package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnixDomainSocketAddress;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TlsCryptoStageTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final String CERTIFIED_HOST = "correct.example";

    private static final String OTHER_HOST = "wrong.example";

    private static final int PORT = 25565;

    // Unresolved so no test here ever touches DNS; only the host string and the port are read.
    private static final SocketAddress INITIATOR_ADDRESS =
            InetSocketAddress.createUnresolved("initiator.example", 51000);

    // A TLS 1.3 handshake is two round trips. The bound is what turns a pump that stops making
    // progress into a failed assertion rather than a build that hangs.
    private static final int MAX_HANDSHAKE_ROUNDS = 16;

    private static SelfSignedCertificate certificate;

    private static X509ExtendedTrustManager trustManager;

    @BeforeAll
    @SuppressWarnings("deprecation")
    static void issueACertificateForOneHostOnly() throws Exception {
        certificate = new SelfSignedCertificate(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
    }

    @AfterAll
    @SuppressWarnings("deprecation")
    static void removeTheCertificateFiles() {
        if (certificate != null) {
            certificate.delete();
        }
    }

    @Test
    void aPlainTrustManagerIsRefusedNamingTheExtendedInterfaceAndWhyItIsRequired() {
        assertThatThrownBy(() -> TlsCryptoStage.forInitiator(new PlainTrustManager()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("javax.net.ssl.X509ExtendedTrustManager")
                .hasMessageContaining("hostname verification")
                .hasMessageContaining("GHSA-p85m-gvr3-788c");
    }

    @Test
    void anExtendedTrustManagerIsAcceptedAndAnsweredWithATlsHandler() {
        final ChannelHandler handler = TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(firstBoundary(CryptoHandover.Role.INITIATOR, peer(CERTIFIED_HOST)));

        assertThat(handler)
                .as("the rejection above is about which trust manager interface is required, not "
                        + "about refusing a caller's trust manager at all")
                .isInstanceOf(SslHandler.class);
    }

    @Test
    void aCertificateThatNamesADifferentHostThanTheOneBeingTalkedToFailsTheHandshake() {
        final SslHandler initiator = initiatorHandlerFor(OTHER_HOST);

        final Throwable refusal = handshakeCause(initiator, acceptorHandler());

        assertThat(refusal)
                .as("the certificate is trusted, unexpired and TLS 1.3 on both ends; the one thing "
                        + "wrong with it is the name it carries, and that alone must end the "
                        + "handshake")
                .isInstanceOf(SSLHandshakeException.class)
                .hasMessageContaining(OTHER_HOST);
    }

    @Test
    void aCertificateThatNamesTheHostBeingTalkedToCompletesTheHandshake() {
        final SslHandler initiator = initiatorHandlerFor(CERTIFIED_HOST);

        final Throwable refusal = handshakeCause(initiator, acceptorHandler());

        assertThat(refusal)
                .as("a stage that failed every handshake would satisfy the mismatch test without "
                        + "verifying anything, and omitting the peer host does exactly that")
                .isNull();
    }

    @Test
    void theSameMismatchedCertificateCompletesTheHandshakeOnceHostnameVerificationIsTurnedOff()
            throws Exception {
        // The same trust manager, the same certificate, the same TLS 1.3 and the same wrong host as
        // the mismatch test, built without this stage so that verification can be turned off - which
        // this stage publishes no way to do.
        final SslHandler initiator = SslContextBuilder.forClient()
                .trustManager(trustManager)
                .protocols("TLSv1.3")
                .endpointIdentificationAlgorithm(null)
                .build()
                .newHandler(ByteBufAllocator.DEFAULT, OTHER_HOST, PORT);

        final Throwable refusal = handshakeCause(initiator, acceptorHandler());

        assertThat(refusal)
                .as("with the hostname check removed the very same fixture succeeds, so nothing "
                        + "else about it - the trust chain, the validity dates, the protocol - can "
                        + "be what failed the mismatch test")
                .isNull();
    }

    @Test
    void everyBoundaryAfterTheConnectionsFirstIsAnsweredWithNothing() {
        final CryptoStage stage = TlsCryptoStage.forInitiator(trustManager);

        assertThat(stage.handoverAt(new CryptoHandover(
                HANDSHAKE, PLAY, peer(CERTIFIED_HOST), CryptoHandover.Role.INITIATOR)))
                .as("this stage encrypts from the first byte, so every later boundary is one it "
                        + "has already handed over at and must not hand over at twice")
                .isNull();
    }

    @Test
    void aStageBuiltForOneEndOfTheConnectionRefusesToAnswerForTheOther() {
        final CryptoStage initiatorStage = TlsCryptoStage.forInitiator(trustManager);

        assertThatThrownBy(() -> initiatorStage.handoverAt(
                firstBoundary(CryptoHandover.Role.ACCEPTOR, peer(CERTIFIED_HOST))))
                .as("answering with nothing would leave the acceptor in the clear, which is the "
                        + "one outcome a misconfiguration here must not have")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INITIATOR")
                .hasMessageContaining("ACCEPTOR");
    }

    @Test
    void aPeerAddressCarryingNoHostToCheckIsRefusedRatherThanEncryptedWithoutTheCheck() {
        final CryptoStage stage = TlsCryptoStage.forInitiator(trustManager);
        final SocketAddress addressWithoutAHost = UnixDomainSocketAddress.of("/dev/null");

        assertThatThrownBy(() -> stage.handoverAt(
                firstBoundary(CryptoHandover.Role.INITIATOR, addressWithoutAHost)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(UnixDomainSocketAddress.class.getName())
                .hasMessageContaining("certificate");
    }

    @Test
    void forInitiatorRejectsANullTrustManager() {
        assertThatThrownBy(() -> TlsCryptoStage.forInitiator(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("trustManager");
    }

    @Test
    @SuppressWarnings("deprecation")
    void forAcceptorRejectsANullPrivateKey() {
        assertThatThrownBy(() -> TlsCryptoStage.forAcceptor(null, certificate.cert()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("privateKey");
    }

    @Test
    @SuppressWarnings("deprecation")
    void forAcceptorRejectsAnEmptyCertificateChain() {
        assertThatThrownBy(() -> TlsCryptoStage.forAcceptor(certificate.key()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty chain");
    }

    @Test
    @SuppressWarnings("deprecation")
    void forAcceptorRejectsANullCertificateInTheChain() {
        assertThatThrownBy(() -> TlsCryptoStage.forAcceptor(
                certificate.key(), certificate.cert(), null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("certificateChain element");
    }

    @Test
    void handoverAtRejectsANullHandover() {
        final CryptoStage stage = TlsCryptoStage.forInitiator(trustManager);

        assertThatThrownBy(() -> stage.handoverAt(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("handover");
    }

    @Test
    @SuppressWarnings("deprecation")
    void aStageBuiltForTheAcceptorRefusesToAnswerForTheInitiator() {
        final CryptoStage acceptorStage =
                TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());

        assertThatThrownBy(() -> acceptorStage.handoverAt(
                firstBoundary(CryptoHandover.Role.INITIATOR, peer(CERTIFIED_HOST))))
                .as("this is the role-refusal test's mirror image: the acceptor side of the same "
                        + "misconfiguration must be refused exactly as the initiator side is")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCEPTOR")
                .hasMessageContaining("INITIATOR");
    }

    @Test
    @SuppressWarnings("deprecation")
    void anAcceptorStageAnswersEveryBoundaryAfterTheFirstWithNothing() {
        final CryptoStage stage = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());

        assertThat(stage.handoverAt(new CryptoHandover(
                HANDSHAKE, PLAY, INITIATOR_ADDRESS, CryptoHandover.Role.ACCEPTOR)))
                .as("forAcceptor is otherwise only ever exercised on its happy path, which never "
                        + "reaches a boundary later than the connection's first")
                .isNull();
    }

    @Test
    void noPipelineTypeAppearsOnThisStagesOwnPublicSurface() {
        final List<Class<?>> published = Arrays.stream(TlsCryptoStage.class.getMethods())
                .filter(method -> method.getDeclaringClass() == TlsCryptoStage.class)
                .flatMap(method -> Stream.concat(
                        Arrays.stream(method.getParameterTypes()),
                        Stream.of(method.getReturnType())))
                .toList();

        assertThat(published)
                .as("the filter above must actually have matched a method, or this assertion has "
                        + "checked nothing")
                .isNotEmpty();
        assertThat(published)
                .as("the factories this class adds to the one inherited question must not put a "
                        + "context, a pipeline or a channel in front of a caller either")
                .doesNotContain(ChannelHandlerContext.class, ChannelPipeline.class, Channel.class);
    }

    @Test
    void theHandlerHandedBackIsNeverTheSameInstanceTwice() {
        final CryptoStage stage = TlsCryptoStage.forInitiator(trustManager);
        final SocketAddress address = peer(CERTIFIED_HOST);

        final ChannelHandler first = stage.handoverAt(
                firstBoundary(CryptoHandover.Role.INITIATOR, address));
        final ChannelHandler second = stage.handoverAt(
                firstBoundary(CryptoHandover.Role.INITIATOR, address));

        assertThat(first)
                .as("a handler holding a session belongs to one connection, and Netty refuses to "
                        + "install one instance in two pipelines")
                .isNotSameAs(second);
    }

    @Test
    void theInitiatorPinsHttpsEndpointIdentificationExplicitlyRatherThanInheritingItsDefault() {
        final SslHandler handler = initiatorHandlerFor(CERTIFIED_HOST);

        assertThat(handler.engine().getSSLParameters().getEndpointIdentificationAlgorithm())
                .as("SslContextBuilder.forClient() reads its own default from the "
                        + "io.netty.handler.ssl.defaultEndpointVerificationAlgorithm system "
                        + "property in a static initializer this class does not control; this "
                        + "stage sets the algorithm itself so nothing outside it can turn hostname "
                        + "verification off")
                .isEqualTo("HTTPS");
    }

    @Test
    void aResolvedAddressCarryingNoHostnameIsCheckedAgainstItsLiteralAddressNotAReverseDnsName()
            throws Exception {
        final SocketAddress resolvedWithNoHostname =
                new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), PORT);

        final SslHandler handler = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(firstBoundary(CryptoHandover.Role.INITIATOR, resolvedWithNoHostname));

        assertThat(handler.engine().getPeerHost())
                .as("InetSocketAddress.getHostName() would perform a reverse DNS lookup here - "
                        + "blocking the event loop and checking the certificate against a name the "
                        + "peer's own network operator controls - where getHostString() reads back "
                        + "the literal address instead")
                .isEqualTo("127.0.0.1");
        assertThat(handler.engine().getPeerPort())
                .as("the port is read from the same address and must survive alongside the host")
                .isEqualTo(PORT);
    }

    @Test
    void aResolvedAddressCarryingAHostnameIsCheckedAgainstThatHostname() {
        final SocketAddress resolvedWithAHostname = new InetSocketAddress("localhost", PORT);

        final SslHandler handler = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(firstBoundary(CryptoHandover.Role.INITIATOR, resolvedWithAHostname));

        assertThat(handler.engine().getPeerHost())
                .as("a resolved address whose InetAddress already carries a hostname must be "
                        + "checked against that hostname exactly as an unresolved one is")
                .isEqualTo("localhost");
        assertThat(handler.engine().getPeerPort()).isEqualTo(PORT);
    }

    @Test
    void theEnabledProtocolIsPinnedToTls13AloneOnBothEnds() {
        final SslHandler initiator = initiatorHandlerFor(CERTIFIED_HOST);
        final SslHandler acceptor = acceptorHandler();

        assertThat(initiator.engine().getEnabledProtocols())
                .as("widening the pin, or dropping it, must be visible without a handshake")
                .containsExactly("TLSv1.3");
        assertThat(acceptor.engine().getEnabledProtocols())
                .containsExactly("TLSv1.3");
    }

    private static SslHandler initiatorHandlerFor(final String peerHost) {
        return (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(firstBoundary(CryptoHandover.Role.INITIATOR, peer(peerHost)));
    }

    @SuppressWarnings("deprecation")
    private static SslHandler acceptorHandler() {
        return (SslHandler) TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert())
                .handoverAt(firstBoundary(CryptoHandover.Role.ACCEPTOR, INITIATOR_ADDRESS));
    }

    private static CryptoHandover firstBoundary(final CryptoHandover.Role role,
                                                final SocketAddress remoteAddress) {
        return new CryptoHandover(null, HANDSHAKE, remoteAddress, role);
    }

    private static SocketAddress peer(final String host) {
        return InetSocketAddress.createUnresolved(host, PORT);
    }

    private static Throwable handshakeCause(final SslHandler initiator, final SslHandler acceptor) {
        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiator);
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel(acceptor);
        try {
            for (int round = 0; round < MAX_HANDSHAKE_ROUNDS; round++) {
                if (!(pass(initiatorChannel, acceptorChannel) | pass(acceptorChannel, initiatorChannel))) {
                    break;
                }
            }
            assertThat(initiator.handshakeFuture().isDone())
                    .as("the handshake must have reached an answer, or what follows asserts "
                            + "nothing about either outcome")
                    .isTrue();
            return initiator.handshakeFuture().cause();
        } finally {
            release(initiatorChannel);
            release(acceptorChannel);
        }
    }

    private static boolean pass(final EmbeddedChannel from, final EmbeddedChannel to) {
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
                // handshake future. The future is what the assertions read, because it says which
                // end refused; this pump only has to keep going until the bytes stop.
            } finally {
                record.release();
            }
        }
        return moved;
    }

    private static void release(final EmbeddedChannel channel) {
        // close() on a channel that still holds a live TLS session writes a close_notify record
        // that releaseOutbound(), called before the close, never sees and so never releases;
        // finishAndReleaseAll() after the close catches that record along with anything else left.
        channel.releaseInbound();
        channel.releaseOutbound();
        channel.close();
        channel.finishAndReleaseAll();
    }

    private static X509ExtendedTrustManager trustManagerAccepting(final X509Certificate accepted)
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

    // A trust manager that is plain rather than extended, which exists only to be refused. Every
    // check throws, so it can never accept a peer even if a change let it through.
    private static final class PlainTrustManager implements X509TrustManager {

        @Override
        public void checkClientTrusted(final X509Certificate[] chain, final String authType)
                throws CertificateException {
            throw new CertificateException("This trust manager exists only to be refused.");
        }

        @Override
        public void checkServerTrusted(final X509Certificate[] chain, final String authType)
                throws CertificateException {
            throw new CertificateException("This trust manager exists only to be refused.");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
