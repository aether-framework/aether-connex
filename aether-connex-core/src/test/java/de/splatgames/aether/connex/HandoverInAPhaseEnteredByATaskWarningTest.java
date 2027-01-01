package de.splatgames.aether.connex;

import de.splatgames.aether.connex.CumulationCheckTest.Switch;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchCodec;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchListener;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.CumulationCheck;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * A handover made by a task that first moves the connection into the plaintext phase with the
 * declared transition into the encrypted phase, out of a plaintext phase that has none: the packet the
 * handover is bound to was handled in the earlier phase, where nothing is held back, so the handover
 * is reported once per protocol and pair of phases. A listener that enters the phase itself, and a
 * handover bound to a packet that was handled in the phase, are not reported.
 *
 * <p>Each test names its phases afresh, because a report is kept once per protocol for the life of
 * the class and protocols compare by value.
 *
 * @author Erik Pförtner
 * @since 0.1.3
 */
class HandoverInAPhaseEnteredByATaskWarningTest {

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int SWITCH_ID = 0x00;

    @Test
    void aHandoverByATaskThatFirstEntersThePhaseIsReportedOncePerProtocol() {
        final PhaseId hello = PhaseId.of("late-hello");
        final PhaseId login = PhaseId.of("late-login");
        final Protocol protocol = protocol(hello, login);

        final List<RecordedLogs.Line> lines;
        final List<Throwable> refusals = new ArrayList<>();
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            for (int connection = 0; connection < 2; connection++) {
                onAFreshChannel(protocol, false, (channel, installed) -> packet ->
                        channel.eventLoop().execute(() -> {
                            installed.enterPhase(login);
                            refusals.add(catchThrowable(
                                    () -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel)));
                        }), "switch");
            }
            lines = logs.lines();
        }

        assertThat(refusals).as("the handover of either connection is refused").hasSize(2)
                .allSatisfy(refusal -> assertThat(refusal).isInstanceOf(ProtocolViolationException.class)
                        .hasMessageContaining("AC3006"));

        assertThat(lines).as("two connections, one line").hasSize(1);
        assertThat(lines.getFirst().level()).isEqualTo(Level.WARN);
        assertThat(lines.getFirst().message()).isEqualTo("[AC3006] An encryption handover was made in the "
                + "plaintext phase 'late-login' before any packet was handled in it. The connection was moved "
                + "there out of the phase 'late-hello' outside the listener of a packet, and none of the "
                + "declared transitions of 'late-hello' leads into a phase declared ENCRYPTED. The packet the "
                + "handover is bound to was therefore handled in 'late-hello', where nothing is held back, "
                + "and the handover is refused. Enter 'late-login' in the listener of that packet, before it "
                + "returns, or declare a transition from 'late-hello' into the phase declared ENCRYPTED, so "
                + "that what the peer sends behind that packet is held back. Reported once per protocol and "
                + "pair of phases.");
    }

    @Test
    void aListenerThatEntersThePhaseItselfAndQueuesTheHandoverIsNotReported() {
        final PhaseId hello = PhaseId.of("entered-by-the-listener-hello");
        final PhaseId login = PhaseId.of("entered-by-the-listener-login");

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            onAFreshChannel(protocol(hello, login), (channel, installed) -> packet -> {
                installed.enterPhase(login);
                channel.eventLoop().execute(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel));
            }, "switch");
            lines = logs.lines();
        }

        assertThat(lines).isEmpty();
    }

    @Test
    void aHandoverInTheListenerOfAPacketHandledInThePhaseATaskEnteredIsNotReported() {
        final PhaseId hello = PhaseId.of("handled-in-the-phase-hello");
        final PhaseId login = PhaseId.of("handled-in-the-phase-login");

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            onAFreshChannel(protocol(hello, login), (channel, installed) -> packet -> {
                if ("enter".equals(packet.name())) {
                    channel.eventLoop().execute(() -> installed.enterPhase(login));
                } else {
                    ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
                }
            }, "enter", "switch");
            lines = logs.lines();
        }

        assertThat(lines).isEmpty();
    }

    @Test
    void aHandoverQueuedByTheListenerOfAPacketHandledInThePhaseATaskEnteredIsNotReported() {
        final PhaseId hello = PhaseId.of("queued-in-the-phase-hello");
        final PhaseId login = PhaseId.of("queued-in-the-phase-login");

        final List<RecordedLogs.Line> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(CumulationCheck.class, Level.WARN)) {
            onAFreshChannel(protocol(hello, login), (channel, installed) -> packet -> {
                if ("enter".equals(packet.name())) {
                    channel.eventLoop().execute(() -> installed.enterPhase(login));
                } else {
                    channel.eventLoop().execute(
                            () -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel));
                }
            }, "enter", "switch");
            lines = logs.lines();
        }

        assertThat(lines).isEmpty();
    }

    /**
     * Makes the one listener both plaintext phases of a connection share.
     */
    private interface Listening {

        @NotNull SwitchListener on(@NotNull Channel channel, @NotNull Connection connection);
    }

    // Installs the protocol on a fresh channel and writes each name as a packet in a read of its own.
    // An embedded channel runs the tasks a listener queued before the write returns.
    private static void onAFreshChannel(final @NotNull Protocol protocol, final @NotNull Listening listening,
                                        final @NotNull String... names) {
        onAFreshChannel(protocol, true, listening, names);
    }

    private static void onAFreshChannel(final @NotNull Protocol protocol, final boolean goesAhead,
                                        final @NotNull Listening listening, final @NotNull String... names) {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> listening.on(channel, connection));
            for (final String name : names) {
                if (goesAhead) {
                    channel.writeInbound(framed(name));
                } else {
                    // The refusal is also fired into the pipeline, and an embedded channel throws
                    // what its pipeline was told out of the write.
                    assertThat(catchThrowable(() -> channel.writeInbound(framed(name))))
                            .isInstanceOf(ProtocolViolationException.class);
                }
            }
            assertThat(channel.isOpen()).as("whether the handover goes ahead").isEqualTo(goesAhead);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static @NotNull Protocol protocol(final @NotNull PhaseId hello, final @NotNull PhaseId login) {
        final PhaseId play = PhaseId.of(login.name() + "-next");
        return new PacketRegistry()
                .declarePhase(hello)
                .declarePhase(login)
                .declarePhase(play, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(hello)
                .declareTransition(hello, login)
                .declareTransition(login, play)
                .register(hello, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .register(login, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .build();
    }

    private static @NotNull ByteBuf framed(final @NotNull String name) {
        final ByteBuf payload = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(SWITCH_ID);
            body.writeString(name);
            PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
            frame.writeBytes(payload);
            return frame.retain();
        } finally {
            payload.release();
            frame.release();
        }
    }
}
