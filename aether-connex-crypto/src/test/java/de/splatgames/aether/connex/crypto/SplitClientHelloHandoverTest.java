package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Recorder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * A late handover to TLS whose switch packet arrives in one read with the first part of the
 * initiator's ClientHello, the rest following in a later read.
 *
 * <p>The ClientHello begins with the byte {@code 0x16}, which the frame decoder reads as the length
 * of a 22-byte frame, so fewer than 23 bytes of it stay waiting in the cumulation. A handover made
 * after the read then finds bytes waiting and a TLS handler in the handover slot - and has to refuse
 * the connection anyway when that read produced a frame behind the switch packet.
 */
class SplitClientHelloHandoverTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final int MAX_HANDSHAKE_ROUNDS = 16;

    // Fewer than the 23 bytes the frame decoder waits for once it has read 0x16 as a length.
    private static final int PART_OF_THE_CLIENT_HELLO = 20;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @ParameterizedTest(name = "{0} bytes of the ClientHello behind the extra packet")
    @ValueSource(ints = {0, 1, 5, PART_OF_THE_CLIENT_HELLO})
    void aHandoverAfterTheReadRefusesAPacketThatCameBehindTheSwitchPacketWhateverIsWaiting(final int part) {
        final Ends ends = new Ends(Timing.AFTER_THE_READ);
        try {
            final byte[] hello = ends.clientHello();
            ends.acceptor.writeInbound(oneRead(ends.acceptor, framed("switch"), framed("extra"),
                    Arrays.copyOfRange(hello, 0, part)));

            final Throwable refusal = catchThrowable(ends::runTheDeferredHandover);
            assertThat(catchThrowable(ends.acceptor::checkException))
                    .as("the refusal is fired into the pipeline too, where a deferred caller can see it")
                    .isSameAs(refusal);
            ends.deliver(Arrays.copyOfRange(hello, part, hello.length));
            ends.pump();
            ends.sendOverTheProtectedChannel("over-tls");

            assertThat(refusal)
                    .as("the read that carried the switch packet produced a second frame, and that is "
                            + "refused however many bytes of the ClientHello waited behind it")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id())
                    .hasMessageContaining("1 further packet");
            assertThat(ends.acceptor.isOpen()).as("the connection is closed").isFalse();
            assertThat(ends.initiatorTls().handshakeFuture().isSuccess())
                    .as("no protected channel is set up behind a refused handover")
                    .isFalse();
            assertThat(ends.protectedSide).as("nothing reaches the protected phase").isEmpty();
        } finally {
            ends.release();
        }
    }

    @Test
    void aHandoverAfterTheReadStillRefusesWhenAnotherReadOfRecordBytesCameInBetween() {
        final Ends ends = new Ends(Timing.AFTER_THE_READ);
        try {
            final byte[] hello = ends.clientHello();
            ends.acceptor.writeInbound(oneRead(ends.acceptor, framed("switch"), framed("extra")));
            // A read that forms no frame, arriving before the deferred handover has run.
            ends.acceptor.writeInbound(oneRead(ends.acceptor, Arrays.copyOfRange(hello, 0, 3)));

            final Throwable refusal = catchThrowable(ends::runTheDeferredHandover);
            assertThat(catchThrowable(ends.acceptor::checkException))
                    .as("the refusal is fired into the pipeline too, where a deferred caller can see it")
                    .isSameAs(refusal);

            assertThat(refusal)
                    .as("a read that formed no frame does not stand in for the read that carried the "
                            + "switch packet")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER.id());
            assertThat(ends.acceptor.isOpen()).isFalse();
        } finally {
            ends.release();
        }
    }

    @ParameterizedTest(name = "{0} bytes of the ClientHello behind the switch packet")
    @ValueSource(ints = {0, 1, PART_OF_THE_CLIENT_HELLO})
    void aHandoverAfterTheReadOfOnlyTheSwitchPacketAndPartOfTheClientHelloCompletesTheHandshake(final int part) {
        final Ends ends = new Ends(Timing.AFTER_THE_READ);
        try {
            final byte[] hello = ends.clientHello();
            ends.acceptor.writeInbound(oneRead(ends.acceptor, framed("switch"), Arrays.copyOfRange(hello, 0, part)));
            ends.runTheDeferredHandover();
            ends.deliver(Arrays.copyOfRange(hello, part, hello.length));
            ends.pump();
            ends.sendOverTheProtectedChannel("over-tls");

            assertThat(ends.initiatorTls().handshakeFuture().isSuccess())
                    .as("a peer that sent the switch packet and its ClientHello and nothing else is not "
                            + "refused, whichever way the link split the ClientHello")
                    .isTrue();
            assertThat(ends.protectedSide).containsExactly("over-tls");
        } finally {
            ends.release();
        }
    }

    @ParameterizedTest(name = "{0} bytes of the ClientHello behind the switch packet")
    @ValueSource(ints = {0, PART_OF_THE_CLIENT_HELLO})
    void aHandoverDuringTheReadAcceptsASwitchPacketThatCameBehindAnEarlierPacketOfTheSameRead(final int part) {
        final Ends ends = new Ends(Timing.DURING_THE_READ);
        try {
            final byte[] hello = ends.clientHello();
            ends.acceptor.writeInbound(oneRead(ends.acceptor, framed("earlier"), framed("switch"),
                    Arrays.copyOfRange(hello, 0, part)));
            ends.deliver(Arrays.copyOfRange(hello, part, hello.length));
            ends.pump();
            ends.sendOverTheProtectedChannel("over-tls");

            assertThat(ends.plaintextSide)
                    .as("a packet ahead of the switch packet is ordinary plaintext")
                    .containsExactly("earlier");
            assertThat(ends.initiatorTls().handshakeFuture().isSuccess())
                    .as("the frames counted during the read include those ahead of the switch packet, "
                            + "and they are no reason to refuse it")
                    .isTrue();
            assertThat(ends.protectedSide).containsExactly("over-tls");
        } finally {
            ends.release();
        }
    }

    private enum Timing {
        DURING_THE_READ,
        AFTER_THE_READ
    }

    // Both ends of one connection: an initiator holding a TLS client handler, and an acceptor whose
    // listener for the clear phase hands over to TLS on the packet named "switch" - either from inside
    // its dispatch, or from a task the test runs once the read has ended, which is what
    // channel.eventLoop().execute(...) amounts to on a real event loop.
    private static final class Ends {

        private final EmbeddedChannel initiator = new EmbeddedChannel(initiatorHandler());

        private final EmbeddedChannel acceptor = new EmbeddedChannel();

        private final List<String> plaintextSide = new ArrayList<>();

        private final List<String> protectedSide = new ArrayList<>();

        private final List<Runnable> deferred = new ArrayList<>();

        Ends(final @NotNull Timing timing) {
            ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(this.acceptor, (phase, connection) -> HANDSHAKE.equals(phase)
                            ? new Switcher(this.acceptor, connection, timing, this.plaintextSide, this.deferred)
                            : new Recorder(this.protectedSide));
        }

        byte[] clientHello() {
            final ByteArrayOutputStream stream = new ByteArrayOutputStream();
            ByteBuf written;
            while ((written = this.initiator.readOutbound()) != null) {
                try {
                    final byte[] run = new byte[written.readableBytes()];
                    written.readBytes(run);
                    stream.writeBytes(run);
                } finally {
                    written.release();
                }
            }
            final byte[] hello = stream.toByteArray();
            assertThat(hello).as("the initiator wrote its ClientHello on handlerAdded").isNotEmpty();
            assertThat(hello[0]).as("a TLS handshake record").isEqualTo((byte) 0x16);
            return hello;
        }

        void runTheDeferredHandover() {
            assertThat(this.deferred).as("the switch packet was dispatched").hasSize(1);
            this.deferred.removeFirst().run();
        }

        SslHandler initiatorTls() {
            return this.initiator.pipeline().get(SslHandler.class);
        }

        // Written by the initiator once its own side considers the channel protected; an initiator
        // whose session was refused has nothing to write it with.
        void sendOverTheProtectedChannel(final @NotNull String name) {
            if (initiatorTls().handshakeFuture().isSuccess()) {
                this.initiator.writeOutbound(oneRead(this.initiator, framed(name)));
                pump();
            }
        }

        void deliver(final byte[] bytes) {
            if (bytes.length == 0 || !this.acceptor.isOpen()) {
                return;
            }
            try {
                this.acceptor.writeInbound(oneRead(this.acceptor, bytes));
            } catch (final Exception refusedByThePipeline) {
                // Read from the state of both ends afterwards.
            }
        }

        void pump() {
            for (int round = 0; round < MAX_HANDSHAKE_ROUNDS; round++) {
                if (!(pass(this.initiator, this.acceptor) | pass(this.acceptor, this.initiator))) {
                    return;
                }
            }
        }

        void release() {
            for (final EmbeddedChannel channel : List.of(this.initiator, this.acceptor)) {
                channel.releaseInbound();
                channel.releaseOutbound();
                channel.close();
                channel.finishAndReleaseAll();
            }
        }
    }

    private static boolean pass(final @NotNull EmbeddedChannel from, final @NotNull EmbeddedChannel to) {
        boolean moved = false;
        ByteBuf record;
        while ((record = from.readOutbound()) != null) {
            moved = true;
            if (!to.isOpen()) {
                record.release();
                continue;
            }
            try {
                to.writeInbound(record.retain());
            } catch (final Exception rethrownByThePipeline) {
                // Read from the state of both ends afterwards.
            } finally {
                record.release();
            }
        }
        return moved;
    }

    private static final class Switcher implements HelloListener {

        private final EmbeddedChannel channel;

        private final Connection connection;

        private final Timing timing;

        private final List<String> plaintextSide;

        private final List<Runnable> deferred;

        Switcher(final @NotNull EmbeddedChannel channel, final @NotNull Connection connection,
                 final @NotNull Timing timing, final @NotNull List<String> plaintextSide,
                 final @NotNull List<Runnable> deferred) {
            this.channel = channel;
            this.connection = connection;
            this.timing = timing;
            this.plaintextSide = plaintextSide;
            this.deferred = deferred;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                this.plaintextSide.add(packet.name());
                return;
            }
            final Runnable move = () -> {
                CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY, acceptorStage(),
                        CryptoHandover.Role.ACCEPTOR);
                this.connection.enterPhase(PLAY);
            };
            if (this.timing == Timing.AFTER_THE_READ) {
                this.deferred.add(move);
            } else {
                move.run();
            }
        }
    }

    private static SslHandler initiatorHandler() {
        return (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(new CryptoHandover(null, HANDSHAKE, peer(), CryptoHandover.Role.INITIATOR));
    }

    private static CryptoStage acceptorStage() {
        return handover -> PLAY.equals(handover.entering())
                ? acceptorTls.handoverAt(new CryptoHandover(null, handover.entering(), handover.remoteAddress(),
                        handover.role()))
                : null;
    }

    private static SocketAddress peer() {
        return InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(PLAY)
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, PLAY)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static ByteBuf oneRead(final @NotNull Channel channel, final byte[]... runs) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (final byte[] run : runs) {
            stream.writeBytes(run);
        }
        final byte[] bytes = stream.toByteArray();
        return channel.alloc().buffer(bytes.length).writeBytes(bytes);
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf scratch = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(scratch);
            body.writeVarInt(HELLO_ID);
            body.writeString(name);
            final ByteBuf frame = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(frame).writeVarInt(scratch.readableBytes());
                frame.writeBytes(scratch);
                final byte[] bytes = new byte[frame.readableBytes()];
                frame.readBytes(bytes);
                return bytes;
            } finally {
                frame.release();
            }
        } finally {
            scratch.release();
        }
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
