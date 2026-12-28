package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class ShellV2DecoderTest {
    @Test
    public void decodesFramesAcrossTransportBoundaries() throws Exception {
        byte[] stream = concatenate(
                frame(1, "started\n".getBytes(StandardCharsets.UTF_8)),
                frame(2, "warning\n".getBytes(StandardCharsets.UTF_8)),
                frame(3, new byte[] {37}));
        ShellV2Decoder decoder = new ShellV2Decoder();
        for (byte value : stream) decoder.accept(new byte[] {value});
        decoder.requireComplete();
        assertEquals("started\n", decoder.stdout());
        assertEquals("warning\n", decoder.stderr());
        assertEquals(37, decoder.exitCode());
    }

    @Test
    public void rejectsTruncationUnknownFramesAndDuplicateExit() throws Exception {
        ShellV2Decoder truncated = new ShellV2Decoder();
        truncated.accept(new byte[] {1, 3, 0});
        assertThrows(IOException.class, truncated::requireComplete);

        ShellV2Decoder unknown = new ShellV2Decoder();
        assertThrows(IOException.class, () -> unknown.accept(frame(7, new byte[0])));

        ShellV2Decoder duplicate = new ShellV2Decoder();
        duplicate.accept(frame(3, new byte[] {0}));
        assertThrows(IOException.class, () -> duplicate.accept(frame(3, new byte[] {0})));
    }

    private static byte[] frame(int id, byte[] payload) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(id);
        output.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(payload.length).array());
        output.write(payload);
        return output.toByteArray();
    }

    private static byte[] concatenate(byte[]... inputs) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] input : inputs) output.write(input);
        return output.toByteArray();
    }
}
