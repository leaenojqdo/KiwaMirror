package org.client.scrcpy;

import android.content.Context;
import android.media.MediaCodec;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Surface;

import org.client.scrcpy.decoder.AudioDecoder;
import org.client.scrcpy.decoder.VideoDecoder;
import org.client.scrcpy.model.VideoPacket;
import org.client.scrcpy.utils.AdbHelper;
import org.client.scrcpy.utils.SessionLog;
import org.client.scrcpy.utils.ExecUtil;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client transport for the pinned Genymobile scrcpy server protocol.
 *
 * The server is started through ADB and exposes one abstract local socket.
 * ADB forward maps a local TCP port to it; the client opens video, optional
 * audio, then control sockets in the exact order expected by DesktopConnection.
 */
public final class GenymobileSession {
    private static final String TAG = "Scrcpy";
    private static final String REMOTE_DIR = "/data/local/tmp";
    private static final int CONNECT_TIMEOUT_MS = 500;
    private static final int CONNECT_ATTEMPTS = 18;
    private static final int SOCKET_TIMEOUT_MS = 30000;

    public interface Listener {
        void onConnected(String deviceName, int width, int height);
        void onSizeChanged(int width, int height);
        void onFailure(Throwable error);
    }

    private final Context context;
    private final String serial;
    private final String tag;
    private final String videoCodec;
    private final int localPort;
    private final int maxSize;
    private final int bitRate;
    private final int maxFps;
    private final boolean audioEnabled;
    private final VideoDecoder videoDecoder;
    private final AudioDecoder audioDecoder;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile Surface surface;
    private volatile Socket videoSocket;
    private volatile Socket audioSocket;
    private volatile Socket controlSocket;
    private volatile DataOutputStream controlOutput;
    private volatile Thread serverThread;
    private volatile Thread videoThread;
    private volatile Thread audioThread;
    private volatile Thread deviceMessageThread;
    private volatile String deviceName = "";
    private volatile int width;
    private volatile int height;
    private volatile boolean hevc;
    private volatile VideoPacket.StreamSettings pendingVideoSettings;
    private volatile byte[] pendingAudioConfig;
    private volatile boolean paused;

    public GenymobileSession(Context context, String serial, String tag, String videoCodec, int localPort,
                             int maxSize, int bitRate, int maxFps, boolean audioEnabled,
                             Surface surface, VideoDecoder videoDecoder,
                             AudioDecoder audioDecoder, Listener listener) {
        this.context = context.getApplicationContext();
        this.serial = serial;
        this.tag = tag;
        this.videoCodec = videoCodec;
        this.localPort = localPort;
        this.maxSize = maxSize;
        this.bitRate = bitRate;
        this.maxFps = maxFps;
        this.audioEnabled = audioEnabled;
        this.surface = surface;
        this.videoDecoder = videoDecoder;
        this.audioDecoder = audioDecoder;
        this.listener = listener;
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        if (videoDecoder != null) videoDecoder.start();
        if (audioEnabled && audioDecoder != null) audioDecoder.start();
        Thread worker = new Thread(this::run, "KiwaMirror-GenymobileSession");
        worker.setDaemon(true);
        worker.start();
    }

