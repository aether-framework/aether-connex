package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a peer that was not updated does with a changed protocol. */
class ChangesTest {

    private static final PhaseId REPORTING = PhaseId.of("reporting");

    private final BlockingQueue<Object> received = new LinkedBlockingQueue<>();

    enum Sky { CLEAR, CLOUDY }

    enum SkyWithFogAtTheEnd { CLEAR, CLOUDY, FOG }

    enum SkyWithFogInTheMiddle { CLEAR, FOG, CLOUDY }

    @Test
    void aNewFieldIsRefusedByAnOldPeer() throws Exception {
        assertThat(sent(new Reading(1, -125, "roof"), readings2(registry(), 1), readings1(registry())))
                .isEqualTo(Diagnostics.PACKET_TRAILING_BYTES_AFTER_BODY);
    }

    @Test
    void aFieldThatIsMissingIsRefusedByANewPeer() throws Exception {
        assertThat(sent(new de.splatgames.aether.connex.examples.docs.station.Reading(1, -125),
                readings1(registry()), readings2(registry(), 1)))
                .isEqualTo(Diagnostics.BUFFER_UNDERRUN);
    }

    @Test
    void aNewPacketIsRefusedByAnOldPeer() throws Exception {
        assertThat(sent(new Reading(1, -125, "roof"), readings2(registry(), 2), readings1(registry())))
                .isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE);
    }

    @Test
    void aPhaseThatDropsIgnoresANewPacketAndReadsTheNext() throws Exception {
        final Protocol newer = readings2(readings1Registry(registry()), 2);
        assertThat(sent(List.of(new Reading(1, -125, "roof"),
                new de.splatgames.aether.connex.examples.docs.station.Reading(2, 7)), newer,
                readings1(ToleratingProtocol.registry()))).isNull();
        assertThat(this.received).containsExactly(new de.splatgames.aether.connex.examples.docs.station.Reading(2, 7));
    }

    @Test
    void anEnumConstantIsItsPosition() {
        final PacketBuffer buffer = PacketBuffer.wrapping(Unpooled.buffer());
        buffer.writeEnum(SkyWithFogAtTheEnd.CLOUDY);
        assertThat(buffer.readEnum(Sky.class)).isEqualTo(Sky.CLOUDY);
        buffer.writeEnum(SkyWithFogAtTheEnd.FOG);
        assertThatThrownBy(() -> buffer.readEnum(Sky.class)).isInstanceOfSatisfying(ProtocolViolationException.class,
                refused -> assertThat(refused.code()).isEqualTo(Diagnostics.UNKNOWN_ENUM_CONSTANT));
        buffer.writeEnum(SkyWithFogInTheMiddle.FOG);
        assertThat(buffer.readEnum(Sky.class)).isEqualTo(Sky.CLOUDY);
    }

    @Test
    void aLongerTextIsRefusedByAnOldPeerAndAShortOneIsNot() {
        final PacketBuffer buffer = PacketBuffer.wrapping(Unpooled.buffer());
        buffer.writeString("roof");
        assertThat(buffer.readString(64)).as("a new receiver, an old sender").isEqualTo("roof");
        buffer.writeString("r".repeat(33));
        assertThatThrownBy(() -> buffer.readString(32)).isInstanceOfSatisfying(ProtocolViolationException.class,
                refused -> assertThat(refused.code()).isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT));
    }

    @Test
    void swappedFieldsOfOneTypeAreNotNoticed() {
        final PacketBuffer buffer = PacketBuffer.wrapping(Unpooled.buffer());
        buffer.writeString("roof");
        buffer.writeString("north-pier");
        assertThat(buffer.readString(32)).as("the station, for a peer that reads it first").isEqualTo("roof");
    }

    @Test
    void theFramesOfBothVersionsAreAsPrinted() throws Exception {
        assertThat(frame(new de.splatgames.aether.connex.examples.docs.station.Reading(1, -125),
                readings1(registry()), 5) + "\n")
                .isEqualTo(resource("reading-version-1.txt"));
        assertThat(frame(new Reading(1, -125, "roof"), readings2(registry(), 1), 10) + "\n")
                .isEqualTo(resource("reading-version-2.txt"));
    }

    private static String frame(final Packet<?> packet, final Protocol sender, final int length) throws Exception {
        try (ServerSocket reader = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final Connection client = Connex.client(sender, (InetSocketAddress) reader.getLocalSocketAddress(), 1024,
                    (phase, connection) -> new Both(received -> { }));
            try (Socket socket = reader.accept()) {
                socket.setSoTimeout(5_000);
                client.send(packet);
                client.close();
                final byte[] bytes = socket.getInputStream().readAllBytes();
                assertThat(bytes).hasSize(length);
                return HexFormat.ofDelimiter(" ").formatHex(bytes);
            }
        }
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = ChangesTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private static PacketRegistry registry() {
        return new PacketRegistry().declarePhase(REPORTING).declareInitialPhase(REPORTING);
    }

    private static PacketRegistry readings1Registry(final PacketRegistry registry) {
        return registry.register(REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                de.splatgames.aether.connex.examples.docs.station.Reading.class,
                de.splatgames.aether.connex.examples.docs.station.ReadingListener.class,
                de.splatgames.aether.connex.examples.docs.station.Reading.CODEC);
    }

    private static Protocol readings1(final PacketRegistry registry) {
        return readings1Registry(registry).build();
    }

    private static Protocol readings2(final PacketRegistry registry, final int id) {
        final Codec<Reading> codec = Reading.CODEC;
        return registry.register(REPORTING, PacketDirection.TO_ACCEPTOR, id,
                Reading.class, ReadingListener.class, codec).build();
    }

    private DiagnosticCode sent(final Packet<?> packet, final Protocol sender, final Protocol reader)
            throws Exception {
        return sent(List.of(packet), sender, reader);
    }

    /** Sends the packets and answers with the code of the refusal, or null once the reader got a packet. */
    private DiagnosticCode sent(final List<Packet<?>> packets, final Protocol sender, final Protocol reader)
            throws Exception {
        final BlockingQueue<Object> outcome = new LinkedBlockingQueue<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(reader, PacketDirection.TO_ACCEPTOR, 1024);
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Channel listening = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel channel) {
                            connex.install(channel, (phase, connection) -> new Both(packet -> {
                                ChangesTest.this.received.add(packet);
                                outcome.add(packet);
                            }));
                            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                                @Override
                                public void exceptionCaught(final ChannelHandlerContext context,
                                                            final Throwable cause) {
                                    outcome.add(cause);
                                }
                            });
                        }
                    }).bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).sync().channel();
            final Connection client = Connex.client(sender, (InetSocketAddress) listening.localAddress(), 1024,
                    (phase, connection) -> new Both(packet -> { }));
            try {
                packets.forEach(client::send);
                final Object first = outcome.poll(5, TimeUnit.SECONDS);
                assertThat(first).isNotNull();
                return first instanceof final ProtocolViolationException refused ? refused.code() : null;
            } finally {
                client.close();
            }
        } finally {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
        }
    }

    /** Takes a reading of either version. */
    private record Both(Consumer<Object> store)
            implements ReadingListener, de.splatgames.aether.connex.examples.docs.station.ReadingListener {

        @Override
        public void onReading(final Reading reading) {
            this.store.accept(reading);
        }

        @Override
        public void onReading(final de.splatgames.aether.connex.examples.docs.station.Reading reading) {
            this.store.accept(reading);
        }
    }
}
