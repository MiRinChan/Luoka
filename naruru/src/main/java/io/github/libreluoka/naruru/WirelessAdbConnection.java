package io.github.libreluoka.naruru;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** One-shot Wireless debugging and ADB-over-TCP client speaking shell v2 and control services. */
final class WirelessAdbConnection {
    private static final int ADB_VERSION = 0x01000001;
    private static final int STLS_VERSION = 0x01000000;
    private static final int LOCAL_STREAM_ID = 1;
    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_CONTROL_RESPONSE_BYTES = 16 * 1024;
    private static final byte[] CONNECT_PAYLOAD =
            "host::features=shell_v2\0".getBytes(StandardCharsets.UTF_8);

    /** Thrown when the ADB daemon rejects the TLS handshake or requires re-pairing. */
    static final class AdbPairingRequiredException extends IOException {
        private static final long serialVersionUID = 1L;

        AdbPairingRequiredException(String message) {
            super(message);
        }

        AdbPairingRequiredException(String message, Throwable cause) {
            super(message, cause);
        }
    }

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

    @FunctionalInterface
    private interface SessionBody<T> {
        T run(InputStream input, OutputStream output) throws IOException;
    }

    @FunctionalInterface
    private interface StreamConsumer {
        void onWrite(byte[] payload) throws IOException;
    }

    static Result start(String host, int port, AdbKeyMaterial identity, String command)
            throws IOException, GeneralSecurityException {
        if (command == null || command.isEmpty() || command.indexOf('\0') >= 0) {
            throw new IOException("Invalid Wireless ADB start command");
        }
        return withSession(host, port, identity, true,
                (input, output) -> runShell(input, output, command));
    }

    static Result startTcp(String host, int port, AdbKeyMaterial identity, String command)
            throws IOException, GeneralSecurityException {
        if (command == null || command.isEmpty() || command.indexOf('\0') >= 0) {
            throw new IOException("Invalid ADB TCP start command");
        }
        return withSession(host, port, identity, false,
                (input, output) -> runShell(input, output, command));
    }

    static String switchToTcp(String host, int port, AdbKeyMaterial identity,
            int targetPort, boolean useTls) throws IOException, GeneralSecurityException {
        if (targetPort < 1024 || targetPort > 65535) {
            throw new IOException("Invalid target ADB TCP port: " + targetPort);
        }
        String service = "tcpip:" + targetPort;
        return withSession(host, port, identity, useTls,
                (input, output) -> runControlService(input, output, service));
    }

    static String disableTcp(String host, int port, AdbKeyMaterial identity)
            throws IOException, GeneralSecurityException {
        return withSession(host, port, identity, false,
                (input, output) -> runControlService(input, output, "usb:"));
    }

    private static <T> T withSession(String host, int port, AdbKeyMaterial identity,
            boolean requireTls, SessionBody<T> body) throws IOException, GeneralSecurityException {
        validateEndpoint(host, port);
        if (identity == null) throw new GeneralSecurityException("Wireless ADB identity is unavailable");
        Socket cleartext = new Socket();
        try {
            cleartext.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            cleartext.setSoTimeout(TIMEOUT_MS);
            InputStream input = cleartext.getInputStream();
            OutputStream output = cleartext.getOutputStream();
            AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                    AdbPacketCodec.CNXN, ADB_VERSION, AdbPacketCodec.MAX_PAYLOAD, CONNECT_PAYLOAD));
            AdbPacketCodec.Packet response = AdbPacketCodec.read(input);