    private void run() {
        try {
            if (!running.get()) return;
            if (TextUtils.isEmpty(serial) || TextUtils.isEmpty(tag)) {
                throw new IllegalArgumentException("Missing Genymobile device or release selection");
            }
            java.io.File serverJar = EngineManager.getOfficialServerJar(context, tag);
            if (serverJar == null) {
                throw new IOException("The selected Genymobile server is not installed or failed SHA-256 verification");
            }

            int scid = (int) (SystemClock.elapsedRealtime() & 0x7fffffff);
            if (scid == 0) scid = 1;
            String socketName = "scrcpy_" + String.format(Locale.US, "%08x", scid);
            String remoteJar = REMOTE_DIR + "/kiwamirror-scrcpy-server-" + tag.replaceAll("[^A-Za-z0-9._-]", "_") + ".jar";

            String push = AdbHelper.adbCmd(context, "-s", serial, "push",
                    serverJar.getAbsolutePath(), remoteJar);
            if (!running.get()) return;
            if (push == null || push.toLowerCase(Locale.US).contains("failed")) {
                throw new IOException("Could not push official scrcpy server: " + push);
            }
            SessionLog.i("Genymobile server pushed: " + remoteJar);

            AdbHelper.adbCmd(context, "-s", serial, "forward", "--remove", "tcp:" + localPort);
            if (!running.get()) return;
            String forward = AdbHelper.adbCmd(context, "-s", serial, "forward",
                    "tcp:" + localPort, "localabstract:" + socketName);
            if (!running.get()) {
                removeForward();
                return;
            }
            String forwardLower = forward == null ? "" : forward.toLowerCase(Locale.US);
            if (forward == null || forwardLower.contains("error")
                    || forwardLower.contains("cannot") || forwardLower.contains("failed")) {
                throw new IOException("Could not create Genymobile ADB forward: " + forward);
            }
            SessionLog.i("Genymobile ADB forward ready: tcp:" + localPort + " -> " + socketName);

            startRemoteServer(remoteJar, tag, scid, videoCodec);
            if (!running.get()) return;

            // "adb forward" creates the local TCP listener before app_process has
            // necessarily bound its abstract Unix socket. Connecting immediately
            // can therefore succeed locally and then be closed by adbd with EOF.
            // Wait until the remote scrcpy socket is actually present before opening
            // the three protocol channels.
            waitForRemoteSocket(socketName);
            if (!running.get()) return;

            videoSocket = connectForwarded();
            SessionLog.i("Genymobile video channel connected");
            if (audioEnabled) {
                audioSocket = connectForwarded();
                SessionLog.i("Genymobile audio channel connected");
            }
            controlSocket = connectForwarded();
            SessionLog.i("Genymobile control channel connected");
            // Unlike video/audio, the device-to-client control channel may stay
            // silent for long periods. A read timeout would permanently kill
            // clipboard/feedback handling after 30 seconds of inactivity.
            controlSocket.setSoTimeout(0);

            DataInputStream videoInput = new DataInputStream(videoSocket.getInputStream());
            deviceName = GenymobileProtocol.readDeviceName(videoInput);
            int videoCodec = GenymobileProtocol.readCodecId(videoInput);
            if (videoCodec == GenymobileProtocol.VIDEO_H264) {
                hevc = false;
            } else if (videoCodec == GenymobileProtocol.VIDEO_H265) {
                hevc = true;
            } else {
                throw new IOException("Unsupported Genymobile video codec id: 0x"
                        + Integer.toHexString(videoCodec));
            }

            GenymobileProtocol.VideoPacketData initialMeta = GenymobileProtocol.readVideoPacket(videoInput);
            if (!initialMeta.isSessionMeta()) {
                throw new IOException("Genymobile server did not send video session metadata");
            }
            updateSize(initialMeta.sessionMeta.width, initialMeta.sessionMeta.height);
            SessionLog.i("Genymobile handshake device=" + deviceName + " codec="
                    + (hevc ? "h265" : "h264") + " video=" + width + "x" + height);

            if (audioEnabled && audioSocket != null) {
                DataInputStream audioInput = new DataInputStream(audioSocket.getInputStream());
                int audioCodec = GenymobileProtocol.readCodecId(audioInput);
                if (audioCodec != 0 && audioCodec != GenymobileProtocol.AUDIO_AAC) {
                    throw new IOException("Unsupported Genymobile audio codec id: 0x"
                            + Integer.toHexString(audioCodec));
                }
                if (audioCodec == GenymobileProtocol.AUDIO_AAC && audioDecoder != null) {
                    audioThread = new Thread(() -> readAudio(audioInput), "KiwaMirror-GenymobileAudio");
                    audioThread.setDaemon(true);
                    audioThread.start();
                } else {
                    Log.w(TAG, "Genymobile server did not provide AAC audio; continuing with video only");
                }
            }

            controlOutput = new DataOutputStream(controlSocket.getOutputStream());
            startDeviceMessageReader(controlSocket);

            // Publish the completed handshake before the reader can fail. Otherwise
            // an immediate EOF could report failure while the owner still considers
            // the session "not connected", then this callback would mark it online.
            if (listener != null) listener.onConnected(deviceName, width, height);
            if (!running.get()) return;

            videoThread = new Thread(() -> readVideo(videoInput), "KiwaMirror-GenymobileVideo");
            videoThread.setDaemon(true);
            videoThread.start();
        } catch (Throwable error) {
            if (running.get()) {
                Log.e(TAG, "Genymobile engine failed", error);
                SessionLog.e("Genymobile engine failed", error);
                if (listener != null) listener.onFailure(error);
            }
            stop();
        }
    }

