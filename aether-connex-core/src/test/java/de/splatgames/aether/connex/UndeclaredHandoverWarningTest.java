package de.splatgames.aether.connex;

import de.splatgames.aether.connex.CumulationCheckTest.Switch;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchCodec;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.CumulationCheck;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A handover asked out of a clear phase whose declared transitions lead into no encrypted phase is
 * allowed, and reported once per protocol and phase, because the frames behind its packet are not held back.
 */
class UndeclaredHandoverWarningTest {

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int SWITCH_ID = 0x00;

    // The warning is kept once per protocol and phase for the life of the class, and protocols compare
    // by value, so each run names its phases afresh: a test repeated in the same JVM is then judged
    // by what it does itself, not by what an earlier run already reported.
    private static final AtomicInteger RUNS = new AtomicInteger();

    @Test
    void aHandoverOutOfAClearPhaseWithoutAnEncryptedNextPhaseIsReportedOncePerPhase() {
        final PhaseId start = unique("undeclared-start");
        final Protocol protocol = protocol(start, SecurityLevel.PLAINTEXT);

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            handOverOnAFreshChannel(protocol);
            handOverOnAFreshChannel(protocol);
            lines = logs.lines();
        }

        assertThat(lines).as("two connections, one line").hasSize(1);
        assertThat(lines.getFirst().level()).isEqualTo(Level.WARN);
        assertThat(lines.getFirst().message())
                .contains("AC3006")
                .contains("'" + start.name() + "'")
                .contains("SecurityLevel.ENCRYPTED");
    }

    @Test
    void twoProtocolsWithAPhaseOfTheSameNameAreEachReported() {
        final PhaseId start = unique("shared-start");
        final Protocol first = protocol(start, SecurityLevel.PLAINTEXT);
        final PhaseId elsewhere = PhaseId.of(start.name() + "-elsewhere");
        final Protocol second = new PacketRegistry()
                .declarePhase(start)
                .declarePhase(elsewhere)
                .declareInitialPhase(start)
                .declareTransition(start, elsewhere)
                .register(start, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .build();

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            handOverOnAFreshChannel(first);
            handOverOnAFreshChannel(second);
            handOverOnAFreshChannel(second);
            lines = logs.lines();
        }

        assertThat(lines).as("one line for each protocol").hasSize(2);
    }

    @Test
    void aHandoverOutOfAClearPhaseThatLeadsIntoAnEncryptedPhaseIsNotReported() {
        final PhaseId start = unique("declared-start");
        final Protocol protocol = protocol(start, SecurityLevel.ENCRYPTED);

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            handOverOnAFreshChannel(protocol);
            lines = logs.lines();
        }

        assertThat(lines).isEmpty();
    }

    private static void handOverOnAFreshChannel(final @NotNull Protocol protocol) {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> (SwitchListener) packet -> { });
            ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
            assertThat(channel.isOpen()).as("nothing was waiting, so the handover goes ahead").isTrue();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static PhaseId unique(final @NotNull String name) {
        return PhaseId.of(name + "-" + RUNS.incrementAndGet());
    }

    private static Protocol protocol(final @NotNull PhaseId start, final @NotNull SecurityLevel next) {
        final PhaseId following = PhaseId.of(start.name() + "-next");
        return new PacketRegistry()
                .declarePhase(start)
                .declarePhase(following, PhaseAttributes.defaults().withSecurityLevel(next))
                .declareInitialPhase(start)
                .declareTransition(start, following)
                .register(start, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .build();
    }
}
