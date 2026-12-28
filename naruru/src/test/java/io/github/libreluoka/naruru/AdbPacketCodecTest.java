package io.github.libreluoka.naruru;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

public class AdbPacketCodecTest {
    @Test
    public void roundTripsCheckedPacket() throws Exception {
        byte[] payload = new byte[] {0, 1, (byte) 255};
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        AdbPacketCodec.write(encoded, new AdbPacketCodec.Packet(
                AdbPacketCodec.OPEN, 7, 9, payload));
        AdbPacketCodec.Packet packet = AdbPacketCodec.read(
                new ByteArrayInputStream(encoded.toByteArray()));
        assertEquals(AdbPacketCodec.OPEN, packet.command);
        assertEquals(7, packet.arg0);
        assertEquals(9, packet.arg1);
        assertArrayEquals(payload, packet.payload);
        assertEquals("OPEN", AdbPacketCodec.commandName(packet.command));
    }

    @Test
    public void rejectsMagicChecksumAndOversize() throws Exception {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        AdbPacketCodec.write(encoded, new AdbPacketCodec.Packet(
                AdbPacketCodec.WRTE, 1, 2, new byte[] {3}));
        byte[] badMagic = encoded.toByteArray();
        badMagic[20] ^= 1;
        assertThrows(IOException.class,
                () -> AdbPacketCodec.read(new ByteArrayInputStream(badMagic)));

        byte[] badChecksum = encoded.toByteArray();
        badChecksum[16] ^= 1;
        assertThrows(IOException.class,
                () -> AdbPacketCodec.read(new ByteArrayInputStream(badChecksum)));

        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(AdbPacketCodec.WRTE).putInt(1).putInt(2)
                .putInt(AdbPacketCodec.MAX_PAYLOAD + 1).putInt(0)
                .putInt(AdbPacketCodec.WRTE ^ -1);
        assertThrows(IOException.class,
                () -> AdbPacketCodec.read(new ByteArrayInputStream(header.array())));
    }
}