    private void startRemoteServer(String remoteJar, String releaseTag, int scid, String selectedVideoCodec) {
        String version = releaseTag.startsWith("v") ? releaseTag.substring(1) : releaseTag;
        java.util.ArrayList<String> args = new java.util.ArrayList<>();
        java.util.Collections.addAll(args,
                "-s", serial,
                "shell",
                "CLASSPATH=" + remoteJar,
                "app_process", "/",
                "com.genymobile.scrcpy.Server",
                version,
                "scid=" + String.format(Locale.US, "%08x", scid),
                "tunnel_forward=true",
                "send_dummy_byte=false",
                "send_device_meta=true",
                "send_stream_meta=true",
                "send_frame_meta=true",
                "video=true",
                "video_codec=" + (Options.CODEC_H265.equalsIgnoreCase(selectedVideoCodec) ? "h265" : "h264"),
                "control=true",
                "audio=" + audioEnabled,
                "audio_codec=aac",
                "log_level=info",
                "cleanup=true");
        if (maxSize > 0) args.add("max_size=" + maxSize);
        if (bitRate > 0) args.add("video_bit_rate=" + bitRate);
        if (maxFps > 0) args.add("max_fps=" + maxFps);

        String[] command = args.toArray(new String[0]);
        serverThread = new Thread(() -> {
            try {
                int exitCode = AdbHelper.adbCmdWithListener(context, new ExecUtil.AdbOutputListener() {
                    @Override public void onLine(String line, boolean isError) {
                        String message = "[scrcpy-server] " + line;
                        if (isError) {
                            Log.e(TAG, message);
                            SessionLog.e(message);
                        } else {
                            Log.i(TAG, message);
                            SessionLog.i(message);
                        }
                    }
                    @Override public void onComplete(int exitCode) {
                        if (running.get()) {
                            String message = "Genymobile server process exited unexpectedly (code "
                                    + exitCode + ")";
                            Log.e(TAG, message);
                            SessionLog.e(message);
                        }
                    }
                }, command);
            } catch (Throwable error) {
                if (running.get()) {
                    Log.e(TAG, "Genymobile ADB server command failed", error);
                    SessionLog.e("Genymobile ADB server command failed", error);
                }
            }
        }, "KiwaMirror-GenymobileServer");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private void waitForRemoteSocket(String socketName) throws IOException, InterruptedException {
        final int attempts = 60;
        final long intervalMs = 150;
        String lastSocketList = "";
        SessionLog.i("Waiting for remote scrcpy socket " + socketName);
        for (int attempt = 0; attempt < attempts && running.get(); attempt++) {
            lastSocketList = AdbHelper.adbCmd(context, "-s", serial, "shell",
                    "cat", "/proc/net/unix");
            if (lastSocketList != null && lastSocketList.contains(socketName)) {
                SessionLog.i("Remote scrcpy socket is listening: " + socketName
                        + " (attempt " + (attempt + 1) + ")");
                return;
            }
            if (serverThread != null && !serverThread.isAlive()) {
                throw new IOException("Genymobile server exited before opening "
                        + socketName + ". Last /proc/net/unix response: " + lastSocketList);
            }
            Thread.sleep(intervalMs);
        }
        if (!running.get()) return;
        throw new IOException("Timed out waiting for remote scrcpy socket " + socketName
                + ". Last /proc/net/unix response: " + lastSocketList);
    }

    private Socket connectForwarded() throws IOException, InterruptedException {
        IOException last = null;
        for (int attempt = 0; attempt < CONNECT_ATTEMPTS && running.get(); attempt++) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", localPort), CONNECT_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.setSoTimeout(SOCKET_TIMEOUT_MS);
                return socket;
            } catch (IOException error) {
                last = error;
                try { socket.close(); } catch (IOException ignored) { }
                Thread.sleep(200);
            }
        }
        throw new IOException("Could not connect to Genymobile forwarded socket", last);
    }

    private void readVideo(DataInputStream input) {
        try {
            while (running.get()) {
                GenymobileProtocol.VideoPacketData packet = GenymobileProtocol.readVideoPacket(input);
                if (packet.isSessionMeta()) {
                    pendingVideoSettings = null;
                    updateSize(packet.sessionMeta.width, packet.sessionMeta.height);
                    continue;
                }
                GenymobileProtocol.Frame frame = packet.frame;
                if (frame.codecConfig) {
                    VideoPacket.StreamSettings settings = VideoPacket.getStreamSettings(frame.data, hevc);
                    pendingVideoSettings = settings;
                    configurePendingVideo();
                } else if (!paused && videoDecoder != null) {
                    int flags = frame.keyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    videoDecoder.decodeSample(frame.data, 0, frame.data.length, frame.pts, flags);
                }
            }
        } catch (Throwable error) {
            if (running.get()) fail(error);
        }
    }

    private void readAudio(DataInputStream input) {
        try {
            while (running.get()) {
                GenymobileProtocol.Frame frame = GenymobileProtocol.readFrame(input);
                if (frame.codecConfig) {
                    pendingAudioConfig = frame.data;
                    if (!paused && audioDecoder != null) audioDecoder.configure(frame.data);
                } else if (!paused && audioDecoder != null) {
                    audioDecoder.decodeSample(frame.data, 0, frame.data.length, frame.pts, 0);
                }
            }
        } catch (Throwable error) {
            if (running.get()) Log.w(TAG, "Genymobile audio stream ended", error);
        }
    }

    private void startDeviceMessageReader(Socket socket) {
        deviceMessageThread = new Thread(() -> {
            try {
                DataInputStream input = new DataInputStream(socket.getInputStream());
                while (running.get()) {
                    int type = input.readUnsignedByte();
                    switch (type) {
                        case 0: {
                            int length = input.readInt();
                            if (length < 0 || length > 262144) throw new IOException("Invalid clipboard message size");
                            input.readFully(new byte[length]);
                            break;
                        }
                        case 1:
                            input.readLong();
                            break;
                        case 2: {
                            input.readUnsignedShort();
                            int length = input.readUnsignedShort();
                            input.readFully(new byte[length]);
                            break;
                        }
                        default:
                            throw new IOException("Unknown Genymobile device message type: " + type);
                    }
                }
            } catch (IOException error) {
                if (running.get()) Log.w(TAG, "Genymobile control feedback stream ended", error);
            }
        }, "KiwaMirror-GenymobileDeviceMessages");
        deviceMessageThread.setDaemon(true);
        deviceMessageThread.start();
    }

    private void updateSize(int newWidth, int newHeight) throws IOException {
        if (newWidth <= 0 || newHeight <= 0 || newWidth > 16384 || newHeight > 16384) {
            throw new IOException("Invalid Genymobile screen size: " + newWidth + "x" + newHeight);
        }
        width = newWidth;
        height = newHeight;
        if (listener != null) listener.onSizeChanged(newWidth, newHeight);
    }

    private void configurePendingVideo() {
        VideoPacket.StreamSettings settings = pendingVideoSettings;
        Surface target = surface;
        if (settings == null || target == null || videoDecoder == null || paused) return;
        if (android.os.Build.VERSION.SDK_INT >= 26 && !target.isValid()) return;
        videoDecoder.configure(target, width, height, settings.sps, settings.pps,
                hevc ? "video/hevc" : "video/avc");
    }

    public void setSurface(Surface surface) {
        this.surface = surface;
        configurePendingVideo();
    }

    public void pause() {
        paused = true;
        if (videoDecoder != null) videoDecoder.stop();
        if (audioDecoder != null) audioDecoder.stop();
    }

    public void resume() {
        paused = false;
        if (videoDecoder != null) videoDecoder.start();
        if (audioDecoder != null) {
            audioDecoder.start();
            byte[] config = pendingAudioConfig;
            if (config != null) audioDecoder.configure(config);
        }
        configurePendingVideo();
        resetVideo();
    }

    public void sendKeyPress(int keyCode) {
        DataOutputStream output = controlOutput;
        if (!running.get() || output == null) return;
        try {
            synchronized (output) {
                GenymobileProtocol.writeKeyPress(output, keyCode);
            }
        } catch (IOException error) {
            fail(error);
        }
    }

    public void sendTouch(int action, long pointerId, int x, int y, float pressure,
                          int actionButton, int buttons) {
        DataOutputStream output = controlOutput;
        int currentWidth = width;
        int currentHeight = height;
        if (!running.get() || output == null || currentWidth <= 0 || currentHeight <= 0) return;
        int fixedPressure = Math.max(0, Math.min(65535, Math.round(pressure * 65535f)));
        try {
            synchronized (output) {
                GenymobileProtocol.writeTouch(output, action, pointerId, x, y,
                        currentWidth, currentHeight, fixedPressure, actionButton, buttons);
            }
        } catch (IOException error) {
            fail(error);
        }
    }

    public void resetVideo() {
        DataOutputStream output = controlOutput;
        if (!running.get() || output == null) return;
        try {
            synchronized (output) {
                output.writeByte(17); // ControlMessage.TYPE_RESET_VIDEO
                output.flush();
            }
        } catch (IOException error) {
            fail(error);
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public String getDeviceName() { return deviceName; }

    private void fail(Throwable error) {
        if (!running.compareAndSet(true, false)) return;
        SessionLog.e("Genymobile media/control stream failed", error);
        if (listener != null) listener.onFailure(error);
        closeSockets();
        stopDecoders();
        removeForward();
    }

    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        if (wasRunning) SessionLog.i("Stopping Genymobile session " + tag);
        closeSockets();
        if (wasRunning) stopDecoders();
        removeForward();
    }

    private void removeForward() {
        Thread cleanup = new Thread(() ->
                AdbHelper.adbCmd(context, "-s", serial, "forward", "--remove", "tcp:" + localPort),
                "KiwaMirror-GenymobileCleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private void stopDecoders() {
        if (videoDecoder != null) videoDecoder.stop();
        if (audioDecoder != null) audioDecoder.stop();
    }

    private void closeSockets() {
        close(videoSocket);
        close(audioSocket);
        close(controlSocket);
        videoSocket = null;
        audioSocket = null;
        controlSocket = null;
        controlOutput = null;
    }

    private static void close(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }
}
