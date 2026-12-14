package org.client.scrcpy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import org.junit.Test;

public class GenymobileProtocolTest {
    @Test
    public void readsDeviceNameAndVideoSessionMetadata() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] name = new byte[GenymobileProtocol.DEVICE_NAME_LENGTH];
        byte[] encoded = "moto e32".getBytes("UTF-8");
        System.arraycopy(encoded, 0, name, 0, encoded.length);
        bytes.write(name);
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(0x80000000);
        output.writeInt(720);
        output.writeInt(1600);

        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals("moto e32", GenymobileProtocol.readDeviceName(input));
        GenymobileProtocol.VideoSessionMeta meta = GenymobileProtocol.readVideoSessionMeta(input);
        assertEquals(720, meta.width);
        assertEquals(1600, meta.height);
        assertFalse(meta.clientResize);
    }

    @Test
    public void parsesConfigAndKeyFrameFlags() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        byte[] payload = new byte[] {1, 2, 3, 4};
        output.writeLong(GenymobileProtocol.PACKET_FLAG_CONFIG);
        output.writeInt(payload.length);
        output.write(payload);
        output.writeLong(123456L | GenymobileProtocol.PACKET_FLAG_KEY_FRAME);
        output.writeInt(payload.length);
        output.write(payload);

        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        GenymobileProtocol.Frame config = GenymobileProtocol.readFrame(input);
        assertTrue(config.codecConfig);
        assertFalse(config.keyFrame);
        assertEquals(0, config.pts);
        GenymobileProtocol.Frame frame = GenymobileProtocol.readFrame(input);
        assertFalse(frame.codecConfig);
        assertTrue(frame.keyFrame);
        assertEquals(123456L, frame.pts);
    }

    @Test
    public void readsSessionMetadataInsideVideoStreamWithoutTreatingItAsAFrame() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeLong(GenymobileProtocol.PACKET_FLAG_SESSION | 1080L);
        output.writeInt(2400);
        output.writeLong(GenymobileProtocol.PACKET_FLAG_CONFIG);
        output.writeInt(3);
        output.write(new byte[] {1, 2, 3});

        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        GenymobileProtocol.VideoPacketData session = GenymobileProtocol.readVideoPacket(input);
        assertTrue(session.isSessionMeta());
        assertEquals(1080, session.sessionMeta.width);
        assertEquals(2400, session.sessionMeta.height);
        GenymobileProtocol.VideoPacketData frame = GenymobileProtocol.readVideoPacket(input);
        assertFalse(frame.isSessionMeta());
        assertNotNull(frame.frame);
        assertTrue(frame.frame.codecConfig);
        assertEquals(3, frame.frame.data.length);
    }

    @Test
    public void writesControlMessagesInBigEndianProtocolOrder() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        GenymobileProtocol.writeTouch(output, 0, 7L, 100, 200, 720, 1600, 65535, 0, 1);

        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(2, input.readUnsignedByte());
        assertEquals(0, input.readUnsignedByte());
        assertEquals(7L, input.readLong());
        assertEquals(100, input.readInt());
        assertEquals(200, input.readInt());
        assertEquals(720, input.readUnsignedShort());
        assertEquals(1600, input.readUnsignedShort());
        assertEquals(65535, input.readUnsignedShort());
        assertEquals(0, input.readInt());
        assertEquals(1, input.readInt());
    }

    @Test
    public void rejectsInvalidSessionResolution() throws Exception {
        ByteBuffer buffer = ByteBuffer.allocate(12);
        buffer.putInt(0x80000000).putInt(0).putInt(1600);
        try {
            GenymobileProtocol.readVideoSessionMeta(
                    new DataInputStream(new ByteArrayInputStream(buffer.array())));
            throw new AssertionError("Expected invalid resolution");
        } catch (IOException expected) {
            // expected
        }
    }
}
