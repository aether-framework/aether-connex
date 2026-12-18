package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RejectionReporterTest {

    // The process-wide budget is one window shared by the whole JVM, so a test that floods it has
    // to reset it before running and restore the real clock after - otherwise a fast run of this
    // class could spend one test's tokens out of another's window, and a slow run could let the real
    // clock roll a window over mid-assertion.
    @BeforeEach
    void resetTheProcessWideBudget() {
        RejectionReporter.resetProcessWideBudgetForTests();
    }

    @AfterEach
    void restoreTheRealClock() {
        RejectionReporter.clock = System::nanoTime;
        RejectionReporter.resetProcessWideBudgetForTests();
    }

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId COMBAT = PhaseId.of("combat");

    private static final int PING_ID = 0x00;

    private static final int REGISTERED_IN_ANOTHER_PHASE = 0x02;

    private static final int REGISTERED_IN_THE_OTHER_DIRECTION = 0x03;

    private static final int REGISTERED_IN_TWO_PHASES = 0x04;

    private static final int REGISTERED_NOWHERE = 0x2A;

    private static final String CLOSE = "close";

    private static final String DROP = "drop";

    private static final String CUSTOM = "custom";

    private static final int A_FLOOD = 1000;

    @Test
    void theLineNamesThePhaseAndDirectionAnotherPhaseRegistersTheIdIn() {
        final List<String> lines = linesFromOneRefusalOf(DROP, REGISTERED_IN_ANOTHER_PHASE);

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("the id sitting in the phase next door is what turns a mystery into an obvious "
                        + "mistake, so the line has to name that phase and the direction it is "
                        + "registered in")
                .contains("That id is registered in phase \"play\" reading TO_ACCEPTOR.");
    }

    @Test
    void theLineNamesTheArrivalPhaseAgainWhenTheIdIsRegisteredThereInTheOtherDirection() {
        final List<String> lines = linesFromOneRefusalOf(DROP, REGISTERED_IN_THE_OTHER_DIRECTION);

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("the lookup that failed proved only that this phase and this direction register "
                        + "nothing, so a scan that dropped the arrival phase by name would throw "
                        + "away the likeliest real mistake of all")
                .contains("That id is registered in phase \"login\" reading TO_INITIATOR.");
    }

    @Test
    void theLineSaysTheIdIsRegisteredNowhereRatherThanTrailingOffIntoAnEmptyList() {
        final List<String> lines = linesFromOneRefusalOf(DROP, REGISTERED_NOWHERE);

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("an id no phase registers reads as a sentence saying so, not as the same "
                        + "sentence with nothing after it")
                .contains("That id is registered in no phase of this protocol, in either direction.");
    }

    @Test
    void theLineListsEveryRegistrationSeparatedByCommaWhenTheIdIsRegisteredInMoreThanOnePlace() {
        // Every id in the other fixtures is registered exactly once, so the ", phase \"" separator
        // and the multi-entry termination this method covers never run there. This id is registered
        // under LOGIN and PLAY, both reading TO_ACCEPTOR, and refused in a third phase that shares
        // neither registration - registrations() is documented as canonically ordered, so the line's
        // shape is deterministic.
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(COMBAT, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, COMBAT)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, REGISTERED_IN_TWO_PHASES,
                        Ping.class, PingListener.class, new PingCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, REGISTERED_IN_TWO_PHASES,
                        Ping.class, PingListener.class, new PingCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Recorder recorder = new Recorder();
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = recorder;
        listeners[table.phaseIndex(PLAY)] = recorder;
        listeners[table.phaseIndex(COMBAT)] = recorder;
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        dispatcher.enterPhase(COMBAT);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);

        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            try {
                channel.pipeline().fireChannelRead(frame(REGISTERED_IN_TWO_PHASES));
            } finally {
                swallowRecordedFailure(channel);
                channel.finishAndReleaseAll();
            }
            lines = logs.messages();
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("both registrations are named, joined by the plural separator rather than only "
                        + "the first one winning")
                .contains("That id is registered in phase \"login\" reading TO_ACCEPTOR, phase "
                        + "\"play\" reading TO_ACCEPTOR.");
    }

    @ParameterizedTest
    @ValueSource(strings = {CLOSE, DROP, CUSTOM})
    void theLineNamesTheIdThePhaseTheDirectionAndThePolicyThatApplied(final String policyName) {
        final List<String> lines = linesFromOneRefusalOf(policyName, REGISTERED_NOWHERE);

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .contains("Packet id 42")
                .contains("phase \"login\"")
                .contains("reading TO_ACCEPTOR")
                .contains("answers an unexpected packet with " + policyName);
    }

    @Test
    void theLineIsWrittenThroughTheFacadeOnTheReportersOwnLoggerAtTrace() {
        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, 1);
            lines = logs.lines();
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().loggerName())
                .as("an operator turns up one logger to get these lines, and it is the one named "
                        + "after the class that writes them")
                .isEqualTo(RejectionReporter.class.getName());
        assertThat(lines.getFirst().level())
                .as("TRACE is the one level no mainstream binding enables out of its own default "
                        + "configuration, which is what keeps a path the peer drives off by default")
                .isEqualTo(Level.TRACE);
    }

    @Test
    void nothingIsWrittenWhenTheLevelIsTurnedUpNoFurtherThanDebug() {
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.DEBUG)) {
            refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, A_FLOOD);
            written = logs.written();
        }

        assertThat(written)
                .as("a thousand refusals at a level this line does not use write nothing at all")
                .isZero();
    }

    @Test
    void aPacketThePhaseRegistersIsDeliveredWithoutALine() {
        final Fixture fixture = fixtureFor(protocolWith(policyOf(DROP)));
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            refuse(fixture, PING_ID, 1);
            written = logs.written();
        } finally {
            fixture.channel().finishAndReleaseAll();
        }

        assertThat(fixture.recorder().calls)
                .as("that id resolves to a codec, so the frame was delivered rather than refused - "
                        + "which is what makes the empty log below a statement about the rejection "
                        + "path and not about a dispatcher that delivered nothing")
                .containsExactly("ping");
        assertThat(written)
                .as("a packet that arrived has nothing to explain")
                .isZero();
    }

    @Test
    void aFloodOfUnexpectedPacketsCostsOneConnectionAFixedNumberOfLinesAndNoMore() {
        final int written;
        final List<String> messages;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, A_FLOOD);
            written = logs.written();
            messages = logs.messages();
        }

        assertThat(written)
                .as("a peer under a dropping policy sends ids nothing registers as fast as the "
                        + "socket allows and the connection never closes, so a line per refusal "
                        + "would be a peer filling a disk on request")
                .isEqualTo(RejectionReporter.REPORTS_PER_CONNECTION);
        assertThat(messages.getLast())
                .as("the silence afterwards is a budget rather than an absence of rejections, and "
                        + "the last line a reader sees has to say which it is")
                .contains("That is the last of the " + RejectionReporter.REPORTS_PER_CONNECTION
                        + " unexpected packets this connection will report");
        assertThat(messages.subList(0, messages.size() - 1))
                .as("and only the last of them says it")
                .noneMatch(message -> message.contains("last of the"));
    }

    @Test
    void eachConnectionIsAllowedItsOwnPerConnectionCountRatherThanSharingOneAllowance() {
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, A_FLOOD);
            refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, A_FLOOD);
            written = logs.written();
        }

        assertThat(written)
                .as("the per-connection count bounds what one connection costs, and two connections "
                        + "that each refuse a thousand packets spend two of those counts rather than "
                        + "one - both comfortably under the process-wide budget, which this test does "
                        + "not exercise")
                .isEqualTo(2 * RejectionReporter.REPORTS_PER_CONNECTION);
    }

    @Test
    void aFloodOfReconnectsCannotOutrunTheProcessWideBudgetHoweverManyDispatchersItSpansEach() {
        // Every dispatcher is a fresh connection with its own full REPORTS_PER_CONNECTION count, so
        // without a process-wide bound, reconnecting is a peer's way of buying more log lines than
        // one connection is ever allowed - the finding this test exists to falsify if it is still
        // possible.
        final int reconnects = (2 * RejectionReporter.LINES_PER_SECOND) / RejectionReporter.REPORTS_PER_CONNECTION;
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            for (int reconnect = 0; reconnect < reconnects; reconnect++) {
                // Each fresh connection tries to refuse enough packets to spend its whole own count.
                refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, RejectionReporter.REPORTS_PER_CONNECTION);
            }
            written = logs.written();
        }

        assertThat(reconnects * RejectionReporter.REPORTS_PER_CONNECTION)
                .as("this many reconnects would, without a process-wide budget, be entitled to more "
                        + "lines than one second's budget allows - which is the whole point of the "
                        + "assertion below")
                .isGreaterThan(RejectionReporter.LINES_PER_SECOND);
        assertThat(written)
                .as("a peer that reconnects gets a fresh per-connection count every time, so only a "
                        + "budget held once for the whole JVM - not one held per dispatcher - can cap "
                        + "what that peer costs an operator's disk")
                .isEqualTo(RejectionReporter.LINES_PER_SECOND);
    }

    @Test
    void theProcessWideBudgetRefillsOnceItsWindowHasPassed() {
        final AtomicLong fakeNanos = new AtomicLong(0L);
        RejectionReporter.clock = fakeNanos::get;
        RejectionReporter.resetProcessWideBudgetForTests();

        final int writtenInTheFirstWindow;
        final int writtenAfterTheWindowRolledOver;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            for (int reconnect = 0; reconnect < 20; reconnect++) {
                refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, RejectionReporter.REPORTS_PER_CONNECTION);
            }
            writtenInTheFirstWindow = logs.written();

            fakeNanos.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(2));
            for (int reconnect = 0; reconnect < 20; reconnect++) {
                refuseOnAFreshConnection(DROP, REGISTERED_NOWHERE, RejectionReporter.REPORTS_PER_CONNECTION);
            }
            writtenAfterTheWindowRolledOver = logs.written() - writtenInTheFirstWindow;
        }

        assertThat(writtenInTheFirstWindow)
                .as("twenty reconnects each spending their whole count is more than one window allows")
                .isEqualTo(RejectionReporter.LINES_PER_SECOND);
        assertThat(writtenAfterTheWindowRolledOver)
                .as("a budget that never refilled would not be a rate at all, only a count with extra "
                        + "steps - the window advancing past its own width is what tells them apart")
                .isEqualTo(RejectionReporter.LINES_PER_SECOND);
    }

    @Test
    void theAllowanceIsSpentOnlyByLinesThatWereActuallyWritten() {
        final Fixture fixture = fixtureFor(protocolWith(policyOf(DROP)));
        final int written;
        try {
            refuse(fixture, REGISTERED_NOWHERE, A_FLOOD);
            try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
                refuse(fixture, REGISTERED_NOWHERE, A_FLOOD);
                written = logs.written();
            }
        } finally {
            fixture.channel().finishAndReleaseAll();
        }

        assertThat(written)
                .as("a thousand refusals nobody was listening to cost nothing, so an operator who "
                        + "turns the level up halfway through a long connection gets the whole "
                        + "allowance rather than the remainder of one spent in silence")
                .isEqualTo(RejectionReporter.REPORTS_PER_CONNECTION);
    }

    @Test
    void aSecondCaptureIsRefusedWhileOneIsStillOpen() {
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            assertThatThrownBy(() -> RecordedLogs.capturing(RejectionReporter.class, Level.TRACE))
                    .as("a capture is process-wide because slf4j binds one provider per JVM, and two "
                            + "tests reading one sink is a failure that would be blamed on the code "
                            + "under test")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("close the one you have")
                    .as("a forgotten close() wedges every later capture in the fork, so the refusal "
                            + "has to name who opened the one still there - not only what it was "
                            + "covering - or the next reader has nothing to go on but the prefix")
                    .hasMessageContaining(RejectionReporterTest.class.getName())
                    .hasMessageContaining("aSecondCaptureIsRefusedWhileOneIsStillOpen");
            assertThat(logs.written())
                    .as("the refusal leaves the open capture recording rather than replacing it")
                    .isZero();
        }
    }

    private static @NotNull List<String> linesFromOneRefusalOf(final @NotNull String policyName,
                                                               final int packetId) {
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            refuseOnAFreshConnection(policyName, packetId, 1);
            return logs.messages();
        }
    }

    private static void refuseOnAFreshConnection(final @NotNull String policyName, final int packetId,
                                                 final int count) {
        final Fixture fixture = fixtureFor(protocolWith(policyOf(policyName)));
        try {
            refuse(fixture, packetId, count);
        } finally {
            swallowRecordedFailure(fixture.channel());
            fixture.channel().finishAndReleaseAll();
        }
    }

    private static void refuse(final @NotNull Fixture fixture, final int packetId, final int count) {
        for (int sent = 0; sent < count; sent++) {
            fixture.channel().pipeline().fireChannelRead(frame(packetId));
        }
    }

    private static @NotNull Protocol protocolWith(final @NotNull UnexpectedPacketPolicy loginPolicy) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(loginPolicy))
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, REGISTERED_IN_THE_OTHER_DIRECTION,
                        Ping.class, PingListener.class, new PingCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, REGISTERED_IN_ANOTHER_PHASE,
                        Ping.class, PingListener.class, new PingCodec())
                .build();
    }

    private static @NotNull UnexpectedPacketPolicy policyOf(final @NotNull String policyName) {
        return switch (policyName) {
            case CLOSE -> UnexpectedPacketPolicy.close();
            case DROP -> UnexpectedPacketPolicy.drop();
            case CUSTOM -> UnexpectedPacketPolicy.custom(context -> {
            });
            default -> throw new IllegalArgumentException("No policy is named " + policyName + ".");
        };
    }

    private static @NotNull Fixture fixtureFor(final @NotNull Protocol protocol) {
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Recorder recorder = new Recorder();
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = recorder;
        listeners[table.phaseIndex(PLAY)] = recorder;
        final PacketDispatcher dispatcher =
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN);
        return new Fixture(new EmbeddedChannel(dispatcher), recorder);
    }

    // Direct rather than heap: the dispatcher owns the release of every frame it is handed, and
    // Netty's leak detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf frame(final int packetId) {
        final ByteBuf bytes = Unpooled.directBuffer();
        PacketBuffer.wrapping(bytes).writeVarInt(packetId);
        return bytes;
    }

    private static void swallowRecordedFailure(final @NotNull EmbeddedChannel channel) {
        try {
            channel.checkException();
        } catch (final Throwable recorded) {
            assertThat(recorded).isNotNull();
        }
    }

    record Fixture(@NotNull EmbeddedChannel channel, @NotNull Recorder recorder) {
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    record Ping() implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping();
        }
    }

    static final class Recorder implements PingListener {

        private final List<String> calls = new ArrayList<>();

        @Override
        public void onPing(final Ping packet) {
            this.calls.add("ping");
        }
    }
}
