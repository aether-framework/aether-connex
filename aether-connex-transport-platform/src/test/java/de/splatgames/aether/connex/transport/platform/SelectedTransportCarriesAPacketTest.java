package de.splatgames.aether.connex.transport.platform;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// Everything else in this module asserts what a driver answers. This asserts that the answers work:
// a real socket, on whatever transport the selection actually chose, carrying a real packet through
// the production path rather than through a harness that pins a transport of its own.
//
// It runs everywhere. On a machine with a native binary loadable - which is CI's Linux runner and
// the container this was written in - the packet crosses epoll or io_uring; on a machine with none,
// it crosses the portable transport and the second test below says so rather than being skipped.
// A test that only ran on one kernel would be a test nobody notices has stopped running.
class SelectedTransportCarriesAPacketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    @Test
    void aPacketCrossesARealSocketOnTheTransportThatWasSelected() throws Exception {
        final BlockingQueue<String> heard = new ArrayBlockingQueue<>(1);
        final InetSocketAddress ephemeral =
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

        try (Connex.Server server = Connex.server(protocol(), ephemeral, MAX_FRAME_LENGTH,
                (phase, connection) -> (Hearing) packet -> heard.offer(packet.name()))) {
            final Connection client = Connex.client(protocol(), server.localAddress(),
                    MAX_FRAME_LENGTH, (phase, connection) -> (Hearing) packet -> {
                    });
            try {
                client.send(new Hello("ada"));

                assertThat(heard.poll(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the packet was framed, written, read and dispatched over "
                                + Transports.select().name() + ", which is the transport this "
                                + "machine selected and the one Connex asked for")
                        .isEqualTo("ada");
            } finally {
                client.close();
            }
        }
    }

    @Test
    void aNativeTransportIsWhatRunsWhereOneCanRun() {
        final TransportDriver selected = Transports.select();
        final boolean anyNativeAvailable = Transports.discovered().stream()
                .anyMatch(driver -> !"nio".equals(driver.name()) && driver.isAvailable());

        if (anyNativeAvailable) {
            assertThat(selected.name())
                    .as("a native transport can run here, so the portable one must not be what "
                            + "was chosen - that is the whole reason this artifact exists, and "
                            + "without this assertion the module could ship three drivers that "
                            + "are never selected and every other test would still pass:\n"
                            + Transports.describe())
                    .isNotEqualTo("nio");
        } else {
            assertThat(selected.name())
                    .as("no native binary is loadable here, so the portable transport is the "
                            + "right answer rather than a failure:\n" + Transports.describe())
                    .isEqualTo("nio");
        }
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, Hearing.class, new HelloCodec())
                .build();
    }

    interface Hearing extends PacketListener {

        void onHello(Hello packet);
    }

    record Hello(String name) implements Packet<Hearing> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull Hearing listener) {
            listener.onHello(this);
        }
    }

    record HelloCodec() implements Codec<Hello> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }
    }
}
