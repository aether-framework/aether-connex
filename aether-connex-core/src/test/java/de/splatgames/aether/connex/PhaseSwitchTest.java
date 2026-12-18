package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.diagnostic.Diagnostic;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.PacketDispatcher;
import de.splatgames.aether.connex.core.internal.PacketEncoder;
import de.splatgames.aether.connex.core.internal.ProtocolTable;
import de.splatgames.aether.connex.core.internal.ProtocolTables;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class PhaseSwitchTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId CLOSING = PhaseId.of("closing");

    // Declared by no definition in this file, so nothing can ever answer that a connection may move
    // into it.
    private static final PhaseId NOWHERE = PhaseId.of("nowhere");

    // Registered in login as a hello and in play as a move: one id, two meanings, so which table a
    // frame was read against is legible from the packet that came out of it.
    private static final int HELLO_ID = 0x00;

    private static final int MOVE_ID = 0x00;

    // Registered in login and in no other phase, which is the second shape a table can differ in.
    private static final int PING_ID = 0x07;

    private static final int GREETING_ID = 0x00;

    private static final int TICK_ID = 0x01;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<Move> MOVE_CODEC = new MoveCodec();

    private static final Codec<Ping> PING_CODEC = new PingCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    private static final Codec<Tick> TICK_CODEC = new TickCodec();

    @Test
    void aSecondFrameArrivingInTheSameReadIsDecodedAgainstThePhaseTheFirstFrameSwitchedInto() {
        final Recorder recorder = new Recorder(connection -> connection.enterPhase(PLAY));
        final EmbeddedChannel channel = installed(recorder);

        // One ByteBuf holding two whole frames and one fireChannelRead: what produces the second
        // frame's dispatch is ByteToMessageDecoder's own loop, which fires each frame through the
        // pipeline before decoding the next out of the same bytes, not a second read this test made.
        channel.pipeline().fireChannelRead(twoFramesInOneRead(HELLO_ID, "ada", MOVE_ID, "bob"));

        assertThat(recorder.heard)
                .as("the two frames carry the same packet id and identical bytes; the second one is "
                        + "a move rather than a second hello only if the table it was read against "
                        + "was the one the first frame's listener switched into")
                .containsExactly("hello ada", "move bob");
        assertThatCode(channel::checkException).doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void thatSameSecondFrameIsDecodedAgainstTheOldPhaseWhenTheFirstFramesListenerSwitchesNothing() {
        final Recorder recorder = new Recorder(connection -> {
        });
        final EmbeddedChannel channel = installed(recorder);

        channel.pipeline().fireChannelRead(twoFramesInOneRead(HELLO_ID, "ada", MOVE_ID, "bob"));

        assertThat(recorder.heard)
                .as("without the switch the same bytes are a second hello, so the assertion above "
                        + "is about the phase in force and not about the bytes")
                .containsExactly("hello ada", "hello bob");
        assertThatCode(channel::checkException).doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSecondFrameArrivingInTheSameReadUnderAnIdTheNewPhaseDoesNotRegisterIsRefusedRatherThanDelivered() {
        final Recorder recorder = new Recorder(connection -> connection.enterPhase(PLAY));
        final EmbeddedChannel channel = installed(recorder);

        channel.pipeline().fireChannelRead(twoFramesInOneRead(HELLO_ID, "ada", PING_ID, "bob"));

        assertThat(recorder.heard)
                .as("the ping id is registered in login and in no other phase, so a frame carrying "
                        + "it after the switch must take the phase's policy rather than be decoded "
                        + "from the table that was left behind")
                .containsExactly("hello ada");
        assertThat(channel.isOpen())
                .as("play closes on a packet it does not expect, which is what the policy path does "
                        + "with this frame")
                .isFalse();
        assertThatThrownBy(channel::checkException)
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id())
                .hasMessageContaining("phase play");
        channel.finishAndReleaseAll();
    }

    @Test
    void thatSameSecondFrameIsDeliveredWhenTheFirstFramesListenerSwitchesNothing() {
        final Recorder recorder = new Recorder(connection -> {
        });
        final EmbeddedChannel channel = installed(recorder);

        channel.pipeline().fireChannelRead(twoFramesInOneRead(HELLO_ID, "ada", PING_ID, "bob"));

        assertThat(recorder.heard)
                .as("login registers the ping id, so the refusal above is the new phase's doing "
                        + "rather than the frame's")
                .containsExactly("hello ada", "ping bob");
        assertThatCode(channel::checkException).doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchAskedForOnTheEventLoopIsCompleteWhenTheCallReturnsRatherThanScheduled() {
        final List<PhaseId> seenInsideTheListener = new ArrayList<>();
        final Recorder recorder = new Recorder(connection -> {
            connection.enterPhase(PLAY);
            seenInsideTheListener.add(connection.phase());
        });
        final EmbeddedChannel channel = installed(recorder);

        // fireChannelRead rather than writeInbound: writeInbound drains EmbeddedChannel's own task
        // queue itself, in flushInbound and again in its finally, which would make hasPendingTasks()
        // answer false below whether or not the switch scheduled a task - the exact shape this
        // assertion exists to rule out. fireChannelRead drains nothing, so a task left behind by a
        // scheduled implementation is still there to be seen.
        channel.pipeline().fireChannelRead(framed(HELLO_ID, "ada"));

        assertThat(seenInsideTheListener)
                .as("a switch handed to the loop instead of made in the call would leave the "
                        + "listener looking at the phase it was trying to leave")
                .containsExactly(PLAY);
        assertThat(channel.hasPendingTasks())
                .as("and would have left a task behind, which is the shape that decodes the next "
                        + "frame of the same read against the wrong table")
                .isFalse();
        assertThatCode(channel::checkException).doesNotThrowAnyException();
        channel.finishAndReleaseAll();
    }

    @Test
    void everyOrderedPairOfDeclaredPhasesSwitchesExactlyWhereTheDefinitionDeclaredTheTransition() {
        final Protocol protocol = matrixProtocol();
        // Driven from the protocol's own declared phases rather than a hand-written list beside it -
        // a fifth declarePhase added to matrixProtocol must widen the grid this test walks on its own,
        // or "exhaustively" would quietly stop meaning the whole square of what the protocol declares.
        final List<PhaseId> matrixPhases = protocol.phases();
        final List<String> taken = new ArrayList<>();
        final List<String> refused = new ArrayList<>();

        for (final PhaseId from : matrixPhases) {
            for (final PhaseId to : matrixPhases) {
                final EmbeddedChannel channel = new EmbeddedChannel();
                final Connection connection = install(protocol, channel, new Recorder(nothing -> {
                }));
                walkTo(connection, from);

                final Throwable failure = catchThrowableOfType(Throwable.class,
                        () -> connection.enterPhase(to));

                if (protocol.allowsTransition(from, to)) {
                    assertThat(failure)
                            .as("the definition declares " + from.name() + " may be followed by "
                                    + to.name())
                            .isNull();
                    assertThat(connection.phase()).isEqualTo(to);
                    taken.add(from.name() + "->" + to.name());
                } else {
                    assertThat(failure)
                            .as("the definition declares no transition from " + from.name() + " to "
                                    + to.name())
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("declares none from \"" + from.name() + "\" to \""
                                    + to.name() + "\"");
                    assertThat(connection.phase())
                            .as("a refused switch leaves the connection where it was")
                            .isEqualTo(from);
                    refused.add(from.name() + "->" + to.name());
                }
                channel.finishAndReleaseAll();
            }
        }

        // In any order rather than containsExactly: matrixPhases is protocol.phases()'s own order,
        // which is that method's implementation detail (sorted by name today) and not something this
        // test - or the mechanism under test - has any reason to depend on.
        assertThat(taken)
                .as("the whole square of the declared phases is walked, and these are the pairs the "
                        + "definition declared - a self-transition among them, and no reverse of any "
                        + "other")
                .containsExactlyInAnyOrder("handshake->login", "login->play", "play->play", "play->closing");
        assertThat(refused)
                .as("and these are the twelve the definition did not, including every pair out of a "
                        + "phase that declares no transition at all and every phase's own self-pair "
                        + "that was not declared")
                .containsExactlyInAnyOrder(
                        "handshake->handshake", "handshake->play", "handshake->closing",
                        "login->handshake", "login->login", "login->closing",
                        "play->handshake", "play->login",
                        "closing->handshake", "closing->login", "closing->play", "closing->closing");
    }

    @Test
    void aDefinitionThatDeclaresNoTransitionAtAllRefusesEverySwitchIncludingTheOneToItsOwnPhase() {
        // One phase and no transitions: a second declared phase would need a transition into it or
        // the definition never builds, and a graph with a transition in it is not the empty one this
        // test is about.
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .build();
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(protocol, channel, new Recorder(nothing -> {
        }));

        assertThatThrownBy(() -> connection.enterPhase(PLAY))
                .as("an empty phase graph is the one that refuses; a definition that says nothing "
                        + "must not accidentally permit everything")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares none from \"login\" to \"play\"");
        assertThatThrownBy(() -> connection.enterPhase(LOGIN))
                .as("and a phase does not follow itself either unless that was declared")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares none from \"login\" to \"login\"");
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aTransitionNamingAPhaseTheDefinitionNeverDeclaredIsRefusedWhenTheProtocolIsBuilt() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, NOWHERE);

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure)
                .as("a switch to an undeclared phase is a mistake in the definition, and the "
                        + "definition is where it is caught")
                .isNotNull();
        assertThat(failure.problems()).hasSize(1);
        final Diagnostic problem = failure.problems().getFirst();
        assertThat(problem.code()).isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED);
        assertThat(problem.description()).contains("nowhere");
        assertThat(problem.action()).contains("declarePhase");
    }

    @Test
    void aSwitchToAPhaseTheDefinitionNeverDeclaredIsRefusedAtRuntimeByTheTransitionItCannotHave() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = install(streamProtocol(), channel, new Recorder(nothing -> {
        }));

        assertThatThrownBy(() -> connection.enterPhase(NOWHERE))
                .as("the build-time refusal above is what keeps such a pair out of the transition "
                        + "matrix, so the runtime question is answered before the table is ever "
                        + "asked for an index it does not have")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares none from \"login\" to \"nowhere\"");
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusedSwitchLeavesBothHalvesOfTheEngineReadingAndWritingThePhaseTheConnectionWasIn() {
        final Recorder recorder = new Recorder(nothing -> {
        });
        final EmbeddedChannel channel = installed(recorder);
        final Connection connection = recorder.connection;

        assertThatThrownBy(() -> connection.enterPhase(NOWHERE))
                .as("a type-only assertion here cannot tell a refusal by allowsTransition from one "
                        + "the dispatcher would have raised had it already moved on its own; naming "
                        + "the phases pins it to the transition check this test means to exercise")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares none from \"login\" to \"nowhere\"");

        channel.writeInbound(framed(HELLO_ID, "ada"));
        assertThat(recorder.heard)
                .as("the inbound half still reads the table login declares")
                .containsExactly("hello ada");
        connection.send(new Greeting("ada"));
        assertThat(outboundHexOf(channel))
                .as("and the outbound half still writes it, so a refusal moved neither of them")
                .containsExactly(framedHexOf(GREETING_ID, "ada"));
        channel.finishAndReleaseAll();
    }

    @Test
    void aPacketSentBeforeASwitchIsWrittenInThePhaseBeingLeftAndOneSentAfterItInThePhaseEntered() {
        final Recorder recorder = new Recorder(connection -> {
            connection.send(new Greeting("ada"));
            connection.enterPhase(PLAY);
            connection.send(new Tick("ada"));
        });
        final EmbeddedChannel channel = installed(recorder);

        channel.writeInbound(framed(HELLO_ID, "ada"));

        assertThat(outboundHexOf(channel))
                .as("the last packet of the phase being left is encoded against its table and the "
                        + "first of the phase being entered against the new one, in that order on "
                        + "the wire, which is what lets the peer cut the stream at the same packet")
                .containsExactly(framedHexOf(GREETING_ID, "ada"), framedHexOf(TICK_ID, "ada"));
        channel.finishAndReleaseAll();
    }

    @Test
    void aPacketOnlyThePhaseBeingLeftRegistersIsRefusedOnceTheConnectionHasMovedOn() {
        final Recorder recorder = new Recorder(nothing -> {
        });
        final EmbeddedChannel channel = installed(recorder);
        final Connection connection = recorder.connection;
        connection.enterPhase(PLAY);

        assertThatThrownBy(() -> connection.send(new Greeting("ada")))
                .as("play registers no greeting in the direction this connection writes, and the "
                        + "encoder moved with the rest of the connection")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("play");
        channel.finishAndReleaseAll();
    }

    @Test
    void aPacketOnlyThePhaseBeingEnteredRegistersIsRefusedBeforeTheConnectionHasMovedOn() {
        final Recorder recorder = new Recorder(nothing -> {
        });
        final EmbeddedChannel channel = installed(recorder);

        assertThatThrownBy(() -> recorder.connection.send(new Tick("ada")))
                .as("the other direction of the same refusal: a packet of the phase ahead is not "
                        + "sendable from the phase behind it")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login");
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandlerInTheReservedSlotIsStillInItAtTheSamePositionAfterASwitch() {
        final Recorder recorder = new Recorder(connection -> connection.enterPhase(PLAY));
        final EmbeddedChannel channel = installed(recorder);
        final ChannelPipeline pipeline = channel.pipeline();
        final ChannelHandler user = new ChannelInboundHandlerAdapter();
        pipeline.addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, user);
        final List<String> namesBefore = List.copyOf(pipeline.names());
        final List<ChannelHandler> handlersBefore = handlersOf(pipeline);

        channel.writeInbound(framed(HELLO_ID, "ada"));

        assertThat(recorder.connection.phase())
                .as("the switch has to have happened, or this proves nothing about surviving one")
                .isEqualTo(PLAY);
        assertThat(pipeline.get(PipelineSlots.USER_HANDLER))
                .as("a phase change moves the phase this framework's handlers read and edits no "
                        + "pipeline, so the handler in the reserved slot is the same instance")
                .isSameAs(user);
        assertThat(pipeline.names())
                .as("at the same position, in a pipeline whose every name is where it was")
                .isEqualTo(namesBefore);
        assertThat(handlersOf(pipeline))
                .as("and nothing was swapped under any name either, this framework's own three "
                        + "handlers included")
                .isEqualTo(handlersBefore);
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchMovesAConnectionWhoseFrameworkHandlerACallerTookOutByHandAndTheUninstallStillTolerates() {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(streamProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Recorder recorder = new Recorder(nothing -> {
        });
        final Connection connection = connex.install(channel, (phase, established) -> recorder.on(established));
        final ChannelHandler user = new ChannelInboundHandlerAdapter();
        channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, user);
        channel.pipeline().remove(PipelineSlots.FRAME_DECODER);

        connection.enterPhase(PLAY);

        assertThat(connection.phase())
                .as("a phase change reads no pipeline, so a caller having taken one of this "
                        + "framework's handlers out by hand does not stop it")
                .isEqualTo(PLAY);
        assertThatCode(() -> connex.uninstall(channel))
                .as("and the uninstall still removes what is left rather than failing over the "
                        + "handler that is already gone")
                .doesNotThrowAnyException();
        assertThat(channel.pipeline().get(PipelineSlots.USER_HANDLER))
                .as("with the caller's own handler where the caller put it")
                .isSameAs(user);
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchAskedForAfterTheFrameworkWasUninstalledIsDiscardedRatherThanRefused() {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(streamProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Recorder recorder = new Recorder(nothing -> {
        });
        final Connection connection = connex.install(channel, (phase, established) -> recorder.on(established));
        connex.uninstall(channel);

        assertThatCode(() -> connection.enterPhase(PLAY))
                .as("a connection this framework has stepped out of writes nothing more, so there "
                        + "is no next packet for a phase change to fall after")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchAskedForOnAConnectionThatHasClosedIsDiscardedRatherThanRefused() {
        final Recorder recorder = new Recorder(nothing -> {
        });
        final EmbeddedChannel channel = installed(recorder);
        final Connection connection = recorder.connection;
        connection.close();

        assertThatCode(() -> connection.enterPhase(PLAY))
                .as("a connection with no next packet has no position in the stream left for a "
                        + "phase change to be bound to, and closing can be the peer's doing, so this "
                        + "is discarded exactly as a send after close is")
                .doesNotThrowAnyException();
        assertThat(connection.phase()).isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aSwitchAskedForByAHandlerRespondingToTheDispatcherSOwnFailureIsDiscardedRatherThanApplied() {
        // PacketDispatcher.end() fires the failure through the pipeline before it closes the channel,
        // so a handler placed after the dispatcher sees this connection with none of closing, detached
        // or !isOpen true yet - the three conditions ConnexChannel itself discards a switch on. A
        // listener throwing is the shortest route to that call: the dispatcher has already recorded
        // itself refused by the time exceptionCaught reaches a handler behind it.
        final Recorder recorder = new Recorder(nothing -> {
            throw new IllegalStateException("This listener refuses to answer.");
        });
        final EmbeddedChannel channel = installed(recorder);
        final Connection connection = recorder.connection;
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void exceptionCaught(final @NotNull ChannelHandlerContext ctx,
                                        final @NotNull Throwable cause) {
                connection.enterPhase(PLAY);
            }
        });

        channel.pipeline().fireChannelRead(framed(HELLO_ID, "ada"));

        assertThat(channel.isOpen())
                .as("the listener's own failure still closes the connection")
                .isFalse();
        assertThat(connection.phase())
                .as("a connection whose dispatcher has already ended it has no next frame left for a "
                        + "switch to bind to, so a handler reacting to that very failure must not be "
                        + "able to move it - the transition is legal, so a version that checked only "
                        + "closing, detached and !isOpen would let this one through")
                .isEqualTo(LOGIN);
        channel.finishAndReleaseAll();
    }

    @Test
    void aPhaseSwitchIsRefusedWhenTheDispatcherAndTheEncoderDisagreeOnTheInitialPhase() {
        // PacketDispatcher's own constructor checks its initial phase against Protocol.initialPhase(),
        // and PacketEncoder's own constructor cannot make the same check - it is never handed a
        // Protocol. This class is the only place that ever holds both for the same connection, so it
        // is the only place that can catch the two disagreeing before a packet exposes it.
        final Protocol protocol = streamProtocol();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = new Recorder(nothing -> {
        });
        listeners[table.phaseIndex(PLAY)] = new Recorder(nothing -> {
        });
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        final PacketEncoder encoder = new PacketEncoder(
                table, UnpooledByteBufAllocator.DEFAULT, PacketDirection.TO_INITIATOR, PLAY);

        assertThatThrownBy(() -> new PhaseSwitch(protocol, dispatcher, encoder, new StubConnection(),
                new EmbeddedChannel().pipeline()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login")
                .hasMessageContaining("play");
    }

    @Test
    void aSwitchAskedForFromAListenersConstructorIsRefusedBecauseTheInstallHasNotReturnedYet() {
        final EmbeddedChannel channel = new EmbeddedChannel();

        assertThatThrownBy(() -> ConnexChannel
                .forProtocol(streamProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> {
                    connection.enterPhase(PLAY);
                    return new Recorder(nothing -> {
                    });
                }))
                .as("the mechanism is wired in at the end of the install, so a factory that asks "
                        + "for a switch is told to wait for a callback rather than moving half a "
                        + "connection")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("until the install that is building it has returned");
        channel.finishAndReleaseAll();
    }

    private static EmbeddedChannel installed(final @NotNull Recorder recorder) {
        final EmbeddedChannel channel = new EmbeddedChannel();
        install(streamProtocol(), channel, recorder);
        return channel;
    }

    private static Connection install(final @NotNull Protocol protocol,
                                      final @NotNull EmbeddedChannel channel,
                                      final @NotNull Recorder recorder) {
        return ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> recorder.on(connection));
    }

    // Walks a connection to the phase a matrix row starts from, along the transitions the matrix
    // protocol declares, because a phase no declared transition reaches cannot be tested from.
    private static void walkTo(final @NotNull Connection connection, final @NotNull PhaseId phase) {
        if (phase.equals(HANDSHAKE)) {
            return;
        }
        connection.enterPhase(LOGIN);
        if (phase.equals(LOGIN)) {
            return;
        }
        connection.enterPhase(PLAY);
        if (phase.equals(PLAY)) {
            return;
        }
        connection.enterPhase(CLOSING);
    }

    private static List<ChannelHandler> handlersOf(final @NotNull ChannelPipeline pipeline) {
        final List<ChannelHandler> handlers = new ArrayList<>();
        for (final String name : pipeline.names()) {
            handlers.add(pipeline.get(name));
        }
        return handlers;
    }

    private static List<String> outboundHexOf(final @NotNull EmbeddedChannel channel) {
        final List<String> written = new ArrayList<>();
        for (ByteBuf frame = channel.readOutbound(); frame != null; frame = channel.readOutbound()) {
            written.add(ByteBufUtil.hexDump(frame));
            frame.release();
        }
        return written;
    }

    private static Protocol streamProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MOVE_ID,
                        Move.class, MoveListener.class, MOVE_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .register(PLAY, PacketDirection.TO_INITIATOR, TICK_ID,
                        Tick.class, TickListener.class, TICK_CODEC)
                .build();
    }

    // Four phases and an asymmetric transition set: one self-transition, one pair declared in one
    // direction only, and one phase nothing may follow.
    private static Protocol matrixProtocol() {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(CLOSING)
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, PLAY)
                .declareTransition(PLAY, CLOSING)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .build();
    }

    private static ByteBuf twoFramesInOneRead(final int firstId, final @NotNull String firstName,
                                              final int secondId, final @NotNull String secondName) {
        final ByteBuf wire = Unpooled.directBuffer();
        final ByteBuf first = framed(firstId, firstName);
        final ByteBuf second = framed(secondId, secondName);
        wire.writeBytes(first);
        wire.writeBytes(second);
        first.release();
        second.release();
        return wire;
    }

    // Direct rather than heap: Netty's leak detector never sees an unpooled heap buffer at any
    // level, and these buffers are handed to a decoder that owns and releases them.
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

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface MoveListener extends PacketListener {

        void onMove(Move packet);
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
    }

    interface TickListener extends PacketListener {

        void onTick(Tick packet);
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

    record Move(String name) implements Packet<MoveListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull MoveListener listener) {
            listener.onMove(this);
        }
    }

    record Ping(String name) implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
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

    record Tick(String name) implements Packet<TickListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull TickListener listener) {
            listener.onTick(this);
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

    record MoveCodec() implements Codec<Move> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Move value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Move decode(final @NotNull PacketBuffer buffer) {
            return new Move(buffer.readString(LARGEST_NAME));
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping(buffer.readString(LARGEST_NAME));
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

    record TickCodec() implements Codec<Tick> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Tick value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Tick decode(final @NotNull PacketBuffer buffer) {
            return new Tick(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Recorder implements HelloListener, MoveListener, PingListener {

        private final List<String> heard = new ArrayList<>();

        private final Consumer<Connection> onHello;

        private Connection connection;

        private Recorder(final @NotNull Consumer<Connection> onHello) {
            this.onHello = onHello;
        }

        private Recorder on(final @NotNull Connection established) {
            this.connection = established;
            return this;
        }

        @Override
        public void onHello(final Hello packet) {
            this.heard.add("hello " + packet.name());
            this.onHello.accept(this.connection);
        }

        @Override
        public void onMove(final Move packet) {
            this.heard.add("move " + packet.name());
        }

        @Override
        public void onPing(final Ping packet) {
            this.heard.add("ping " + packet.name());
        }
    }

    // A connection this test never actually drives - it exists only so that PhaseSwitch's
    // constructor has one to store, for a test about the constructor refusing to pair a dispatcher
    // and an encoder that disagree on the initial phase before either engine object is ever asked
    // to do anything.
    private static final class StubConnection implements Connection {

        @Override
        public void send(final @NotNull Packet<?> packet) {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public @NotNull PhaseId phase() {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public void enterPhase(final @NotNull PhaseId phase) {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public @NotNull ConnectionAttributes attributes() {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public @NotNull SocketAddress remoteAddress() {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public void close() {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }

        @Override
        public void onClose(final @NotNull CloseListener listener) {
            throw new UnsupportedOperationException("Not exercised by the test that uses this stub.");
        }
    }
}
