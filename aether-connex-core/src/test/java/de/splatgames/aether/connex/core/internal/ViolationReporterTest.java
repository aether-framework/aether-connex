package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

// The line for a refused connection is budgeted like the other refusal lines: at most 100 a second
// for the whole JVM. The clock is stepped by hand, so no test waits a real second.
class ViolationReporterTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final InetSocketAddress PEER = InetSocketAddress.createUnresolved("peer.example", 4000);

    private static final ProtocolViolationException REFUSED = new ProtocolViolationException(
            Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE, "Packet id 42 is not registered in this phase and direction.",
            LOGIN, PacketDirection.TO_ACCEPTOR, 42);

    private final AtomicLong fakeNanos = new AtomicLong(0L);

    @BeforeEach
    void stepTheClockByHand() {
        ViolationReporter.clock = this.fakeNanos::get;
        ViolationReporter.resetProcessWideBudgetForTests();
    }

    @AfterEach
    void restoreTheRealClock() {
        ViolationReporter.clock = System::nanoTime;
        ViolationReporter.resetProcessWideBudgetForTests();
    }

    @Test
    void atMostTheBudgetOfLinesIsWrittenInOneSecondAndTheRestIsDropped() {
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(ViolationReporter.class, Level.INFO)) {
            for (int refused = 0; refused < ViolationReporter.LINES_PER_SECOND * 3; refused++) {
                ViolationReporter.report(PEER, LOGIN, REFUSED);
            }
            written = logs.written();
        }

        assertThat(ViolationReporter.LINES_PER_SECOND)
                .as("the same budget as the other refusal lines")
                .isEqualTo(RejectionReporter.LINES_PER_SECOND)
                .isEqualTo(100);
        assertThat(written).isEqualTo(ViolationReporter.LINES_PER_SECOND);
    }

    @Test
    void theBudgetRefillsOnceItsSecondHasPassed() {
        final int first;
        final int second;
        try (RecordedLogs logs = RecordedLogs.capturing(ViolationReporter.class, Level.INFO)) {
            for (int refused = 0; refused < ViolationReporter.LINES_PER_SECOND * 2; refused++) {
                ViolationReporter.report(PEER, LOGIN, REFUSED);
            }
            first = logs.written();

            this.fakeNanos.set(TimeUnit.MILLISECONDS.toNanos(999));
            ViolationReporter.report(PEER, LOGIN, REFUSED);
            final int stillInTheFirstSecond = logs.written() - first;
            assertThat(stillInTheFirstSecond).as("the window is one second wide").isZero();

            this.fakeNanos.set(TimeUnit.SECONDS.toNanos(1));
            for (int refused = 0; refused < ViolationReporter.LINES_PER_SECOND * 2; refused++) {
                ViolationReporter.report(PEER, LOGIN, REFUSED);
            }
            second = logs.written() - first;
        }

        assertThat(first).isEqualTo(ViolationReporter.LINES_PER_SECOND);
        assertThat(second).isEqualTo(ViolationReporter.LINES_PER_SECOND);
    }

    @Test
    void aLineNobodyListensForSpendsNoBudget() {
        // No capture is open, so the logger is off at INFO in this module's tests.
        for (int refused = 0; refused < ViolationReporter.LINES_PER_SECOND * 2; refused++) {
            ViolationReporter.report(PEER, LOGIN, REFUSED);
        }

        try (RecordedLogs logs = RecordedLogs.capturing(ViolationReporter.class, Level.INFO)) {
            ViolationReporter.report(PEER, LOGIN, REFUSED);
            assertThat(logs.written()).isEqualTo(1);
        }
    }
}
