package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.buffer.UnpooledDirectByteBuf;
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
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PacketEncoderTest {

    private static final int MAX_FRAME_LENGTH = 64 * 1024;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int PING_ID = 0x00;

    private static final int MESSAGE_ID = 0x05;

    // A whole byte wider than MESSAGE_ID, and one more than that: three ids whose canonical VarInt
    // spellings are one, two and three bytes long.
    private static final int BROAD_ID = 0x80;

    private static final int DISTANT_ID = 0x4000;

    // The upper edge of each VarInt width rather than its lower one: BROAD_ID and DISTANT_ID above
    // are the first id of their width, and a scan that only ever tries the first id of a width never
    // exercises the byte at which the writer has to decide to stop rather than continue.
    private static final int ONE_BYTE_EDGE_ID = 0x7F;

    private static final int TWO_BYTE_EDGE_ID = 0x3FFF;

    // The largest id a registration may take. One below what a plain three-byte VarInt can carry,
    // because that one is reserved for a packet of this framework's own - the encoding under test
    // still spans three bytes at this value, which is what this constant is here for.
    private static final int THREE_BYTE_EDGE_ID = 2_097_150;

    private static final int DISAGREEING_ID = 0x0B;

    // The same class as MESSAGE_ID's, in another phase, which is what a phase change has to change.
    private static final int MESSAGE_ID_IN_PLAY = 0x09;

    private static final int GREETING_ID = 0x03;

    private static final int FAREWELL_ID = 0x02;

    private static final Protocol PROTOCOL = new PacketRegistry()
            .declarePhase(LOGIN)
            .declarePhase(PLAY)
            .declareInitialPhase(LOGIN)
            .declareTransition(LOGIN, PLAY)
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                    Ping.class, Recorder.class, new PingCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                    Message.class, Recorder.class, new MessageCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, BROAD_ID,
                    Broad.class, Recorder.class, new BroadCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, DISTANT_ID,
                    Distant.class, Recorder.class, new DistantCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, ONE_BYTE_EDGE_ID,
                    OneByteEdge.class, Recorder.class, new OneByteEdgeCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, TWO_BYTE_EDGE_ID,
                    TwoByteEdge.class, Recorder.class, new TwoByteEdgeCodec())
            // THREE_BYTE_EDGE_ID is not registered here: it alone reserves the whole table's budget
            // (AC1011 bounds the total across every phase and direction, not one row), so it is
            // exercised by its own dedicated protocol below rather than sharing this one.
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, DISAGREEING_ID,
                    Disagreeing.class, Recorder.class, new DisagreeingCodec())
            .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                    Greeting.class, Recorder.class, new GreetingCodec())
            .register(PLAY, PacketDirection.TO_ACCEPTOR, FAREWELL_ID,
                    Farewell.class, Recorder.class, new FarewellCodec())
            .register(PLAY, PacketDirection.TO_ACCEPTOR, MESSAGE_ID_IN_PLAY,
                    Message.class, Recorder.class, new MessageCodec())
            .build();

    private static final ProtocolTable TABLE = ProtocolTables.of(PROTOCOL);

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

    // What one packet's departure can reach on this side: encode is the entry point and write is the
    // only thing it calls into on this class. enterPhase is deliberately excluded - it runs once per
    // phase entry, which is where a lookup is allowed to happen.
    private static final List<String> ENCODER_PER_PACKET_METHODS = List.of("encode", "write");

    // The other half of the same path, and the half a scan of the encoder alone would miss: the
    // reverse lookup lives on the table, so an encoder that consults no map while calling a table
    // method that does would pass a scan that never opened ProtocolTable.
    private static final List<String> TABLE_PER_PACKET_METHODS = List.of("packetId", "codec", "rowOf");

    // The Protocol member this encoder does not hold today but that PacketDispatcherTest's own scan
    // has to name beside Protocol.policy: PacketEncoder takes no Protocol at all (only the frozen
    // ProtocolTable), so this owner and these members can never appear on its encode path, but the
    // scan below is written to catch a call into either one the same way the dispatcher's scan does,
    // rather than relying on that absence never changing.
    private static final String PROTOCOL_OWNER = "de/splatgames/aether/connex/api/registry/Protocol";

    private static final List<String> PROTOCOL_PER_PHASE_MEMBERS = List.of("policy", "allowsTransition");

    @Test
    void aPacketTheCurrentPhaseAndDirectionRegistersNothingForIsRefusedAtTheCallersLine() {
        final CountingAllocator allocator = new CountingAllocator();
        final PacketEncoder encoder = new PacketEncoder(
                TABLE, allocator, PacketDirection.TO_ACCEPTOR, LOGIN);

        assertThatThrownBy(() -> encoder.encode(new Farewell()))
                .as("registered in play and in no other phase")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Farewell.class.getName())
                .hasMessageContaining("login")
                .hasMessageContaining("TO_ACCEPTOR");
        assertThatThrownBy(() -> encoder.encode(new Greeting()))
                .as("registered in this phase, traveling the other way")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Greeting.class.getName());
        assertThatThrownBy(() -> encoder.encode(new Stray()))
                .as("registered nowhere at all")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Stray.class.getName());

        assertThat(allocator.handedOut)
                .as("a packet with no id is refused before anything is asked for, so a refusal "
                        + "cannot leak a buffer it never took")
                .isEmpty();
    }

    @Test
    void aPacketRegisteredInThisPhaseAndDirectionRoundTripsThroughTheDispatcherAsAnEqualPacket() {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final Fixture fixture = dispatcherIn(LOGIN);
        final Message sent = new Message(0x2A);

        fixture.channel().pipeline().fireChannelRead(encoder.encode(sent));

        assertThat(fixture.recorder().received)
                .as("what the encoder wrote is what the dispatcher's registered codec reads back")
                .containsExactly(sent);
        assertThatCode(fixture.channel()::checkException).doesNotThrowAnyException();
        fixture.channel().finishAndReleaseAll();
    }

    @Test
    void theRegisteredCodecsEncodeIsWhatReachesTheWireRatherThanThePacketsOwnWrite() {
        // Every other fixture's write() and its registered codec's encode() happen to agree, which
        // is exactly what would let PacketEncoder call packet.write(buffer) directly and still pass
        // every other test in this class. This fixture's two write sides disagree on purpose: write()
        // puts a value a thousand higher on the wire than the registered codec does.
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final Fixture fixture = dispatcherIn(LOGIN);
        final Disagreeing sent = new Disagreeing(7);

        fixture.channel().pipeline().fireChannelRead(encoder.encode(sent));

        assertThat(fixture.recorder().received)
                .as("the payload carries the registered codec's bytes: had PacketEncoder called "
                        + "write() instead, the dispatcher's registered decode would read 1007 back "
                        + "rather than 7, and this packet would not equal what was sent")
                .containsExactly(sent);
        fixture.channel().finishAndReleaseAll();
    }

    @ParameterizedTest
    @ValueSource(ints = {PING_ID, MESSAGE_ID, BROAD_ID, DISTANT_ID, ONE_BYTE_EDGE_ID, TWO_BYTE_EDGE_ID})
    void everyPacketOfThisPhaseAndDirectionRoundTripsWhateverWidthItsIdIs(final int packetId) {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final Fixture fixture = dispatcherIn(LOGIN);
        final Packet<Recorder> sent = packetFor(packetId);

        fixture.channel().pipeline().fireChannelRead(encoder.encode(sent));

        assertThat(fixture.recorder().received).containsExactly(sent);
        fixture.channel().finishAndReleaseAll();
    }

    @Test
    void whatTheEncoderProducesIsAPayloadTheFramingLayerCarriesWholeAndUnchanged() {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final Message sent = new Message(0x7F);
        final Recording recorder = new Recording();
        final EmbeddedChannel writing = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final EmbeddedChannel reading = new EmbeddedChannel(
                new FrameDecoder(MAX_FRAME_LENGTH), dispatcherFor(LOGIN, recorder));

        writing.writeOutbound(encoder.encode(sent));
        reading.writeInbound(writing.<ByteBuf>readOutbound());

        assertThat(recorder.received)
                .as("a frame's declared length is the payload's readable bytes, so nothing this "
                        + "class writes may be missing from the frame or left over after it")
                .containsExactly(sent);
        writing.finishAndReleaseAll();
        reading.finishAndReleaseAll();
    }

    @ParameterizedTest
    @ValueSource(ints = {PING_ID, MESSAGE_ID, BROAD_ID, DISTANT_ID, ONE_BYTE_EDGE_ID, TWO_BYTE_EDGE_ID})
    void theIdIsWrittenInTheCanonicalVarIntSpellingAtEveryWidthAnIdCanHave(final int packetId) {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final byte[] expectedPrefix = varIntOf(packetId);

        final byte[] payload = bytesOf(encoder, packetFor(packetId));

        assertThat(Arrays.copyOf(payload, expectedPrefix.length))
                .as("the id is written by the one writer whose spelling is the fewest bytes it "
                        + "needs, which is the same writer the framing layer's length prefix uses")
                .containsExactly(expectedPrefix);
    }

    @ParameterizedTest
    @ValueSource(ints = {PING_ID, MESSAGE_ID, BROAD_ID, DISTANT_ID, ONE_BYTE_EDGE_ID, TWO_BYTE_EDGE_ID})
    void reEncodingWhatAPayloadDecodesToReproducesItsBytesRatherThanAnEqualPacket(final int packetId) {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        final byte[] payload = bytesOf(encoder, packetFor(packetId));

        final byte[] reEncoded = bytesOf(encoder, decodedFrom(payload));

        assertThat(reEncoded)
                .as("one packet has one encoding: a payload that decodes and encodes back to bytes "
                        + "other than its own would give every packet as many spellings as there "
                        + "are ways to write its id")
                .containsExactly(payload);
    }

    @Test
    void theLargestIdAVarIntCanCarryIsWrittenCanonicallyAndReEncodesToTheSameBytes() {
        // THREE_BYTE_EDGE_ID cannot share PROTOCOL: on its own it already reserves the whole table's
        // AC1011 budget, so it gets its own one-packet protocol rather than joining the shared one.
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, THREE_BYTE_EDGE_ID,
                        ThreeByteEdge.class, Recorder.class, new ThreeByteEdgeCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketEncoder encoder = new PacketEncoder(
                table, ByteBufAllocator.DEFAULT, PacketDirection.TO_ACCEPTOR, LOGIN);
        final byte[] expectedPrefix = varIntOf(THREE_BYTE_EDGE_ID);

        final byte[] payload = bytesOf(encoder, new ThreeByteEdge(0x03));

        assertThat(Arrays.copyOf(payload, expectedPrefix.length))
                .as("three bytes is the widest a VarInt id ever spells, and this is the id at which "
                        + "the writer needs every one of them")
                .containsExactly(expectedPrefix);
        assertThat(bytesOf(encoder, decodedFrom(table, payload)))
                .as("the same canonicity guarantee at the top of the range rather than only at its "
                        + "lower edges")
                .containsExactly(payload);
    }

    @Test
    void aPayloadWhoseIdIsSpelledWithATrailingZeroContinuationByteIsRefusedRatherThanDecoded() {
        // The test above only ever hands the decoder bytes this encoder itself produced, which are
        // canonical by construction and can never demonstrate that a longer, equally-valued spelling
        // is refused rather than silently accepted. This is that proof: Ping's id is canonically one
        // byte, 0x00, and this payload spells the same value across two bytes instead: a continuation
        // byte re-spelling a short value long, which is the shape a non-canonical read has to refuse.
        final Fixture fixture = dispatcherIn(LOGIN);
        final ByteBuf nonCanonical = Unpooled.directBuffer().writeByte(0x80).writeByte(0x00);
        try {
            fixture.channel().pipeline().fireChannelRead(nonCanonical);

            assertThatThrownBy(fixture.channel()::checkException)
                    .as("a spelling this encoder would never emit must not be decoded as if it had "
                            + "been, because a peer that speaks two spellings of one id has as many "
                            + "wire encodings for it as bytes can express")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2001");
            assertThat(fixture.recorder().received).isEmpty();
        } finally {
            if (nonCanonical.refCnt() > 0) {
                nonCanonical.release();
            }
            fixture.channel().finishAndReleaseAll();
        }
    }

    @Test
    void enteringAnotherPhaseWritesTheSamePacketClassUnderThatPhasesOwnId() {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);

        assertThat(bytesOf(encoder, new Message(1))[0]).isEqualTo((byte) MESSAGE_ID);

        encoder.enterPhase(PLAY);

        assertThat(encoder.phase()).isEqualTo(PLAY);
        assertThat(bytesOf(encoder, new Message(1))[0])
                .as("an id belongs to a phase and a direction, so the same class is a different "
                        + "number on the wire once the connection has moved on")
                .isEqualTo((byte) MESSAGE_ID_IN_PLAY);
        assertThatThrownBy(() -> encoder.encode(new Ping()))
                .as("and a packet play registers nothing for is refused there, however well login "
                        + "knew it")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("play");
    }

    @Test
    void aPhaseTheTableDoesNotHoldIsRefusedWhenItIsEnteredAndLeavesTheEncoderWhereItWas() {
        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);

        assertThatThrownBy(() -> encoder.enterPhase(PhaseId.of("configuration")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configuration");
        assertThat(encoder.phase())
                .as("nothing is written until the index has been resolved")
                .isEqualTo(LOGIN);
    }

    @Test
    void anEncoderIsRefusedAnInitialPhaseTheTableDoesNotHoldRatherThanOnItsFirstPacket() {
        assertThatThrownBy(() -> new PacketEncoder(TABLE, ByteBufAllocator.DEFAULT,
                PacketDirection.TO_ACCEPTOR, PhaseId.of("configuration")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("configuration");
    }

    @Test
    void aNullTableAllocatorDirectionPhaseOrPacketIsARejectedArgument() {
        assertThatThrownBy(() -> new PacketEncoder(null, ByteBufAllocator.DEFAULT,
                PacketDirection.TO_ACCEPTOR, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("table");
        assertThatThrownBy(() -> new PacketEncoder(TABLE, null, PacketDirection.TO_ACCEPTOR, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("allocator");
        assertThatThrownBy(() -> new PacketEncoder(TABLE, ByteBufAllocator.DEFAULT, null, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
        assertThatThrownBy(() -> new PacketEncoder(TABLE, ByteBufAllocator.DEFAULT,
                PacketDirection.TO_ACCEPTOR, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("initialPhase");

        final PacketEncoder encoder = encoderIn(LOGIN, ByteBufAllocator.DEFAULT);
        assertThatThrownBy(() -> encoder.encode(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("packet");
        assertThatThrownBy(() -> encoder.enterPhase(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void aBufferIsReleasedWhenTheCodecThrowsPartWayThroughTheBody() {
        final CountingAllocator allocator = new CountingAllocator();
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                        Message.class, Recorder.class, new HalfWritingCodec())
                .build();
        final PacketEncoder encoder = new PacketEncoder(ProtocolTables.of(protocol), allocator,
                PacketDirection.TO_ACCEPTOR, LOGIN);

        assertThatThrownBy(() -> encoder.encode(new Message(7)))
                .as("an encode has no undo, so a codec that gives up part way through leaves a "
                        + "buffer holding half a packet and nothing else can be done with it")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refuses to finish");
        assertThat(allocator.handedOut).hasSize(1);
        assertThat(allocator.handedOut.getFirst().refCnt())
                .as("the partially written buffer is this class's until it is handed back, and it "
                        + "is never handed back")
                .isZero();
    }

    @Test
    void theBufferAnEncodeAnswersWithIsAliveAndIsTheCallersToRelease() {
        final CountingAllocator allocator = new CountingAllocator();
        final PacketEncoder encoder = new PacketEncoder(
                TABLE, allocator, PacketDirection.TO_ACCEPTOR, LOGIN);

        final ByteBuf payload = encoder.encode(new Message(3));

        assertThat(allocator.handedOut).hasSize(1);
        assertThat(allocator.handedOut.getFirst()).isSameAs(payload);
        assertThat(payload.refCnt()).isOne();
        payload.release();
        assertThat(payload.refCnt()).isZero();
    }

    @Test
    void oneEncodeTakesOneBufferAndNoMore() {
        final CountingAllocator allocator = new CountingAllocator();
        final PacketEncoder encoder = new PacketEncoder(
                TABLE, allocator, PacketDirection.TO_ACCEPTOR, LOGIN);

        final ByteBuf payload = encoder.encode(new Distant(0x1234));

        assertThat(allocator.handedOut)
                .as("the payload is written straight into the buffer that leaves this class, never "
                        + "into a scratch buffer that is then copied")
                .hasSize(1);
        payload.release();
    }

    @Test
    void theEncodePathCallsNoMapMethodOnEitherHalfOfIt() {
        assertThat(callsIntoAMapFrom(PacketEncoder.class, ENCODER_PER_PACKET_METHODS))
                .as("encode and the cast it concentrates are what a packet's departure reaches in "
                        + "this class")
                .isEmpty();
        assertThat(callsIntoAMapFrom(ProtocolTable.class, TABLE_PER_PACKET_METHODS))
                .as("and packetId, codec and rowOf are what it reaches in the table; the reverse "
                        + "lookup lives there, so an encoder scanned on its own would prove "
                        + "nothing about the lookup it makes")
                .isEmpty();
    }

    @Test
    void theCallGraphScanSeesAnEncodeThatCallsAMapMethod() {
        assertThat(callsIntoAMapFrom(EncodeCallsAMapPerPacketFixture.class, List.of("encode")))
                .as("a scan that reports nothing about an encode() plainly calling Map.get every "
                        + "time is a scan that reports nothing about anything")
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanSeesAnEncodeThatCallsProtocolAllowsTransition() {
        assertThat(callsIntoAMapFrom(EncodeCallsProtocolAllowsTransitionPerPacketFixture.class,
                List.of("encode")))
                .as("PacketEncoder cannot hold a Protocol today, but a scan that reports nothing "
                        + "about an encode() that plainly calls Protocol.allowsTransition every time "
                        + "would report nothing if one ever were added")
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanTellsAPhaseEntryLookupApartFromAPerPacketOne() {
        assertThat(callsIntoAMapFrom(PhaseEntryLooksUpAMapFixture.class, List.of("encode")))
                .as("a lookup made once when a phase is entered is allowed, and a scan that could "
                        + "not tell it from a per-packet one would either forbid it or pass "
                        + "anything")
                .isEmpty();
        assertThat(callsIntoAMapFrom(PhaseEntryLooksUpAMapFixture.class, List.of("enterPhase")))
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanReadsInstructionsRatherThanTheNamesAClassFileHappensToHold() {
        assertThat(mapTypesNamedBy(EncodeTouchesNoMapButTheClassHoldsOneFixture.class))
                .as("this fixture's class file names a map, which is what a name scan would report")
                .isNotEmpty();
        assertThat(callsIntoAMapFrom(EncodeTouchesNoMapButTheClassHoldsOneFixture.class,
                List.of("encode")))
                .as("and its encode() calls into none, which is what the instruction scan reports")
                .isEmpty();
    }

    @Test
    void theCallGraphScanFindsTheOneMapThisEngineDoesBuild() {
        assertThat(callsIntoAMapFrom(ProtocolTables.class, List.of("of")))
                .as("freezing a protocol groups its registrations by packet class through a real "
                        + "map; that this scan sees it there and nowhere on the encode path is the "
                        + "whole claim, and a scan that saw it in neither place would be broken "
                        + "rather than reassuring")
                .isNotEmpty();
    }

    @Test
    void theCallGraphScanFollowsALookupHiddenInsideALambdaBody() {
        // A raw scan of encode()'s own bytecode sees only invokedynamic here - the map lookup lives
        // in the synthetic method the lambda compiles to, not in encode() itself - which is exactly
        // the blind spot a scan that only reads InvokeInstruction and never InvokeDynamicInstruction
        // has. Confirmed on this fixture before the scan below existed: it reported nothing.
        assertThat(callsIntoAMapFrom(EncodeHidesAMapLookupInsideALambdaFixture.class, List.of("encode")))
                .as("the lambda's own body is where Map.get actually runs, and a scan that cannot "
                        + "follow invokedynamic to it would report this fixture clean")
                .isNotEmpty();
    }

    @Test
    void theClassValueThatFindsAPacketsIdCallsAMapOnlyForAClassThisProtocolNeverRegistered()
            throws ClassNotFoundException {
        // ProtocolTables$1 is the anonymous ClassValue this table's reverse lookup is built on
        // (ProtocolTables.packetIdsOf); it is not named in ENCODER_PER_PACKET_METHODS or
        // TABLE_PER_PACKET_METHODS because nothing on the encode path calls it directly - it sits
        // behind ClassValue.get, which is JDK-internal machinery this scan cannot open. Scanned on
        // its own, computeValue does call Map.getOrDefault, once, for a class this protocol never
        // registered; ClassValue remembers the answer afterward, so the miss is paid at most once
        // per class rather than once per packet.
        final Class<?> reverseLookup = Class.forName(
                "de.splatgames.aether.connex.core.internal.ProtocolTables$1");

        assertThat(callsIntoAMapFrom(reverseLookup, List.of("computeValue")))
                .as("this method has two entries on the class file - the real override and a "
                        + "bridge covering ClassValue<int[]>'s erased signature - and the scan has "
                        + "to see both without treating the second as a name it never asked for")
                .isNotEmpty();
    }

    @Test
    void nothingTheEncoderHoldsOrHandsBackIsAChannelHandlerContext() {
        assertThat(PacketEncoder.class.getDeclaredFields())
                .as("a context reachable from an object the framework hands around is a context "
                        + "used from the wrong thread waiting to happen")
                .noneMatch(field -> ChannelHandlerContext.class.isAssignableFrom(field.getType()));
        for (final Method method : PacketEncoder.class.getDeclaredMethods()) {
            assertThat(ChannelHandlerContext.class.isAssignableFrom(method.getReturnType()))
                    .as(method + " must not answer with one")
                    .isFalse();
            assertThat(method.getParameterTypes())
                    .as(method + " must not take one")
                    .noneMatch(ChannelHandlerContext.class::isAssignableFrom);
        }
    }

    private static PacketEncoder encoderIn(final @NotNull PhaseId phase,
                                           final @NotNull ByteBufAllocator allocator) {
        return new PacketEncoder(TABLE, allocator, PacketDirection.TO_ACCEPTOR, phase);
    }

    private static Fixture dispatcherIn(final @NotNull PhaseId phase) {
        final Recording recorder = new Recording();
        return new Fixture(new EmbeddedChannel(dispatcherFor(phase, recorder)), recorder);
    }

    private static PacketDispatcher dispatcherFor(final @NotNull PhaseId phase,
                                                  final @NotNull Recording recorder) {
        final PacketListener[] listeners = new PacketListener[TABLE.phaseCount()];
        Arrays.setAll(listeners, index -> recorder);
        return new PacketDispatcher(TABLE, PROTOCOL, PacketDirection.TO_ACCEPTOR, listeners, phase);
    }

    private static Packet<Recorder> packetFor(final int packetId) {
        return switch (packetId) {
            case PING_ID -> new Ping();
            case MESSAGE_ID -> new Message(0x2A);
            case BROAD_ID -> new Broad(0x0F);
            case DISTANT_ID -> new Distant(0x1234);
            case ONE_BYTE_EDGE_ID -> new OneByteEdge(0x01);
            case TWO_BYTE_EDGE_ID -> new TwoByteEdge(0x02);
            case THREE_BYTE_EDGE_ID -> new ThreeByteEdge(0x03);
            default -> throw new IllegalArgumentException("No fixture packet carries id " + packetId + ".");
        };
    }

    private static byte[] bytesOf(final @NotNull PacketEncoder encoder,
                                  final @NotNull Packet<?> packet) {
        final ByteBuf payload = encoder.encode(packet);
        try {
            return ByteBufUtil.getBytes(payload);
        } finally {
            payload.release();
        }
    }

    // The dispatcher's own reading of a payload, open-coded because a PacketDispatcher only ever
    // hands what it decoded to a listener and this test needs the packet itself.
    private static Packet<Recorder> decodedFrom(final byte[] payload) {
        return decodedFrom(TABLE, payload);
    }

    private static Packet<Recorder> decodedFrom(final @NotNull ProtocolTable table,
                                                final byte[] payload) {
        final ByteBuf bytes = UnpooledByteBufAllocator.DEFAULT.directBuffer(payload.length);
        try {
            bytes.writeBytes(payload);
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            final int packetId = buffer.readVarInt();
            final Codec<? extends Packet<?>> codec =
                    table.codec(table.phaseIndex(LOGIN), PacketDirection.TO_ACCEPTOR, packetId);
            assertThat(codec).as("the payload has to carry an id this phase registers").isNotNull();
            @SuppressWarnings("unchecked")
            final Packet<Recorder> packet = (Packet<Recorder>) codec.decode(buffer);
            assertThat(buffer.readableBytes())
                    .as("the codec has to have consumed the whole payload")
                    .isZero();
            return packet;
        } finally {
            bytes.release();
        }
    }

    // Direct rather than heap: this buffer is released here, but a heap one built this way is
    // invisible to Netty's leak detector at every level and reading bytes off it would say nothing
    // about the buffers the tests around it are watching.
    private static byte[] varIntOf(final int value) {
        final ByteBuf bytes = UnpooledByteBufAllocator.DEFAULT.directBuffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(value);
            return ByteBufUtil.getBytes(bytes);
        } finally {
            bytes.release();
        }
    }

    private static List<String> mapTypesNamedBy(final @NotNull Class<?> type) {
        final String constants = new String(classFileOf(type), StandardCharsets.ISO_8859_1);
        return MAP_TYPES.stream().filter(constants::contains).toList();
    }

    // Follows a call out of a named method into a lambda body compiled in the same class, because a
    // lookup hidden behind invokedynamic is otherwise a lookup this scan never opens. javac compiles
    // a lambda to a bootstrap call whose static arguments carry a MethodHandleDesc naming the
    // synthetic method that actually holds the body; when that method belongs to the class being
    // scanned, its code is walked exactly as a named method's is, recursively, so a lambda inside a
    // lambda is followed too. What this does not attempt is a call that leaves the class file
    // being scanned - ClassValue.get, for instance - because there is no source to read once the
    // owner is a type this scan was not pointed at.
    private static List<String> callsIntoAMapFrom(final @NotNull Class<?> type,
                                                  final @NotNull List<String> methodNames) {
        final ClassModel model = ClassFile.of().parse(classFileOf(type));
        final List<String> hits = new ArrayList<>();
        // A Set rather than a List: an overload or a bridge method shares one name with another
        // method the scan was pointed at by that name alone, and a scan that reports each hit
        // individually while checking "was every requested name reached" against a name that can
        // legitimately match twice must not let the second match look like a name that was missed.
        final Set<String> seenNames = new LinkedHashSet<>();
        final Set<String> visitedMethods = new HashSet<>();
        for (final MethodModel method : model.methods()) {
            final String name = method.methodName().stringValue();
            if (!methodNames.contains(name)) {
                continue;
            }
            seenNames.add(name);
            scanMethod(model, method, hits, visitedMethods);
        }
        assertThat(seenNames)
                .as("every method this scan was pointed at has to exist on " + type.getName()
                        + ", or a rename would silently turn the scan into a scan of nothing")
                .containsExactlyInAnyOrderElementsOf(new LinkedHashSet<>(methodNames));
        return hits;
    }

    private static void scanMethod(final @NotNull ClassModel model,
                                   final @NotNull MethodModel method,
                                   final @NotNull List<String> hits,
                                   final @NotNull Set<String> visitedMethods) {
        // Identified by name and descriptor together, not by name alone: a bridge method and the
        // method it bridges to share a name, and matching only on that would stop the walk at the
        // first of the two and call the second one already scanned.
        final String identity = method.methodName().stringValue() + method.methodType().stringValue();
        if (!visitedMethods.add(identity)) {
            return;
        }
        method.code().ifPresent(code -> {
            for (final CodeElement element : code) {
                if (element instanceof final InvokeInstruction invoke
                        && (isAMapType(invoke.owner().asInternalName())
                        || (invoke.owner().asInternalName().equals(PROTOCOL_OWNER)
                        && PROTOCOL_PER_PHASE_MEMBERS.contains(invoke.name().stringValue())))) {
                    hits.add(method.methodName().stringValue() + " calls "
                            + invoke.owner().asInternalName() + "." + invoke.name().stringValue());
                } else if (element instanceof final InvokeDynamicInstruction indy) {
                    followInvokeDynamic(model, indy, hits, visitedMethods);
                }
            }
        });
    }

    private static void followInvokeDynamic(final @NotNull ClassModel model,
                                            final @NotNull InvokeDynamicInstruction indy,
                                            final @NotNull List<String> hits,
                                            final @NotNull Set<String> visitedMethods) {
        for (final ConstantDesc argument : indy.bootstrapArgs()) {
            if (!(argument instanceof final DirectMethodHandleDesc handle)
                    || !model.thisClass().matches(handle.owner())) {
                // Either not a method handle at all - the lambda metafactory's other static
                // arguments are MethodTypeDescs - or a handle naming a method on some other class,
                // which this scan has no class file open for and cannot follow.
                continue;
            }
            findMethod(model, handle.methodName(), handle.lookupDescriptor())
                    .ifPresent(target -> scanMethod(model, target, hits, visitedMethods));
        }
    }

    private static @NotNull Optional<MethodModel> findMethod(final @NotNull ClassModel model,
                                                              final @NotNull String name,
                                                              final @NotNull String descriptor) {
        return model.methods().stream()
                .filter(candidate -> candidate.methodName().stringValue().equals(name)
                        && candidate.methodType().stringValue().equals(descriptor))
                .findFirst();
    }

    private static boolean isAMapType(final @NotNull String internalName) {
        if (MAP_TYPES.contains(internalName)) {
            return true;
        }
        try {
            final Class<?> owner = Class.forName(internalName.replace('/', '.'), false,
                    PacketEncoderTest.class.getClassLoader());
            return Map.class.isAssignableFrom(owner);
        } catch (final ClassNotFoundException | LinkageError unresolvable) {
            return false;
        }
    }

    private static byte[] classFileOf(final @NotNull Class<?> type) {
        final String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream bytes = type.getResourceAsStream(resource)) {
            if (bytes == null) {
                throw new AssertionError("The class file of " + type.getName() + " has to be readable.");
            }
            return bytes.readAllBytes();
        } catch (final IOException cause) {
            throw new UncheckedIOException("Failed to read the class file of " + type.getName(), cause);
        }
    }

    private record Fixture(EmbeddedChannel channel, Recording recorder) {
    }

    interface Recorder extends PacketListener {

        void onPacket(Packet<Recorder> packet);
    }

    record Ping() implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // A ping carries nothing, which is what makes it the shortest payload a phase can send.
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Message(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Broad(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Distant(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    // The largest id a one-byte VarInt spells.
    record OneByteEdge(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    // The largest id a two-byte VarInt spells.
    record TwoByteEdge(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    // The largest id a VarInt can spell at all - PacketRegistry's own ceiling.
    record ThreeByteEdge(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    // write() and the registered codec's encode() deliberately disagree, so that any mechanism
    // calling write() instead of the registered codec is caught by a wrong value on the wire rather
    // than passing because every other fixture's two write sides happen to agree.
    record Disagreeing(int value) implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value + 1000);
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Greeting() implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // Registered in the other direction only, so nothing here ever encodes it.
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Farewell() implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // Registered in play only, so login never encodes it.
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
        }
    }

    record Stray() implements Packet<Recorder> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // Registered nowhere at all, which is the third shape a refusal has.
        }

        @Override
        public void handle(final @NotNull Recorder listener) {
            listener.onPacket(this);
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

    record BroadCodec() implements Codec<Broad> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Broad value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Broad decode(final @NotNull PacketBuffer buffer) {
            return new Broad(buffer.readVarInt());
        }
    }

    record DistantCodec() implements Codec<Distant> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Distant value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Distant decode(final @NotNull PacketBuffer buffer) {
            return new Distant(buffer.readVarInt());
        }
    }

    record OneByteEdgeCodec() implements Codec<OneByteEdge> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull OneByteEdge value) {
            value.write(buffer);
        }

        @Override
        public @NotNull OneByteEdge decode(final @NotNull PacketBuffer buffer) {
            return new OneByteEdge(buffer.readVarInt());
        }
    }

    record TwoByteEdgeCodec() implements Codec<TwoByteEdge> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull TwoByteEdge value) {
            value.write(buffer);
        }

        @Override
        public @NotNull TwoByteEdge decode(final @NotNull PacketBuffer buffer) {
            return new TwoByteEdge(buffer.readVarInt());
        }
    }

    record ThreeByteEdgeCodec() implements Codec<ThreeByteEdge> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull ThreeByteEdge value) {
            value.write(buffer);
        }

        @Override
        public @NotNull ThreeByteEdge decode(final @NotNull PacketBuffer buffer) {
            return new ThreeByteEdge(buffer.readVarInt());
        }
    }

    record DisagreeingCodec() implements Codec<Disagreeing> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Disagreeing value) {
            // Deliberately not value.write(buffer): this is the codec's own encoding, and it is the
            // one obligated to round-trip with this same codec's decode below.
            buffer.writeVarInt(value.value());
        }

        @Override
        public @NotNull Disagreeing decode(final @NotNull PacketBuffer buffer) {
            return new Disagreeing(buffer.readVarInt());
        }
    }

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting();
        }
    }

    record FarewellCodec() implements Codec<Farewell> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Farewell value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Farewell decode(final @NotNull PacketBuffer buffer) {
            return new Farewell();
        }
    }

    // Writes part of a body and then gives up, which is the one failure Codec#encode documents as
    // leaving a buffer holding a partial write.
    record HalfWritingCodec() implements Codec<Message> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Message value) {
            buffer.writeVarInt(value.value());
            throw new IllegalStateException("This codec refuses to finish what it started.");
        }

        @Override
        public @NotNull Message decode(final @NotNull PacketBuffer buffer) {
            return new Message(buffer.readVarInt());
        }
    }

    static final class Recording implements Recorder {

        final List<Packet<Recorder>> received = new ArrayList<>();

        @Override
        public void onPacket(final Packet<Recorder> packet) {
            this.received.add(packet);
        }
    }

    // What the encode path must not look like: an id resolved out of a map keyed by packet class,
    // which is the shape the reverse half of the table exists to avoid.
    static final class EncodeCallsAMapPerPacketFixture {

        private final Map<Class<?>, Integer> idsByClass = new HashMap<>();

        int encode(final Packet<?> packet) {
            return this.idsByClass.get(packet.getClass());
        }
    }

    // What a scan of this test's own predicate has to catch even though PacketEncoder cannot produce
    // it today: an encode() that calls Protocol.allowsTransition per packet, the same shape
    // PacketDispatcherTest's own fixture exercises against Protocol.policy.
    static final class EncodeCallsProtocolAllowsTransitionPerPacketFixture {

        private Protocol protocol;

        private PhaseId phase;

        boolean encode(final Packet<?> packet) {
            return this.protocol.allowsTransition(this.phase, this.phase);
        }
    }

    // What the scan must not report: the same map, consulted once when a phase is entered. A scan
    // that could not tell the two apart passed a dispatcher with a real Map.get inside its own
    // per-packet method.
    static final class PhaseEntryLooksUpAMapFixture {

        private final Map<PhaseId, Integer> indexes = new HashMap<>();

        private int phaseIndex;

        void enterPhase(final PhaseId phase) {
            this.phaseIndex = this.indexes.get(phase);
        }

        int encode(final Packet<?> packet) {
            return this.phaseIndex;
        }
    }

    // Holds a map, names it in its class file, and never calls into it from encode: what separates
    // an instruction scan from a scan for a name that appears somewhere in the constant pool.
    static final class EncodeTouchesNoMapButTheClassHoldsOneFixture {

        private final Map<Class<?>, Integer> unused = new HashMap<>();

        int encode(final Packet<?> packet) {
            return packet.hashCode();
        }
    }

    // What an instruction scan misses if it only ever looks at InvokeInstruction: encode() itself
    // contains nothing but an invokedynamic call site, because javac compiles the lambda's body into
    // a private synthetic method of its own, and the real Map.get sits there rather than in encode().
    static final class EncodeHidesAMapLookupInsideALambdaFixture {

        private final Map<Class<?>, Integer> idsByClass = new HashMap<>();

        int encode(final Packet<?> packet) {
            final Supplier<Integer> lookup = () -> this.idsByClass.get(packet.getClass());
            final Integer found = lookup.get();
            return found == null ? -1 : found;
        }
    }

    private static final class CountingAllocator extends AbstractByteBufAllocator {

        private final List<ByteBuf> handedOut = new ArrayList<>();

        private CountingAllocator() {
            super(false);
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            return record(UnpooledByteBufAllocator.DEFAULT.heapBuffer(initialCapacity, maxCapacity));
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            return record(toLeakAwareBuffer(
                    new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity)));
        }

        // A lie about pooling, and the only one: it is what routes ioBuffer() to newDirectBuffer on
        // every JVM rather than only on those with unsafe, which is what keeps the buffer these
        // tests watch a leak-aware one wherever they run.
        @Override
        public boolean isDirectBufferPooled() {
            return true;
        }

        private ByteBuf record(final ByteBuf buffer) {
            this.handedOut.add(buffer);
            return buffer;
        }
    }
}
