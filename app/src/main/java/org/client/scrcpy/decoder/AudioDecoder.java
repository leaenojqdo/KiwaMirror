package org.client.scrcpy.decoder;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AAC decoder with a bounded input queue.
 *
 * The socket reader must never wait indefinitely for a MediaCodec input buffer:
 * doing so stops reading the shared audio/video TCP stream and creates
 * head-of-line blocking for the video decoder.
 */
public class AudioDecoder {

    public static final String MIMETYPE_AUDIO_AAC = "audio/mp4a-latm";
    private static final String TAG = "Scrcpy";
    private static final int SAMPLE_RATE = 48000;
    private static final int CHANNEL_COUNT = 2;
    private static final int INPUT_QUEUE_CAPACITY = 12;

    private volatile Worker worker;

    public void decodeSample(byte[] data, int offset, int size,
                             long presentationTimeUs, int flags) {
        Worker current = worker;
        if (current != null) {
            current.enqueue(data, offset, size, presentationTimeUs, flags);
        }
    }

    public void configure(byte[] data) {
        Worker current = worker;
        if (current != null && data != null && data.length > 0) {
            current.setConfig(data);
        }
    }

    public synchronized void start() {
        if (worker == null || !worker.isAlive()) {
            worker = new Worker();
            worker.start();
        }
    }

