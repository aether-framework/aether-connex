package de.splatgames.aether.connex;

import de.splatgames.aether.connex.PrologueDigestTest.Hello;
import de.splatgames.aether.connex.PrologueDigestTest.HelloCodec;
import de.splatgames.aether.connex.PrologueDigestTest.HelloListener;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the documentation of {@link ConnexChannel#prologueDigest(Connection)} promises, read off
 * connections on an embedded channel.
 *
 * <p>The method returns the digest of what a connection exchanged before encryption began. It is
 * empty on a connection whose protocol declares no phase requiring encryption. Reading it closes the
 * record the same way the handover does: every frame after the first call is left out, and every
 * later call answers the same bytes. A call before the handover cuts the prologue short. A
 * {@code null} connection is refused with a {@link NullPointerException}.
 *
 * <p>{@link PrologueDigestTest} covers the connections protected from their first byte; this class
 * covers the rest of that documentation. Each comparison here is between two connections of the
 * same end, which exchanged their frames in the same order.
 */
class PrologueDigestContractTest {

    private static final PhaseId LOGIN = PhaseId.of("contract-login");

    private static final PhaseId PLAY = PhaseId.of("contract-play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int SHA_256_LENGTH = 32;

    private static final String SWITCH = "switch";

    /**
     * Where two prologues differ by one byte.
     */
    enum Differs {
        IN_A_PACKET_RECEIVED,
        IN_A_PACKET_SENT
    }

    @Test
    void aNullConnectionIsRefusedNamingTheArgument() {
        assertThatThrownBy(() -> ConnexChannel.prologueDigest(nullConnection()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("connection");
    }

    @Test
    void aConnectionWhoseProtocolDeclaresNoEncryptedPhaseHasAnEmptyDigest() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final Connection connection = install(channel, protocol(SecurityLevel.PLAINTEXT), null);
            channel.writeInbound(framed("ada"));
            connection.send(new Hello("grace"));
            channel.runPendingTasks();

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("empty on a connection whose protocol declares no phase requiring encryption, "
                            + "whatever it exchanged")
                    .isEmpty();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void twoConnectionsThatExchangedTheSameFramesInTheSameOrderHaveTheSameDigest() {
        final byte[] first = digestAfter("ada", "grace", "alan");
        final byte[] second = digestAfter("ada", "grace", "alan");

        assertThat(first).hasSize(SHA_256_LENGTH);
        assertThat(second).as("the digest of the same exchange").isEqualTo(first);
    }

    @ParameterizedTest
    @EnumSource(Differs.class)
    void aPrologueThatDiffersInOneByteHasADifferentDigest(final @NotNull Differs where) {
        final byte[] original = digestAfter("ada", "grace", "alan");
        final byte[] changed = where == Differs.IN_A_PACKET_RECEIVED
                ? digestAfter("adb", "grace", "alan")
                : digestAfter("ada", "grace", "alam");

        assertThat(changed).hasSize(SHA_256_LENGTH);
        assertThat(changed).as("the digest of an exchange that differs in one byte").isNotEqualTo(original);
    }

    @Test
    void everyLaterCallAnswersTheSameBytesWhateverWasExchangedOrChangedInBetween() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final Connection connection = install(channel, protocol(SecurityLevel.ENCRYPTED), null);
            channel.writeInbound(framed("ada"));
            final byte[] first = ConnexChannel.prologueDigest(connection);
            final byte[] kept = first.clone();

            channel.writeInbound(framed("alan"));
            connection.send(new Hello("grace"));
            channel.runPendingTasks();
            first[0] ^= (byte) 0xFF;

            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("a frame in either direction after the first call is left out, and every later "
                            + "call answers the same bytes")
                    .isEqualTo(kept);
            assertThat(ConnexChannel.prologueDigest(connection)).isEqualTo(kept);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void theHandoverClosesTheRecordTheSameWayReadingItDoes() {
        final byte[] readAtTheSwitch = digestAfter("ada", SWITCH);

        final EmbeddedChannel channel = new EmbeddedChannel();
        final AtomicReference<Throwable> handover = new AtomicReference<>();
        try {
            final Connection connection = install(channel, protocol(SecurityLevel.ENCRYPTED), handover);
            channel.writeInbound(framed("ada"));
            channel.writeInbound(framed(SWITCH));
            channel.writeInbound(framed("alan"));
            connection.send(new Hello("grace"));
            channel.runPendingTasks();

            assertThat(handover.get()).as("the handover the listener of the switch packet made").isNull();
            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("every frame after the handover is left out")
                    .isEqualTo(readAtTheSwitch);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aReadBeforeTheHandoverCutsThePrologueShort() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final AtomicReference<Throwable> handover = new AtomicReference<>();
        try {
            final Connection connection = install(channel, protocol(SecurityLevel.ENCRYPTED), handover);
            channel.writeInbound(framed("ada"));
            final byte[] early = ConnexChannel.prologueDigest(connection);

            connection.send(new Hello("grace"));
            channel.runPendingTasks();
            channel.writeInbound(framed(SWITCH));

            assertThat(handover.get()).as("the handover the listener of the switch packet made").isNull();
            assertThat(ConnexChannel.prologueDigest(connection))
                    .as("the prologue ends where it was first read, not at the later handover")
                    .isEqualTo(early)
                    .isEqualTo(digestAfter("ada"));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    // A connection of a protocol that leads into an encrypted phase, which receives the first name,
    // sends the second and receives the rest; read once the last of them was handled.
    private static byte @NotNull [] digestAfter(final @NotNull String received, final @NotNull String... rest) {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final Connection connection = install(channel, protocol(SecurityLevel.ENCRYPTED), null);
            channel.writeInbound(framed(received));
            for (int index = 0; index < rest.length; index++) {
                if (index == 0) {
                    connection.send(new Hello(rest[index]));
                    channel.runPendingTasks();
                } else {
                    channel.writeInbound(framed(rest[index]));
                }
            }
            return ConnexChannel.prologueDigest(connection);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    // With a place to put the outcome, the listener makes the handover through the public seam when
    // the switch packet arrives, during the read, as an application that hands over itself does.
    private static @NotNull Connection install(final @NotNull EmbeddedChannel channel,
                                               final @NotNull Protocol protocol,
                                               final @Nullable AtomicReference<Throwable> handover) {
        return ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> (HelloListener) packet -> {
                    if (handover != null && SWITCH.equals(packet.name())) {
                        try {
                            ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
                        } catch (final RuntimeException refused) {
                            handover.set(refused);
                        }
                    }
                });
    }

    // One plaintext phase with a declared transition into a phase of the given level.
    private static @NotNull Protocol protocol(final @NotNull SecurityLevel next) {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(next))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private static @NotNull ByteBuf framed(final @NotNull String name) {
        final ByteBuf payload = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(HELLO_ID);
            body.writeString(name);
            PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
            frame.writeBytes(payload);
            return frame.retain();
        } finally {
            payload.release();
            frame.release();
        }
    }

    // Typed as nullable so that the call above passes null where the parameter forbids it.
    private static @Nullable Connection nullConnection() {
        return null;
    }
}
