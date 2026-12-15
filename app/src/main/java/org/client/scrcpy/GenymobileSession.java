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
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client transport for the pinned Genymobile scrcpy server protocol.
 *
 * The server is started through ADB and connects back through an ADB reverse
 * tunnel. The client accepts video, optional audio, then control sockets in
 * the exact order expected by Genymobile's DesktopConnection.
 */
public final class GenymobileSession {
    private static final String TAG = "Scrcpy";
    private static final String REMOTE_DIR = "/data/local/tmp";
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
    private volatile ServerSocket reverseServerSocket;
    private volatile Socket videoSocket;
    private volatile Socket audioSocket;
    private volatile Socket controlSocket;
    private volatile DataOutputStream controlOutput;
    private volatile Thread serverThread;
    private volatile Thread workerThread;
    private final AtomicBoolean cleanupStarted = new AtomicBoolean(false);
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
        workerThread = worker;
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
            currentScid = scid;
            String socketName = "scrcpy_" + String.format(Locale.US, "%08x", scid);
            String remoteJar = REMOTE_DIR + "/kiwamirror-scrcpy-server-" + tag.replaceAll("[^A-Za-z0-9._-]", "_") + ".jar";

            String push = AdbHelper.adbCmd(context, "-s", serial, "push",
                    serverJar.getAbsolutePath(), remoteJar);
            if (!running.get()) return;
            if (push == null || push.toLowerCase(Locale.US).contains("failed")) {
                throw new IOException("Could not push official scrcpy server: " + push);
            }
            SessionLog.i("Genymobile server pushed: " + remoteJar);

            // Remove only this device's previous forward. The old bundled engine
            // may have left it behind; never use --remove-all because other devices
            // can have independent ADB sessions.
            AdbHelper.adbCmd(context, "-s", serial, "forward", "--remove", "tcp:" + localPort);

            // Use scrcpy's default reverse tunnel: the app listens locally and
            // the remote server connects through "adb reverse". Prefer the normal
            // port, but fall back to an OS-assigned loopback port if another device
            // already owns it.
            ServerSocket reverseListener = new ServerSocket();
            reverseListener.setReuseAddress(true);
            try {
                reverseListener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), localPort));
            } catch (BindException portBusy) {
                try { reverseListener.close(); } catch (IOException ignored) { }
                reverseListener = new ServerSocket();
                reverseListener.setReuseAddress(true);
                reverseListener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
                SessionLog.i("Preferred Genymobile port " + localPort
                        + " is busy; using isolated port " + reverseListener.getLocalPort());
            }
            int reversePort = reverseListener.getLocalPort();
            reverseListener.setSoTimeout(20000);
            reverseServerSocket = reverseListener;
            if (!running.get()) return;

            String reverse = AdbHelper.adbCmd(context, "-s", serial, "reverse",
                    "localabstract:" + socketName, "tcp:" + reversePort);
            if (!running.get()) {
                removeReverse();
                return;
            }
            String reverseLower = reverse == null ? "" : reverse.toLowerCase(Locale.US);
            String reverseList = AdbHelper.adbCmd(context, "-s", serial, "reverse", "--list");
            if (!running.get()) {
                removeReverse();
                return;
            }
            if (reverseLower.contains("error") || reverseLower.contains("cannot")
                    || reverseLower.contains("failed") || reverseList == null
                    || !reverseList.contains("localabstract:" + socketName)
                    || !reverseList.contains("tcp:" + reversePort)) {
                throw new IOException("Genymobile ADB reverse mapping was not created. "
                        + "Command output: " + reverse + "; active mappings: " + reverseList);
            }
            SessionLog.i("Genymobile ADB reverse verified: " + socketName + " -> tcp:" + reversePort);

            startRemoteServer(remoteJar, tag, scid, videoCodec);
            if (!running.get()) return;

            videoSocket = acceptReverse(reverseListener, "video");
            if (audioEnabled) audioSocket = acceptReverse(reverseListener, "audio");
            controlSocket = acceptReverse(reverseListener, "control");
            SessionLog.i("Genymobile reverse channels accepted: video"
                    + (audioEnabled ? ", audio" : "") + ", control");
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
                "tunnel_forward=false",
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

    private Socket acceptReverse(ServerSocket listener, String channel)
            throws IOException {
        if (!running.get()) throw new IOException("Session stopped before " + channel + " channel");
        Socket socket = listener.accept();
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        socket.setSoTimeout(SOCKET_TIMEOUT_MS);
        SessionLog.i("Genymobile " + channel + " reverse channel accepted");
        return socket;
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

    public boolean sendText(String text) {
        DataOutputStream output = controlOutput;
        if (!running.get() || output == null || text == null || text.isEmpty()) return false;
        try {
            synchronized (output) {
                GenymobileProtocol.writeText(output, text);
            }
            return true;
        } catch (IOException error) {
            fail(error);
            return false;
        }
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
        stop();
    }

    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        if (wasRunning) SessionLog.i("Stopping Genymobile session " + tag);
        closeSockets();
        stopDecoders();
        Thread worker = workerThread;
        if (worker != null && worker != Thread.currentThread()) worker.interrupt();
        if (!cleanupStarted.compareAndSet(false, true)) return;
        Thread cleanup = new Thread(() -> {
            try {
                // Remove only this device's reverse mapping before a subsequent session can reuse the listener.
                Thread sessionWorker = workerThread;
                if (sessionWorker != null && sessionWorker != Thread.currentThread()) sessionWorker.join(2500L);
                removeReverse();
                Thread server = serverThread;
                if (server != null && server != Thread.currentThread()) server.join(2500L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Throwable error) {
                Log.w(TAG, "Genymobile cleanup did not complete cleanly", error);
                SessionLog.e("Genymobile cleanup failed", error);
            }
        }, "KiwaMirror-GenymobileCleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private void removeReverse() {
        try {
            AdbHelper.adbCmd(context, "-s", serial, "reverse", "--remove",
                    "localabstract:scrcpy_" + String.format(Locale.US, "%08x", currentScid));
        } catch (Throwable error) {
            Log.w(TAG, "Could not remove Genymobile ADB reverse", error);
        }
        ServerSocket listener = reverseServerSocket;
        reverseServerSocket = null;
        if (listener != null) {
            try { listener.close(); } catch (IOException ignored) { }
        }
    }

    private volatile int currentScid;

    private void stopDecoders() {
        if (videoDecoder != null) videoDecoder.stop();
        if (audioDecoder != null) audioDecoder.stop();
    }

    private void closeSockets() {
        ServerSocket listener = reverseServerSocket;
        reverseServerSocket = null;
        if (listener != null) {
            try { listener.close(); } catch (IOException ignored) { }
        }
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
