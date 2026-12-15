package org.client.scrcpy.decoder;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Surface video decoder.
 *
 * Network input is deliberately decoupled from MediaCodec: the old implementation called
 * dequeueInputBuffer(-1) on the socket reader thread and continuously polled output buffers
 * with a zero timeout. A slow decoder could therefore stop socket reads, while the output
 * thread could spin at full CPU when idle.
 */
public class VideoDecoder {
    private static final String TAG = "Scrcpy";
    private static final int QUEUE_CAPACITY = 6;
    private static final long INPUT_TIMEOUT_US = 5_000;
    private static final long OUTPUT_TIMEOUT_US = 2_000;

    private final ArrayBlockingQueue<Frame> frames = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean configured = new AtomicBoolean(false);
    private final AtomicBoolean awaitingKeyFrame = new AtomicBoolean(true);
    private volatile Worker worker;
    private volatile Config pendingConfig;
    private volatile Config lastConfig;
    private int recoveryAttempts;
    private volatile MediaCodec codec;
    private volatile boolean lowLatencyEnabled;

    public void decodeSample(byte[] data, int offset, int size, long presentationTimeUs, int flags) {
        if (data == null || size <= 0 || offset < 0 || offset + size > data.length) {
            return;
        }
        boolean keyFrame = (flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
        if (awaitingKeyFrame.get()) {
            if (!keyFrame) {
                return;
            }
            awaitingKeyFrame.set(false);
        }

        // The socket reader reuses packet buffers; the decoder queue owns its copy.
        byte[] copy = Arrays.copyOfRange(data, offset, offset + size);
        Frame frame = new Frame(copy, presentationTimeUs, flags);
        if (!frames.offer(frame)) {
            // Never let a slow decoder create an unbounded latency/memory backlog.
            // Resume only at a clean H.264/HEVC random-access frame.
            frames.clear();
            awaitingKeyFrame.set(true);
            Log.w(TAG, "Decoder queue saturated; dropping backlog and waiting for key frame");
            if (keyFrame) {
                awaitingKeyFrame.set(false);
                frames.offer(frame);
            }
        }
    }

    public void configure(Surface surface, int width, int height, ByteBuffer csd0, ByteBuffer csd1) {
        configure(surface, width, height, csd0, csd1, "video/avc");
    }

    public void configure(Surface surface, int width, int height, ByteBuffer csd0,
                          ByteBuffer csd1, String mimeType) {
        if (surface == null || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !surface.isValid())) {
            Log.e(TAG, "Decoder configure skipped: surface is null or invalid");
            return;
        }
        if (width <= 0 || height <= 0) {
            Log.e(TAG, "Decoder configure skipped: invalid size " + width + "x" + height);
            return;
        }
        ByteBuffer config0 = duplicate(csd0);
        ByteBuffer config1 = duplicate(csd1);
        pendingConfig = new Config(surface, width, height, config0, config1,
                TextUtils.isEmpty(mimeType) ? "video/avc" : mimeType);
        frames.clear();
        awaitingKeyFrame.set(true);
        configured.set(false);
        ensureWorker();
    }

    public synchronized void start() {
        ensureWorker();
    }

    public synchronized void stop() {
        Worker current = worker;
        worker = null;
        if (current != null) {
            current.shutdown();
            current.interrupt();
            try {
                current.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        releaseCodec();
        configured.set(false);
        frames.clear();
        pendingConfig = null;
        awaitingKeyFrame.set(true);
    }

    private synchronized void ensureWorker() {
        if (worker == null || !worker.isAlive()) {
            worker = new Worker();
            worker.start();
        }
    }

    private static ByteBuffer duplicate(ByteBuffer source) {
        if (source == null) return null;
        ByteBuffer copy = ByteBuffer.allocate(source.remaining());
        copy.put(source.duplicate());
        copy.flip();
        return copy;
    }

    private void configureCodec(Config config) {
        releaseCodec();
        lastConfig = config;
        String mime = config.mime;
        MediaFormat format = MediaFormat.createVideoFormat(mime, config.width, config.height);
        if (config.csd0 != null) format.setByteBuffer("csd-0", config.csd0.duplicate());
        if (config.csd1 != null && "video/avc".equals(mime)) {
            format.setByteBuffer("csd-1", config.csd1.duplicate());
        }

        MediaCodec created = null;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                lowLatencyEnabled = true;
            }
            created = MediaCodec.createDecoderByType(mime);
            created.configure(format, config.surface, null, 0);
            created.start();
        } catch (Exception lowLatencyFailure) {
            Log.w(TAG, "Decoder configure with low-latency failed; retrying standard mode",
                    lowLatencyFailure);
            if (created != null) {
                try { created.release(); } catch (Exception ignored) { }
                created = null;
            }
            try {
                MediaFormat fallback = MediaFormat.createVideoFormat(mime, config.width, config.height);
                if (config.csd0 != null) fallback.setByteBuffer("csd-0", config.csd0.duplicate());
                if (config.csd1 != null && "video/avc".equals(mime)) {
                    fallback.setByteBuffer("csd-1", config.csd1.duplicate());
                }
                created = MediaCodec.createDecoderByType(mime);
                created.configure(fallback, config.surface, null, 0);
                created.start();
                lowLatencyEnabled = false;
            } catch (Exception fallbackFailure) {
                if (created != null) {
                    try { created.release(); } catch (Exception ignored) { }
                    created = null;
                }
                try {
                    created = createSoftwareDecoder(mime);
                    if (created == null) throw new IllegalStateException("No compatible software decoder found", fallbackFailure);
                    MediaFormat softwareFormat = MediaFormat.createVideoFormat(mime, config.width, config.height);
                    if (config.csd0 != null) softwareFormat.setByteBuffer("csd-0", config.csd0.duplicate());
                    if (config.csd1 != null && "video/avc".equals(mime)) {
                        softwareFormat.setByteBuffer("csd-1", config.csd1.duplicate());
                    }
                    created.configure(softwareFormat, config.surface, null, 0);
                    created.start();
                    lowLatencyEnabled = false;
                    Log.w(TAG, "Hardware decoder unavailable; using software decoder " + created.getName());
                } catch (Exception softwareFailure) {
                    if (created != null) {
                        try { created.release(); } catch (Exception ignored) { }
                    }
                    configured.set(false);
                    Log.e(TAG, "Hardware and software decoder configuration failed for " + mime
                            + " " + config.width + "x" + config.height, softwareFailure);
                    throw new IllegalStateException("No decoder could configure " + mime, softwareFailure);
                }
            }
        }

        codec = created;
        configured.set(true);
        Log.i(TAG, "Decoder ready name=" + created.getName() + " mime=" + mime
                + " size=" + config.width + "x" + config.height
                + " lowLatency=" + lowLatencyEnabled);
    }

