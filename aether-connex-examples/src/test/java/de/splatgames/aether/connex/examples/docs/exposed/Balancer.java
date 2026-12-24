package de.splatgames.aether.connex.examples.docs.exposed;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

/** A load balancer for one connection: the line and the first bytes in one packet, then the bytes of both ends. */
final class Balancer implements AutoCloseable {

    private final ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());

    Balancer(final InetSocketAddress server, final String line) throws IOException {
        this.listening.setSoTimeout(5_000);
        Thread.ofVirtual().start(() -> {
            try (Socket station = this.listening.accept();
                 Socket collector = new Socket(server.getAddress(), server.getPort())) {
                final byte[] first = new byte[16_384];
                final int length = station.getInputStream().read(first);
                final ByteArrayOutputStream start = new ByteArrayOutputStream();
                start.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
                start.write(first, 0, Math.max(length, 0));
                collector.getOutputStream().write(start.toByteArray());
                final Thread back = Thread.ofVirtual().start(() -> pass(collector, station));
                pass(station, collector);
                back.join(5_000);
            } catch (final IOException noConnection) {
                throw new IllegalStateException(noConnection);
            } catch (final InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
    }

    int port() {
        return this.listening.getLocalPort();
    }

    /** Ends when one of the two connections ends, and then ends the other. */
    private static void pass(final Socket from, final Socket to) {
        try {
            final InputStream in = from.getInputStream();
            final OutputStream out = to.getOutputStream();
            in.transferTo(out);
            to.shutdownOutput();
        } catch (final SocketException ended) {
            // The other direction has closed the connection.
        } catch (final IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public void close() throws IOException {
        this.listening.close();
    }
}
