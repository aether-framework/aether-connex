package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.ssl.NotSslRecordException;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class CoalescedClientHelloTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    // A TLS 1.3 handshake is two round trips. The bound is what turns a pump that stops making
    // progress into a failed assertion rather than a build that hangs.
    private static final int MAX_HANDSHAKE_ROUNDS = 16;

    private static SelfSignedCertificate certificate;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    @BeforeAll
    @SuppressWarnings("deprecation")
    static void issueACertificateForTheHostTheInitiatorAsksFor() throws Exception {
        certificate = new SelfSignedCertificate(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @AfterAll
    @SuppressWarnings("deprecation")
    static void removeTheCertificateFiles() {
        if (certificate != null) {
            certificate.delete();
        }
    }

    @Test
    void aClientHelloArrivingInTheSameReadAsTheSwitchFrameCompletesTheHandshake() {
        final SslHandler initiator = initiatorHandler();
        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiator);
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(acceptorChannel, delivered);
        try {
            acceptorChannel.writeInbound(oneRead(acceptorChannel,
                    framed(helloBody("switch")), drainOutbound(initiatorChannel)));
            final SslHandler acceptor =
                    (SslHandler) acceptorChannel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER);
            pump(initiatorChannel, acceptorChannel);

            assertThat(initiator.handshakeFuture().isSuccess())
                    .as("the initiator wrote its ClientHello the moment its own handler was added, "
                            + "and on the acceptor that record arrived in the same read as the frame "
                            + "the handover is bound to")
                    .isTrue();
            assertThat(acceptor.handshakeFuture().isSuccess()).isTrue();
        } finally {
            release(initiatorChannel);
            release(acceptorChannel);
        }
    }

    @Test
    void aPacketWrittenOverTheProtectedChannelAfterwardsIsDeliveredToItsListener() {
        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiatorHandler());
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(acceptorChannel, delivered);
        try {
            acceptorChannel.writeInbound(oneRead(acceptorChannel,
                    framed(helloBody("switch")), drainOutbound(initiatorChannel)));
            pump(initiatorChannel, acceptorChannel);

            initiatorChannel.writeOutbound(oneRead(initiatorChannel, framed(helloBody("after-tls"))));
            pump(initiatorChannel, acceptorChannel);

            assertThat(delivered)
                    .as("the framing layer picks up exactly where the handover left it, so a packet "
                            + "sent inside the protected channel is decoded and dispatched as any "
                            + "other is")
                    .containsExactly("switch", "after-tls");
        } finally {
            release(initiatorChannel);
            release(acceptorChannel);
        }
    }

    @Test
    void plaintextAThirdPartyAppendedBehindTheClientHelloNeverReachesAListener() {
        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiatorHandler());
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(acceptorChannel, delivered);
        try {
            // The injection the check exists to close: a third party on the path appends a
            // well-formed packet of its own behind the initiator's first TLS record, so that an end
            // buffering across the switch would hand it to a listener as though it had been
            // decrypted. Nothing here is the initiator's and nothing here is encrypted.
            final Throwable refusal = catchThrowable(() -> acceptorChannel.writeInbound(oneRead(acceptorChannel,
                    framed(helloBody("switch")), drainOutbound(initiatorChannel),
                    framed(helloBody("injected")))));
            pump(initiatorChannel, acceptorChannel);

            assertThat(delivered)
                    .as("the appended packet is handed to the handler now protecting the channel "
                            + "rather than to the framing layer, so nothing above ever sees it as a "
                            + "packet")
                    .containsExactly("switch");
            assertThat(refusal)
                    .as("it is the handler protecting the channel that refuses them, reading them as "
                            + "records it cannot account for rather than a frame decoder reading them "
                            + "as packets - and it says so with a type, which is what a caller catches")
                    .isInstanceOf(DecoderException.class)
                    .hasRootCauseInstanceOf(NotSslRecordException.class);
            assertThat(refusal)
                    .as("it keeps that type rather than being rewritten into a violation of ours: this "
                            + "framework never read these bytes, and what it did identify as packets "
                            + "behind a handover it refuses itself, with AC3006")
                    .isNotInstanceOf(ProtocolViolationException.class);
            assertThat(acceptorChannel.isOpen())
                    .as("bytes that are not the peer's records end the connection rather than being "
                            + "skipped over and the handshake carrying on around them")
                    .isFalse();
        } finally {
            release(initiatorChannel);
            release(acceptorChannel);
        }
    }

    private static SslHandler initiatorHandler() {
        return (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(firstBoundary(HANDSHAKE, CryptoHandover.Role.INITIATOR, peer()));
    }

    // TlsCryptoStage answers only at a connection's first boundary, where there is no framing layer
    // yet and nothing can have been cumulated. The shape this test is about hands over at a later
    // one, so this stage asks that stage for the handler it builds at a first boundary and installs
    // it at the switch instead: a real SslHandler running a real session, at the boundary a
    // switch-then-encrypt protocol reaches it from.
    private static CryptoStage acceptorStage() {
        return handover -> PLAY.equals(handover.entering())
                ? acceptorTls.handoverAt(firstBoundary(handover.entering(), handover.role(),
                        handover.remoteAddress()))
                : null;
    }

    private static CryptoHandover firstBoundary(final @NotNull PhaseId entering,
                                                final @NotNull CryptoHandover.Role role,
                                                final @NotNull SocketAddress remoteAddress) {
        return new CryptoHandover(null, entering, remoteAddress, role);
    }

    private static SocketAddress peer() {
        return InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);
    }

    private static void install(final @NotNull EmbeddedChannel channel,
                                final @NotNull List<String> delivered) {
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> HANDSHAKE.equals(phase)
                        ? new Switcher(channel, connection, delivered)
                        : new Recorder(delivered));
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

    private static void pump(final @NotNull EmbeddedChannel initiator, final @NotNull EmbeddedChannel acceptor) {
        for (int round = 0; round < MAX_HANDSHAKE_ROUNDS; round++) {
            if (!(pass(initiator, acceptor) | pass(acceptor, initiator))) {
                return;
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
                // A refused handshake surfaces both here, wrapped by the pipeline, and on the
                // handshake future. The future is what the assertions read; this pump only has to
                // keep going until the bytes stop.
            } finally {
                record.release();
            }
        }
        return moved;
    }

    private static void release(final @NotNull EmbeddedChannel channel) {
        // close() on a channel that still holds a live TLS session writes a close_notify record
        // that releaseOutbound(), called before the close, never sees and so never releases;
        // finishAndReleaseAll() after the close catches that record along with anything else left.
        channel.releaseInbound();
        channel.releaseOutbound();
        channel.close();
        channel.finishAndReleaseAll();
    }

    // Everything a peer wrote before waiting arrives as one read, which is what the framing layer
    // cumulates whole before it dispatches the first frame out of it. Allocated through the channel
    // so Netty's leak detector watches it.
    private static ByteBuf oneRead(final @NotNull Channel channel, final byte[]... runs) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (final byte[] run : runs) {
            stream.writeBytes(run);
        }
        final byte[] bytes = stream.toByteArray();
        return channel.alloc().buffer(bytes.length).writeBytes(bytes);
    }

    private static byte[] drainOutbound(final @NotNull EmbeddedChannel channel) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        ByteBuf written;
        while ((written = channel.readOutbound()) != null) {
            try {
                final byte[] run = new byte[written.readableBytes()];
                written.readBytes(run);
                stream.writeBytes(run);
            } finally {
                written.release();
            }
        }
        return stream.toByteArray();
    }

    private static byte[] helloBody(final @NotNull String name) {
        final ByteBuf scratch = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(scratch);
            buffer.writeVarInt(HELLO_ID);
            buffer.writeString(name);
            final byte[] body = new byte[scratch.readableBytes()];
            scratch.readBytes(body);
            return body;
        } finally {
            scratch.release();
        }
    }

    private static byte[] framed(final byte[] payload) {
        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.writeBytes(varIntOf(payload.length));
        frame.writeBytes(payload);
        return frame.toByteArray();
    }

    private static byte[] varIntOf(final int value) {
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            encoded.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        encoded.write(remaining);
        return encoded.toByteArray();
    }

    private static X509ExtendedTrustManager trustManagerAccepting(final @NotNull X509Certificate accepted)
            throws Exception {
        // An empty key store loaded with one certificate, so what this test trusts is that
        // certificate and never whatever the machine running it happens to trust.
        final KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", accepted);
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return (X509ExtendedTrustManager) factory.getTrustManagers()[0];
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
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

    static final class Recorder implements HelloListener {

        private final List<String> delivered;

        Recorder(final @NotNull List<String> delivered) {
            this.delivered = delivered;
        }

        @Override
        public void onHello(final Hello packet) {
            this.delivered.add(packet.name());
        }
    }

    // The documented order for a late handover: hand over on the packet the switch is bound to, then
    // move the connection. Both run from inside the dispatch of that packet, which is exactly where
    // whatever followed it in the same read is still sitting undecoded in the decoder's cumulation.
    static final class Switcher implements HelloListener {

        private final EmbeddedChannel channel;

        private final Connection connection;

        private final List<String> delivered;

        Switcher(final @NotNull EmbeddedChannel channel,
                 final @NotNull Connection connection,
                 final @NotNull List<String> delivered) {
            this.channel = channel;
            this.connection = connection;
            this.delivered = delivered;
        }

        @Override
        public void onHello(final Hello packet) {
            this.delivered.add(packet.name());
            CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY, acceptorStage(),
                    CryptoHandover.Role.ACCEPTOR);
            this.connection.enterPhase(PLAY);
        }
    }
}
