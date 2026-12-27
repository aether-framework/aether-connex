package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** What the tests of this package share: both ends of a connection without a socket, and the files they compare. */
final class Samples {

    private static final PhaseId REPORTING = PhaseId.of("reporting");

    private Samples() {
    }

    /** One end of a connection, with the bytes it writes and what happens to the bytes it reads. */
    static final class End implements AutoCloseable {

        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection;
        private final List<String> events;

        End(final Protocol protocol, final PacketDirection reads, final int maxFrameLength,
            final ListenerFactory listeners, final List<String> events, final List<Throwable> failures) {
            this.events = events;
            this.connection = ConnexChannel.forProtocol(protocol, reads, maxFrameLength)
                    .install(this.channel, listeners);
            this.channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                @Override
                public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
                    failures.add(cause);
                    End.this.events.add(cause instanceof final ProtocolViolationException violation
                            ? "closed with " + violation.code().id() : "closed with " + cause);
                }
            });
        }

        /** Hands the bytes over as one read, and returns what came of it. */
        String read(final String hex) {
            final int before = this.events.size();
            this.channel.writeInbound(Unpooled.wrappedBuffer(bytes(hex)));
            this.channel.checkException();
            final List<String> fresh = this.events.subList(before, this.events.size());
            return fresh.isEmpty() ? "nothing yet" : String.join(", ", fresh);
        }

        String sent(final Packet<?> packet) {
            this.connection.send(packet);
            final StringBuilder hex = new StringBuilder();
            for (ByteBuf out = this.channel.readOutbound(); out != null; out = this.channel.readOutbound()) {
                hex.append(ByteBufUtil.hexDump(out));
                out.release();
            }
            return spaced(hex.toString());
        }

        @Override
        public void close() {
            this.channel.finishAndReleaseAll();
        }
    }

    static <L extends PacketListener, P extends Packet<L>> Protocol protocol(
            final int id, final Class<P> type, final Class<L> listener, final Codec<P> codec) {
        return new PacketRegistry().declarePhase(REPORTING).declareInitialPhase(REPORTING)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, id, type, listener, codec).build();
    }

    static End initiator(final Protocol protocol, final int maxFrameLength) {
        return new End(protocol, PacketDirection.TO_INITIATOR, maxFrameLength,
                (phase, connection) -> new PacketListener() { }, new ArrayList<>(), new ArrayList<>());
    }

    static End acceptor(final Protocol protocol, final int maxFrameLength,
                        final PacketListener listener, final List<String> events) {
        return acceptor(protocol, maxFrameLength, listener, events, new ArrayList<>());
    }

    static End acceptor(final Protocol protocol, final int maxFrameLength, final PacketListener listener,
                        final List<String> events, final List<Throwable> failures) {
        return new End(protocol, PacketDirection.TO_ACCEPTOR, maxFrameLength,
                (phase, connection) -> listener, events, failures);
    }

    /** The hexadecimal column of a file whose lines are bytes, two or more spaces, and an explanation. */
    static String bytesIn(final String name) throws IOException {
        return text(name).lines().map(line -> line.split(" {2,}")[0].strip())
                .collect(Collectors.joining(" "));
    }

    static String text(final String name) throws IOException {
        try (InputStream in = Samples.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    static byte[] bytes(final String hex) {
        return HexFormat.of().parseHex(hex.replace(" ", ""));
    }

    static String spaced(final String hex) {
        return HexFormat.ofDelimiter(" ").formatHex(HexFormat.of().parseHex(hex));
    }
}
