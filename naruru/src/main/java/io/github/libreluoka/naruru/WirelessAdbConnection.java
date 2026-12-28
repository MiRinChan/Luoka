package io.github.libreluoka.naruru;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** One-shot Wireless debugging client that runs the canonical start command over shell v2. */
final class WirelessAdbConnection {
    private static final int ADB_VERSION = 0x01000001;
    private static final int STLS_VERSION = 0x01000000;
    private static final int LOCAL_STREAM_ID = 1;
    private static final int TIMEOUT_MS = 15_000;
    private static final byte[] CONNECT_PAYLOAD =
            "host::features=shell_v2\0".getBytes(StandardCharsets.UTF_8);

    static final class Result {
        final int exitCode;
        final String stdout;
        final String stderr;

        Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    static Result start(String host, int port, AdbKeyMaterial identity, String command)
            throws IOException, GeneralSecurityException {
        validateEndpoint(host, port);
        if (identity == null) throw new GeneralSecurityException("Wireless ADB identity is unavailable");
        if (command == null || command.isEmpty() || command.indexOf('\0') >= 0) {
            throw new IOException("Invalid Wireless ADB start command");
        }
        Socket cleartext = new Socket();
        try {
            cleartext.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            cleartext.setSoTimeout(TIMEOUT_MS);
            InputStream input = cleartext.getInputStream();
            OutputStream output = cleartext.getOutputStream();
            AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                    AdbPacketCodec.CNXN, ADB_VERSION, AdbPacketCodec.MAX_PAYLOAD, CONNECT_PAYLOAD));
            AdbPacketCodec.Packet startTls = AdbPacketCodec.read(input);
            requireCommand(startTls, AdbPacketCodec.STLS, "Wireless ADB TLS negotiation");
            if (startTls.arg0 != STLS_VERSION) throw new IOException("Unsupported Wireless ADB TLS version");
            AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                    AdbPacketCodec.STLS, STLS_VERSION, 0, null));

            SSLContext context = createTlsContext(identity);
            SSLSocket tls = (SSLSocket) context.getSocketFactory()
                    .createSocket(cleartext, host, port, true);
            cleartext = null;
            try (SSLSocket socket = tls) {
                socket.setUseClientMode(true);
                socket.setSoTimeout(TIMEOUT_MS);
                socket.startHandshake();
                return runShell(socket.getInputStream(), socket.getOutputStream(), command);
            }
        } finally {
            if (cleartext != null) cleartext.close();
        }
    }

    private static Result runShell(InputStream input, OutputStream output, String command)
            throws IOException {
        AdbPacketCodec.Packet connected = AdbPacketCodec.read(input);
        requireCommand(connected, AdbPacketCodec.CNXN, "Wireless ADB connect");

        byte[] service = ("shell,v2,raw:" + command + "\0").getBytes(StandardCharsets.UTF_8);
        AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                AdbPacketCodec.OPEN, LOCAL_STREAM_ID, 0, service));
        int remoteId = 0;
        ShellV2Decoder shell = new ShellV2Decoder();
        boolean closed = false;
        while (!closed) {
            AdbPacketCodec.Packet packet = AdbPacketCodec.read(input);
            if (packet.command == AdbPacketCodec.OKAY) {
                requireLocalId(packet);
                if (remoteId == 0) remoteId = packet.arg0;
                else if (packet.arg0 != remoteId) throw new IOException("Wireless ADB stream id changed");
            } else if (packet.command == AdbPacketCodec.WRTE) {
                requireLocalId(packet);
                if (remoteId == 0) remoteId = packet.arg0;
                if (packet.arg0 != remoteId) throw new IOException("Unexpected Wireless ADB stream");
                shell.accept(packet.payload);
                AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                        AdbPacketCodec.OKAY, LOCAL_STREAM_ID, remoteId, null));
            } else if (packet.command == AdbPacketCodec.CLSE) {
                requireLocalId(packet);
                if (remoteId != 0 && packet.arg0 != remoteId) {
                    throw new IOException("Unexpected Wireless ADB close stream");
                }
                if (remoteId == 0) remoteId = packet.arg0;
                AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                        AdbPacketCodec.CLSE, LOCAL_STREAM_ID, remoteId, null));
                closed = true;
            } else {
                throw new IOException("Unexpected ADB command "
                        + AdbPacketCodec.commandName(packet.command));
            }
        }
        shell.requireComplete();
        return new Result(shell.exitCode(), shell.stdout(), shell.stderr());
    }

    private static SSLContext createTlsContext(AdbKeyMaterial identity)
            throws GeneralSecurityException, IOException {
        TrustManager[] trust = {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new javax.net.ssl.KeyManager[] {new AdbTlsKeyManager(identity)},
                trust, new SecureRandom());
        return context;
    }

    private static void requireCommand(AdbPacketCodec.Packet packet, int command, String stage)
            throws IOException {
        if (packet.command != command) {
            throw new IOException(stage + " expected " + AdbPacketCodec.commandName(command)
                    + " but received " + AdbPacketCodec.commandName(packet.command));
        }
    }

    private static void requireLocalId(AdbPacketCodec.Packet packet) throws IOException {
        if (packet.arg1 != LOCAL_STREAM_ID) throw new IOException("Unexpected Wireless ADB local stream");
    }

    private static void validateEndpoint(String host, int port) throws IOException {
        if (host == null || host.isEmpty() || host.indexOf('\0') >= 0 || port < 1 || port > 65535) {
            throw new IOException("Invalid Wireless ADB endpoint");
        }
    }
}