    public synchronized void stop() {
        Worker current = worker;
        worker = null;
        if (current != null) {
            current.shutdown();
            current.interrupt();
            try {
                current.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class EncodedFrame {
        final byte[] data;
        final long presentationTimeUs;
        final int flags;

        EncodedFrame(byte[] data, long presentationTimeUs, int flags) {
            this.data = data;
            this.presentationTimeUs = presentationTimeUs;
            this.flags = flags;
        }
    }

    private final class Worker extends Thread {
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final ArrayBlockingQueue<EncodedFrame> inputQueue =
                new ArrayBlockingQueue<>(INPUT_QUEUE_CAPACITY);

        private volatile byte[] pendingConfig;
        private volatile byte[] lastConfig;
        private int recoveryAttempts;
        private MediaCodec codec;
        private AudioTrack audioTrack;

        Worker() {
            super("Scrcpy-AudioDecoder");
        }

        void shutdown() {
            running.set(false);
            inputQueue.clear();
        }

        void setConfig(byte[] data) {
            pendingConfig = Arrays.copyOf(data, data.length);
            recoveryAttempts = 0;
            inputQueue.clear();
        }

        void enqueue(byte[] data, int offset, int size, long ptsUs, int flags) {
            if (!running.get() || data == null || size <= 0
                    || offset < 0 || offset + size > data.length) {
                return;
            }
            byte[] copy = Arrays.copyOfRange(data, offset, offset + size);
            EncodedFrame frame = new EncodedFrame(copy, ptsUs, flags);
            if (!inputQueue.offer(frame)) {
                // Prefer fresh audio over playing an increasingly stale backlog.
                inputQueue.poll();
                inputQueue.offer(frame);
            }
        }

        @Override
        public void run() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try {
                while (running.get()) {
                    try {
                        byte[] config = pendingConfig;
                        if (config != null) {
                            pendingConfig = null;
                            configureCodec(config);
                        }

                        if (codec == null || audioTrack == null) {
                            Thread.sleep(5);
                            continue;
                        }

                        EncodedFrame frame = inputQueue.poll(2, TimeUnit.MILLISECONDS);
                        if (frame != null) {
                            queueInput(frame);
                        }
                        drainOutput(info);
                    } catch (InterruptedException e) {
                        if (!running.get()) {
                            break;
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Audio decoder worker failed; resetting codec", e);
                        releaseAudioPipeline();
                        if (lastConfig != null && ++recoveryAttempts <= 3) {
                            pendingConfig = Arrays.copyOf(lastConfig, lastConfig.length);
                            try { Thread.sleep(250); } catch (InterruptedException ignored) {
                                if (!running.get()) break;
                            }
                        } else if (recoveryAttempts > 3) {
                            Log.e(TAG, "Audio decoder disabled after repeated codec failures");
                            lastConfig = null;
                        }
                    }
                }
            } finally {
                releaseAudioPipeline();
            }
        }

        private void configureCodec(byte[] csd0) throws IOException {
            releaseAudioPipeline();
            lastConfig = Arrays.copyOf(csd0, csd0.length);

            MediaFormat format = MediaFormat.createAudioFormat(
                    MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNEL_COUNT);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));

            MediaCodec created = MediaCodec.createDecoderByType(MIMETYPE_AUDIO_AAC);
            try {
                created.configure(format, null, null, 0);
                created.start();

                int bufferSize = AudioTrack.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT);
                if (bufferSize <= 0) {
                    throw new IllegalStateException("Invalid AudioTrack buffer size: " + bufferSize);
                }
                AudioTrack track = new AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(bufferSize * 2, 4096),
                        AudioTrack.MODE_STREAM);
                if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                    track.release();
                    throw new IllegalStateException("AudioTrack initialization failed");
                }
                track.play();

                codec = created;
                audioTrack = track;
                Log.i(TAG, "Audio decoder ready name=" + created.getName()
                        + " sampleRate=" + SAMPLE_RATE + " channels=" + CHANNEL_COUNT);
            } catch (RuntimeException e) {
                try { created.stop(); } catch (Exception ignored) { }
                try { created.release(); } catch (Exception ignored) { }
                throw e;
            }
        }

        private void queueInput(EncodedFrame frame) {
            MediaCodec active = codec;
            if (active == null) return;

            int index = active.dequeueInputBuffer(5000);
            if (index < 0) {
                // Drop this packet rather than blocking the socket reader.
                return;
            }

            ByteBuffer input = active.getInputBuffer(index);
            if (input == null || frame.data.length > input.capacity()) {
                active.queueInputBuffer(index, 0, 0,
                        frame.presentationTimeUs, 0);
                Log.w(TAG, "Audio input buffer too small; packet dropped");
                return;
            }

            input.clear();
            input.put(frame.data);
            active.queueInputBuffer(index, 0, frame.data.length,
                    frame.presentationTimeUs, frame.flags);
        }

        private void drainOutput(MediaCodec.BufferInfo info) {
            MediaCodec active = codec;
            AudioTrack track = audioTrack;
            if (active == null || track == null) return;

            int index = active.dequeueOutputBuffer(info, 2000);
            if (index < 0) return;

            try {
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }
                ByteBuffer output = active.getOutputBuffer(index);
                if (output != null && info.size > 0) {
                    output.position(info.offset);
                    output.limit(info.offset + info.size);
                    byte[] pcm = new byte[info.size];
                    output.get(pcm);
                    int offset = 0;
                    while (offset < pcm.length && running.get()) {
                        int written = track.write(pcm, offset, pcm.length - offset,
                                AudioTrack.WRITE_BLOCKING);
                        if (written < 0) {
                            throw new IllegalStateException("AudioTrack write failed: " + written);
                        }
                        if (written == 0) {
                            break;
                        }
                        offset += written;
                    }
                    if (offset < pcm.length && running.get()) {
                        Log.w(TAG, "AudioTrack accepted only " + offset + "/" + pcm.length + " PCM bytes");
                    }
                    recoveryAttempts = 0;
                }
            } finally {
                active.releaseOutputBuffer(index, false);
            }
        }

        private void releaseAudioPipeline() {
            AudioTrack track = audioTrack;
            audioTrack = null;
            if (track != null) {
                try { track.pause(); } catch (Exception ignored) { }
                try { track.flush(); } catch (Exception ignored) { }
                try { track.stop(); } catch (Exception ignored) { }
                track.release();
            }

            MediaCodec active = codec;
            codec = null;
            if (active != null) {
                try { active.stop(); } catch (Exception ignored) { }
                active.release();
            }
        }
    }
}
