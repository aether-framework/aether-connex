package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.throwable;

class PacketDispatcherTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int PING_ID = 0x00;

    private static final int MESSAGE_ID = 0x05;

    // Registered only in play, so it is a hole inside login's row rather than past the end of it.
    private static final int REGISTERED_IN_ANOTHER_PHASE = 0x02;

    // Registered only in the other direction, which is the second shape of hole a row can have.
    private static final int REGISTERED_IN_THE_OTHER_DIRECTION = 0x03;

    // Past the end of login's row, which stops at MESSAGE_ID, and registered nowhere at all.
    private static final int REGISTERED_NOWHERE = 0x2A;

    private static final int[] EVERY_OUT_OF_PHASE_SHAPE = {
            REGISTERED_IN_ANOTHER_PHASE, REGISTERED_IN_THE_OTHER_DIRECTION, REGISTERED_NOWHERE};

    private static final String CLOSE = "close";

    private static final String DROP = "drop";

    private static final String CUSTOM = "custom";

    private static final Codec<Ping> PING_CODEC = new PingCodec();

    private static final Codec<Message> MESSAGE_CODEC = new MessageCodec();

    private static final List<String> MAP_TYPES = List.of(
            "java/util/Map",
            "java/util/AbstractMap",
            "java/util/HashMap",
            "java/util/Hashtable",
            "java/util/LinkedHashMap",
            "java/util/TreeMap",
            "java/util/SortedMap",
            "java/util/NavigableMap",
            "java/util/IdentityHashMap",
            "java/util/EnumMap",
            "java/util/WeakHashMap",
            "java/util/concurrent/ConcurrentMap",
            "java/util/concurrent/ConcurrentHashMap",
            "java/util/concurrent/ConcurrentSkipListMap",
            "io/netty/util/collection/IntObjectHashMap");

    // The methods a packet's arrival can actually reach: channelRead is Netty's own entry point, and
    // dispatch/unexpected/deliver/requireFrameFullyConsumed are everything it calls into on that
    // path. enterPhase is deliberately excluded - it runs once per phase entry, and it is the one
    // place this class is documented to call Protocol.policy at all.
    private static final List<String> PER_PACKET_METHOD_NAMES = List.of(
            "channelRead", "dispatch", "unexpected", "deliver", "requireFrameFullyConsumed");

    private static final String PROTOCOL_POLICY_OWNER =
            "de/splatgames/aether/connex/api/registry/Protocol";

    // Every member of Protocol that is called once per phase change rather than once per packet.
    // A phase change is rare and a wrong answer to any of these questions decodes every following
    // packet against the wrong table, so they are looked up rather than computed - but a call into
    // one of them from the per-packet path is exactly the lookup this shape exists to avoid.
    // attributes is the one enterPhase actually calls: everything a phase declared arrives through
    // it, so a per-packet call to it would be the map lookup policy used to be.
    private static final List<String> PROTOCOL_PER_PHASE_MEMBERS =
            List.of("attributes", "policy", "allowsTransition");

    @Test
    void aRegisteredPacketIsDecodedAndHandedToTheListenerOfTheCurrentPhase() {
        final Fixture fixture = fixtureWith(CLOSE, new Recorder());
        final ByteBuf frame = frame(MESSAGE_ID, 0x2A);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(fixture.recorder().calls)
                    .as("the packet the id resolved to is decoded and calls its own method on the "
                            + "listener the phase was built with")
                    .containsExactly("message 42");
            assertThatCode(fixture.channel()::checkException).doesNotThrowAnyException();
            assertThat(frame.refCnt())
                    .as("whoever takes a frame owns it, and this handler is where it stops")
                    .isZero();
        } finally {
            finish(fixture, frame);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {CLOSE, DROP, CUSTOM})
    void noPolicyValueDeliversAnOutOfPhasePacketToARegisteredHandler(final String policyName) {
        for (final int packetId : EVERY_OUT_OF_PHASE_SHAPE) {
            final Fixture fixture = fixtureWith(policyName, new Recorder());
            final ByteBuf frame = frame(packetId, 0x7F);
            try {
                fixture.channel().pipeline().fireChannelRead(frame);

                assertThat(fixture.recorder().calls)
                        .as("policy " + policyName + " must not deliver id " + packetId
                                + ", which this phase and direction registers nothing under")
                        .isEmpty();
                assertThat(frame.refCnt())
                        .as("a packet the phase does not register still costs the whole frame")
                        .isZero();
            } finally {
                swallowRecordedFailure(fixture.channel());
                finish(fixture, frame);
            }
        }

        final Fixture control = fixtureWith(policyName, new Recorder());
        final ByteBuf registered = frame(MESSAGE_ID, 0x0D);
        try {
            control.channel().pipeline().fireChannelRead(registered);

            assertThat(control.recorder().calls)
                    .as("the same fixture under policy " + policyName + " does deliver an id the "
                            + "phase registers, so the three empty results above are about the id "
                            + "and not about a dispatcher that delivers nothing to anybody")
                    .containsExactly("message 13");
        } finally {
            finish(control, registered);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {CLOSE, DROP, CUSTOM})
    void anOutOfPhasePacketReachesNoListenerOnAnyPathThroughTheDispatcher(final String policyName) {
        for (final Supplier<ByteBuf> shape : everyFrameThatMustNotReachAListener()) {
            final Fixture fixture = fixtureWith(policyName, new Recorder());
            final ByteBuf frame = shape.get();
            try {
                fixture.channel().pipeline().fireChannelRead(frame);

                assertThat(fixture.recorder().calls)
                        .as("under policy " + policyName + ", a frame of "
                                + frame.readableBytes() + " bytes that resolves to nothing must "
                                + "reach no listener whichever way it fails to resolve")
                        .isEmpty();
                assertThat(frame.refCnt()).as("every one of those paths releases the frame").isZero();
            } finally {
                swallowRecordedFailure(fixture.channel());
                finish(fixture, frame);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {CLOSE, DROP, CUSTOM})
    void aFrameArrivingAfterTheConnectionWasEndedReachesNoListenerUnderAnyPolicy(final String policyName) {
        // Each policy has to reach end() by its own route, or all three parameters would run
        // byte-identical code: an id the phase registers, decoded and handed to a throwing listener,
        // never consults the policy at all. Close and Custom are driven by an out-of-phase id -
        // Close because that is what its own policy answers, Custom by a callback that itself throws,
        // since the no-op callback the other tests use never ends anything on its own. Drop never
        // ends a connection over an unregistered id by design, so its route is the same throwing
        // listener the other two are built to avoid relying on alone.
        final RouteToEnd route = routeToEndUnder(policyName);
        final ByteBuf second = frame(MESSAGE_ID, 0x01);
        try {
            route.fixture().channel().pipeline().fireChannelRead(route.first());
            swallowRecordedFailure(route.fixture().channel());

            // Handed to the handler rather than fired down the pipeline, because closing an
            // EmbeddedChannel destroys its pipeline and takes the dispatcher out of it: a second
            // fireChannelRead would then prove that Netty removed the handler, not that the
            // dispatcher discards. This is the real situation instead - a read arriving while a
            // close a handler nearer the head has not finished is still in flight.
            route.fixture().dispatcher().channelRead(route.fixture().context(), second);

            assertThat(route.fixture().recorder().calls)
                    .as("under policy " + policyName + " the connection ended on the first frame, "
                            + "and the second must not be dispatched as though nothing had happened")
                    .isEqualTo(route.expectedCalls());
            assertThat(second.refCnt())
                    .as("a frame that arrives while the close is in flight is discarded, not held")
                    .isZero();
        } finally {
            swallowRecordedFailure(route.fixture().channel());
            finish(route.fixture(), route.first(), second);
        }
    }

    private record RouteToEnd(Fixture fixture, ByteBuf first, List<String> expectedCalls) {
    }

    private static RouteToEnd routeToEndUnder(final String policyName) {
        return switch (policyName) {
            case CLOSE -> new RouteToEnd(
                    fixtureWith(CLOSE, new Recorder()), frame(REGISTERED_NOWHERE), List.of());
            case CUSTOM -> {
                final Protocol protocol = protocolWith(UnexpectedPacketPolicy.custom(context -> {
                    throw new IllegalStateException("This callback refuses to answer.");
                }));
                yield new RouteToEnd(
                        fixtureFor(protocol, new Recorder()), frame(REGISTERED_NOWHERE), List.of());
            }
            case DROP -> new RouteToEnd(
                    fixtureWith(DROP, new ThrowingRecorder()), frame(PING_ID), List.of("ping"));
            default -> throw new IllegalArgumentException("No policy is named " + policyName + ".");
        };
    }

    @Test
    void theClosingPolicyIsTheOnlyOneThatEndsTheConnection() {
        assertThat(closureUnder(CLOSE)).as("closing is what the default policy means").isTrue();
        assertThat(closureUnder(DROP)).as("dropping reads on").isFalse();
        assertThat(closureUnder(CUSTOM))
                .as("a callback that returns normally decides out of band, and the framework "
                        + "neither closes nor delivers on its behalf")
                .isFalse();
    }

    @Test
    void theClosingPolicyReportsThatTheIdIsRegisteredInNeitherThisPhaseNorThisDirection() {
        final Fixture fixture = fixtureWith(CLOSE, new Recorder());
        final ByteBuf frame = frame(REGISTERED_NOWHERE);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThatThrownBy(fixture.channel()::checkException)
                    .isInstanceOf(ProtocolViolationException.class)
                    .asInstanceOf(throwable(ProtocolViolationException.class))
                    .satisfies(violation -> assertThat(violation.code())
                            .isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE))
                    .satisfies(violation -> assertThat(violation.context())
                            .contains(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, REGISTERED_NOWHERE)))
                    .satisfies(violation -> assertThat(violation.getMessage())
                            .contains(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id())
                            .contains("Packet id 42"));
            assertThat(fixture.channel().isOpen()).isFalse();
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void theClosingPolicyAnswersAnIdRegisteredElsewhereExactlyAsOneRegisteredNowhere() {
        for (final int packetId : EVERY_OUT_OF_PHASE_SHAPE) {
            final Fixture fixture = fixtureWith(CLOSE, new Recorder());
            final ByteBuf frame = frame(packetId);
            try {
                fixture.channel().pipeline().fireChannelRead(frame);

                assertThat(recordedFailureOf(fixture.channel()).getMessage())
                        .as("the refusal for id " + packetId + " names the id and nothing about "
                                + "where else that id lives; naming the other phase would be the "
                                + "second lookup the table's own documentation says is deliberately "
                                + "absent, and a peer timing the two answers could map a protocol "
                                + "it was never shown")
                        .contains(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id())
                        .contains("Packet id " + packetId)
                        .contains("phase login")
                        .doesNotContain("play")
                        .doesNotContain("TO_INITIATOR");
            } finally {
                finish(fixture, frame);
            }
        }
    }

    @Test
    void theDroppingPolicyKeepsTheConnectionReadingTheNextPacket() {
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        final ByteBuf dropped = frame(REGISTERED_NOWHERE, 0x01, 0x02, 0x03);
        final ByteBuf expected = frame(MESSAGE_ID, 0x07);
        try {
            fixture.channel().pipeline().fireChannelRead(dropped);
            fixture.channel().pipeline().fireChannelRead(expected);

            assertThat(fixture.recorder().calls)
                    .as("a dropped packet is a whole frame discarded, so the frame after it is read "
                            + "exactly as it would have been without the drop")
                    .containsExactly("message 7");
            assertThat(fixture.channel().isOpen()).isTrue();
            assertThatCode(fixture.channel()::checkException).doesNotThrowAnyException();
        } finally {
            finish(fixture, dropped, expected);
        }
    }

    @Test
    void theCustomCallbackIsToldThePhaseTheDirectionAndTheIdAndIsHandedNoChannelOrBuffer() {
        final List<PacketContext> seen = new ArrayList<>();
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.custom(seen::add));
        final Fixture fixture = fixtureFor(protocol, new Recorder());
        final ByteBuf frame = frame(REGISTERED_NOWHERE, 0x09);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(seen)
                    .as("a callback is told which packet and nothing more: not the frame, not the "
                            + "bytes still in it and nothing Netty owns")
                    .containsExactly(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, REGISTERED_NOWHERE));
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void aListenerThatThrowsClosesTheConnection() {
        final Fixture fixture = fixtureWith(CLOSE, new ThrowingRecorder());
        final ByteBuf frame = frame(PING_ID);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(fixture.channel().isOpen())
                    .as("Netty logs an unhandled inbound exception and reads on, so the dispatcher "
                            + "has to close the connection itself")
                    .isFalse();
            assertThat(fixture.channel().config().isAutoRead())
                    .as("a connection that is over asks for no more bytes")
                    .isFalse();
            assertThat(frame.refCnt()).as("the frame is released on the throwing path too").isZero();
            assertThatThrownBy(fixture.channel()::checkException)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("This listener refuses to answer.");
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void twoFramesInOneSocketReadThroughARealFrameDecoderStopDeliveringAfterTheFirstListenerThrows() {
        // Corroborates aFrameArrivingAfterTheConnectionWasEndedReachesNoListenerUnderAnyPolicy with
        // the shape a peer actually produces: two whole frames arriving in one socket read, decoded
        // by the real FrameDecoder rather than handed to the dispatcher pre-cut, so that
        // ByteToMessageDecoder's own loop is what fires the second frame's channelRead - not a second
        // call this test wrote by hand.
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.close());
        final ProtocolTable table = ProtocolTables.of(protocol);
        final ThrowingMessageRecorder recorder = new ThrowingMessageRecorder();
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = recorder;
        listeners[table.phaseIndex(PLAY)] = recorder;
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(1024), dispatcher);
        final ByteBuf wire = Unpooled.buffer();
        final ByteBuf firstOnTheWire = wireFrame(MESSAGE_ID, 0x01);
        final ByteBuf secondOnTheWire = wireFrame(MESSAGE_ID, 0x02);
        wire.writeBytes(firstOnTheWire);
        wire.writeBytes(secondOnTheWire);
        firstOnTheWire.release();
        secondOnTheWire.release();
        try {
            // fireChannelRead rather than writeInbound: writeInbound calls checkException right
            // after firing the read and would rethrow the very exception this test drives on
            // purpose, before the assertions below ever ran.
            channel.pipeline().fireChannelRead(wire);
            swallowRecordedFailure(channel);

            assertThat(recorder.calls)
                    .as("the first frame is decoded and its listener throws; the second frame, "
                            + "produced by the same call into the real frame decoder, must not reach "
                            + "the listener as though nothing had happened")
                    .containsExactly("message 1");
            assertThat(channel.isOpen())
                    .as("the dispatcher closes the connection itself once a listener throws")
                    .isFalse();
        } finally {
            swallowRecordedFailure(channel);
            channel.finishAndReleaseAll();
        }
    }

    // Writes a frame the way FrameEncoder's own protocol does: a VarInt length followed by that many
    // bytes, so that a real FrameDecoder can cut it back apart.
    private static ByteBuf wireFrame(final int packetId, final int body) {
        final ByteBuf payload = frame(packetId, body);
        try {
            final ByteBuf wire = Unpooled.buffer();
            final PacketBuffer prefixed = PacketBuffer.wrapping(wire);
            prefixed.writeVarInt(payload.readableBytes());
            wire.writeBytes(payload);
            return wire;
        } finally {
            payload.release();
        }
    }

    @Test
    void aCustomCallbackThatThrowsClosesTheConnection() {
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.custom(context -> {
            throw new IllegalStateException("This callback refuses to answer.");
        }));
        final Fixture fixture = fixtureFor(protocol, new Recorder());
        final ByteBuf refused = frame(REGISTERED_NOWHERE);
        final ByteBuf next = frame(MESSAGE_ID, 0x01);
        try {
            fixture.channel().pipeline().fireChannelRead(refused);

            assertThat(fixture.channel().isOpen())
                    .as("a callback that fails leaves the framework with no answer about a packet "
                            + "nothing can decode, and reading on would be inventing one")
                    .isFalse();
            assertThatThrownBy(fixture.channel()::checkException)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("This callback refuses to answer.");

            // See aFrameArrivingAfterTheConnectionWasEndedReachesNoListenerUnderAnyPolicy for why
            // this goes to the handler rather than down a pipeline the close has already destroyed.
            fixture.dispatcher().channelRead(fixture.context(), next);

            assertThat(fixture.recorder().calls)
                    .as("the packet after a failing callback must not be processed normally")
                    .isEmpty();
            assertThat(refused.refCnt()).isZero();
            assertThat(next.refCnt()).isZero();
        } finally {
            finish(fixture, refused, next);
        }
    }

    @Test
    void anEmptyFrameIsRefusedWhereAPacketIdIsExpected() {
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        final ByteBuf empty = Unpooled.EMPTY_BUFFER;
        try {
            fixture.channel().pipeline().fireChannelRead(empty);

            assertThatThrownBy(fixture.channel()::checkException)
                    .as("a frame with no id in it is neither a delivery nor one of the three "
                            + "policies; it fails before an id exists to look anything up with")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2004");
            assertThat(fixture.recorder().calls).isEmpty();
            assertThat(fixture.channel().isOpen()).isFalse();
        } finally {
            finish(fixture);
        }
    }

    @Test
    void aPacketIdThatIsNotAWellFormedVariableLengthIntegerIsRefusedRatherThanLookedUp() {
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        // Three continuation bytes: the grammar allows three bytes in total, so the third one
        // asking for a fourth is already a violation and no id is ever produced.
        final ByteBuf malformed = Unpooled.directBuffer().writeByte(0x80).writeByte(0x80).writeByte(0x80);
        try {
            fixture.channel().pipeline().fireChannelRead(malformed);

            assertThatThrownBy(fixture.channel()::checkException)
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2000");
            assertThat(fixture.recorder().calls).isEmpty();
            assertThat(malformed.refCnt()).isZero();
        } finally {
            finish(fixture, malformed);
        }
    }

    @Test
    void aCodecThatRefusesTheBytesEndsTheConnectionAndReleasesTheFrame() {
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        // A message frame whose body is missing: the codec asks for a VarInt that is not there.
        final ByteBuf truncated = frame(MESSAGE_ID);
        try {
            fixture.channel().pipeline().fireChannelRead(truncated);

            assertThatThrownBy(fixture.channel()::checkException)
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2004");
            assertThat(fixture.recorder().calls)
                    .as("a packet that did not decode is not handed to anything")
                    .isEmpty();
            assertThat(fixture.channel().isOpen()).isFalse();
            assertThat(truncated.refCnt()).isZero();
        } finally {
            finish(fixture, truncated);
        }
    }

    @Test
    void aFrameWithBytesLeftOverAfterTheCodecReturnsIsRefusedRatherThanDeliveredWithThemIgnored() {
        // PingCodec reads nothing at all, so a frame carrying a ping id followed by any body has
        // bytes left over once the codec has returned - the shape a peer would use to give the
        // registered id extra, silently ignored, valid encodings.
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        final ByteBuf padded = frame(PING_ID, 0x7F);
        try {
            fixture.channel().pipeline().fireChannelRead(padded);

            assertThatThrownBy(fixture.channel()::checkException)
                    .as("a codec that decoded without reading the whole frame must not have its "
                            + "packet delivered as though the trailing byte was never sent")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC4011")
                    .hasMessageContaining("1");
            assertThat(fixture.recorder().calls)
                    .as("the packet is never handed to the listener once trailing bytes are found")
                    .isEmpty();
            assertThat(fixture.channel().isOpen()).isFalse();
            assertThat(padded.refCnt()).isZero();
        } finally {
            finish(fixture, padded);
        }
    }

    @Test
    void aCodecThatDecodesNullEndsTheConnectionWithAMessageNamingTheCodecAndTheId() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new NullDecodingCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Recorder recorder = new Recorder();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, protocol,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{recorder}, LOGIN);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        final Fixture fixture = new Fixture(channel, dispatcher, channel.pipeline().context(dispatcher), recorder);
        final ByteBuf frame = frame(PING_ID);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThatThrownBy(fixture.channel()::checkException)
                    .as("a codec violating its own @NotNull decode contract must not surface as a "
                            + "bare NullPointerException with nothing to say about where it came from")
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("" + PING_ID)
                    .hasMessageContaining("login");
            assertThat(fixture.recorder().calls).isEmpty();
            assertThat(fixture.channel().isOpen()).isFalse();
            assertThat(frame.refCnt()).isZero();
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void aMessageThatIsNotAFrameIsPassedOnUntouched() {
        final Fixture fixture = fixtureWith(DROP, new Recorder());
        try {
            fixture.channel().pipeline().fireChannelRead("not a frame");

            final String forwarded = fixture.channel().readInbound();
            assertThat(forwarded)
                    .as("whoever produced a message this handler does not read decides who owns it")
                    .isEqualTo("not a frame");
            assertThat(fixture.recorder().calls).isEmpty();
        } finally {
            finish(fixture);
        }
    }

    @Test
    void enteringAPhaseChangesTheRowThatIsReadAndTheListenerThatIsCalled() {
        final Fixture fixture = fixtureWith(CLOSE, new Recorder());
        final ByteBuf inPlay = frame(REGISTERED_IN_ANOTHER_PHASE);
        try {
            fixture.dispatcher().enterPhase(PLAY);

            assertThat(fixture.dispatcher().phase()).isEqualTo(PLAY);

            fixture.channel().pipeline().fireChannelRead(inPlay);

            assertThat(fixture.recorder().calls)
                    .as("the id that was a hole in login's row is a registration in play's")
                    .containsExactly("ping");
        } finally {
            finish(fixture, inPlay);
        }
    }

    @Test
    void enteringAPhaseTheTableDoesNotHoldLeavesTheConnectionInThePhaseItWasAlreadyIn() {
        final Fixture fixture = fixtureWith(CLOSE, new Recorder());
        final ByteBuf frame = frame(MESSAGE_ID, 0x0B);
        try {
            assertThatThrownBy(() -> fixture.dispatcher().enterPhase(PhaseId.of("configuration")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("configuration");

            assertThat(fixture.dispatcher().phase()).isEqualTo(LOGIN);

            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(fixture.recorder().calls)
                    .as("a refused phase change leaves a working connection rather than a half-"
                            + "entered one")
                    .containsExactly("message 11");
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void aCodecThatEntersAnotherPhaseDuringDecodeStillHasThisFrameResolvedAndDeliveredAgainstThePhaseItArrivedIn() {
        // Login and play both register id 0x00, against different packet types and different
        // listener interfaces - the same shape PacketRegistry itself allows, since the two rows are
        // in different phases. Login's codec calls the dispatcher's own enterPhase(PLAY) from inside
        // decode(), which is reachable from a codec exactly as it already is from a listener: nothing
        // stops application code that holds a live Connection from calling it there too. If the rest
        // of this dispatch read this.phase/this.listener again after that call returned, delivery
        // would resolve them against play - and play's listener does not implement PingListener at
        // all, so this frame's own Ping would reach a ClassCastException raised out of the packet's
        // own synthetic bridge method rather than being handed to the login listener it was decoded
        // for.
        final PhaseSwitchingCodec codec = new PhaseSwitchingCodec();
        final AltCodec altCodec = new AltCodec();
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, codec)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Alt.class, AltListener.class, altCodec)
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Recorder pingRecorder = new Recorder();
        final AltRecorder altRecorder = new AltRecorder();
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = pingRecorder;
        listeners[table.phaseIndex(PLAY)] = altRecorder;
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        codec.dispatcher = dispatcher;
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        final ByteBuf frame = frame(PING_ID);
        try {
            channel.pipeline().fireChannelRead(frame);

            assertThat(dispatcher.phase())
                    .as("the codec's own call to enterPhase did take effect - this test is about "
                            + "which phase this one frame's dispatch read, not about whether entering "
                            + "a phase from a codec works at all")
                    .isEqualTo(PLAY);
            assertThat(pingRecorder.calls)
                    .as("this frame arrived in login and must be delivered as login's ping, to "
                            + "login's own listener, even though the codec moved the connection to "
                            + "play before decode() returned")
                    .containsExactly("ping");
            assertThat(altRecorder.calls).isEmpty();
            assertThatCode(channel::checkException)
                    .as("play's listener does not implement PingListener at all, so a dispatch that "
                            + "read the listener field again after decode would have raised a "
                            + "ClassCastException here instead of delivering cleanly")
                    .doesNotThrowAnyException();
            assertThat(channel.isOpen()).isTrue();
        } finally {
            if (frame.refCnt() > 0) {
                frame.release();
            }
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aDispatcherIsRefusedWithoutExactlyOneListenerPerDeclaredPhase() {
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.close());
        final ProtocolTable table = ProtocolTables.of(protocol);

        assertThatThrownBy(() -> new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                new PacketListener[]{new Recorder()}, LOGIN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("one listener per declared phase");
        assertThatThrownBy(() -> new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                new PacketListener[]{new Recorder(), null}, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("listeners[1]")
                .hasMessageContaining("play");
    }

    @Test
    void aDispatcherIsRefusedWhenAPhasesListenerDoesNotImplementEveryInterfaceItRegisters() {
        // login registers id PING_ID against PingListener and id MESSAGE_ID against MessageListener,
        // both in this direction. A listener implementing only one of the two is legal by every
        // check that ran before this fix, and the peer's first ping under it would have surfaced as
        // a bare ClassCastException instead of a mistake caught while the dispatcher is built.
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.close());
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = new OnlyMessageListener();
        listeners[table.phaseIndex(PLAY)] = new Recorder();

        assertThatThrownBy(() -> new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                listeners, LOGIN))
                .as("the listener supplied for login implements MessageListener but not the "
                        + "PingListener id 0x00 in this phase and direction is registered against")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login")
                .hasMessageContaining(PingListener.class.getName())
                .hasMessageContaining(OnlyMessageListener.class.getName());
    }

    @Test
    void aDispatcherIsRefusedATableFrozenFromAnotherProtocol() {
        final Protocol twoPhases = protocolWith(UnexpectedPacketPolicy.close());
        final Protocol onePhase = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();

        assertThatThrownBy(() -> new PacketDispatcher(ProtocolTables.of(onePhase), twoPhases,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{new Recorder()}, LOGIN))
                .as("an index that means one phase in the table and another in the protocol would "
                        + "surface as a packet dispatched to the wrong listener")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("some other definition");
    }

    @Test
    void aDispatcherIsRefusedATableWhosePhasesAreOrderedDifferentlyFromTheProtocolsEvenAtTheSameCount() {
        // The count branch is exercised by aDispatcherIsRefusedATableFrozenFromAnotherProtocol above,
        // pairing a one-phase table with a two-phase protocol. This is the other branch: same count,
        // same phase at position 1, but position 0 disagrees on the name.
        final Protocol tableProtocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();
        final ProtocolTable table = ProtocolTables.of(tableProtocol);
        final Protocol renamedFirstPhase = new PacketRegistry()
                .declarePhase(PhaseId.of("aaa"))
                .declarePhase(PLAY)
                .declareInitialPhase(PhaseId.of("aaa"))
                .declareTransition(PhaseId.of("aaa"), PLAY)
                .register(PhaseId.of("aaa"), PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();

        assertThatThrownBy(() -> new PacketDispatcher(table, renamedFirstPhase,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{new Recorder(), new Recorder()}, LOGIN))
                .as("this table addresses phase 0 as \"login\" and the protocol declares \"aaa\" there")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("addresses phase 0");
    }

    @Test
    void aDispatcherIsRefusedAnInitialPhaseTheTableDoesNotHold() {
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.close());
        final ProtocolTable table = ProtocolTables.of(protocol);

        assertThatThrownBy(() -> new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                new PacketListener[]{new Recorder(), new Recorder()}, PhaseId.of("configuration")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configuration");
    }

    @Test
    void aDispatcherIsRefusedAnInitialPhaseTheTableHoldsButTheProtocolDoesNotStartIn() {
        // PLAY is a phase both the table and protocolWith's protocol hold, so this is not the case
        // above at all: enterPhase(PLAY) would succeed on its own, which is exactly why this is a
        // third, separate disagreement the constructor has to check for itself rather than one
        // requireTableOf or the enterPhase call already catches.
        final Protocol protocol = protocolWith(UnexpectedPacketPolicy.close());
        final ProtocolTable table = ProtocolTables.of(protocol);

        assertThatThrownBy(() -> new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                new PacketListener[]{new Recorder(), new Recorder()}, PLAY))
                .as("protocolWith declares login as its initial phase; a dispatcher built to start "
                        + "somewhere else disagrees with the protocol it was handed about where a "
                        + "connection begins")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login")
                .hasMessageContaining("play");
    }

    @Test
    void theDispatcherNamesNoMapTypeAtAll() {
        assertThat(mapTypesReferencedBy(PacketDispatcher.class))
                .as("a map from a listener class to an instance, or a policy fetched per packet out "
                        + "of the protocol's own map, is the lookup this shape exists to avoid; the "
                        + "table it reads is covered by LookupPathTest in the architecture module")
                .isEmpty();
    }

    // A name that appears somewhere in a class file is not the same claim as a name that is called
    // from a particular method - the previous test alone would still pass if dispatch() called
    // Protocol.policy(phase) per packet, because Protocol itself is already named in this class's
    // constant pool for reasons that have nothing to do with the per-packet path. These tests read
    // the actual invoke instructions inside the methods a packet's arrival reaches instead.
    @Test
    void theDispatchPathCallsNeitherAMapMethodNorProtocolPolicy() {
        assertThat(callsIntoAMapOrProtocolPolicyFrom(PacketDispatcher.class, PER_PACKET_METHOD_NAMES))
                .as("dispatch, unexpected, deliver and requireFrameFullyConsumed are what a packet's "
                        + "arrival reaches; a call from any of them into a Map method or into "
                        + "Protocol.policy is the per-packet lookup this shape exists to avoid, "
                        + "resolved to the same map by a different route")
                .isEmpty();
    }

    @Test
    void theCallGraphScanSeesADispatchThatCallsProtocolPolicy() {
        assertThat(callsIntoAMapOrProtocolPolicyFrom(
                DispatchCallsProtocolPolicyPerPacketFixture.class, List.of("dispatch")))
                .as("a scan that reports nothing about a dispatch() that plainly calls "
                        + "Protocol.policy(phase) every time is a scan that reports nothing about "
                        + "anything")
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanSeesADispatchThatCallsProtocolAllowsTransition() {
        assertThat(callsIntoAMapOrProtocolPolicyFrom(
                DispatchCallsProtocolAllowsTransitionPerPacketFixture.class, List.of("dispatch")))
                .as("a scan that reports nothing about a dispatch() that plainly calls "
                        + "Protocol.allowsTransition(from, to) every time is a scan that would let a "
                        + "phase-change-only lookup move onto the per-packet path unnoticed")
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanSeesADispatchThatCallsAMapMethod() {
        assertThat(callsIntoAMapOrProtocolPolicyFrom(
                DispatchCallsAMapPerPacketFixture.class, List.of("dispatch")))
                .as("a scan that reports nothing about a dispatch() that plainly calls Map.get is a "
                        + "scan that reports nothing about anything")
                .isNotEmpty();
    }

    @Test
    void noMemberOfTheDispatcherHandsAChannelHandlerContextToAnythingOutsideTheFramework() {
        assertThat(PacketDispatcher.class.getDeclaredFields())
                .as("a context stored on the dispatcher is a context a later accessor can hand out; "
                        + "every path here takes the one Netty passes in and lets it go again")
                .noneMatch(field -> ChannelHandlerContext.class.isAssignableFrom(field.getType()));

        final List<Method> handingOneOut = new ArrayList<>();
        for (final Method method : PacketDispatcher.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            if (ChannelHandlerContext.class.isAssignableFrom(method.getReturnType())) {
                handingOneOut.add(method);
            }
        }

        assertThat(handingOneOut)
                .as("channelRead takes a context because Netty's own signature does; nothing here "
                        + "may give one back")
                .isEmpty();

        // The assertion's own words claim something about the packet and the PacketContext a
        // callback receives, not only about this class's own fields and public return types - so
        // the value a Custom callback is actually handed is checked here as well, rather than
        // trusted because it lives outside this class.
        assertThat(PacketContext.class.getDeclaredFields())
                .as("a PacketContext that grew a field carrying a ChannelHandlerContext would make "
                        + "this class's own restraint meaningless: it is the value every Custom "
                        + "callback is actually handed")
                .noneMatch(field -> ChannelHandlerContext.class.isAssignableFrom(field.getType()));
        assertThat(PacketContext.class.getDeclaredMethods())
                .as("none of PacketContext's own accessors may answer with one either")
                .noneMatch(method -> ChannelHandlerContext.class.isAssignableFrom(method.getReturnType()));

        // Likewise for the packet a listener is handed: neither of this test's own packet records
        // carries a ChannelHandlerContext field, and a future packet type growing one would be
        // exactly the same defect in a different place.
        for (final Class<?> packetType : List.of(Ping.class, Message.class)) {
            assertThat(packetType.getDeclaredFields())
                    .as(packetType.getSimpleName() + " must not carry a ChannelHandlerContext, "
                            + "because a packet handed to a listener is handed outside the framework")
                    .noneMatch(field -> ChannelHandlerContext.class.isAssignableFrom(field.getType()));
        }
    }

    @Test
    void theMapScanSeesAListenerLookupKeyedByListenerClass() {
        assertThat(mapTypesReferencedBy(ListenerLookupFixture.class))
                .as("a scan that reports nothing about a class that plainly consults a map is a "
                        + "scan that reports nothing about anything")
                .contains("java/util/Map");
    }

    @Test
    void theModeAnsweredIsTheOneThePhaseTheConnectionIsInWasDeclaredWith() {
        final Fixture fixture = fixtureFor(protocolWithModes(), new Recorder());
        try {
            assertThat(fixture.dispatcher().dispatchMode())
                    .as("login names no mode, so it gets the default one")
                    .isEqualTo(DispatchMode.EVENT_LOOP);

            fixture.dispatcher().enterPhase(PLAY);

            assertThat(fixture.dispatcher().dispatchMode())
                    .as("the mode is the entered phase's own declaration, resolved beside its "
                            + "policy and its listener")
                    .isEqualTo(DispatchMode.ORDERED_OFFLOAD);
        } finally {
            finish(fixture);
        }
    }

    @Test
    void theModeIsResolvedWhenThePhaseIsEnteredRatherThanWhenItsFirstPacketArrives() {
        final Fixture fixture = fixtureFor(protocolWithModes(), new Recorder());
        fixture.dispatcher().enterPhase(PLAY);
        final DispatchMode beforeAnyPacketOfThatPhase = fixture.dispatcher().dispatchMode();
        final ByteBuf frame = frame(PING_ID);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(beforeAnyPacketOfThatPhase)
                    .as("read after enterPhase returned and before the phase had carried anything: "
                            + "a mode worked out on a packet's arrival would still have been the "
                            + "phase that was left")
                    .isEqualTo(DispatchMode.ORDERED_OFFLOAD);
            assertThat(fixture.dispatcher().dispatchMode())
                    .as("and a packet passing through changes nothing about it")
                    .isEqualTo(beforeAnyPacketOfThatPhase);
            assertThat(fixture.recorder().calls).containsExactly("ping");
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void theModeAListenerReadsWhileItIsHandlingAPacketIsTheOneItsPhaseWasDeclaredWith() {
        final ModeReadingRecorder recorder = new ModeReadingRecorder();
        final Fixture fixture = fixtureFor(protocolWithModes(), recorder);
        recorder.dispatcher = fixture.dispatcher();
        fixture.dispatcher().enterPhase(PLAY);
        final ByteBuf frame = frame(PING_ID);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);

            assertThat(recorder.modeWhileHandling)
                    .as("the field the phase entry wrote is what the dispatch path reads, so the "
                            + "answer does not change under a packet being handled")
                    .isEqualTo(DispatchMode.ORDERED_OFFLOAD);
        } finally {
            finish(fixture, frame);
        }
    }

    @Test
    void theModeAccessorReadsAFieldRatherThanAskingTheProtocolAgain() {
        assertThat(callsIntoAMapOrProtocolPolicyFrom(PacketDispatcher.class, List.of("dispatchMode")))
                .as("the mode is resolved where the phase is entered, so reading it back is a "
                        + "field read; an accessor that asked the protocol again would be the "
                        + "per-phase lookup moved to wherever somebody reads it")
                .isEmpty();
    }

    private static Protocol protocolWithModes() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();
    }

    private static boolean closureUnder(final String policyName) {
        final Fixture fixture = fixtureWith(policyName, new Recorder());
        final ByteBuf frame = frame(REGISTERED_NOWHERE);
        try {
            fixture.channel().pipeline().fireChannelRead(frame);
            return !fixture.channel().isOpen();
        } finally {
            swallowRecordedFailure(fixture.channel());
            finish(fixture, frame);
        }
    }

    // Suppliers rather than buffers, so that an assertion failing part-way through the loop does
    // not leave the shapes it never reached allocated and unreleased.
    private static List<Supplier<ByteBuf>> everyFrameThatMustNotReachAListener() {
        final List<Supplier<ByteBuf>> shapes = new ArrayList<>();
        // A real empty frame rather than Unpooled.EMPTY_BUFFER, whose refCnt is permanently one and
        // would make the release assertion beside it say nothing; the shared empty buffer has a
        // test of its own.
        shapes.add(Unpooled::directBuffer);
        shapes.add(() -> Unpooled.directBuffer().writeByte(0x80).writeByte(0x80).writeByte(0x80));
        for (final int packetId : EVERY_OUT_OF_PHASE_SHAPE) {
            shapes.add(() -> frame(packetId));
            shapes.add(() -> frame(packetId, 0x01, 0x02));
        }
        return shapes;
    }

    private static Protocol protocolWith(final @NotNull UnexpectedPacketPolicy loginPolicy) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(loginPolicy))
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, REGISTERED_IN_THE_OTHER_DIRECTION,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, REGISTERED_IN_ANOTHER_PHASE,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();
    }

    private static Fixture fixtureWith(final @NotNull String policyName, final @NotNull Recorder recorder) {
        return fixtureFor(protocolWith(policyOf(policyName)), recorder);
    }

    private static UnexpectedPacketPolicy policyOf(final @NotNull String policyName) {
        return switch (policyName) {
            case CLOSE -> UnexpectedPacketPolicy.close();
            case DROP -> UnexpectedPacketPolicy.drop();
            case CUSTOM -> UnexpectedPacketPolicy.custom(context -> { });
            default -> throw new IllegalArgumentException("No policy is named " + policyName + ".");
        };
    }

    private static Fixture fixtureFor(final @NotNull Protocol protocol, final @NotNull Recorder recorder) {
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = recorder;
        listeners[table.phaseIndex(PLAY)] = recorder;
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        return new Fixture(channel, dispatcher, channel.pipeline().context(dispatcher), recorder);
    }

    // Direct rather than heap: the release path is what most of these tests check, and Netty's leak
    // detector never sees an unpooled heap buffer at any detection level.
    private static ByteBuf frame(final int packetId, final int... body) {
        final ByteBuf bytes = Unpooled.directBuffer();
        final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
        buffer.writeVarInt(packetId);
        for (final int value : body) {
            buffer.writeVarInt(value);
        }
        return bytes;
    }

    private static Throwable recordedFailureOf(final @NotNull EmbeddedChannel channel) {
        try {
            channel.checkException();
        } catch (final Throwable recorded) {
            return recorded;
        }
        throw new AssertionError("The channel recorded no failure.");
    }

    private static void swallowRecordedFailure(final @NotNull EmbeddedChannel channel) {
        try {
            channel.checkException();
        } catch (final Throwable recorded) {
            // Consumed so that finishing the channel does not rethrow a failure this test has
            // already made its assertion about, or deliberately does not assert on.
        }
    }

    private static void finish(final @NotNull Fixture fixture, final ByteBuf... frames) {
        for (final ByteBuf frame : frames) {
            if (frame.refCnt() > 0) {
                frame.release();
            }
        }
        fixture.channel().finishAndReleaseAll();
    }

    private static List<String> mapTypesReferencedBy(final @NotNull Class<?> type) {
        final String resource = "/" + type.getName().replace('.', '/') + ".class";
        final byte[] classFile;
        try (InputStream bytes = type.getResourceAsStream(resource)) {
            if (bytes == null) {
                throw new AssertionError("The class file of " + type.getName() + " has to be readable.");
            }
            classFile = bytes.readAllBytes();
        } catch (final IOException cause) {
            throw new UncheckedIOException("Failed to read the class file of " + type.getName(), cause);
        }
        // Every class name a class file mentions - in a field descriptor, a method descriptor or a
        // class entry - is a UTF-8 constant in its pool, so a substring search over the raw bytes
        // sees a map a source scan could be talked out of seeing by a comment or an import.
        final String constants = new String(classFile, StandardCharsets.ISO_8859_1);
        return MAP_TYPES.stream().filter(constants::contains).toList();
    }

    /**
     * Returns one description per call, from the named methods of {@code type}, that reaches a
     * {@code Map} method or one of {@link #PROTOCOL_PER_PHASE_MEMBERS} on {@code Protocol} - reading
     * the actual invoke instructions inside those methods' bytecode rather than searching the class
     * file for a name that merely appears somewhere in it, which is what {@link #mapTypesReferencedBy}
     * does and, on its own, cannot tell "this type is named" from "this method calls into it".
     */
    private static List<String> callsIntoAMapOrProtocolPolicyFrom(final @NotNull Class<?> type,
                                                                   final @NotNull List<String> methodNames) {
        final String resource = "/" + type.getName().replace('.', '/') + ".class";
        final byte[] classFile;
        try (InputStream bytes = type.getResourceAsStream(resource)) {
            if (bytes == null) {
                throw new AssertionError("The class file of " + type.getName() + " has to be readable.");
            }
            classFile = bytes.readAllBytes();
        } catch (final IOException cause) {
            throw new UncheckedIOException("Failed to read the class file of " + type.getName(), cause);
        }
        final ClassModel model = ClassFile.of().parse(classFile);
        final List<String> hits = new ArrayList<>();
        for (final MethodModel method : model.methods()) {
            if (!methodNames.contains(method.methodName().stringValue())) {
                continue;
            }
            method.code().ifPresent(code -> {
                for (final CodeElement element : code) {
                    if (!(element instanceof final InvokeInstruction invoke)) {
                        continue;
                    }
                    final String owner = invoke.owner().asInternalName();
                    final String memberName = invoke.name().stringValue();
                    if (owner.equals(PROTOCOL_POLICY_OWNER)
                            && PROTOCOL_PER_PHASE_MEMBERS.contains(memberName)) {
                        hits.add(method.methodName().stringValue() + " calls " + owner + "." + memberName);
                    } else if (isAMapType(owner)) {
                        hits.add(method.methodName().stringValue() + " calls " + owner + "." + memberName);
                    }
                }
            });
        }
        return hits;
    }

    private static boolean isAMapType(final @NotNull String internalName) {
        if (MAP_TYPES.contains(internalName)) {
            return true;
        }
        // Beyond the named families: a map implementation this list has not been told about, caught
        // by asking whether the JDK itself considers it one, rather than missed silently.
        try {
            final Class<?> owner = Class.forName(internalName.replace('/', '.'), false,
                    PacketDispatcherTest.class.getClassLoader());
            return Map.class.isAssignableFrom(owner);
        } catch (final ClassNotFoundException | LinkageError unresolvable) {
            return false;
        }
    }

    private record Fixture(EmbeddedChannel channel,
                           PacketDispatcher dispatcher,
                           ChannelHandlerContext context,
                           Recorder recorder) {
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    interface MessageListener extends PacketListener {

        void onMessage(Message packet);
    }

    record Ping() implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // A ping carries nothing.
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record Message(int value) implements Packet<MessageListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull MessageListener listener) {
            listener.onMessage(this);
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping();
        }
    }

    record MessageCodec() implements Codec<Message> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Message value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Message decode(final @NotNull PacketBuffer buffer) {
            return new Message(buffer.readVarInt());
        }
    }

    // Breaks its own @NotNull decode contract on purpose, so the dispatcher's handling of that
    // violation can be tested without touching a real codec's own guarantees.
    record NullDecodingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            // Never exercised by the test that uses this fixture.
        }

        @Override
        public Ping decode(final @NotNull PacketBuffer buffer) {
            return null;
        }
    }

    // A listener interface Recorder does not implement, so play's row over the same id as login's
    // ping resolves to a listener a wrongly-read dispatch cannot deliver to without a
    // ClassCastException.
    interface AltListener extends PacketListener {

        void onAlt(Alt packet);
    }

    record Alt() implements Packet<AltListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // An alt carries nothing.
        }

        @Override
        public void handle(final @NotNull AltListener listener) {
            listener.onAlt(this);
        }
    }

    record AltCodec() implements Codec<Alt> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Alt value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Alt decode(final @NotNull PacketBuffer buffer) {
            return new Alt();
        }
    }

    static final class AltRecorder implements AltListener {

        final List<String> calls = new ArrayList<>();

        @Override
        public void onAlt(final Alt packet) {
            this.calls.add("alt");
        }
    }

    // Moves the connection into another phase from inside decode(), which is reachable from a codec
    // holding a live reference to the dispatcher exactly as it already is from a listener holding a
    // live Connection - this framework hands neither a way to tell that it must not.
    static final class PhaseSwitchingCodec implements Codec<Ping> {

        private PacketDispatcher dispatcher;

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            // Never exercised by the test that uses this fixture.
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            this.dispatcher.enterPhase(PLAY);
            return new Ping();
        }
    }

    static final class ModeReadingRecorder extends Recorder {

        PacketDispatcher dispatcher;

        DispatchMode modeWhileHandling;

        @Override
        public void onPing(final Ping packet) {
            super.onPing(packet);
            this.modeWhileHandling = this.dispatcher.dispatchMode();
        }
    }

    static class Recorder implements PingListener, MessageListener {

        final List<String> calls = new ArrayList<>();

        @Override
        public void onPing(final Ping packet) {
            this.calls.add("ping");
        }

        @Override
        public void onMessage(final Message packet) {
            this.calls.add("message " + packet.value());
        }
    }

    static final class ThrowingRecorder extends Recorder {

        @Override
        public void onPing(final Ping packet) {
            super.onPing(packet);
            throw new IllegalStateException("This listener refuses to answer.");
        }
    }

    static final class ThrowingMessageRecorder extends Recorder {

        @Override
        public void onMessage(final Message packet) {
            super.onMessage(packet);
            throw new IllegalStateException("This listener refuses to answer.");
        }
    }

    // Implements only one of the two interfaces login registers against, which is exactly the
    // wiring mistake Recorder's implementing both interfaces has hidden from every other test.
    static final class OnlyMessageListener implements MessageListener {

        @Override
        public void onMessage(final Message packet) {
            // Never reached by the test that uses this fixture: the constructor is expected to
            // refuse the pairing before any packet arrives.
        }
    }

    // What the dispatcher must not look like, so that the scan above is known to fire.
    static final class ListenerLookupFixture {

        private final Map<Class<? extends PacketListener>, PacketListener> byClass = new HashMap<>();

        PacketListener listenerFor(final Class<? extends PacketListener> type) {
            return this.byClass.get(type);
        }
    }

    // What the call-graph scan must catch: a method named dispatch() that calls Protocol.policy per
    // call, exactly the shape the trap in this unit's dossier warns against writing inline.
    static final class DispatchCallsProtocolPolicyPerPacketFixture {

        private Protocol protocol;

        private PhaseId phase;

        UnexpectedPacketPolicy dispatch() {
            return this.protocol.policy(this.phase);
        }
    }

    // What the call-graph scan must also catch: a method named dispatch() that calls
    // Protocol.allowsTransition per call - the transition question, asked once per phase change and
    // never per packet, in exactly the shape Protocol.policy is refused above.
    static final class DispatchCallsProtocolAllowsTransitionPerPacketFixture {

        private Protocol protocol;

        private PhaseId phase;

        boolean dispatch() {
            return this.protocol.allowsTransition(this.phase, this.phase);
        }
    }

    // What the call-graph scan must also catch: a method named dispatch() that resolves a listener
    // out of a map keyed by class, the same lookup in a different shape.
    static final class DispatchCallsAMapPerPacketFixture {

        private final Map<Class<? extends PacketListener>, PacketListener> byClass = new HashMap<>();

        PacketListener dispatch() {
            return this.byClass.get(PacketListener.class);
        }
    }
}
