package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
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
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnexChannelTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    // Small enough that an ordinary greeting overflows it, so a send can be refused by the frame
    // limit rather than by anything the registry knows about.
    private static final int TINY_FRAME_LENGTH = 4;

    // Two bytes of a six-byte frame: the whole length prefix and one byte of the payload it names,
    // which is the shape that leaves the decoder holding bytes it cannot yet turn into a frame.
    private static final int HALF_A_FRAME = 2;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    @Test
    void aProtocolInstalledIntoAChannelTheFrameworkDidNotCreateDecodesAFrameAndAnswersIt() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Answering answering = new Answering();
        acceptorSide().install(channel, (phase, connection) -> answering.on(connection));

        channel.writeInbound(framed(HELLO_ID, "ada"));

        assertThat(answering.heard).containsExactly("ada");
        final ByteBuf answer = channel.readOutbound();
        assertThat(answer).as("the listener answered, and the answer has to have been framed").isNotNull();
        assertThat(ByteBufUtil.hexDump(answer)).isEqualTo(framedHexOf(GREETING_ID, "ada"));
        answer.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerTheApplicationInstalledBeforeTheInstallStillSeesEveryByteThatArrives() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ByteCounter tap = new ByteCounter();
        channel.pipeline().addLast("application-tap", tap);
        final Answering answering = new Answering();
        acceptorSide().install(channel, (phase, connection) -> answering.on(connection));

        final ByteBuf frame = framed(HELLO_ID, "ada");
        final int bytes = frame.readableBytes();
        channel.writeInbound(frame);

        assertThat(tap.bytes)
                .as("a handler the application installed first stays nearer the head, so the raw "
                        + "bytes still reach it before this framework's decoder does")
                .isEqualTo(bytes);
        assertThat(answering.heard)
                .as("and it forwarded them, so the packet still arrived")
                .containsExactly("ada");
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerTheApplicationInstallsIntoTheReservedSlotSeesAWholeFrameBeforeTheDispatcherDecodesIt() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Answering answering = new Answering();
        acceptorSide().install(channel, (phase, connection) -> answering.on(connection));
        final FrameTap tap = new FrameTap();
        channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, tap);

        channel.writeInbound(framed(HELLO_ID, "ada"));

        assertThat(tap.frames)
                .as("the reserved slot is handed one whole frame, its packet id included, and "
                        + "nothing this framework has decoded out of it")
                .containsExactly(payloadHexOf(HELLO_ID, "ada"));
        assertThat(answering.heard)
                .as("and the dispatcher behind it still decoded the same frame")
                .containsExactly("ada");
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerTheApplicationInstalledAfterTheFrameworksOwnStillSeesTheWritesItOriginates() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));
        final WriteTap tap = new WriteTap();
        channel.pipeline().addLast("application-tail", tap);

        connection.send(new Greeting("ada"));

        assertThat(tap.written)
                .as("a write starts at the tail, so a handler the application installed behind this "
                        + "framework's own is the first thing the payload passes, and it passes it "
                        + "before the frame encoder has put a length in front of it")
                .containsExactly(payloadHexOf(GREETING_ID, "ada"));
        final ByteBuf framed = channel.readOutbound();
        assertThat(ByteBufUtil.hexDump(framed))
                .as("and it forwarded the payload, so what reached the wire is still a frame")
                .isEqualTo(framedHexOf(GREETING_ID, "ada"));
        framed.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void uninstallingLeavesEveryHandlerTheApplicationInstalledAtItsOwnNameAsTheSameInstance() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ChannelPipeline pipeline = channel.pipeline();
        pipeline.addLast("application-head", new ChannelInboundHandlerAdapter());
        pipeline.addLast(PipelineSlots.userSlot("audit"), new ChannelInboundHandlerAdapter());
        final List<Map.Entry<String, ChannelHandler>> before = new ArrayList<>(pipeline.toMap().entrySet());
        final ConnexChannel connex = acceptorSide();
        connex.install(channel, (phase, connection) -> new Answering().on(connection));

        connex.uninstall(channel);

        assertThat(pipeline.toMap().entrySet())
                .as("uninstalling restores the pipeline to the handlers it had before: the same "
                        + "names, in the same order, holding the same instances")
                .containsExactlyElementsOf(before);
        channel.finishAndReleaseAll();
    }

    @Test
    void uninstallingWhileAFrameIsHalfArrivedGivesTheHeldBytesUpUnframedRatherThanToTheDispatcher() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Answering answering = new Answering();
        final ConnexChannel connex = acceptorSide();
        connex.install(channel, (phase, connection) -> answering.on(connection));
        final FrameTap behind = new FrameTap();
        channel.pipeline().addLast("application-tail", behind);
        final ByteBuf whole = framed(HELLO_ID, "ada");
        final ByteBuf firstHalf = Unpooled.directBuffer().writeBytes(whole, 0, HALF_A_FRAME);
        final String heldBytes = ByteBufUtil.hexDump(whole, 0, HALF_A_FRAME);
        whole.release();

        channel.writeInbound(firstHalf);
        connex.uninstall(channel);

        assertThat(behind.frames)
                .as("the decoder gives its cumulation up as one unframed read on removal, length "
                        + "prefix and all, and the removal order is what keeps that read away from "
                        + "a dispatcher that would take the prefix for a packet id")
                .containsExactly(heldBytes);
        assertThat(answering.heard)
                .as("half a frame is not a packet and never becomes one")
                .isEmpty();
        assertThatCode(channel::checkException)
                .as("and nothing refused the connection over it")
                .doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSendMadeOnTheEventLoopWritesTheFramedPacketThroughTheEncoderTheInstallPutInPlace() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        connection.send(new Greeting("ada"));

        final ByteBuf written = channel.readOutbound();
        assertThat(written).as("the send has to have reached the wire").isNotNull();
        assertThat(ByteBufUtil.hexDump(written)).isEqualTo(framedHexOf(GREETING_ID, "ada"));
        written.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aPacketThisPhaseAndDirectionRegistersNothingForIsRefusedAtTheCallingLineOnTheEventLoop() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        assertThatThrownBy(() -> connection.send(new Hello("ada")))
                .as("Hello travels to the acceptor, and this end is the acceptor, so this end has "
                        + "no id to send it under")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Hello")
                .hasMessageContaining("login");
        assertThat((Object) channel.readOutbound())
                .as("a refusal happens before anything is allocated, so nothing reached the wire")
                .isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void theConnectionStaysOpenAndKeepsSendingAfterAPacketThisPhaseDoesNotRegisterWasRefusedOnTheEventLoop() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        assertThatThrownBy(() -> connection.send(new Hello("ada")))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(channel.isOpen())
                .as("the caller was handed the refusal, and the connection stays open")
                .isTrue();
        assertThat(connection.isWritable()).as("and can still be written to").isTrue();
        connection.send(new Greeting("ada"));
        final ByteBuf written = channel.readOutbound();
        assertThat(written).as("a packet the phase registers still reaches the wire").isNotNull();
        assertThat(ByteBufUtil.hexDump(written))
                .as("framed whole, so the refused send left nothing half written ahead of it")
                .isEqualTo(framedHexOf(GREETING_ID, "ada"));
        written.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSendMadeAfterCloseIsDiscardedRatherThanThrown() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        connection.close();

        assertThatCode(() -> connection.send(new Greeting("ada")))
                .as("closing is asynchronous and can be caused by the peer, so a caller cannot "
                        + "avoid the race by checking first")
                .doesNotThrowAnyException();
        assertThat((Object) channel.readOutbound()).isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSendMadeAfterUninstallIsDiscardedRatherThanReachingTheWireWithNoLengthPrefixOnIt() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex = acceptorSide();
        final Connection connection =
                connex.install(channel, (phase, established) -> new Answering().on(established));

        connex.uninstall(channel);
        connection.send(new Greeting("ada"));

        assertThat((Object) channel.readOutbound())
                .as("the frame encoder has gone, so a payload written here would reach the wire "
                        + "unframed and desynchronise the peer for good")
                .isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void installingIntoAChannelThatAlreadyCarriesAnInstallIsRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex = acceptorSide();
        connex.install(channel, (phase, connection) -> new Answering().on(connection));

        assertThatThrownBy(() -> connex.install(channel, (phase, connection) -> new Answering().on(connection)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already carries an installation");
        channel.finishAndReleaseAll();
    }

    @Test
    void uninstallingAChannelThatCarriesNoInstallIsRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> acceptorSide().uninstall(channel))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nothing to take out of it");
        channel.finishAndReleaseAll();
    }

    @Test
    void uninstallingAChannelThatHasClosedAndBeenDeregisteredIsRefusedRatherThanHalfDone() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex = acceptorSide();
        connex.install(channel, (phase, connection) -> new Answering().on(connection));
        channel.close();

        assertThatThrownBy(() -> connex.uninstall(channel))
                .as("a closed channel has been deregistered and its pipeline emptied by Netty, so "
                        + "there is no loop to do this on and nothing left to hand back")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("registered with none");
        channel.finishAndReleaseAll();
    }

    @Test
    void theListenerFactoryIsAskedOncePerDeclaredPhaseAndHandedTheConnectionItWillAnswerOn() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> asked = new ArrayList<>();
        final List<Connection> handed = new ArrayList<>();

        final Connection connection = acceptorSide().install(channel, (phase, established) -> {
            asked.add(phase.name());
            handed.add(established);
            return new Answering().on(established);
        });

        assertThat(asked).containsExactly(LOGIN.name(), PLAY.name());
        assertThat(handed).allSatisfy(each -> assertThat(each).isSameAs(connection));
        channel.finishAndReleaseAll();
    }

    @Test
    void aListenerThatSendsWhileItIsBeingBuiltIsRefusedBecauseTheInstallHasNothingToWriteThroughYet() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> acceptorSide().install(channel, (phase, connection) -> {
            connection.send(new Greeting("too early"));
            return new Answering().on(connection);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has returned");
        channel.finishAndReleaseAll();
    }

    @Test
    void aFactoryThatAnswersNullForAPhaseIsRefusedNamingThatPhase() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> acceptorSide().install(channel, (phase, connection) -> null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining(LOGIN.name());
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusalWhileTheListenersAreBeingBuiltLeavesThePipelineExactlyAsItWasFound() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast("application-head", new ChannelInboundHandlerAdapter());
        final List<String> before = channel.pipeline().names();

        assertThatThrownBy(() -> acceptorSide().install(channel, (phase, connection) -> {
            throw new IllegalStateException("This factory refuses to build a listener.");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(channel.pipeline().names())
                .as("nothing is added to the pipeline until every listener has been built")
                .isEqualTo(before);
        channel.finishAndReleaseAll();
    }

    @Test
    void aFrameLimitLargerThanTheWireFormatCanSpellIsRefusedWhereTheNumberWasHandedOver() {
        assertThatThrownBy(() -> ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 2_097_152))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2097151");
    }

    @Test
    void aFrameLimitOfZeroIsRefusedWhereTheNumberWasHandedOver() {
        assertThatThrownBy(() -> ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aFrameLongerThanTheLimitTheInstallWasGivenIsRefusedByTheDecoderItPutInPlace() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Answering answering = new Answering();
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 4)
                .install(channel, (phase, connection) -> answering.on(connection));

        // EmbeddedChannel rethrows what the pipeline recorded out of the write itself, so the
        // refusal arrives here rather than at a later checkException.
        assertThatThrownBy(() -> channel.writeInbound(framed(HELLO_ID, "a name that does not fit in four bytes")))
                .as("the limit the install was handed is the one the framing layer enforces, and this is "
                        + "a peer that sent too long a frame rather than a mistake this end made")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");
        assertThat(answering.heard).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void theConnectionAnswersWithThePhaseTheProtocolSaysAConnectionStartsIn() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void theConnectionAnswersWithTheSameAttributesInstanceOnEveryCall() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        assertThat(connection.attributes()).isSameAs(connection.attributes());
        channel.finishAndReleaseAll();
    }

    @Test
    void theConnectionAnswersWithTheAddressOfThePeerTheChannelWasConnectedTo() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        assertThat(connection.remoteAddress()).isEqualTo(channel.remoteAddress());
        channel.finishAndReleaseAll();
    }

    @Test
    void oneInstallerServesEveryChannelInstalledFromItAndFreezesTheProtocolOnlyOnce() {
        final ConnexChannel connex = acceptorSide();
        final EmbeddedChannel first = new EmbeddedChannel();
        final EmbeddedChannel second = new EmbeddedChannel();
        final Answering firstListener = new Answering();
        final Answering secondListener = new Answering();
        connex.install(first, (phase, connection) -> firstListener.on(connection));
        connex.install(second, (phase, connection) -> secondListener.on(connection));

        first.writeInbound(framed(HELLO_ID, "ada"));
        second.writeInbound(framed(HELLO_ID, "grace"));

        assertThat(firstListener.heard).containsExactly("ada");
        assertThat(secondListener.heard)
                .as("two connections speak the same frozen protocol without either seeing the "
                        + "other's state")
                .containsExactly("grace");
        first.finishAndReleaseAll();
        second.finishAndReleaseAll();
    }

    @Test
    void aSendWhosePayloadIsLongerThanTheFrameLimitIsRefusedSynchronouslyOnTheEventLoop() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR,
                        TINY_FRAME_LENGTH)
                .install(channel, (phase, established) -> new Answering().on(established));

        assertThatThrownBy(() -> connection.send(new Greeting("a name too long for four bytes")))
                .as("FrameEncoder fails the write's own promise rather than throwing out of the call "
                        + "that made it, and on the event loop that promise is already done by the time "
                        + "send reads it back, so the failure has to be rethrown here rather than "
                        + "dropped silently")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("carries at most");
        assertThat((Object) channel.readOutbound())
                .as("a refused frame never reaches the wire")
                .isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void installingIntoAChannelThatAlreadyHoldsAHandlerInTheReservedUserSlotIsRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.USER_HANDLER, new ChannelInboundHandlerAdapter());

        assertThatThrownBy(() -> acceptorSide().install(channel,
                (phase, connection) -> new Answering().on(connection)))
                .as("appending the framework's three handlers behind an existing USER_HANDLER would "
                        + "hand it raw fragments in and unframed bytes out, which is exactly what that "
                        + "reserved slot exists to prevent")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(PipelineSlots.USER_HANDLER)
                .hasMessageContaining("addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER");
        channel.finishAndReleaseAll();
    }

    @Test
    void installingIntoAPipelineThatAlreadyHoldsAHandlerAtOneOfTheFrameworksSlotsIsRefused() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new ChannelInboundHandlerAdapter());

        assertThatThrownBy(() -> acceptorSide().install(channel,
                (phase, connection) -> new Answering().on(connection)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already holds a handler at")
                .hasMessageContaining(PipelineSlots.FRAME_DECODER);
        channel.finishAndReleaseAll();
    }

    @Test
    void uninstallingAChannelThatIsMissingOneOfTheFrameworksHandlersRemovesTheOthersAndFinishesCleanly() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex = acceptorSide();
        connex.install(channel, (phase, connection) -> new Answering().on(connection));
        channel.pipeline().remove(PipelineSlots.FRAME_ENCODER);

        connex.uninstall(channel);

        assertThat(channel.pipeline().names())
                .as("the pipeline is missing a handler the application removed by hand before "
                        + "uninstalling, which PipelineSlots' own javadoc says is a supported situation")
                .doesNotContain(PipelineSlots.FRAME_DECODER, PipelineSlots.PACKET_DISPATCHER);
        assertThatThrownBy(() -> connex.uninstall(channel))
                .as("uninstall finished, cleared the installation record and detached the connection, "
                        + "so a second call correctly finds nothing left to take out")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nothing to take out of it");
        channel.finishAndReleaseAll();
    }

    @Test
    void aFailedInstallUnregistersAnyCloseListenerTheFactoryAddedToTheHalfBuiltConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> ran = new ArrayList<>();

        assertThatThrownBy(() -> acceptorSide().install(channel, (phase, connection) -> {
            connection.onClose(closed -> ran.add("ran"));
            throw new IllegalStateException("This factory refuses to build a listener.");
        })).isInstanceOf(IllegalStateException.class);

        channel.close();
        channel.finishAndReleaseAll();

        assertThat(ran)
                .as("the connection this failed install handed the factory was never installed, so its "
                        + "close listener must not run when the channel it was never wired to eventually "
                        + "closes")
                .isEmpty();
    }

    @Test
    void theConnectionsPhaseCopyIsReachableByAMechanismInThisSamePackage() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));

        ConnexChannel.recordPhase(connection, PLAY);

        assertThat(connection.phase())
                .as("the connection's own copy of the phase is not write-once: a mechanism sharing this "
                        + "package can move it, which is the seam the phase switch reaches for it")
                .isEqualTo(PLAY);
        channel.finishAndReleaseAll();
    }

    @Test
    void closeWaitsUpToTwoSecondsForTheLastWriteToLeaveThenClosesAnyway() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection =
                acceptorSide().install(channel, (phase, established) -> new Answering().on(established));
        channel.pipeline().addLast("stall", new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
                // Forwarded under a promise of its own, so the one send() is actually waiting on is
                // never completed - the shape closeNow's own drain has to tolerate.
                ctx.write(msg, ctx.newPromise());
            }
        });
        channel.freezeTime();

        connection.send(new Greeting("ada"));
        connection.close();

        assertThat(channel.isOpen()).as("the drain has not elapsed yet").isTrue();
        channel.runScheduledPendingTasks();
        assertThat(channel.isOpen()).as("and no scheduled task fires before its own deadline").isTrue();
        channel.advanceTimeBy(2, TimeUnit.SECONDS);
        channel.runScheduledPendingTasks();
        assertThat(channel.isOpen())
                .as("the two-second bound elapsed with the write never acknowledged, so close ran anyway")
                .isFalse();
        channel.finishAndReleaseAll();
    }

    private static ConnexChannel acceptorSide() {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .build();
    }

    // Direct rather than heap: several of these tests are about who releases what, and Netty's leak
    // detector never sees an unpooled heap buffer at any detection level.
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

    private static String framedHexOf(final int packetId, final @NotNull String name) {
        final ByteBuf frame = framed(packetId, name);
        final String hex = ByteBufUtil.hexDump(frame);
        frame.release();
        return hex;
    }

    private static String payloadHexOf(final int packetId, final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(packetId);
        body.writeString(name);
        final String hex = ByteBufUtil.hexDump(payload);
        payload.release();
        return hex;
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
    }

    record Hello(String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    record Greeting(String name) implements Packet<GreetingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull GreetingListener listener) {
            listener.onGreeting(this);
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

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Answering implements HelloListener, GreetingListener {

        private final List<String> heard = new ArrayList<>();

        private Connection connection;

        private Answering on(final @NotNull Connection established) {
            this.connection = established;
            return this;
        }

        @Override
        public void onHello(final Hello packet) {
            this.heard.add(packet.name());
            this.connection.send(new Greeting(packet.name()));
        }

        @Override
        public void onGreeting(final Greeting packet) {
            this.heard.add(packet.name());
        }
    }

    private static final class ByteCounter extends ChannelInboundHandlerAdapter {

        private int bytes;

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            if (message instanceof final ByteBuf bytesRead) {
                this.bytes += bytesRead.readableBytes();
            }
            ctx.fireChannelRead(message);
        }
    }

    // Records what an outbound message looked like on its way from the tail towards the head, and
    // passes it on without taking ownership.
    private static final class WriteTap extends ChannelOutboundHandlerAdapter {

        private final List<String> written = new ArrayList<>();

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message,
                          final ChannelPromise promise) {
            if (message instanceof final ByteBuf payload) {
                this.written.add(ByteBufUtil.hexDump(payload));
            }
            ctx.write(message, promise);
        }
    }

    // Records what a whole message looked like and passes it on without taking ownership, which is
    // what a handler sitting in the reserved slot is documented to do.
    private static final class FrameTap extends ChannelInboundHandlerAdapter {

        private final List<String> frames = new ArrayList<>();

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            if (message instanceof final ByteBuf frame) {
                this.frames.add(ByteBufUtil.hexDump(frame));
            }
            ctx.fireChannelRead(message);
        }
    }
}
