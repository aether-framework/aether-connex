package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.CumulationCheck;
import de.splatgames.aether.connex.core.internal.FrameDecoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.OptionalSslHandler;
import io.netty.handler.ssl.SniHandler;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.ssl.SslClientHelloHandler;
import io.netty.util.concurrent.Future;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class CumulationCheckTest {

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int SWITCH_ID = 0x00;

    private static final int FIRST_RECORD_LENGTH = 5;

    private EventLoopGroup sockets;

    @BeforeEach
    void startTheEventLoop() {
        this.sockets = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheEventLoop() throws InterruptedException {
        this.sockets.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void refusesAPipelineWhoseFrameDecoderIsStillHoldingBytes() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(bytes(channel, 5, 1, 2));

        final ProtocolViolationException violation = catchThrowableOfType(ProtocolViolationException.class,
                () -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER));

        assertThat(violation)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                .hasMessageContaining("The peer sent 3 byte(s)");
        assertThat(violation.code()).isEqualTo(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER);
        channel.finishAndReleaseAll();
    }

    @Test
    void acceptsAPipelineWhoseFrameDecoderHasHandedOnEveryByteItRead() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(bytes(channel, 2, 1, 2));

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void acceptsAPipelineHoldingNoFrameDecoderOfThisFrameworksAtAll() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a handover made before a protocol is installed has no framing layer that could "
                        + "have read anything early")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void ignoresAFrameDecoderInstalledUnderADifferentSlotEvenWhenItIsHoldingBytes() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.userSlot("framing"), new FrameDecoder(MAX_FRAME_LENGTH));
        channel.writeInbound(bytes(channel, 5, 1, 2));

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a decoder sitting under a name nothing asked about is not this framework's own "
                        + "framing layer, and reading it as one would be inventing an answer")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void findsTheRealFrameDecoderByItsSlotEvenWhenAnEmptyDecoderSitsAheadOfItUnderAnotherName() {
        // This is the shape a pipeline.get(FrameDecoder.class) lookup gets wrong: it walks from the
        // head and returns the first match by type, and a decoy positioned there can have cumulated
        // nothing of its own even while the framework's own decoder further back is genuinely holding
        // piggy-backed plaintext. The decoy here fully decodes one outer frame and forwards its
        // payload downstream as a raw read - which is exactly what one ByteToMessageDecoder handing a
        // decoded frame to another one behind it looks like - and that payload is itself an
        // incomplete frame for the real decoder, which is left holding it.
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.userSlot("decoy"), new FrameDecoder(MAX_FRAME_LENGTH));
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(MAX_FRAME_LENGTH));
        final ByteBuf innerFrame = bytes(channel, 5, 1, 2);
        final int innerLength = innerFrame.readableBytes();
        final ByteBuf outerFrame = channel.alloc().buffer();
        PacketBuffer.wrapping(outerFrame).writeVarInt(innerLength);
        outerFrame.writeBytes(innerFrame);
        innerFrame.release();
        channel.writeInbound(outerFrame);

        assertThatThrownBy(() ->
                CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the lookup is by the slot the framework installs under, not by the first match "
                        + "of the type walking the pipeline finds")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("The peer sent 3 byte(s)");
        channel.finishAndReleaseAll();
    }

    @Test
    void ignoresWhateverStandsInForTheFrameDecoderUnderItsOwnSlotRatherThanCastingIt() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new ChannelInboundHandlerAdapter());

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a decoder path must never surface ClassCastException, so a stand-in under the "
                        + "real slot is read as nothing this framework installed rather than cast")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectsAPipelineThatIsNull() {
        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(null, PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("pipeline");
    }

    @Test
    void rejectsAFrameDecoderSlotThatIsNull() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), null,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("frameDecoderSlot");
        channel.finishAndReleaseAll();
    }

    @Test
    void rejectsAnEncryptionHandoverSlotThatIsNull() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("encryptionHandoverSlot");
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusalDiscardsTheCumulationRatherThanLeavingItForTheDecoderToReplayLater() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(bytes(channel, 5, 1, 2));

        catchThrowableOfType(ProtocolViolationException.class,
                () -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER));

        assertThatCode(() ->
                CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the check's own javadoc used to claim the bytes stay exactly where they were "
                        + "found for the frame decoder to discard on close - that was never true, and "
                        + "this is the check discarding them itself instead: asked again, there is "
                        + "nothing left to find")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusalLeavesNothingForHandlerRemovedToFireDownstreamAsARawRead() {
        // ByteToMessageDecoder.handlerRemoved reads its cumulation directly and never asks decode() at
        // all, so a decoder merely marked refused - without its bytes actually discarded - still
        // fires everything it was holding downstream as one unframed read the moment it is removed.
        final EmbeddedChannel channel = framing();
        final FrameTap tap = new FrameTap();
        channel.pipeline().addLast("application-tail", tap);
        channel.writeInbound(bytes(channel, 5, 1, 2));

        catchThrowableOfType(ProtocolViolationException.class,
                () -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER));
        channel.pipeline().remove(PipelineSlots.FRAME_DECODER);

        assertThat(tap.frames)
                .as("nothing that was piggy-backed on the handover reaches a handler further down the "
                        + "pipeline, whether the connection closes or the decoder is merely removed")
                .isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void theSeamStopsReadingAndClosesTheChannelBeforeItRaisesTheViolation() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(bytes(channel, 5, 1, 2));

        assertThatThrownBy(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        assertThat(channel.config().isAutoRead()).isFalse();
        assertThat(channel.isOpen()).isFalse();
        // The violation is also fired into the pipeline (Finding 2 of the correctness review), and
        // EmbeddedChannel records whatever reaches its tail unhandled to rethrow from checkException
        // - which finishAndReleaseAll calls - so it is consumed here rather than left for that call.
        assertThatThrownBy(channel::checkException)
                .as("the same violation, reported a second time through the route an asynchronous "
                        + "caller can still be listening on")
                .isInstanceOf(ProtocolViolationException.class);
        channel.finishAndReleaseAll();
    }

    @Test
    void theSeamLeavesAChannelWithNothingWaitingOpenAndReading() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(bytes(channel, 2, 1, 2));

        assertThatCode(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel))
                .doesNotThrowAnyException();
        assertThat(channel.config().isAutoRead()).isTrue();
        assertThat(channel.isOpen()).isTrue();
        channel.finishAndReleaseAll();
    }

    @Test
    void theSeamRefusesACallMadeFromAnywhereButTheChannelsOwnEventLoop() {
        final Channel channel = new NioSocketChannel();
        this.sockets.register(channel).syncUninterruptibly();

        assertThatThrownBy(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel))
                .as("the cumulated bytes belong to that loop and are not safe to read from another")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("A channel is checked on its own event loop");
        channel.close().syncUninterruptibly();
    }

    @Test
    void theSeamRejectsAChannelThatIsNull() {
        assertThatThrownBy(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("channel");
    }

    @Test
    void anAsynchronousCallStillReportsTheViolationThroughThePipelineRatherThanOnlyThrowing()
            throws InterruptedException {
        // A real event loop, and an asynchronous call made through it exactly as ConnexChannel's own
        // javadoc says "anything else" reaches this seam - not EmbeddedChannel's task queue, whose
        // runPendingTasks records a task's exception into checkException() for the test to see, which
        // no real event loop does. AbstractEventExecutor.safeExecute catches whatever a Runnable
        // throws and only logs it - a caller waiting on the pipeline is the one thing left to notice.
        final Channel channel = new NioSocketChannel();
        this.sockets.register(channel).syncUninterruptibly();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(MAX_FRAME_LENGTH));
        final List<Throwable> caught = new CopyOnWriteArrayList<>();
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
                caught.add(cause);
            }
        });
        channel.eventLoop().submit(() -> channel.pipeline().fireChannelRead(bytes(channel, 5, 1, 2)))
                .syncUninterruptibly();

        channel.eventLoop().execute(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel));
        // The event loop is single-threaded and runs its tasks in order it received them, so a task
        // submitted afterwards and waited on here has run only once the execute() above has finished.
        channel.eventLoop().submit(() -> null).syncUninterruptibly();

        assertThat(caught)
                .as("thrown from inside a Runnable an event loop executes, the violation would "
                        + "otherwise reach nothing but that loop's own log")
                .hasSize(1)
                .first()
                .isInstanceOf(ProtocolViolationException.class);
        channel.close().syncUninterruptibly();
    }

    @Test
    void thePiggyBackedFrameIsDiscardedRatherThanReachingAHandlerInTheReservedSlot() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = acceptorSide().install(channel, (phase, established) ->
                new SwitchingListener(channel));
        final FrameTap tap = new FrameTap();
        channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, tap);

        // One read carrying the switch packet immediately followed by a plaintext packet the peer
        // wrote before waiting for the handover to complete - exactly the shape a piggy-backing peer
        // produces. EmbeddedChannel.writeInbound rethrows what it recorded reaching the tail
        // unhandled, which is the violation fired into the pipeline as well as thrown.
        assertThatThrownBy(() -> channel.writeInbound(
                Unpooled.wrappedBuffer(framed(SWITCH_ID, "switch"), framed(SWITCH_ID, "piggy"))))
                .isInstanceOf(ProtocolViolationException.class);

        assertThat(tap.frames)
                .as("the reserved slot sits behind the frame decoder, so a piggy-backed frame the "
                        + "check refused must never reach it - reaching it is exactly what a decoder "
                        + "that only threw, without discarding and latching itself, still allowed")
                .doesNotContain(payloadHexOf(SWITCH_ID, "piggy"));
        assertThat(connection.phase()).isEqualTo(LOGIN);
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void aListenerThatCatchesTheViolationStillNeverSeesThePiggyBackedPacket() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        acceptorSide().install(channel, (phase, established) -> new CatchingListener(channel, delivered));

        // The listener catches the violation this method raises, but the violation was already fired
        // into the pipeline before it was thrown to that listener, and EmbeddedChannel rethrows what
        // it recorded reaching the tail unhandled from the write that carried it.
        assertThatThrownBy(() -> channel.writeInbound(
                Unpooled.wrappedBuffer(framed(SWITCH_ID, "switch"), framed(SWITCH_ID, "piggy"))))
                .isInstanceOf(ProtocolViolationException.class);

        assertThat(delivered)
                .as("a listener that catches the violation and returns must still never be handed the "
                        + "packet piggy-backed on the handover, on a channel that is already closed")
                .containsExactly("switch");
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void bytesWaitingWhenATlsHandlerTakesTheChannelOverAheadOfFramingAreNotRefused() throws Exception {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a TLS initiator writes its first record on handlerAdded rather than waiting, so "
                        + "on the acceptor that record coalesces with the switch frame whenever the "
                        + "link merges the two writes, and it is the beginning of the protected "
                        + "channel rather than plaintext sent on the unprotected one")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void bytesWaitingWhenATlsHandlerTakesTheChannelOverAreFiredFromTheHeadOfThePipeline() throws Exception {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        final List<Integer> aheadOfTheTlsHandler = new ArrayList<>();
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());
        // Head-most of everything, so it sees the hand-on only if the bytes were fired from the head
        // of the pipeline. Fired towards the tail instead, they would travel away from the TLS
        // handler and into the decoders that must never read a byte meant for the protected channel.
        channel.pipeline().addFirst(PipelineSlots.userSlot("ahead-of-tls"), new Counting(aheadOfTheTlsHandler));

        CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER);

        assertThat(aheadOfTheTlsHandler)
                .as("every byte the framing layer was still holding reaches the handler that took "
                        + "the channel over, whole and in one read")
                .containsExactly(FIRST_RECORD_LENGTH);
        channel.finishAndReleaseAll();
    }

    @Test
    void theHandOnIsFiredAsACompleteReadEventRatherThanOnlyItsFirstHalf() throws Exception {
        // Finding 2 of the correctness review: SslHandler defers whatever it builds out of an
        // inbound record to channelReadComplete0, which only fires on the second half of a read.
        // Called directly here, off any live read - exactly the shape this method's own javadoc
        // endorses for a call reached through channel.eventLoop().execute(...), which every
        // ORDERED_OFFLOAD phase's listener is required to use - a hand-on that fired only the first
        // half would never be followed by a channelReadComplete of its own, and a handler such as
        // SslHandler that waits for one would build a flight and never flush it.
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        final ReadEventRecorder aheadOfTheHandover = new ReadEventRecorder();
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());
        channel.pipeline().addFirst(PipelineSlots.userSlot("ahead-of-handover"), aheadOfTheHandover);

        CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                PipelineSlots.ENCRYPTION_HANDOVER);

        assertThat(aheadOfTheHandover.reads)
                .as("the hand-on reached the handler that took the channel over")
                .isEqualTo(1);
        assertThat(aheadOfTheHandover.readCompletes)
                .as("a hand-on made off any live read still has to be followed by a read-complete of "
                        + "its own, or a handler that defers flushing what it builds until then - "
                        + "exactly what SslHandler does - would build it and never send it")
                .isEqualTo(1);
        channel.finishAndReleaseAll();
    }

    @Test
    void bytesShapedLikeATlsRecordAreStillRefusedWhenNothingIsProtectingTheChannel() {
        final EmbeddedChannel channel = framing();

        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("what the waiting bytes look like is the peer's to choose, so reading a record "
                        + "header out of them would let anyone wave piggy-backed plaintext through "
                        + "by writing three bytes in front of it")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverHandlerThatIsNotProtectingTheChannelDoesNotExemptTheWaitingBytes() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new ChannelInboundHandlerAdapter());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("every handover installs something at that slot before this check is reached, so "
                        + "exempting on the presence of a handler would exempt every connection, the "
                        + "one piggy-backing plaintext included")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverHandlerThatIsNotProtectingTheChannelIsNotExemptedByAnotherSslHandlerInThePipeline()
            throws Exception {
        // Finding 1 of the correctness review: a connection handed over to TLS once earlier - that
        // handler is still ahead of the frame decoder, under a slot of its own, exactly as a
        // completed first handover leaves it - handed over again, at a later boundary, to a handler
        // that protects nothing at all. The discriminator asking "is any SslHandler ahead of framing"
        // would find the stale one and wrongly exempt this handover's own leftover bytes on the
        // strength of a handler that has nothing to do with them.
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.userSlot("earlier-handover"), tlsHandler());
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new ChannelInboundHandlerAdapter());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the handler this handover installed under its own slot is what decides this, never "
                        + "an SslHandler left behind by an earlier, unrelated handover")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    @Test
    void theTwoHandlersNettyShipsForThisJobSitOnOppositeSidesOfWhatCountsAsProtecting() {
        // This is the fact the rule below rests on, pinned rather than described. SniHandler extends
        // AbstractSniHandler extends SslClientHelloHandler, and none of those is an SslHandler - so a
        // discriminator recognizing only SslHandler discards the very ClientHello an SNI handover was
        // installed to read. OptionalSslHandler is a plain ByteToMessageDecoder and is deliberately
        // on the other side: measured against netty-handler 4.2.17, SslClientHelloHandler names
        // NotSslRecordException twelve times and OptionalSslHandler names it not at all, carrying
        // handleNonSsl instead.
        assertThat(SslClientHelloHandler.class)
                .as("what SniHandler is built on is what makes it safe to hand a first record to: it "
                        + "refuses a first record that is not one")
                .isAssignableFrom(SniHandler.class);
        assertThat(SslClientHelloHandler.class.isAssignableFrom(OptionalSslHandler.class))
                .as("OptionalSslHandler installs TLS when the peer starts it and continues in the "
                        + "clear when the peer does not, so it cannot be what exempts plaintext from "
                        + "this check; if a Netty release ever moved it under this type, this rule "
                        + "would start exempting it and nothing else here would notice")
                .isFalse();
    }

    @Test
    void aHandoverToAHandlerThatRefusesAnythingButATlsRecordExemptsTheWaitingBytes() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new RefusesAnythingButATlsRecord());

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("what counts is that the handler refuses anything which is not a TLS record, not "
                        + "which class it is; discarding the first record a handler was installed to "
                        + "read is the opposite of what the handover asked for")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverToADecoderThatIsNotOneOfThoseDoesNotExemptTheWaitingBytes() {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new ReadsBytesAndDecidesLater());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a decoder that reads the bytes and decides afterwards is the shape "
                        + "OptionalSslHandler has, and a handler that will let plaintext through when "
                        + "the peer sends plaintext cannot be what exempts plaintext from this check")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    private static final class RefusesAnythingButATlsRecord extends SslClientHelloHandler<Void> {

        @Override
        protected Future<Void> lookup(final ChannelHandlerContext ctx, final ByteBuf clientHello) {
            return ctx.executor().newSucceededFuture(null);
        }

        @Override
        protected void onLookupComplete(final ChannelHandlerContext ctx, final Future<Void> future) {
        }
    }

    private static final class ReadsBytesAndDecidesLater extends ByteToMessageDecoder {

        @Override
        protected void decode(final ChannelHandlerContext ctx, final ByteBuf in, final List<Object> out) {
        }
    }

    @Test
    void aReadThatRePresentsItselfWhileTheFramingLayerIsStillDeliveringIsRefusedRatherThanSilent() {
        // The shape takeCumulation's own documentation names: something forwards inbound data
        // synchronously out of a call the framing layer is already inside, so the buffer the outer
        // call is decoding out of is released and replaced under it. Nothing this framework installs
        // does that, and nothing stops an application handler from doing it. Detected rather than
        // documented, because what a silent one produces is another allocation's memory parsed as a
        // packet.
        final EmbeddedChannel channel = framing();
        final java.util.concurrent.atomic.AtomicBoolean reentered =
                new java.util.concurrent.atomic.AtomicBoolean();
        final ByteBuf refusedRead = Unpooled.wrappedBuffer(bytes(channel, 1, 9));
        final ByteBuf outerRead = Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2));
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(final ChannelHandlerContext ctx, final Object message) {
                try {
                    if (reentered.compareAndSet(false, true)) {
                        ctx.pipeline().fireChannelRead(refusedRead);
                    }
                } finally {
                    io.netty.util.ReferenceCountUtil.release(message);
                }
            }
        });

        assertThatThrownBy(() -> channel.writeInbound(outerRead))
                .as("a read arriving while the framing layer is still delivering the one before it "
                        + "would leave the outer call parsing a buffer the inner one released; the "
                        + "window cannot be closed from here, because the field that would have to be "
                        + "cleared is package-private to Netty, so it is refused where it can be seen")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must not decode and forward inbound data synchronously");
        assertThat(refusedRead.refCnt())
                .as("the refused read was handed to the framing layer, which owns it from then on and "
                        + "releases it before refusing it, or nothing ever would")
                .isZero();
        channel.finishAndReleaseAll();
        assertThat(outerRead.refCnt())
                .as("the read the framing layer was still delivering is released as usual")
                .isZero();
    }

    @Test
    void plaintextAlreadyFramedOutOfTheHandoversOwnReadIsRefusedEvenThoughNothingIsStillWaiting() {
        // The route this check could not see. A handover deferred through eventLoop().execute is
        // endorsed by refusePlaintextPiggyBackedOnAHandover's own javadoc, and a listener of an
        // offloaded phase has no alternative to it - CryptoInstaller refuses any other thread. By
        // the time that task runs, the framing layer's own loop has handed on every frame the
        // coalesced bytes formed: measured, a switch frame and a frame behind it arrive as two
        // deliveries out of one read. The cumulation is then empty, and an empty cumulation used to
        // mean "the peer sent nothing else" - which is what let the peer's plaintext through.
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), bytes(channel, 3, 7, 8, 9)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new ChannelInboundHandlerAdapter());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("nothing is waiting because it has already gone to the application; how many "
                        + "frames came out of that read is what tells a peer who sent one packet "
                        + "from one who coalesced, and the second is the injection this check is for")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                .hasMessageContaining("1 further packet");
        channel.finishAndReleaseAll();
    }

    @Test
    void oneFrameOutOfTheHandoversOwnReadIsNotRefusedHoweverLateTheHandoverAsks() {
        // The control. A deferred handover is a supported path and stays one: a peer that sent the
        // packet the handover is bound to and nothing else must not be refused because its handover
        // happened to be made from a task rather than from the dispatch.
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new ChannelInboundHandlerAdapter());

        assertThatCode(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("one frame out of that read is a peer that sent one packet, and refusing it "
                        + "would take away the path an offloaded listener has no alternative to")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSecondFrameOutOfTheHandoversOwnReadIsRefusedAfterTheReadEvenWithRecordBytesWaitingForATlsHandler()
            throws Exception {
        // The switch frame, a frame behind it, and the first bytes of a TLS record, all in one read.
        // The record bytes stay waiting; a TLS handler takes the channel over after the read. The
        // frame behind the switch frame has already been passed on in the clear, and the waiting
        // record bytes do not change that.
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), bytes(channel, 3, 7, 8, 9),
                coalescedFirstRecord(channel)));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());
        final List<Integer> handedOn = new ArrayList<>();
        channel.pipeline().addFirst(PipelineSlots.userSlot("ahead-of-tls"), new Counting(handedOn));

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the count of frames in that read is asked before the branch for a TLS handler")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                .hasMessageContaining("1 further packet");
        assertThat(handedOn)
                .as("the waiting record bytes are discarded rather than handed on")
                .isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void aReadThatFormsNoFrameDoesNotWipeTheCountOfTheReadBeforeIt() throws Exception {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), bytes(channel, 3, 7, 8, 9)));
        // A second read, before the handover, that only starts a frame.
        channel.writeInbound(coalescedFirstRecord(channel));
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, tlsHandler());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("the read that carried the switch frame produced two frames, and a later read of "
                        + "a few record bytes is not the read the handover is asking about")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchFrameBehindAnEarlierFrameOfTheSameReadIsNotRefusedByAHandoverDuringThatRead() {
        // Asked from the listener of the second frame, while the read is being delivered: the count is
        // then two, the earlier frame among them, and nothing came behind the switch frame.
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        acceptorSide().install(channel, (phase, connection) -> (SwitchListener) packet -> {
            delivered.add(packet.name());
            if ("switch".equals(packet.name())) {
                ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
            }
        });

        assertThatCode(() -> channel.writeInbound(Unpooled.wrappedBuffer(framed(SWITCH_ID, "earlier"),
                framed(SWITCH_ID, "switch"))))
                .as("frames ahead of the switch frame in the same read are ordinary")
                .doesNotThrowAnyException();
        assertThat(delivered).containsExactly("earlier", "switch");
        assertThat(channel.isOpen()).isTrue();
        channel.finishAndReleaseAll();
    }

    @Test
    void aTlsHandlerInstalledBehindTheFrameDecoderDoesNotExemptTheWaitingBytes() throws Exception {
        final EmbeddedChannel channel = framing();
        channel.writeInbound(Unpooled.wrappedBuffer(bytes(channel, 2, 1, 2), coalescedFirstRecord(channel)));
        channel.pipeline().addLast(PipelineSlots.userSlot("tls-behind-framing"), tlsHandler());

        assertThatThrownBy(() -> CumulationCheck.requireAnEmptyCumulation(channel.pipeline(),
                PipelineSlots.FRAME_DECODER, PipelineSlots.ENCRYPTION_HANDOVER))
                .as("a handler back there decrypts nothing the frame decoder reads, so handing the "
                        + "waiting bytes to the head would send them through the frame decoder as "
                        + "plaintext on their way to it")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
        channel.finishAndReleaseAll();
    }

    // The five bytes of a TLS record header, left in the cumulation as a frame whose declared length
    // never arrives. What they say is deliberately irrelevant to every assertion above; they are
    // shaped this way so that a check reading the bytes rather than the pipeline would be caught.
    private static ByteBuf coalescedFirstRecord(final @NotNull Channel channel) {
        return channel.alloc().buffer(FIRST_RECORD_LENGTH)
                .writeByte(0x16).writeByte(0x03).writeByte(0x01).writeByte(0x00).writeByte(0x05);
    }

    // A client engine from the platform's own default context: this framework installs an audited
    // implementation and never writes one, and what the check reads is that a handler of this type
    // is in the pipeline rather than anything about the handshake it is running.
    private static SslHandler tlsHandler() throws Exception {
        final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
        engine.setUseClientMode(true);
        return new SslHandler(engine);
    }

    private static EmbeddedChannel framing() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(MAX_FRAME_LENGTH));
        return channel;
    }

    private static ConnexChannel acceptorSide() {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .build();
    }

    // A frame whose declared length is longer than the payload that follows leaves the decoder
    // holding every byte of it, which is the shape a peer that piggy-backs plaintext produces.
    // Allocated through the channel so Netty's leak detector watches it.
    private static ByteBuf bytes(final @NotNull Channel channel, final int... values) {
        final ByteBuf buffer = channel.alloc().buffer(values.length);
        for (final int value : values) {
            buffer.writeByte(value);
        }
        return buffer;
    }

    private static ByteBuf framed(final int packetId, final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(packetId);
        body.writeString(name);
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    private static String payloadHexOf(final int packetId, final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(packetId);
        body.writeString(name);
        final String hex = io.netty.buffer.ByteBufUtil.hexDump(payload);
        payload.release();
        return hex;
    }

    interface SwitchListener extends PacketListener {

        void onSwitch(Switch packet);
    }

    record Switch(String name) implements Packet<SwitchListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull SwitchListener listener) {
            listener.onSwitch(this);
        }
    }

    record SwitchCodec() implements Codec<Switch> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Switch value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Switch decode(final @NotNull PacketBuffer buffer) {
            return new Switch(buffer.readString(LARGEST_NAME));
        }
    }

    // Simulates a real encryption handover's own call into the seam: the first packet it sees is
    // treated as the switch point, and the check is asked from inside that packet's own listener
    // callback - exactly where a real CryptoInstaller.handOver ends up asking it from - without
    // catching what it throws.
    private static final class SwitchingListener implements SwitchListener {

        private final Channel channel;

        private boolean switched;

        private SwitchingListener(final @NotNull Channel channel) {
            this.channel = channel;
        }

        @Override
        public void onSwitch(final Switch packet) {
            if (this.switched) {
                return;
            }
            this.switched = true;
            ConnexChannel.refusePlaintextPiggyBackedOnAHandover(this.channel);
        }
    }

    // The same simulated handover, but the caller catches the violation and returns - the shape
    // Finding 1 of the correctness review reproduced as the worse of the two consequences, because
    // it lets the connection's own dispatcher carry on decoding as though nothing had happened.
    private static final class CatchingListener implements SwitchListener {

        private final Channel channel;

        private final List<String> delivered;

        private boolean switched;

        private CatchingListener(final @NotNull Channel channel, final @NotNull List<String> delivered) {
            this.channel = channel;
            this.delivered = delivered;
        }

        @Override
        public void onSwitch(final Switch packet) {
            this.delivered.add(packet.name());
            if (this.switched) {
                return;
            }
            this.switched = true;
            try {
                ConnexChannel.refusePlaintextPiggyBackedOnAHandover(this.channel);
            } catch (final ProtocolViolationException ignoredOnPurpose) {
                // Deliberately swallowed: this is the shape Finding 1's second consequence names -
                // this family is a normal operating condition, and a caller is
                // entitled to catch it instead of letting it propagate.
            }
        }
    }

    // Records what a whole message looked like and passes it on without taking ownership, exactly as
    // a handler in the reserved slot is documented to do.
    private static final class FrameTap extends ChannelInboundHandlerAdapter {

        private final List<String> frames = new ArrayList<>();

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            if (message instanceof final ByteBuf frame) {
                this.frames.add(io.netty.buffer.ByteBufUtil.hexDump(frame));
            }
            ctx.fireChannelRead(message);
        }
    }

    // Records how many bytes each inbound message carried and passes it on without taking ownership.
    private static final class Counting extends ChannelInboundHandlerAdapter {

        private final List<Integer> lengths;

        private Counting(final @NotNull List<Integer> lengths) {
            this.lengths = lengths;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            if (message instanceof final ByteBuf read) {
                this.lengths.add(read.readableBytes());
            }
            ctx.fireChannelRead(message);
        }
    }

    // Counts how many times each half of a read event reaches this handler, and passes both on
    // without taking ownership of what it read.
    private static final class ReadEventRecorder extends ChannelInboundHandlerAdapter {

        private int reads;

        private int readCompletes;

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            this.reads++;
            ctx.fireChannelRead(message);
        }

        @Override
        public void channelReadComplete(final ChannelHandlerContext ctx) {
            this.readCompletes++;
            ctx.fireChannelReadComplete();
        }
    }
}
