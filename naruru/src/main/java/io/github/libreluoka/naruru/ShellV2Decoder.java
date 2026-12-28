package io.github.libreluoka.naruru;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Incremental decoder for shell v2 frames carried across arbitrary ADB WRTE boundaries. */
final class ShellV2Decoder {
    static final int STDOUT = 1;
    static final int STDERR = 2;
    static final int EXIT = 3;
    private static final int HEADER_SIZE = 5;
    private static final int MAX_FRAME = 1024 * 1024;
    private static final int MAX_OUTPUT = 256 * 1024;

    private final byte[] header = new byte[HEADER_SIZE];
    private int headerOffset;
    private int id;
    private byte[] payload;
    private int payloadOffset;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private Integer exitCode;

    void accept(byte[] bytes) throws IOException {
        int offset = 0;
        while (offset < bytes.length) {
            if (payload == null) {
                int copied = Math.min(HEADER_SIZE - headerOffset, bytes.length - offset);
                System.arraycopy(bytes, offset, header, headerOffset, copied);
                headerOffset += copied;
                offset += copied;
                if (headerOffset != HEADER_SIZE) continue;
                id = header[0] & 0xff;
                int length = ByteBuffer.wrap(header, 1, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (length < 0 || length > MAX_FRAME) throw new IOException("Invalid shell v2 frame length");
                payload = new byte[length];
                payloadOffset = 0;
                headerOffset = 0;
                if (length == 0) finishFrame();
            } else {
                int copied = Math.min(payload.length - payloadOffset, bytes.length - offset);
                System.arraycopy(bytes, offset, payload, payloadOffset, copied);
                payloadOffset += copied;
                offset += copied;
                if (payloadOffset == payload.length) finishFrame();
            }
        }
    }

    boolean hasExitCode() {
        return exitCode != null;
    }

    int exitCode() throws IOException {
        if (exitCode == null) throw new IOException("Remote shell did not report an exit code");
        return exitCode;
    }

    String stdout() {
        return new String(stdout.toByteArray(), StandardCharsets.UTF_8);
    }

    String stderr() {
        return new String(stderr.toByteArray(), StandardCharsets.UTF_8);
    }

    void requireComplete() throws IOException {
        if (headerOffset != 0 || payload != null) throw new IOException("Truncated shell v2 frame");
    }

    private void finishFrame() throws IOException {
        switch (id) {
            case STDOUT:
                appendBounded(stdout, payload);
                break;
            case STDERR:
                appendBounded(stderr, payload);
                break;
            case EXIT:
                if (payload.length != 1) throw new IOException("Invalid shell v2 exit frame");
                if (exitCode != null) throw new IOException("Duplicate shell v2 exit frame");
                exitCode = payload[0] & 0xff;
                break;
            default:
                throw new IOException("Unexpected shell v2 frame id " + id);
        }
        payload = null;
        payloadOffset = 0;
    }

    private static void appendBounded(ByteArrayOutputStream output, byte[] value) throws IOException {
        if (output.size() + value.length > MAX_OUTPUT) throw new IOException("Remote shell output is too large");
        output.write(value);
    }
}