            if (response.command == AdbPacketCodec.STLS) {
                if (response.arg0 != STLS_VERSION) {
                    throw new IOException("Unsupported Wireless ADB TLS version");
                }
                AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                        AdbPacketCodec.STLS, STLS_VERSION, 0, null));
                SSLContext context = createTlsContext(identity);
                SSLSocket tls = (SSLSocket) context.getSocketFactory()
                        .createSocket(cleartext, host, port, true);
                cleartext = null;
                try (SSLSocket socket = tls) {
                    socket.setUseClientMode(true);
                    socket.setSoTimeout(TIMEOUT_MS);
                    String[] supported = socket.getSupportedProtocols();
                    if (supported != null && Arrays.asList(supported).contains("TLSv1.3")) {
                        socket.setEnabledProtocols(new String[] {"TLSv1.3"});
                    }
                    try {
                        socket.startHandshake();
                    } catch (SSLHandshakeException | EOFException error) {
                        throw new AdbPairingRequiredException(
                                "Wireless ADB pairing is required or expired", error);
                    }
                    InputStream tlsIn = socket.getInputStream();
                    OutputStream tlsOut = socket.getOutputStream();
                    AdbPacketCodec.Packet connected;
                    try {
                        connected = AdbPacketCodec.read(tlsIn);
                    } catch (SSLHandshakeException | EOFException error) {
                        throw new AdbPairingRequiredException(
                                "Wireless ADB rejected the client certificate; pair again", error);
                    }
                    requireCommand(connected, AdbPacketCodec.CNXN, "Wireless ADB connect");
                    return body.run(tlsIn, tlsOut);
                }
            }

            if (requireTls) {
                throw new IOException("Wireless ADB TLS negotiation expected STLS but received "
                        + AdbPacketCodec.commandName(response.command));
            }

            authenticateCleartext(input, output, response, identity);
            return body.run(input, output);
        } finally {
            if (cleartext != null) cleartext.close();
        }
    }

    private static void authenticateCleartext(InputStream input, OutputStream output,
            AdbPacketCodec.Packet initial, AdbKeyMaterial identity)
            throws IOException, GeneralSecurityException {
        if (initial.command == AdbPacketCodec.CNXN) return;
        requireCommand(initial, AdbPacketCodec.AUTH, "ADB TCP connect");
        if (initial.arg0 != AdbPacketCodec.AUTH_TOKEN) {
            throw new IOException("Unexpected ADB AUTH type: " + initial.arg0);
        }
        byte[] signature = identity.signAdbAuthToken(initial.payload);
        AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                AdbPacketCodec.AUTH, AdbPacketCodec.AUTH_SIGNATURE, 0, signature));

        AdbPacketCodec.Packet next = AdbPacketCodec.read(input);
        if (next.command == AdbPacketCodec.CNXN) return;
        if (next.command == AdbPacketCodec.AUTH && next.arg0 == AdbPacketCodec.AUTH_TOKEN) {
            byte[] publicKey = (identity.adbPublicKey + "\0").getBytes(StandardCharsets.UTF_8);
            AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                    AdbPacketCodec.AUTH, AdbPacketCodec.AUTH_RSAPUBLICKEY, 0, publicKey));
            AdbPacketCodec.Packet connected = AdbPacketCodec.read(input);
            requireCommand(connected, AdbPacketCodec.CNXN, "ADB TCP key authentication");
            return;
        }
        throw new IOException("Unexpected ADB TCP response: "
                + AdbPacketCodec.commandName(next.command));
    }

    private static void runStream(InputStream input, OutputStream output, String service,
            StreamConsumer onWrite) throws IOException {
        byte[] payload = (service + "\0").getBytes(StandardCharsets.UTF_8);
        AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                AdbPacketCodec.OPEN, LOCAL_STREAM_ID, 0, payload));
        int remoteId = 0;
        boolean closed = false;
        while (!closed) {
            AdbPacketCodec.Packet packet = AdbPacketCodec.read(input);
            if (packet.command == AdbPacketCodec.OKAY) {
                requireLocalId(packet);
                if (remoteId == 0) remoteId = packet.arg0;
                else if (packet.arg0 != remoteId) throw new IOException("ADB stream id changed");
            } else if (packet.command == AdbPacketCodec.WRTE) {
                requireLocalId(packet);
                if (remoteId == 0) remoteId = packet.arg0;
                if (packet.arg0 != remoteId) throw new IOException("Unexpected ADB stream");
                onWrite.onWrite(packet.payload);
                AdbPacketCodec.write(output, new AdbPacketCodec.Packet(
                        AdbPacketCodec.OKAY, LOCAL_STREAM_ID, remoteId, null));
            } else if (packet.command == AdbPacketCodec.CLSE) {
                requireLocalId(packet);
                if (remoteId != 0 && packet.arg0 != remoteId) {
                    throw new IOException("Unexpected ADB close stream");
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
    }

    private static String runControlService(InputStream input, OutputStream output, String service)
            throws IOException {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        runStream(input, output, service, chunk -> {
            int remaining = MAX_CONTROL_RESPONSE_BYTES - collected.size();
            if (remaining > 0) {
                collected.write(chunk, 0, Math.min(remaining, chunk.length));
            }
        });
        return collected.toString(StandardCharsets.UTF_8.name()).trim();
    }

    private static Result runShell(InputStream input, OutputStream output, String command)
            throws IOException {
        ShellV2Decoder shell = new ShellV2Decoder();
        runStream(input, output, "shell,v2,raw:" + command, shell::accept);
        shell.requireComplete();
        return new Result(shell.exitCode(), shell.stdout(), shell.stderr());
    }

    private static SSLContext createTlsContext(AdbKeyMaterial identity)
            throws GeneralSecurityException, IOException {
        TrustManager[] trust = {new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                if (chain == null || chain.length == 0 || chain[0] == null) {
                    throw new CertificateException("Wireless ADB server presented no certificate");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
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

    private WirelessAdbConnection() {}
}
