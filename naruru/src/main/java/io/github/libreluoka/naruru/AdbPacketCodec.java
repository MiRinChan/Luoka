package io.github.libreluoka.naruru;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Minimal checked codec for the public ADB transport packet format. */
final class AdbPacketCodec {
    static final int HEADER_SIZE = 24;
    static final int MAX_PAYLOAD = 1024 * 1024;

    static final int CNXN = command("CNXN");
    static final int AUTH = command("AUTH");
    static final int OPEN = command("OPEN");
    static final int OKAY = command("OKAY");
    static final int CLSE = command("CLSE");
    static final int WRTE = command("WRTE");
    static final int STLS = command("STLS");

    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;

    static final class Packet {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload == null ? new byte[0] : payload.clone();
        }
    }

    static void write(OutputStream output, Packet packet) throws IOException {
        if (packet.payload.length > MAX_PAYLOAD) throw new IOException("ADB payload is too large");
        ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(packet.command);
        header.putInt(packet.arg0);
        header.putInt(packet.arg1);
        header.putInt(packet.payload.length);
        header.putInt(checksum(packet.payload));
        header.putInt(packet.command ^ -1);
        output.write(header.array());
        output.write(packet.payload);
        output.flush();
    }

    static Packet read(InputStream input) throws IOException {
        byte[] headerBytes = readExactly(input, HEADER_SIZE);
        ByteBuffer header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN);
        int command = header.getInt();
        int arg0 = header.getInt();
        int arg1 = header.getInt();
        int length = header.getInt();
        int expectedChecksum = header.getInt();
        int magic = header.getInt();
        if (magic != (command ^ -1)) throw new IOException("Invalid ADB packet magic");
        if (length < 0 || length > MAX_PAYLOAD) throw new IOException("Invalid ADB payload length");
        byte[] payload = readExactly(input, length);
        // Protocol 0x01000001 permits a zero checksum. A nonzero checksum must still match.
        if (expectedChecksum != 0 && expectedChecksum != checksum(payload)) {
            throw new IOException("Invalid ADB payload checksum");
        }
        return new Packet(command, arg0, arg1, payload);
    }

    static int command(String ascii) {
        if (ascii.length() != 4) throw new IllegalArgumentException("ADB command must be four bytes");
        return (ascii.charAt(0) & 0xff)
                | ((ascii.charAt(1) & 0xff) << 8)
                | ((ascii.charAt(2) & 0xff) << 16)
                | ((ascii.charAt(3) & 0xff) << 24);
    }

    static String commandName(int command) {
        char[] value = new char[4];
        for (int i = 0; i < value.length; i++) value[i] = (char) ((command >>> (i * 8)) & 0xff);
        return new String(value);
    }

    private static int checksum(byte[] payload) {
        int result = 0;
        for (byte value : payload) result += value & 0xff;
        return result;
    }

    private static byte[] readExactly(InputStream input, int length) throws IOException {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(result, offset, length - offset);
            if (read < 0) throw new EOFException("Unexpected end of ADB stream");
            if (read == 0) continue;
            offset += read;
        }
        return result;
    }
}
