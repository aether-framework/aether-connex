package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Frames held back while a packet of a clear phase that leads into an encrypted phase is with its
 * listener, on either end of a connection, with the handover deferred to the event loop.
 *
 * <p>On an {@link EmbeddedChannel} each {@code writeInbound} is one read, and the tasks queued during
 * it - the handover the listener queued, then the dispatcher's own resume - run at its end in that
 * order, as they would on a real event loop.
 */
class HeldFramesHandoverTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void aPacketInTheSameReadBehindTheSwitchPacketIsRefusedWithoutBeingDelivered(final CryptoHandover.Role role) {
        final End end = new End(role, SecurityLevel.ENCRYPTED, Queue.ON_THE_EVENT_LOOP);
        try {
            final Throwable refusal = end.read(framed("switch"), framed("behind"));

            assertThat(refusal)
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                    .hasMessageContaining("held back");
            assertThat(end.plaintextSide).as("the packet behind the switch packet is never delivered").isEmpty();
            assertThat(end.protectedSide).isEmpty();
            assertThat(end.channel.isOpen()).isFalse();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void severalPacketsBehindTheSwitchPacketAreAllRefused(final CryptoHandover.Role role) {
        final End end = new End(role, SecurityLevel.ENCRYPTED, Queue.ON_THE_EVENT_LOOP);
        try {
            final Throwable refusal = end.read(framed("switch"), framed("one"), framed("two"), framed("three"));

            assertThat(refusal).hasMessageContaining("3 further packet(s)");
            assertThat(end.plaintextSide).isEmpty();
            assertThat(end.channel.isOpen()).isFalse();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void packetsAheadOfTheSwitchPacketInTheSameReadAreRefusedByAQueuedHandover(final CryptoHandover.Role role) {
        // As in 0.1.1: a handover made after the read cannot tell its own switch packet from a later
        // one, so it judges the read by its frames. Only a handover made in the listener during the
        // read accepts packets bundled ahead of the switch packet.
        final End end = new End(role, SecurityLevel.ENCRYPTED, Queue.ON_THE_EVENT_LOOP);
        try {
            final Throwable refusal = end.read(framed("first"), framed("second"), framed("switch"));

            assertThat(refusal)
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                    .hasMessageContaining("2 further packet(s) in the same read");
            assertThat(end.plaintextSide).containsExactly("first", "second");
            assertThat(end.protectedSide).isEmpty();
            assertThat(end.channel.isOpen()).isFalse();
        } finally {
            end.release();
        }
    }

    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void aClearPhaseThatLeadsIntoAnEncryptedPhaseHandsItsListenerOnePacketPerTask(final CryptoHandover.Role role) {
        final End end = new End(role, SecurityLevel.ENCRYPTED, Queue.ON_THE_EVENT_LOOP);
        try {
            end.channel.writeInbound(bytes(end.channel, framed("first"), framed("second"), framed("third")));

            assertThat(end.plaintextSide).containsExactly("first", "second", "third");
            assertThat(end.channel.config().isAutoRead())
                    .as("reading is on again once nothing is held back")
                    .isTrue();
        } finally {
            end.release();
        }
    }

    // A handover queued after the listener returned is bound to no packet: what the peer sent in
    // between was handled before anything said a handover would come. It is refused.
    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void aHandoverQueuedAfterTheListenerReturnedIsRefused(final CryptoHandover.Role role) {
        final End end = new End(role, SecurityLevel.ENCRYPTED, Queue.LATER);
        try {
            assertThat(end.read(framed("switch"))).isNull();
            assertThat(end.read(framed("later"))).isNull();
            end.runTheLaterHandover();

            assertThat(end.plaintextSide)
                    .as("a packet read before any handover was asked for is a packet of the clear phase")
                    .containsExactly("later");
            assertThat(catchThrowable(end.channel::checkException))
                    .as("the later handover is refused")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC3006")
                    .hasMessageContaining("outside the listener of a packet");
            assertThat(end.channel.isOpen()).isFalse();
        } finally {
            end.release();
        }
    }

    // A phase that does not declare its successor ENCRYPTED holds nothing back; the count of frames
    // in the read is all the check has there, and it can only refuse after the fact.
    @ParameterizedTest
    @EnumSource(CryptoHandover.Role.class)
    void anUndeclaredEncryptedPhaseIsOnlyRefusedAfterTheFact(final CryptoHandover.Role role) {
        final End end = new End(role, SecurityLevel.PLAINTEXT, Queue.ON_THE_EVENT_LOOP);
        try {
            final Throwable refusal = end.read(framed("switch"), framed("behind"));

            assertThat(refusal).hasMessageContaining("1 further packet(s) in the same read");
            assertThat(end.plaintextSide).containsExactly("behind");
            assertThat(end.channel.isOpen()).isFalse();
        } finally {
            end.release();
        }
    }

    private enum Queue {
        ON_THE_EVENT_LOOP,
        LATER
    }

    // One end of a connection whose clear-phase listener hands over on "switch", either through
    // channel.eventLoop().execute(...) before it returns, or from a step the test runs later.
    private static final class End {

        private final EmbeddedChannel channel = new EmbeddedChannel();

        private final List<String> plaintextSide = new ArrayList<>();

        private final List<String> protectedSide = new ArrayList<>();

        private final List<Runnable> later = new ArrayList<>();

        End(final CryptoHandover.@NotNull Role role, final @NotNull SecurityLevel play, final @NotNull Queue queue) {
            final PacketDirection inbound = role == CryptoHandover.Role.ACCEPTOR
                    ? PacketDirection.TO_ACCEPTOR : PacketDirection.TO_INITIATOR;
            ConnexChannel.forProtocol(protocol(inbound, play), inbound, MAX_FRAME_LENGTH)
                    .install(this.channel, (phase, connection) -> LOGIN.equals(phase)
                            ? (HelloListener) packet -> {
                                if (!"switch".equals(packet.name())) {
                                    this.plaintextSide.add(packet.name());
                                    return;
                                }
                                final Runnable move = () -> {
                                    CryptoInstaller.handOverBeforeEntering(this.channel, connection, PLAY,
                                            stageFor(role), role);
                                    connection.enterPhase(PLAY);
                                };
                                if (queue == Queue.ON_THE_EVENT_LOOP) {
                                    this.channel.eventLoop().execute(move);
                                } else {
                                    this.later.add(move);
                                }
                            }
                            : (HelloListener) packet -> this.protectedSide.add(packet.name()));
        }

        // One read; answers what was refused, if anything.
        @Nullable Throwable read(final byte[]... frames) {
            try {
                this.channel.writeInbound(bytes(this.channel, frames));
                this.channel.checkException();
                return null;
            } catch (final Throwable refused) {
                return refused;
            }
        }

        void runTheLaterHandover() {
            assertThat(this.later).hasSize(1);
            this.channel.eventLoop().execute(this.later.removeFirst());
            this.channel.runPendingTasks();
        }

        void release() {
            this.channel.releaseInbound();
            this.channel.releaseOutbound();
            this.channel.close();
            try {
                this.channel.finishAndReleaseAll();
            } catch (final RuntimeException alreadyReported) {
                // Read from the state the test asserted on.
            }
        }
    }

    private static CryptoStage stageFor(final CryptoHandover.@NotNull Role role) {
        final TlsCryptoStage tls = role == CryptoHandover.Role.ACCEPTOR
                ? acceptorTls : TlsCryptoStage.forInitiator(trustManager);
        return handover -> PLAY.equals(handover.entering())
                ? tls.handoverAt(new CryptoHandover(null, handover.entering(),
                        role == CryptoHandover.Role.ACCEPTOR ? handover.remoteAddress() : peer(), role))
                : null;
    }

    private static Protocol protocol(final @NotNull PacketDirection inbound, final @NotNull SecurityLevel play) {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(play))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static SocketAddress peer() {
        return InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);
    }

    private static ByteBuf bytes(final @NotNull EmbeddedChannel channel, final byte[]... runs) {
        final ByteBuf buffer = channel.alloc().buffer();
        for (final byte[] run : runs) {
            buffer.writeBytes(run);
        }
        return buffer;
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        PacketBuffer.wrapping(body).writeVarInt(HELLO_ID);
        PacketBuffer.wrapping(body).writeString(name);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
        frame.writeBytes(body);
        body.release();
        final byte[] bytes = new byte[frame.readableBytes()];
        frame.readBytes(bytes);
        frame.release();
        return bytes;
    }

    private static X509ExtendedTrustManager trustManagerAccepting(final @NotNull X509Certificate accepted)
            throws Exception {
        final KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", accepted);
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return (X509ExtendedTrustManager) factory.getTrustManagers()[0];
    }
}
