package de.splatgames.aether.connex.core;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.fail;

class TransitionMatrixTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId CLOSING = PhaseId.of("closing");

    private static final String AC3004 = "AC3004";

    private static final int HELLO_ID = 0x00;

    private static final int MARKER_ID = 0x01;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<MarkerHandshake> MARKER_HANDSHAKE_CODEC = new MarkerCodec<>(MarkerHandshake::new);

    private static final Codec<MarkerLogin> MARKER_LOGIN_CODEC = new MarkerCodec<>(MarkerLogin::new);

    private static final Codec<MarkerPlay> MARKER_PLAY_CODEC = new MarkerCodec<>(MarkerPlay::new);

    private static final Codec<MarkerClosing> MARKER_CLOSING_CODEC = new MarkerCodec<>(MarkerClosing::new);

    @Test
    void everyOrderedPairOfDeclaredPhasesOnAnUnprotectedChannelEndsAsTheDecisionTableRecords()
            throws Exception {
        final Map<String, Outcome> table = theUnprotectedDecisionTable();

        final Map<String, Observation> observed = walkTheMatrix(false);

        assertThat(observed.keySet())
                .as("the grid walked is the square of the phases the protocol declares and the "
                        + "table beside it is written by hand, so a phase added to the fixture "
                        + "widens the grid and leaves the table short")
                .containsExactlyInAnyOrderElementsOf(table.keySet());
        for (final Map.Entry<String, Observation> cell : observed.entrySet()) {
            assertTheCellEndedAsRecorded(cell.getKey() + " on an unprotected channel",
                    cell.getValue(), table.get(cell.getKey()));
        }
    }

    @Test
    void everyOrderedPairOfDeclaredPhasesOnAProtectedChannelEndsAsTheDecisionTableRecords()
            throws Exception {
        final Map<String, Outcome> table = theProtectedDecisionTable();

        final Map<String, Observation> observed = walkTheMatrix(true);

        assertThat(observed.keySet())
                .as("the grid walked is the square of the phases the protocol declares and the "
                        + "table beside it is written by hand, so a phase added to the fixture "
                        + "widens the grid and leaves the table short")
                .containsExactlyInAnyOrderElementsOf(table.keySet());
        for (final Map.Entry<String, Observation> cell : observed.entrySet()) {
            assertTheCellEndedAsRecorded(cell.getKey() + " on a protected channel",
                    cell.getValue(), table.get(cell.getKey()));
        }
    }

    @Test
    void theDecisionTablesRecordAnOutcomeForEveryCellOfEveryRowTheProtocolDeclares() {
        final Protocol protocol = matrixProtocol();
        final List<String> cells = new ArrayList<>();
        for (final PhaseId from : protocol.phases()) {
            for (final PhaseId to : protocol.phases()) {
                cells.add(cell(from, to));
            }
        }

        assertThat(theUnprotectedDecisionTable().keySet())
                .as("a phase added to the fixture puts a whole new row and a new column in this "
                        + "grid and nothing at all in the table, so the matrix cannot be widened "
                        + "without deciding what every one of the new cells must do")
                .containsExactlyInAnyOrderElementsOf(cells);
        assertThat(theProtectedDecisionTable().keySet())
                .as("and the same holds of the protected half, which is a second decision per cell "
                        + "rather than a repetition of the first")
                .containsExactlyInAnyOrderElementsOf(cells);
    }

    @Test
    void everyOrderedPairIsGenuinelyAttemptedOnceTheChannelIsProtected() throws Exception {
        final Map<String, Observation> observed = walkTheMatrix(true);

        assertThat(observed.values())
                .as("every row can be stood in once the channel is protected, so on that half every "
                        + "ordered pair the walk actually produced is a transition genuinely "
                        + "attempted rather than one an unreachable origin excused from being "
                        + "attempted at all - checked against the walk itself rather than against "
                        + "the hand-written table beside it, which could claim the same thing while "
                        + "the walk quietly disagreed")
                .allMatch(Observation::originReached);
    }

    @Test
    void allFourOutcomesActuallyOccurOnTheWalkOfAnUnprotectedChannel() throws Exception {
        final Map<String, Observation> observed = walkTheMatrix(false);

        assertThat(observed.values())
                .as("the walk itself reaches an entered cell, not only the table beside it")
                .anyMatch(observation -> observation.originReached() && observation.thrown() == null);
        assertThat(observed.values())
                .as("the walk itself reaches an undeclared-transition refusal")
                .anyMatch(observation -> observation.originReached()
                        && observation.thrown() != null
                        && !(observation.thrown() instanceof PhaseBoundaryRefusedException));
        assertThat(observed.values())
                .as("the walk itself reaches a coded phase-boundary refusal")
                .anyMatch(observation -> observation.originReached()
                        && observation.thrown() instanceof PhaseBoundaryRefusedException);
        assertThat(observed.values())
                .as("the walk itself reaches a row whose own origin could not be entered at all")
                .anyMatch(observation -> !observation.originReached());
    }

    @Test
    void originRefusedRowsOnAnUnprotectedChannelAreExactlyTheEncryptedPhases() throws Exception {
        final Protocol protocol = matrixProtocol();
        final Map<String, Observation> observed = walkTheMatrix(false);

        final Set<PhaseId> originsNeverReached = new HashSet<>();
        for (final Observation observation : observed.values()) {
            if (!observation.originReached()) {
                originsNeverReached.add(observation.from());
            }
        }
        final Set<PhaseId> encryptedPhases = new HashSet<>();
        for (final PhaseId phase : protocol.phases()) {
            if (protocol.securityLevel(phase).isAtLeast(SecurityLevel.ENCRYPTED)) {
                encryptedPhases.add(phase);
            }
        }

        assertThat(originsNeverReached)
                .as("a row is filed as origin-refused only because its own phase requires a "
                        + "protected channel this walk never gave it - never because the walk merely "
                        + "gave up somewhere on the way, and never because of a route search that "
                        + "grows an unbounded number of unattempted rows silently as phases are added")
                .containsExactlyInAnyOrderElementsOf(encryptedPhases);
    }

    @Test
    void theFixtureDeclaresPlaintextAndEncryptedPhasesSoOneMatrixReachesBothKindsOfRefusal() {
        final Protocol protocol = matrixProtocol();
        final List<PhaseId> encrypted = new ArrayList<>();
        for (final PhaseId phase : protocol.phases()) {
            if (protocol.securityLevel(phase).isAtLeast(SecurityLevel.ENCRYPTED)) {
                encrypted.add(phase);
            }
        }

        assertThat(protocol.phases()).containsExactlyInAnyOrder(HANDSHAKE, LOGIN, PLAY, CLOSING);
        assertThat(encrypted)
                .as("a matrix over phases that all require the same of the channel could never "
                        + "produce the coded refusal, and the tables above would be asserting one "
                        + "refusal kind while claiming to tell two apart")
                .containsExactlyInAnyOrder(PLAY, CLOSING);
        assertThat(protocol.initialPhase()).isEqualTo(HANDSHAKE);
        assertThat(protocol.securityLevel(HANDSHAKE)).isEqualTo(SecurityLevel.PLAINTEXT);
    }

    // Recorded rather than proven against the mechanism itself: routeTo below walks only declared
    // transitions and never asks protocol.securityLevel(PhaseId) at all, which is sound only because
    // a definition whose every transition lowers the security level it hands a connection is refused
    // when the protocol is built, as AC1018 - PacketRegistry's own TRANSITION_LOWERS_SECURITY_LEVEL.
    // That invariant is what lets a route search ignore levels entirely and still never hand this
    // walk a path that quietly drops a connection back to plaintext mid-route; it is not proven here,
    // only pinned against this fixture, because AC1018 is enforced at PacketRegistry.build() and not
    // by anything this module can call directly.
    @Test
    void everyDeclaredTransitionInTheFixtureHoldsOrRaisesTheSecurityLevelNeverLowersIt() {
        final Protocol protocol = matrixProtocol();
        for (final PhaseId from : protocol.phases()) {
            for (final PhaseId to : protocol.phases()) {
                if (!protocol.allowsTransition(from, to)) {
                    continue;
                }
                final boolean fromIsEncrypted = protocol.securityLevel(from).isAtLeast(SecurityLevel.ENCRYPTED);
                final boolean toIsEncrypted = protocol.securityLevel(to).isAtLeast(SecurityLevel.ENCRYPTED);
                assertThat(fromIsEncrypted && !toIsEncrypted)
                        .as("declareTransition(" + from.name() + ", " + to.name() + ") would lower the "
                                + "security level a connection has already reached, which AC1018 refuses "
                                + "at build time - and which routeTo's own BFS below relies on never "
                                + "seeing, since it never asks protocol.securityLevel(PhaseId) itself")
                        .isFalse();
            }
        }
    }

    @Test
    void theTwoRefusalsAreDistinguishedByTypeRatherThanByReadingTheirMessages() throws Exception {
        final Map<String, Observation> observed = walkTheMatrix(false);
        final Throwable undeclared = observed.get(cell(HANDSHAKE, CLOSING)).thrown();
        final Throwable unprotected = observed.get(cell(HANDSHAKE, PLAY)).thrown();

        assertThat(undeclared)
                .as("closing requires an encrypted channel this connection has not got, and the "
                        + "refusal is still the undeclared-transition one, because the transition "
                        + "is checked before the channel is")
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(PhaseBoundaryRefusedException.class);
        assertThat(unprotected)
                .as("while the declared route into an equally encrypted phase reaches the gate and "
                        + "is refused by the coded type")
                .isInstanceOf(PhaseBoundaryRefusedException.class);
        assertThat(((PhaseBoundaryRefusedException) unprotected).code().id())
                .isEqualTo(AC3004);
    }

    private static void assertTheCellEndedAsRecorded(final @NotNull String cell,
                                                     final @NotNull Observation observed,
                                                     final @Nullable Outcome expected) {
        assertThat(expected)
                .as("the table records no outcome for " + cell)
                .isNotNull();
        switch (expected) {
            case ENTERED -> {
                assertThat(observed.originReached())
                        .as(cell + "'s own route - the sequence of declared transitions this walk "
                                + "takes from the protocol's initial phase to \"" + observed.from().name()
                                + "\" - has to succeed before this cell's own transition can be "
                                + "attempted at all")
                        .isTrue();
                assertThat(observed.thrown())
                        .as(cell + " is declared, and the phase it enters asks nothing of the "
                                + "channel that this connection does not already have")
                        .isNull();
                assertThat(observed.phaseAfter())
                        .as(cell + " leaves the connection in the phase it entered")
                        .isEqualTo(observed.to());
                if (observed.dispatcherEnteredTo() != null) {
                    assertThat(observed.dispatcherEnteredTo())
                            .as(cell + " also moved the dispatcher's own copy of the phase - the one "
                                    + "the next inbound frame is decoded against - into "
                                    + observed.to().name() + ", proven by decoding a frame carrying an "
                                    + "id registered only there")
                            .isTrue();
                }
                assertThat(observed.encoderEnteredTo())
                        .as(cell + " also moved the encoder's own copy of the phase - the one the "
                                + "next outbound packet is encoded against - into " + observed.to().name()
                                + ", proven by sending a packet registered only there")
                        .isTrue();
            }
            case REFUSED_UNCODED_ILLEGAL_ARGUMENT -> {
                assertThat(observed.originReached())
                        .as(cell + "'s own route into \"" + observed.from().name() + "\" has to "
                                + "succeed before this cell's own refused transition can be attempted")
                        .isTrue();
                assertThat(observed.thrown())
                        .as(cell + " is a transition the definition never declared; that refusal "
                                + "carries no diagnostic code by design, so its exact type is the "
                                + "whole of what tells it apart from the encryption refusal")
                        .isExactlyInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("declares none from \"" + observed.from().name()
                                + "\" to \"" + observed.to().name() + "\"");
                assertThat(observed.phaseAfter())
                        .as(cell + " leaves the connection in the phase it was refused from")
                        .isEqualTo(observed.from());
                if (observed.dispatcherEnteredTo() != null) {
                    assertThat(observed.dispatcherEnteredTo())
                            .as(cell + "'s dispatcher copy of the phase moved into " + observed.to().name()
                                    + " only if that is also where it already stood, since the refused "
                                    + "transition must not have moved it there")
                            .isEqualTo(observed.from().equals(observed.to()));
                }
                assertThat(observed.encoderEnteredTo())
                        .as(cell + "'s encoder copy of the phase moved into " + observed.to().name()
                                + " only if that is also where it already stood, for the same reason")
                        .isEqualTo(observed.from().equals(observed.to()));
            }
            case REFUSED_AC3004_PHASE_BOUNDARY -> {
                assertThat(observed.originReached())
                        .as(cell + "'s own route into \"" + observed.from().name() + "\" has to "
                                + "succeed before this cell's own refused transition can be attempted")
                        .isTrue();
                assertThat(observed.thrown())
                        .as(cell + " is declared, and is refused because the phase it enters "
                                + "requires an encrypted channel this connection has not got")
                        .isInstanceOf(PhaseBoundaryRefusedException.class)
                        .hasMessageContaining(AC3004)
                        .hasMessageContaining(observed.to().name());
                assertThat(((PhaseBoundaryRefusedException) observed.thrown()).code())
                        .as(cell + " carries the code as a value a caller can switch on rather "
                                + "than only as text in a message")
                        .isEqualTo(Diagnostics.PHASE_REQUIRES_A_PROTECTED_CHANNEL);
                assertThat(observed.phaseAfter())
                        .as(cell + " leaves the connection in the phase it was refused from, so no "
                                + "packet of the phase it was entering is read or written in the clear")
                        .isEqualTo(observed.from());
                if (observed.dispatcherEnteredTo() != null) {
                    assertThat(observed.dispatcherEnteredTo())
                            .as(cell + "'s dispatcher copy - the one the next inbound frame is decoded "
                                    + "against - must not have moved into " + observed.to().name()
                                    + " either, or a packet of that phase would be read in the clear on "
                                    + "a channel this refusal just said had none")
                            .isEqualTo(observed.from().equals(observed.to()));
                }
                assertThat(observed.encoderEnteredTo())
                        .as(cell + "'s encoder copy - the one the next outbound packet is encoded "
                                + "against - must not have moved into " + observed.to().name()
                                + " either, for the same reason")
                        .isEqualTo(observed.from().equals(observed.to()));
            }
            case ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY -> {
                assertThat(observed.originReached())
                        .as(cell + " starts in a phase requiring an encrypted channel, and this "
                                + "connection has none, so the row cannot be entered to be walked")
                        .isFalse();
                assertThat(observed.thrown())
                        .as(cell + " is refused on the way into its own starting phase, by the "
                                + "same coded type the gate refuses any other route with")
                        .isInstanceOf(PhaseBoundaryRefusedException.class)
                        .hasMessageContaining(AC3004);
                assertThat(((PhaseBoundaryRefusedException) observed.thrown()).code())
                        .isEqualTo(Diagnostics.PHASE_REQUIRES_A_PROTECTED_CHANNEL);
                assertThat(observed.phaseAfter())
                        .as(cell + " never leaves the connection standing in the phase it was "
                                + "refused entry to")
                        .isNotEqualTo(observed.from());
                // observed.from() itself is not necessarily named in the message: the fixture's own
                // "closing" is reachable only through "play" (no direct transition is declared into
                // it), so a route into "closing" is refused on entering "play" first and the message
                // names "play" rather than "closing" - the row is still correctly filed as
                // origin-refused (proven above and, in aggregate, by
                // originRefusedRowsOnAnUnprotectedChannelAreExactlyTheEncryptedPhases), but naming
                // observed.from() here would be a false demand this fixture's own graph cannot meet.
                // What can be checked without lying about the graph is that the phase actually named
                // is the one this walk actually stopped on.
                assertThat(observed.blockedAt()).isNotNull();
                assertThat(observed.thrown().getMessage())
                        .as(cell + " names the phase its route actually failed to enter, "
                                + observed.blockedAt().name() + ", rather than a phase nobody tried "
                                + "to reach")
                        .contains(observed.blockedAt().name());
            }
            default -> fail("Unhandled outcome " + expected + " recorded for " + cell + ".");
        }
    }

    private static @NotNull Map<String, Observation> walkTheMatrix(final boolean protectTheChannel)
            throws Exception {
        final Protocol protocol = matrixProtocol();
        final Map<String, Observation> observed = new LinkedHashMap<>();
        for (final PhaseId from : protocol.phases()) {
            final List<PhaseId> route = routeTo(protocol, from);
            for (final PhaseId to : protocol.phases()) {
                final EmbeddedChannel channel = new EmbeddedChannel();
                try {
                    if (protectTheChannel) {
                        channel.pipeline().addFirst(PipelineSlots.userSlot("tls"), tlsHandler());
                    }
                    final Set<PhaseId> delivered = new HashSet<>();
                    final Connection connection = install(protocol, channel, delivered);
                    final RouteAttempt routeAttempt = walkAlong(connection, route);
                    if (routeAttempt.reachedOrigin()) {
                        final Throwable thrown = catchThrowable(() -> connection.enterPhase(to));
                        // The dispatcher's own copy is proven by an inbound frame that has to travel
                        // through whatever this cell's channel actually is - and a protected channel's
                        // SslHandler here is a bare handshake nobody ever completes (see this class's
                        // own javadoc on tlsHandler()), which would swallow any plaintext frame this
                        // walk wrote into it whether or not the dispatcher moved. That proof is only
                        // meaningful on the unprotected walk, where the frame reaches the decoder
                        // directly; on the protected walk it stays null and is not asserted.
                        final Boolean dispatcherEnteredTo = protectTheChannel
                                ? null
                                : dispatcherEnteredPhase(channel, to, delivered);
                        final boolean encoderEnteredTo = encoderAcceptsMarkerFor(connection, to);
                        observed.put(cell(from, to), new Observation(from, to, true, thrown,
                                connection.phase(), dispatcherEnteredTo, encoderEnteredTo, null));
                    } else {
                        observed.put(cell(from, to),
                                new Observation(from, to, false, routeAttempt.thrown(), connection.phase(),
                                        null, false, routeAttempt.blockedAt()));
                    }
                } finally {
                    channel.finishAndReleaseAll();
                }
            }
        }
        return observed;
    }

    private static @NotNull RouteAttempt walkAlong(final @NotNull Connection connection,
                                                    final @NotNull List<PhaseId> route) {
        for (final PhaseId step : route) {
            final Throwable thrown = catchThrowable(() -> connection.enterPhase(step));
            if (thrown != null) {
                return new RouteAttempt(false, step, thrown);
            }
        }
        return new RouteAttempt(true, null, null);
    }

    /**
     * Writes an inbound frame carrying the id registered only in {@code phase}'s own fixture
     * registration and reports whether that phase's marker was the one actually delivered.
     *
     * <p>This reads {@link de.splatgames.aether.connex.core.internal.PacketDispatcher}'s own copy of
     * the phase - the one the next inbound frame is decoded against - rather than
     * {@link Connection#phase()}, which is the last of the three copies {@code PhaseSwitch} writes
     * and the only one this class can otherwise see at all.
     */
    private static boolean dispatcherEnteredPhase(final @NotNull EmbeddedChannel channel,
                                                  final @NotNull PhaseId phase,
                                                  final @NotNull Set<PhaseId> delivered) {
        delivered.clear();
        channel.writeInbound(markerFrame(channel));
        return delivered.contains(phase);
    }

    private static @NotNull ByteBuf markerFrame(final @NotNull EmbeddedChannel channel) {
        final ByteBuf idOnly = channel.alloc().buffer();
        PacketBuffer.wrapping(idOnly).writeVarInt(MARKER_ID);
        final int length = idOnly.readableBytes();
        final ByteBuf frame = channel.alloc().buffer();
        PacketBuffer.wrapping(frame).writeVarInt(length);
        frame.writeBytes(idOnly);
        idOnly.release();
        return frame;
    }

    /**
     * Sends the packet registered only in {@code phase}'s own fixture registration and reports
     * whether the encoder accepted it without refusing it.
     *
     * <p>This reads {@link de.splatgames.aether.connex.core.internal.PacketEncoder}'s own copy of the
     * phase - the one the next outbound packet is encoded against - rather than
     * {@link Connection#phase()}.
     */
    private static boolean encoderAcceptsMarkerFor(final @NotNull Connection connection,
                                                    final @NotNull PhaseId phase) {
        return catchThrowable(() -> connection.send(markerPacket(phase))) == null;
    }

    private static @NotNull Packet<MarkerListener> markerPacket(final @NotNull PhaseId phase) {
        if (phase.equals(HANDSHAKE)) {
            return new MarkerHandshake();
        }
        if (phase.equals(LOGIN)) {
            return new MarkerLogin();
        }
        if (phase.equals(PLAY)) {
            return new MarkerPlay();
        }
        if (phase.equals(CLOSING)) {
            return new MarkerClosing();
        }
        throw new IllegalStateException(
                "No marker packet is fixture-registered for phase \"" + phase.name() + "\".");
    }

    // The route into a row is searched over the transitions the protocol declares rather than
    // written down beside the phases, so a phase added to the fixture is walked to without anyone
    // remembering to say how it is reached. It never asks protocol.securityLevel(PhaseId) at all -
    // everyDeclaredTransitionInTheFixtureHoldsOrRaisesTheSecurityLevelNeverLowersIt above is what
    // pins the invariant that makes that sound: a declared transition never steps down in security
    // level, so a route built from declared transitions alone can never hand this walk a path that
    // quietly re-enters plaintext after the channel was protected.
    private static @NotNull List<PhaseId> routeTo(final @NotNull Protocol protocol,
                                                  final @NotNull PhaseId target) {
        final PhaseId start = protocol.initialPhase();
        if (target.equals(start)) {
            return List.of();
        }
        final Map<PhaseId, PhaseId> arrivedFrom = new HashMap<>();
        final Set<PhaseId> seen = new HashSet<>();
        final Deque<PhaseId> pending = new ArrayDeque<>();
        seen.add(start);
        pending.addLast(start);
        while (!pending.isEmpty()) {
            final PhaseId current = pending.removeFirst();
            for (final PhaseId next : protocol.phases()) {
                if (seen.contains(next) || !protocol.allowsTransition(current, next)) {
                    continue;
                }
                arrivedFrom.put(next, current);
                if (next.equals(target)) {
                    return pathTo(arrivedFrom, start, target);
                }
                seen.add(next);
                pending.addLast(next);
            }
        }
        return fail("The fixture declares phase \"" + target.name() + "\" and no sequence of "
                + "declared transitions reaches it from \"" + start.name() + "\", so no connection "
                + "can stand in it and its row of the matrix cannot be walked.");
    }

    private static @NotNull List<PhaseId> pathTo(final @NotNull Map<PhaseId, PhaseId> arrivedFrom,
                                                 final @NotNull PhaseId start,
                                                 final @NotNull PhaseId target) {
        final List<PhaseId> route = new ArrayList<>();
        PhaseId current = target;
        while (!current.equals(start)) {
            route.add(0, current);
            current = arrivedFrom.get(current);
        }
        return route;
    }

    private static @NotNull Map<String, Outcome> theUnprotectedDecisionTable() {
        final Map<String, Outcome> table = new LinkedHashMap<>();
        table.put("handshake->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("handshake->login", Outcome.ENTERED);
        table.put("handshake->play", Outcome.REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("handshake->closing", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->login", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->play", Outcome.REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("login->closing", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("play->handshake", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("play->login", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("play->play", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("play->closing", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("closing->handshake", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("closing->login", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("closing->play", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        table.put("closing->closing", Outcome.ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY);
        return table;
    }

    private static @NotNull Map<String, Outcome> theProtectedDecisionTable() {
        final Map<String, Outcome> table = new LinkedHashMap<>();
        table.put("handshake->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("handshake->login", Outcome.ENTERED);
        table.put("handshake->play", Outcome.ENTERED);
        table.put("handshake->closing", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->login", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("login->play", Outcome.ENTERED);
        table.put("login->closing", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("play->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("play->login", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("play->play", Outcome.ENTERED);
        table.put("play->closing", Outcome.ENTERED);
        table.put("closing->handshake", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("closing->login", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("closing->play", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        table.put("closing->closing", Outcome.REFUSED_UNCODED_ILLEGAL_ARGUMENT);
        return table;
    }

    private static @NotNull String cell(final @NotNull PhaseId from, final @NotNull PhaseId to) {
        return from.name() + "->" + to.name();
    }

    private static @NotNull Connection install(final @NotNull Protocol protocol,
                                               final @NotNull EmbeddedChannel channel,
                                               final @NotNull Set<PhaseId> delivered) {
        return ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> new Recorder(delivered));
    }

    // A client engine from the platform's own default context: what the gate reads is that a handler
    // of this type sits ahead of the frame decoder, never anything about the handshake it is running,
    // and this module cannot reach the encryption stage that would stand a real one up.
    private static @NotNull SslHandler tlsHandler() throws Exception {
        final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
        engine.setUseClientMode(true);
        return new SslHandler(engine);
    }

    // Every declared phase carries an id, MARKER_ID, registered under a phase-specific class and
    // under no other phase at all - HANDSHAKE's own registration is MarkerHandshake, LOGIN's is
    // MarkerLogin, and so on. That is what lets a marker frame or a marker send tell which phase the
    // dispatcher's or the encoder's own copy is actually in: the same id decodes to a different class
    // depending on which phase's table answers it, and a class registered nowhere but its own phase
    // cannot be sent successfully from any other. Each marker is registered in both directions so it
    // can prove either copy: TO_ACCEPTOR is what PacketDispatcher (built to read TO_ACCEPTOR here)
    // resolves an inbound frame against, and TO_INITIATOR is what PacketEncoder (built to write the
    // opposite direction) resolves an outbound send against.
    private static @NotNull Protocol matrixProtocol() {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(CLOSING, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, LOGIN)
                .declareTransition(HANDSHAKE, PLAY)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, PLAY)
                .declareTransition(PLAY, CLOSING)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, MARKER_ID,
                        MarkerHandshake.class, MarkerListener.class, MARKER_HANDSHAKE_CODEC)
                .register(HANDSHAKE, PacketDirection.TO_INITIATOR, MARKER_ID,
                        MarkerHandshake.class, MarkerListener.class, MARKER_HANDSHAKE_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, MARKER_ID,
                        MarkerLogin.class, MarkerListener.class, MARKER_LOGIN_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, MARKER_ID,
                        MarkerLogin.class, MarkerListener.class, MARKER_LOGIN_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MARKER_ID,
                        MarkerPlay.class, MarkerListener.class, MARKER_PLAY_CODEC)
                .register(PLAY, PacketDirection.TO_INITIATOR, MARKER_ID,
                        MarkerPlay.class, MarkerListener.class, MARKER_PLAY_CODEC)
                .register(CLOSING, PacketDirection.TO_ACCEPTOR, MARKER_ID,
                        MarkerClosing.class, MarkerListener.class, MARKER_CLOSING_CODEC)
                .register(CLOSING, PacketDirection.TO_INITIATOR, MARKER_ID,
                        MarkerClosing.class, MarkerListener.class, MARKER_CLOSING_CODEC)
                .build();
    }

    private enum Outcome {

        ENTERED,

        REFUSED_UNCODED_ILLEGAL_ARGUMENT,

        REFUSED_AC3004_PHASE_BOUNDARY,

        ORIGIN_REFUSED_AC3004_PHASE_BOUNDARY
    }

    /**
     * What a route walk found on the way into one row's own starting phase.
     *
     * @param reachedOrigin whether every declared transition on the route succeeded
     * @param blockedAt     the phase the route was trying to enter when it failed, or {@code null}
     *                      if it never failed
     * @param thrown        what the failing attempt threw, or {@code null} if it never failed
     */
    private record RouteAttempt(boolean reachedOrigin,
                                @Nullable PhaseId blockedAt,
                                @Nullable Throwable thrown) {
    }

    /**
     * One cell of the matrix, as this walk actually observed it.
     *
     * @param from               the phase the row starts in
     * @param to                 the phase the column names
     * @param originReached      whether the route into {@code from} succeeded
     * @param thrown             what the cell's own attempt threw - the route's own failure when
     *                           {@code originReached} is {@code false}, the final transition's own
     *                           failure otherwise, or {@code null} if the transition was entered
     * @param phaseAfter         {@link Connection#phase()} once this cell's attempt is over - the
     *                           last of {@code PhaseSwitch}'s three copies
     * @param dispatcherEnteredTo whether the dispatcher's own copy of the phase - proven by decoding
     *                           a frame carrying an id registered only in {@code to} - stood in
     *                           {@code to} once this cell's attempt was over; {@code null} when
     *                           {@code originReached} is {@code false}, and also on the protected
     *                           walk, where the {@code SslHandler} standing in for a real handover -
     *                           see {@link #tlsHandler()} - never completes a handshake and so never
     *                           lets a plaintext frame this walk wrote reach the frame decoder at all
     * @param encoderEnteredTo   the same proof for the encoder's own copy of the phase, by sending a
     *                           packet registered only in {@code to}; unlike the dispatcher's copy
     *                           this is read before anything reaches the pipeline, so it holds on
     *                           both walks
     * @param blockedAt          the phase the route into {@code from} was trying to enter when it
     *                           failed, or {@code null} when {@code originReached} is {@code true}
     */
    private record Observation(@NotNull PhaseId from,
                               @NotNull PhaseId to,
                               boolean originReached,
                               @Nullable Throwable thrown,
                               @NotNull PhaseId phaseAfter,
                               @Nullable Boolean dispatcherEnteredTo,
                               boolean encoderEnteredTo,
                               @Nullable PhaseId blockedAt) {
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface MarkerListener extends PacketListener {

        void onMarker(@NotNull PhaseId phase);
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

    record MarkerHandshake() implements Packet<MarkerListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull MarkerListener listener) {
            listener.onMarker(HANDSHAKE);
        }
    }

    record MarkerLogin() implements Packet<MarkerListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull MarkerListener listener) {
            listener.onMarker(LOGIN);
        }
    }

    record MarkerPlay() implements Packet<MarkerListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull MarkerListener listener) {
            listener.onMarker(PLAY);
        }
    }

    record MarkerClosing() implements Packet<MarkerListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull MarkerListener listener) {
            listener.onMarker(CLOSING);
        }
    }

    static final class HelloCodec implements Codec<Hello> {

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            buffer.writeString(value.name());
        }
    }

    // One reusable codec for every marker: none of them carries a field, so there is nothing to read
    // or write, and what distinguishes one marker from another is the class the fixture registered
    // it under rather than anything in its bytes.
    static final class MarkerCodec<T extends Packet<MarkerListener>> implements Codec<T> {

        private final Supplier<T> factory;

        MarkerCodec(final @NotNull Supplier<T> factory) {
            this.factory = factory;
        }

        @Override
        public @NotNull T decode(final @NotNull PacketBuffer buffer) {
            return this.factory.get();
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
        }
    }

    static final class Recorder implements HelloListener, MarkerListener {

        private final Set<PhaseId> delivered;

        Recorder(final @NotNull Set<PhaseId> delivered) {
            this.delivered = delivered;
        }

        @Override
        public void onHello(final Hello packet) {
        }

        @Override
        public void onMarker(final @NotNull PhaseId phase) {
            this.delivered.add(phase);
        }
    }
}
