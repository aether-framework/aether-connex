package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * An uninstall made while a clear phase that leads into an encrypted phase holds frames back, on
 * either end of a connection: the held frames go to the handler the application put behind the
 * framework's own, as the bytes the peer wrote, ahead of whatever followed them.
 */
class HeldFramesUninstallTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final byte[] LINE = "line\n".getBytes(StandardCharsets.US_ASCII);

    @ParameterizedTest
    @EnumSource(Role.class)
    void anUninstallQueuedByTheListenerPassesTheHeldFramesOnAsTheBytesThePeerWrote(final Role role) {
        final End end = new End(role, false);
        try {
            end.channel.writeInbound(bytes(end.channel, framed("handoff"), framed("next"), LINE));

            assertThat(end.plaintextSide).as("the frame behind the hand-off packet is not a packet of "
                    + "the protocol that was uninstalled").isEmpty();
            assertThat(end.next.received.toByteArray())
                    .as("the next handler reads the held frame with its length prefix, then the rest")
                    .isEqualTo(concat(framed("next"), LINE));
            assertThat(end.channel.pipeline().get(PipelineSlots.PACKET_DISPATCHER)).isNull();
            assertThat(end.channel.config().isAutoRead()).as("reading is on again").isTrue();
            assertThat(end.channel.isOpen()).isTrue();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void anUninstallByTheListenerOfAHeldPacketPassesOnWhatWasHeldBehindIt(final Role role) {
        final End end = new End(role, true);
        try {
            end.channel.writeInbound(bytes(end.channel, framed("first"), framed("handoff"), framed("next"),
                    framed("last")));

            assertThat(end.plaintextSide).containsExactly("first");
            assertThat(end.next.received.toByteArray()).isEqualTo(concat(framed("next"), framed("last")));
            assertThat(end.channel.pipeline().get(PipelineSlots.FRAME_DECODER)).isNull();
            assertThat(end.channel.config().isAutoRead()).isTrue();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void framesHeldWhenTheConnectionIsClosedByItsOwnSideAreNotPassedOn(final Role role) {
        final End end = new End(role, false);
        try {
            end.closeOnHandoff = true;
            end.channel.writeInbound(bytes(end.channel, framed("handoff"), framed("next")));

            assertThat(end.plaintextSide).isEmpty();
            assertThat(end.next.received.size()).isZero();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void framesHeldWhenTheApplicationPutsTlsInFrontBeforeUninstallingAreRefused(final Role role) throws Exception {
        final End end = new End(role, false);
        try {
            end.tlsFirst = SslContextBuilder.forClient().build();
            // The uninstall runs in a task the listener queued, and the embedded loop rethrows what a
            // task throws out of the write that ran it.
            final Throwable refusal = catchThrowable(() -> end.channel.writeInbound(
                    bytes(end.channel, framed("handoff"), framed("next"), LINE)));

            assertThat(end.next.received.size())
                    .as("nothing that arrived in the clear reaches the handler behind the TLS handler")
                    .isZero();
            assertThat(end.channel.isOpen()).isFalse();
            assertThat(refusal)
                    .isInstanceOf(ProtocolViolationException.class)
                    .extracting(failure -> ((ProtocolViolationException) failure).code())
                    .isEqualTo(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER);
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void aTlsHandlerInFrontWithNothingHeldDoesNotStopTheUninstall(final Role role) throws Exception {
        final End end = new End(role, false);
        try {
            end.tlsFirst = SslContextBuilder.forClient().build();
            end.channel.writeInbound(bytes(end.channel, framed("handoff")));

            assertThat(end.channel.pipeline().get(PipelineSlots.FRAME_DECODER)).isNull();
            assertThat(end.channel.isOpen()).as("nothing arrived before the TLS handler").isTrue();
        } finally {
            end.release();
        }
    }

    enum Role {
        ACCEPTOR,
        INITIATOR
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void readingTurnedOffAfterTheUninstallStaysOff(final Role role) {
        final End end = new End(role, false);
        end.readingOffAfterUninstall = true;
        try {
            end.channel.writeInbound(bytes(end.channel, framed("handoff"), framed("next"), LINE));

            assertThat(end.next.received.toByteArray()).isEqualTo(concat(framed("next"), LINE));
            assertThat(end.channel.config().isAutoRead())
                    .as("the uninstall gave reading back before the application turned it off").isFalse();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void anUninstallDuringAPauseTurnsReadingOnEvenWhenAHandlerAddedBeforeItTurnedItOff(final Role role) {
        // What the uninstall documents: it cannot tell a handler's own switch from its own pause,
        // both being the same autoRead flag, so it gives reading back; a handler that wants it off
        // turns it off after the uninstall, as the test above does.
        final End end = new End(role, false);
        end.next.turnsReadingOff = true;
        try {
            end.channel.writeInbound(bytes(end.channel, framed("handoff"), framed("next"), LINE));

            assertThat(end.channel.config().isAutoRead()).isTrue();
        } finally {
            end.release();
        }
    }

    // One end whose clear-phase listener hands the channel to a raw handler on "handoff": through
    // channel.eventLoop().execute(...), or at once.
    private static final class End {

        private final EmbeddedChannel channel = new EmbeddedChannel();

        private final List<String> plaintextSide = new ArrayList<>();

        private final Collector next = new Collector();

        private final ConnexChannel connex;

        private boolean closeOnHandoff;

        private SslContext tlsFirst;

        private boolean readingOffAfterUninstall;

        End(final @NotNull Role role, final boolean atOnce) {
            final PacketDirection inbound = role == Role.ACCEPTOR
                    ? PacketDirection.TO_ACCEPTOR : PacketDirection.TO_INITIATOR;
            this.connex = ConnexChannel.forProtocol(protocol(inbound), inbound, MAX_FRAME_LENGTH);
            this.connex.install(this.channel, (phase, connection) -> (HelloListener) packet -> {
                if (!"handoff".equals(packet.name())) {
                    this.plaintextSide.add(packet.name());
                    return;
                }
                if (this.closeOnHandoff) {
                    this.channel.pipeline().addLast(this.next);
                    this.channel.eventLoop().execute(connection::close);
                    return;
                }
                final Runnable handOff = () -> {
                    if (this.tlsFirst != null) {
                        this.channel.pipeline().addFirst(this.tlsFirst.newHandler(this.channel.alloc()));
                    }
                    this.channel.pipeline().addLast(this.next);
                    this.connex.uninstall(this.channel);
                    if (this.readingOffAfterUninstall) {
                        this.channel.config().setAutoRead(false);
                    }
                };
                if (atOnce) {
                    handOff.run();
                } else {
                    this.channel.eventLoop().execute(handOff);
                }
            });
        }

        void release() {
            this.channel.releaseInbound();
            this.channel.releaseOutbound();
            this.channel.close();
            this.channel.finishAndReleaseAll();
        }
    }

    private static final class Collector extends ChannelInboundHandlerAdapter {

        private final ByteArrayOutputStream received = new ByteArrayOutputStream();

        private boolean turnsReadingOff;

        @Override
        public void handlerAdded(final ChannelHandlerContext ctx) {
            if (this.turnsReadingOff) {
                ctx.channel().config().setAutoRead(false);
            }
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            try {
                final ByteBuf buffer = (ByteBuf) message;
                final byte[] run = new byte[buffer.readableBytes()];
                buffer.readBytes(run);
                this.received.writeBytes(run);
            } finally {
                ReferenceCountUtil.release(message);
            }
        }
    }

    private static Protocol protocol(final @NotNull PacketDirection inbound) {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static byte[] concat(final byte[]... runs) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (final byte[] run : runs) {
            stream.writeBytes(run);
        }
        return stream.toByteArray();
    }

    private static ByteBuf bytes(final @NotNull EmbeddedChannel channel, final byte[]... runs) {
        return channel.alloc().buffer().writeBytes(concat(runs));
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        PacketBuffer.wrapping(body).writeVarInt(HELLO_ID);
        PacketBuffer.wrapping(body).writeString(name);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
        frame.writeBytes(body);
        body.release();
        final byte[] bytes = new byte[frame.readableBytes()];
        frame.readBytes(bytes);
        frame.release();
        return bytes;
    }
}
