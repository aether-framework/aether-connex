package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.RejectionReporterTest.Ping;
import de.splatgames.aether.connex.core.internal.RejectionReporterTest.PingCodec;
import de.splatgames.aether.connex.core.internal.RejectionReporterTest.PingListener;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lines for refused connections have a budget separate from the one for refusals of a peer's
 * protocol violations: at most 8 lines per connection and 100 a second for the process for the
 * refusals, one line each and 100 a second for the refused connections, and a peer that spends one
 * budget to the last line leaves the other whole.
 *
 * <p>The refusals are made by a real {@link PacketDispatcher} under a dropping policy, one fresh
 * connection after another. The line for a refused connection is written through
 * {@link ViolationReporter#report}, which the dispatcher calls when it is the last handler of a
 * connection that is not an {@link EmbeddedChannel}. Both clocks are held still, so no window rolls
 * over while a test runs, and the numbers are written out rather than read from the constants.
 */
class RefusedConnectionsHaveABudgetOfTheirOwnTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int PING_ID = 0x00;

    private static final int REGISTERED_NOWHERE = 0x2A;

    // More frames than one connection may report, so that each connection spends its whole share.
    private static final int FRAMES_PER_CONNECTION = 20;

    // Thirteen connections of eight lines each want 104 lines, four more than one second allows.
    private static final int CONNECTIONS_TO_SPEND_THE_REFUSAL_BUDGET = 13;

    private static final InetSocketAddress PEER = InetSocketAddress.createUnresolved("peer.example", 4000);

    private static final ProtocolViolationException REFUSED = new ProtocolViolationException(
            Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE, "Packet id 42 is not registered in this phase and direction.",
            LOGIN, PacketDirection.TO_ACCEPTOR, 42);

    @BeforeEach
    void holdBothClocksStill() {
        RejectionReporter.clock = () -> 0L;
        ViolationReporter.clock = () -> 0L;
        RejectionReporter.resetProcessWideBudgetForTests();
        ViolationReporter.resetProcessWideBudgetForTests();
    }

    @AfterEach
    void restoreTheRealClocks() {
        RejectionReporter.clock = System::nanoTime;
        ViolationReporter.clock = System::nanoTime;
        RejectionReporter.resetProcessWideBudgetForTests();
        ViolationReporter.resetProcessWideBudgetForTests();
    }

    @Test
    void aSpentBudgetForRefusalsLeavesTheLinesForRefusedConnectionsWhole() {
        final int refusals;
        final int refusalsAfterTheBudgetWasSpent;
        final int refusedConnections;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class.getPackageName(), Level.TRACE)) {
            for (int connection = 0; connection < CONNECTIONS_TO_SPEND_THE_REFUSAL_BUDGET; connection++) {
                refuseOnAFreshConnection(FRAMES_PER_CONNECTION);
            }
            refusals = written(logs, RejectionReporter.class);
            refuseOnAFreshConnection(FRAMES_PER_CONNECTION);
            refusalsAfterTheBudgetWasSpent = written(logs, RejectionReporter.class) - refusals;

            for (int connection = 0; connection < 150; connection++) {
                ViolationReporter.report(PEER, LOGIN, REFUSED);
            }
            refusedConnections = written(logs, ViolationReporter.class);
        }

        assertThat(refusals).as("refusals in one second, for the whole process").isEqualTo(100);
        assertThat(refusalsAfterTheBudgetWasSpent).as("a fresh connection once that budget is spent").isZero();
        assertThat(refusedConnections)
                .as("refused connections still get their own 100 lines in the same second")
                .isEqualTo(100);
    }

    @Test
    void aSpentBudgetForRefusedConnectionsLeavesTheLinesForRefusalsWhole() {
        final int refusedConnections;
        final int refusals;
        try (RecordedLogs logs = RecordedLogs.capturing(RejectionReporter.class.getPackageName(), Level.TRACE)) {
            for (int connection = 0; connection < 150; connection++) {
                ViolationReporter.report(PEER, LOGIN, REFUSED);
            }
            refusedConnections = written(logs, ViolationReporter.class);

            refuseOnAFreshConnection(FRAMES_PER_CONNECTION);
            refusals = written(logs, RejectionReporter.class);
        }

        assertThat(refusedConnections).as("refused connections in one second, one line each").isEqualTo(100);
        assertThat(refusals)
                .as("a connection whose peer breaks the protocol still gets its 8 lines in the same second")
                .isEqualTo(8);
    }

    private static int written(final @NotNull RecordedLogs logs, final @NotNull Class<?> reporter) {
        return (int) logs.lines().stream().filter(line -> line.loggerName().equals(reporter.getName())).count();
    }

    private static void refuseOnAFreshConnection(final int frames) {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID, Ping.class, PingListener.class, new PingCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = new RejectionReporterTest.Recorder();
        final EmbeddedChannel channel = new EmbeddedChannel(
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN));
        try {
            for (int sent = 0; sent < frames; sent++) {
                channel.pipeline().fireChannelRead(frame());
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    // Direct rather than heap, as RejectionReporterTest explains: the dispatcher releases it.
    private static @NotNull ByteBuf frame() {
        final ByteBuf bytes = Unpooled.directBuffer();
        PacketBuffer.wrapping(bytes).writeVarInt(REGISTERED_NOWHERE);
        return bytes;
    }
}
