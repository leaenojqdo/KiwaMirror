package org.client.scrcpy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Wire primitives for the pinned Genymobile scrcpy v5.1 server protocol. */
public final class GenymobileProtocol {
    public static final int VIDEO_H264 = 0x68323634;
    public static final int VIDEO_H265 = 0x68323635;
    public static final int AUDIO_AAC = 0x00616163;
    public static final long PACKET_FLAG_SESSION = 1L << 63;
    public static final long PACKET_FLAG_CONFIG = 1L << 62;
    public static final long PACKET_FLAG_KEY_FRAME = 1L << 61;
    public static final long PTS_MASK = (1L << 61) - 1;
    public static final int DEVICE_NAME_LENGTH = 64;
    public static final int MAX_FRAME_SIZE = 4 * 1024 * 1024;

    private static final int CONTROL_INJECT_KEYCODE = 0;
    private static final int CONTROL_INJECT_TOUCH_EVENT = 2;

    private GenymobileProtocol() { }

    public static String readDeviceName(DataInputStream input) throws IOException {
        byte[] bytes = new byte[DEVICE_NAME_LENGTH];
        input.readFully(bytes);
        int length = 0;
        while (length < bytes.length && bytes[length] != 0) length++;
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    public static int readCodecId(DataInputStream input) throws IOException {
        return input.readInt();
    }

    public static VideoSessionMeta readVideoSessionMeta(DataInputStream input) throws IOException {
        int flags = input.readInt();
        int width = input.readInt();
        int height = input.readInt();
        if ((flags & 0x80000000) == 0) {
            throw new IOException("Missing Genymobile video session metadata flag");
        }
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            throw new IOException("Invalid Genymobile video resolution: " + width + "x" + height);
        }
        return new VideoSessionMeta(width, height, (flags & 1) != 0);
    }

    public static VideoPacketData readVideoPacket(DataInputStream input) throws IOException {
        long header = input.readLong();
        if ((header & PACKET_FLAG_SESSION) != 0) {
            int flags = (int) (header >>> 32);
            int width = (int) header;
            int height = input.readInt();
            if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
                throw new IOException("Invalid Genymobile video resolution: " + width + "x" + height);
            }
            return new VideoPacketData(new VideoSessionMeta(width, height, (flags & 1) != 0), null);
        }
        return new VideoPacketData(null, readFramePayload(input, header));
    }

    public static Frame readFrame(DataInputStream input) throws IOException {
        long header = input.readLong();
        if ((header & PACKET_FLAG_SESSION) != 0) {
            throw new IOException("Unexpected session metadata in media frame stream");
        }
        return readFramePayload(input, header);
    }

    private static Frame readFramePayload(DataInputStream input, long ptsAndFlags) throws IOException {
        int size = input.readInt();
        if (size <= 0 || size > MAX_FRAME_SIZE) {
            throw new IOException("Invalid Genymobile frame size: " + size);
        }
        byte[] data = new byte[size];
        input.readFully(data);
        return new Frame(ptsAndFlags & PTS_MASK, data,
                (ptsAndFlags & PACKET_FLAG_CONFIG) != 0,
                (ptsAndFlags & PACKET_FLAG_KEY_FRAME) != 0);
    }

    public static void writeText(DataOutputStream output, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 4096) {
            throw new IOException("Invalid text input length");
        }
        // scrcpy ControlMessage.TYPE_INJECT_TEXT
        output.writeByte(1);
        output.writeInt(bytes.length);
        output.write(bytes);
        output.flush();
    }

    public static void writeKeyPress(DataOutputStream output, int keyCode) throws IOException {
        writeKey(output, 0, keyCode, 0, 0);
        writeKey(output, 1, keyCode, 0, 0);
        output.flush();
    }

    public static void writeKey(DataOutputStream output, int action, int keyCode,
                                int repeat, int metaState) throws IOException {
        output.writeByte(CONTROL_INJECT_KEYCODE);
        output.writeByte(action);
        output.writeInt(keyCode);
        output.writeInt(repeat);
        output.writeInt(metaState);
    }

    public static void writeTouch(DataOutputStream output, int action, long pointerId,
                                  int x, int y, int screenWidth, int screenHeight,
                                  int pressure, int actionButton, int buttons) throws IOException {
        if (screenWidth <= 0 || screenHeight <= 0 || screenWidth > 65535 || screenHeight > 65535) {
            throw new IOException("Unsupported touch coordinate space: " + screenWidth + "x" + screenHeight);
        }
        if (pressure < 0 || pressure > 65535) throw new IOException("Invalid touch pressure");
        output.writeByte(CONTROL_INJECT_TOUCH_EVENT);
        output.writeByte(action & 0xff);
        output.writeLong(pointerId);
        output.writeInt(x);
        output.writeInt(y);
        output.writeShort(screenWidth);
        output.writeShort(screenHeight);
        output.writeShort(pressure);
        output.writeInt(actionButton);
        output.writeInt(buttons);
        output.flush();
    }

    public static final class VideoSessionMeta {
        public final int width;
        public final int height;
        public final boolean clientResize;

        VideoSessionMeta(int width, int height, boolean clientResize) {
            this.width = width;
            this.height = height;
            this.clientResize = clientResize;
        }
    }

    public static final class VideoPacketData {
        public final VideoSessionMeta sessionMeta;
        public final Frame frame;
        VideoPacketData(VideoSessionMeta sessionMeta, Frame frame) {
            this.sessionMeta = sessionMeta;
            this.frame = frame;
        }
        public boolean isSessionMeta() { return sessionMeta != null; }
    }

    public static final class Frame {
        public final long pts;
        public final byte[] data;
        public final boolean codecConfig;
        public final boolean keyFrame;

        Frame(long pts, byte[] data, boolean codecConfig, boolean keyFrame) {
            this.pts = pts;
            this.data = data;
            this.codecConfig = codecConfig;
            this.keyFrame = keyFrame;
        }
    }
}