    private MediaCodec createSoftwareDecoder(String mime) throws java.io.IOException {
        MediaCodecList list = new MediaCodecList(MediaCodecList.ALL_CODECS);
        for (MediaCodecInfo info : list.getCodecInfos()) {
            if (info.isEncoder()) continue;
            boolean supportsMime = false;
            for (String supported : info.getSupportedTypes()) {
                if (mime.equalsIgnoreCase(supported)) {
                    supportsMime = true;
                    break;
                }
            }
            if (!supportsMime) continue;
            String name = info.getName();
            boolean software = Build.VERSION.SDK_INT >= 29
                    ? info.isSoftwareOnly()
                    : name.startsWith("OMX.google.") || name.startsWith("c2.android.");
            if (software) return MediaCodec.createByCodecName(name);
        }
        return null;
    }

    private void releaseCodec() {
        MediaCodec current = codec;
        codec = null;
        configured.set(false);
        if (current != null) {
            try { current.stop(); } catch (Exception ignored) { }
            try { current.release(); } catch (Exception ignored) { }
        }
    }

    private final class Worker extends Thread {
        private volatile boolean running = true;

        Worker() {
            super("Scrcpy-VideoDecoder");
        }

        void shutdown() {
            running = false;
        }

        @Override
        public void run() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (running) {
                try {
                    Config config = pendingConfig;
                    if (config != null) {
                        pendingConfig = null;
                        configureCodec(config);
                    }

                    MediaCodec active = codec;
                    if (!configured.get() || active == null) {
                        Thread.sleep(5);
                        continue;
                    }

                    Frame frame = frames.poll(2, TimeUnit.MILLISECONDS);
                    if (frame != null) {
                        int inputIndex = active.dequeueInputBuffer(INPUT_TIMEOUT_US);
                        if (inputIndex >= 0) {
                            ByteBuffer input = active.getInputBuffer(inputIndex);
                            if (input != null && input.capacity() >= frame.data.length) {
                                input.clear();
                                input.put(frame.data);
                                active.queueInputBuffer(inputIndex, 0, frame.data.length,
                                        frame.ptsUs, frame.flags);
                            } else {
                                active.queueInputBuffer(inputIndex, 0, 0, frame.ptsUs, 0);
                                awaitingKeyFrame.set(true);
                                frames.clear();
                                Log.w(TAG, "Decoder input buffer too small; waiting for next key frame");
                            }
                        } else {
                            Log.w(TAG, "Decoder input buffer unavailable; waiting for next key frame");
                            awaitingKeyFrame.set(true);
                            frames.clear();
                        }
                    }

                    int outputIndex = active.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US);
                    if (outputIndex >= 0) {
                        active.releaseOutputBuffer(outputIndex, true);
                        recoveryAttempts = 0;
                    }
                } catch (InterruptedException e) {
                    if (!running) break;
                } catch (IllegalStateException | IllegalArgumentException e) {
                    configured.set(false);
                    releaseCodec();
                    frames.clear();
                    awaitingKeyFrame.set(true);
                    if (lastConfig != null && ++recoveryAttempts <= 3) {
                        Log.w(TAG, "Recovering video decoder (attempt " + recoveryAttempts + "/3)", e);
                        pendingConfig = lastConfig;
                        try { Thread.sleep(250); } catch (InterruptedException ignored) {
                            if (!running) break;
                        }
                    } else {
                        Log.e(TAG, "Video decoder stopped after bounded recovery attempts", e);
                        lastConfig = null;
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {
                            if (!running) break;
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "VideoDecoder worker error", e);
                    try { Thread.sleep(20); } catch (InterruptedException ignored) {
                        if (!running) break;
                    }
                }
            }
            releaseCodec();
        }
    }

    private static final class Config {
        final Surface surface;
        final int width;
        final int height;
        final ByteBuffer csd0;
        final ByteBuffer csd1;
        final String mime;

        Config(Surface surface, int width, int height, ByteBuffer csd0,
               ByteBuffer csd1, String mime) {
            this.surface = surface;
            this.width = width;
            this.height = height;
            this.csd0 = csd0;
            this.csd1 = csd1;
            this.mime = mime;
        }
    }

    private static final class Frame {
        final byte[] data;
        final long ptsUs;
        final int flags;

        Frame(byte[] data, long ptsUs, int flags) {
            this.data = data;
            this.ptsUs = ptsUs;
            this.flags = flags;
        }
    }
}
