package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class AdbTcpProtocolTest {
    @Test
    public void switchToTcpAuthenticatesWithSignatureFallbackAndRunsControlService()
            throws Exception {
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                Files.createTempDirectory("adb-tcp-test").toFile());
        AtomicReference<String> receivedService = new AtomicReference<>();
        AtomicReference<Boolean> receivedSignature = new AtomicReference<>(false);
        AtomicReference<Boolean> receivedPublicKey = new AtomicReference<>(false);

        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Future<?> serverTask = serverPool.submit(() -> {
                try (Socket client = server.accept()) {
                    InputStream in = client.getInputStream();
                    OutputStream out = client.getOutputStream();

                    AdbPacketCodec.Packet cnxn = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.CNXN, cnxn.command);

                    // Send first AUTH token -> client responds with AUTH_SIGNATURE.
                    byte[] token = new byte[20];
                    for (int i = 0; i < token.length; i++) token[i] = (byte) (i + 1);
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.AUTH, AdbPacketCodec.AUTH_TOKEN, 0, token));

                    AdbPacketCodec.Packet sig = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.AUTH, sig.command);
                    assertEquals(AdbPacketCodec.AUTH_SIGNATURE, sig.arg0);
                    assertTrue(sig.payload.length > 0);
                    receivedSignature.set(true);

                    // Ask again -> client falls back to AUTH_RSAPUBLICKEY.
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.AUTH, AdbPacketCodec.AUTH_TOKEN, 0, token));
                    AdbPacketCodec.Packet pub = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.AUTH, pub.command);
                    assertEquals(AdbPacketCodec.AUTH_RSAPUBLICKEY, pub.arg0);
                    receivedPublicKey.set(true);

                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.CNXN, 0x01000001, AdbPacketCodec.MAX_PAYLOAD,
                            "device::\0".getBytes(StandardCharsets.UTF_8)));

                    AdbPacketCodec.Packet open = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.OPEN, open.command);
                    receivedService.set(new String(open.payload, StandardCharsets.UTF_8));

                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.OKAY, 7, open.arg0, null));
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.WRTE, 7, open.arg0,
                            "restarting in TCP mode port: 5555\n".getBytes(StandardCharsets.UTF_8)));
                    AdbPacketCodec.Packet ack = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.OKAY, ack.command);
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.CLSE, 7, open.arg0, null));
                    AdbPacketCodec.Packet closeAck = AdbPacketCodec.read(in);
                    assertEquals(AdbPacketCodec.CLSE, closeAck.command);
                }
                return null;
            });

            String reply = WirelessAdbConnection.switchToTcp(
                    "127.0.0.1", port, identity, 5555, false);
            serverTask.get();

            assertTrue(receivedSignature.get());
            assertTrue(receivedPublicKey.get());
            assertEquals("tcpip:5555\0", receivedService.get());
            assertEquals("restarting in TCP mode port: 5555", reply);
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    public void disableTcpSendsUsbControlService() throws Exception {
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                Files.createTempDirectory("adb-usb-test").toFile());
        AtomicReference<String> receivedService = new AtomicReference<>();

        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Future<?> serverTask = serverPool.submit(() -> {
                try (Socket client = server.accept()) {
                    InputStream in = client.getInputStream();
                    OutputStream out = client.getOutputStream();

                    assertEquals(AdbPacketCodec.CNXN, AdbPacketCodec.read(in).command);
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.CNXN, 0x01000001, AdbPacketCodec.MAX_PAYLOAD,
                            "device::\0".getBytes(StandardCharsets.UTF_8)));

                    AdbPacketCodec.Packet open = AdbPacketCodec.read(in);
                    receivedService.set(new String(open.payload, StandardCharsets.UTF_8));
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.WRTE, 9, open.arg0,
                            "restarting in USB mode\n".getBytes(StandardCharsets.UTF_8)));
                    assertEquals(AdbPacketCodec.OKAY, AdbPacketCodec.read(in).command);
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.CLSE, 9, open.arg0, null));
                    assertEquals(AdbPacketCodec.CLSE, AdbPacketCodec.read(in).command);
                }
                return null;
            });

            String reply = WirelessAdbConnection.disableTcp("127.0.0.1", port, identity);
            serverTask.get();

            assertEquals("usb:\0", receivedService.get());
            assertEquals("restarting in USB mode", reply);
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    public void tlsStartThrowsPairingRequiredOnPrematureEofAfterStls() throws Exception {
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(
                Files.createTempDirectory("adb-stls-test").toFile());
        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Future<?> serverTask = serverPool.submit(() -> {
                try (Socket client = server.accept()) {
                    InputStream in = client.getInputStream();
                    OutputStream out = client.getOutputStream();
                    assertEquals(AdbPacketCodec.CNXN, AdbPacketCodec.read(in).command);
                    AdbPacketCodec.write(out, new AdbPacketCodec.Packet(
                            AdbPacketCodec.STLS, 0x01000000, 0, null));
                    assertEquals(AdbPacketCodec.STLS, AdbPacketCodec.read(in).command);
                }
                return null;
            });

            org.junit.Assert.assertThrows(
                    WirelessAdbConnection.AdbPairingRequiredException.class,
                    () -> WirelessAdbConnection.start("127.0.0.1", port, identity, "id"));
            serverTask.get();
        } finally {
            serverPool.shutdownNow();
        }
    }
}
