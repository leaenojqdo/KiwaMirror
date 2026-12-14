package org.client.scrcpy.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

import org.junit.Test;

public class MediaPacketReaderTest {
    @Test
    public void readsPacketsWhenTransportReturnsSmallFragments() throws Exception {
        byte[] packet = new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
        byte[] frame = frame(packet);
        InputStream fragmented = new FilterInputStream(new ByteArrayInputStream(frame)) {
            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                return super.read(buffer, offset, Math.min(length, 2));
            }
        };

        assertArrayEquals(packet, MediaPacketReader.readPacket(new DataInputStream(fragmented)));
    }

    @Test
    public void rejectsPacketLengthsBelowProtocolMinimum() throws Exception {
        byte[] header = ByteBuffer.allocate(4).putInt(9).array();
        try {
            MediaPacketReader.readPacket(new DataInputStream(new ByteArrayInputStream(header)));
            fail("Expected invalid packet length to be rejected");
        } catch (IOException expected) {
            // expected
        }
    }

    @Test
    public void rejectsPacketLengthsAboveProtocolMaximum() throws Exception {
        byte[] header = ByteBuffer.allocate(4).putInt(4 * 1024 * 1024 + 1).array();
        try {
            MediaPacketReader.readPacket(new DataInputStream(new ByteArrayInputStream(header)));
            fail("Expected oversized packet to be rejected");
        } catch (IOException expected) {
            // expected
        }
    }

    private static byte[] frame(byte[] packet) {
        ByteBuffer buffer = ByteBuffer.allocate(4 + packet.length);
        buffer.putInt(packet.length);
        buffer.put(packet);
        return buffer.array();
    }
}
