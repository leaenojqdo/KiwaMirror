package org.client.scrcpy.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

import java.nio.ByteBuffer;
import org.junit.Test;

public class VideoPacketTest {
    @Test
    public void parsesH264AnnexBSequenceParameterSets() {
        byte[] config = new byte[] {
                0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1e,
                0, 0, 0, 1, 0x68, (byte) 0xce, 0x06
        };
        VideoPacket.StreamSettings settings = VideoPacket.getStreamSettings(config);
        assertArrayEquals(new byte[] {0,0,0,1,0x67,0x42,0x00,0x1e}, bytes(settings.sps));
        assertArrayEquals(new byte[] {0,0,0,1,0x68,(byte)0xce,0x06}, bytes(settings.pps));
    }

    @Test
    public void rejectsH264ConfigurationWithoutPpsInsteadOfSpinning() {
        byte[] config = new byte[] {0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1e};
        assertThrows(IllegalArgumentException.class, () -> VideoPacket.getStreamSettings(config));
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] result = new byte[buffer.remaining()];
        buffer.duplicate().get(result);
        return result;
    }
}