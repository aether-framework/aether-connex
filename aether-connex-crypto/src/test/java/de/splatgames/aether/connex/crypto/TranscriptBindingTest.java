package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SSLKeyException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class TranscriptBindingTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final SocketAddress ACCEPTOR_ADDRESS =
            InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);

    private static final SocketAddress INITIATOR_ADDRESS =
            InetSocketAddress.createUnresolved("initiator.example", 51000);

    private static final int MAX_HANDSHAKE_ROUNDS = 16;

    // Spelled out here rather than read off the production class: the label is part of the wire
    // contract, so a change to it must fail a test rather than silently stop two deployed ends
    // agreeing.
    private static final String EXPORTER_LABEL = "EXPERIMENTAL aether-connex prologue binding";

    private static final byte[] PROLOGUE_DIGEST = digestOf("the plaintext prologue as it was sent");

    private static final byte[] PROLOGUE_DIGEST_ONE_BIT_APART = flipOneBitOf(PROLOGUE_DIGEST);

    private static SelfSignedCertificate certificate;

    private static X509ExtendedTrustManager trustManager;

    private static Session firstConnection;

    private static Session secondConnection;

    @BeforeAll
    @SuppressWarnings("deprecation")
    static void handshakeTwiceOverTwoIndependentConnections() throws Exception {
        certificate = new SelfSignedCertificate(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
        firstConnection = handshake();
        secondConnection = handshake();
    }

    @AfterAll
    @SuppressWarnings("deprecation")
    static void removeTheCertificateFiles() {
        if (certificate != null) {
            certificate.delete();
        }
    }

    @Test
    void theConfirmationIsExactlyWhatThePlatformsOwnExporterReturnsWithThePrologueAsItsContext()
            throws Exception {
        final byte[] fromTheFramework =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();

        final byte[] fromThePlatform = firstConnection.initiator().exportKeyingMaterialData(
                EXPORTER_LABEL, PROLOGUE_DIGEST, TranscriptBinding.CONFIRMATION_LENGTH);

        assertThat(fromTheFramework)
                .as("the confirmation is the platform's exporter output over this prologue and "
                        + "nothing this repository computed on top of it, and the label, the "
                        + "context and the length are all part of what two ends have to agree on")
                .isEqualTo(fromThePlatform);
    }

    @Test
    void aPrologueDifferingInOneBitDerivesADifferentConfirmationUnderTheSameSession() {
        final byte[] asSent =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final byte[] asRewritten = TranscriptBinding
                .over(firstConnection.initiator(), PROLOGUE_DIGEST_ONE_BIT_APART).confirmation();

        assertThat(asRewritten)
                .as("the session is the same for both, so if the prologue did not reach the "
                        + "exporter's context argument these two would be the same value and the "
                        + "binding would bind nothing")
                .isNotEqualTo(asSent);
    }

    @Test
    void aSingleAlteredByteAnywhereInThePlaintextPrologueMakesTheBindingFail() {
        final byte[] confirmationForTheRealPrologue =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final TranscriptBinding peerThatSawARewrittenPrologue =
                TranscriptBinding.over(firstConnection.acceptor(), PROLOGUE_DIGEST_ONE_BIT_APART);

        assertThatThrownBy(() -> peerThatSawARewrittenPrologue.verify(confirmationForTheRealPrologue))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3005")
                .hasMessageContaining("plaintext prologue");
    }

    @Test
    void everyBytePositionOfThePrologueDigestChangesTheConfirmationWhenItChanges() {
        final byte[] asSent =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();

        for (int position = 0; position < PROLOGUE_DIGEST.length; position++) {
            final byte[] altered = PROLOGUE_DIGEST.clone();
            altered[position] ^= (byte) 0x01;

            assertThat(TranscriptBinding.over(firstConnection.initiator(), altered).confirmation())
                    .as("a byte at position " + position + " that no confirmation depends on is a "
                            + "byte of the prologue a relay could rewrite unnoticed")
                    .isNotEqualTo(asSent);
        }
    }

    @Test
    void aConfirmationValueTakenFromADifferentTlsSessionIsRejected() {
        final byte[] capturedFromAnotherConnection =
                TranscriptBinding.over(secondConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final TranscriptBinding thisConnection =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST);

        assertThatThrownBy(() -> thisConnection.verify(capturedFromAnotherConnection))
                .as("the prologue is byte for byte the same in both, so the only thing that differs "
                        + "is the session - which is what stops a value captured once from being "
                        + "replayed for ever")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3005")
                .hasMessageContaining("different session");
    }

    @Test
    void twoTlsSessionsDeriveDifferentConfirmationsFromOneUnchangedPrologue() {
        final byte[] first =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final byte[] second =
                TranscriptBinding.over(secondConnection.initiator(), PROLOGUE_DIGEST).confirmation();

        assertThat(second)
                .as("a bare hash of the prologue would be equal here, which is precisely what a "
                        + "relay terminating TLS on both sides would forward unchanged")
                .isNotEqualTo(first);
    }

    @Test
    void theConfirmationIsNoPlainDigestOfThePrologueItBinds() throws Exception {
        final byte[] confirmation =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();

        assertThat(confirmation)
                .as("keyed to the session, so it is neither the digest handed in")
                .isNotEqualTo(PROLOGUE_DIGEST);
        assertThat(confirmation)
                .as("nor that digest hashed again, which is the shape a reader would most easily "
                        + "mistake this for")
                .isNotEqualTo(MessageDigest.getInstance("SHA-256").digest(PROLOGUE_DIGEST));
    }

    @Test
    void bothEndsOfOneHandshakeDeriveTheSameConfirmationForTheSamePrologue() {
        final byte[] initiatorSide =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final byte[] acceptorSide =
                TranscriptBinding.over(firstConnection.acceptor(), PROLOGUE_DIGEST).confirmation();

        assertThat(acceptorSide)
                .as("nothing above could be checked at all if the two ends of one connection "
                        + "derived different values from the same prologue")
                .isEqualTo(initiatorSide);
    }

    @Test
    void aPeerThatSawTheSamePrologueOverTheSameSessionIsAccepted() {
        final byte[] fromTheInitiator =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation();
        final TranscriptBinding acceptor =
                TranscriptBinding.over(firstConnection.acceptor(), PROLOGUE_DIGEST);

        assertThatCode(() -> acceptor.verify(fromTheInitiator))
                .as("a binding that refused everything would satisfy every rejection above without "
                        + "verifying anything")
                .doesNotThrowAnyException();
    }

    @Test
    void anEmptyPrologueDigestIsRefusedBecauseTls13ReadsAnEmptyExporterContextAsAnAbsentOne() {
        assertThatThrownBy(() -> TranscriptBinding.over(firstConnection.initiator(), new byte[0]))
                .as("an empty context is the one input that would derive the same value for every "
                        + "prologue, and the exporter accepts it silently")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("binds nothing")
                .hasMessageContaining("absent");
    }

    @Test
    void aPrologueDigestLongerThanAnExporterContextIsRefusedNamingBothLengths() {
        assertThatThrownBy(() -> TranscriptBinding.over(firstConnection.initiator(), new byte[256]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("256")
                .hasMessageContaining("255");
    }

    @Test
    void aOneByteDigestIsRefusedNamingBothTheOfferedAndTheRequiredLength() {
        assertThatThrownBy(() -> TranscriptBinding.over(firstConnection.initiator(), new byte[] {0x5a}))
                .as("a one-byte value is non-empty, so the empty-context guard alone would let it "
                        + "through even though it distinguishes only 256 prologues")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1")
                .hasMessageContaining("32");
    }

    @Test
    void aPrologueDigestOfExactlyTheMinimumLengthIsAccepted() {
        final byte[] shortestAccepted = new byte[32];
        Arrays.fill(shortestAccepted, (byte) 0x5a);

        assertThat(TranscriptBinding.over(firstConnection.initiator(), shortestAccepted).confirmation())
                .as("the refusal above is about the byte short of the floor, not about the floor itself")
                .hasSize(TranscriptBinding.CONFIRMATION_LENGTH);
    }

    @Test
    void aPrologueDigestOfExactlyTheLongestExporterContextIsAccepted() {
        final byte[] longestContext = new byte[255];
        Arrays.fill(longestContext, (byte) 0x5a);

        assertThat(TranscriptBinding.over(firstConnection.initiator(), longestContext).confirmation())
                .as("the refusal above is about the byte past the limit, not about the limit itself")
                .hasSize(TranscriptBinding.CONFIRMATION_LENGTH);
    }

    @Test
    void aSessionWhoseHandshakeHasNotCompletedIsRefusedRatherThanBoundToNoKeyingMaterial() {
        final SslHandler beforeItsHandshakeHasRun = (SslHandler) TlsCryptoStage
                .forInitiator(trustManager)
                .handoverAt(new CryptoHandover(
                        null, HANDSHAKE, ACCEPTOR_ADDRESS, CryptoHandover.Role.INITIATOR));
        final SSLSession placeholder = beforeItsHandshakeHasRun.engine().getSession();

        assertThatThrownBy(() -> TranscriptBinding.over(placeholder, PROLOGUE_DIGEST))
                .as("a stage answers with its handler before any byte has been exchanged, so the "
                        + "session at that moment is a placeholder that has not negotiated a protocol "
                        + "at all yet, which is the platform's SSLKeyException decline")
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(SSLKeyException.class)
                .hasMessageContaining("could not generate")
                .hasMessageContaining("handshake has succeeded");
    }

    @Test
    void aSessionPumpedThroughExactlyOneRoundOfTheHandshakeHasNegotiatedAProtocolButNoExporterSecretYet() {
        final SslHandler initiator = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(new CryptoHandover(
                        null, HANDSHAKE, ACCEPTOR_ADDRESS, CryptoHandover.Role.INITIATOR));
        final SslHandler acceptor =
                (SslHandler) TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert())
                        .handoverAt(new CryptoHandover(
                                null, HANDSHAKE, INITIATOR_ADDRESS, CryptoHandover.Role.ACCEPTOR));
        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiator);
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel(acceptor);
        try {
            // Exactly one round: the acceptor has read the client hello and answered, so its session
            // has negotiated TLS 1.3 already, but its own exporter master secret is captured only once
            // the handshake finishes - a distinct decline from a session that has not started at all.
            pass(initiatorChannel, acceptorChannel);
            pass(acceptorChannel, initiatorChannel);
            final SSLSession midHandshake = acceptor.engine().getSession();

            assertThatThrownBy(() -> TranscriptBinding.over(midHandshake, PROLOGUE_DIGEST))
                    .as("this is the platform's IllegalStateException decline, not the SSLKeyException "
                            + "one a never-started session reports")
                    .isInstanceOf(IllegalStateException.class)
                    .hasCauseExactlyInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no keying material")
                    .hasMessageContaining("handshake has succeeded");
        } finally {
            release(initiatorChannel);
            release(acceptorChannel);
        }
    }

    @Test
    void aProviderThatNeverOverrodeTheExporterIsRefusedNamingTheOperationAsUnsupported() {
        assertThatThrownBy(
                () -> TranscriptBinding.over(new UnsupportedExportingSession(), PROLOGUE_DIGEST))
                .as("ExtendedSSLSession.exportKeyingMaterialData throws UnsupportedOperationException "
                        + "by default, which is what a provider that never implemented it reports - a "
                        + "different decline from a session that simply has not finished its handshake")
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("unsupported")
                .hasMessageContaining("exportKeyingMaterialKey");
    }

    @Test
    void anExporterThatReturnsNullIsRefusedRatherThanLeftToThrowFromConfirmation() {
        final ExtendedSSLSession session = new ControllableExportingSession(length -> null);

        assertThatThrownBy(() -> TranscriptBinding.over(session, PROLOGUE_DIGEST))
                .as("over is the boundary that accepted an arbitrary ExtendedSSLSession, so it is the "
                        + "one place a provider's null answer has to be caught rather than surfacing "
                        + "later as a NullPointerException out of confirmation()")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no keying material");
    }

    @Test
    void anExporterThatReturnsTheWrongLengthIsRefusedRatherThanTrusted() {
        final ExtendedSSLSession session =
                new ControllableExportingSession(length -> new byte[5]);

        assertThatThrownBy(() -> TranscriptBinding.over(session, PROLOGUE_DIGEST))
                .as("confirmation() is published as always CONFIRMATION_LENGTH bytes, so a provider "
                        + "that returns a different length is refused here rather than believed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("5 bytes")
                .hasMessageContaining(String.valueOf(TranscriptBinding.CONFIRMATION_LENGTH));
    }

    @Test
    void theBindingIsNotAffectedByTheProviderMutatingTheArrayItReturned() {
        final byte[] providerOwned = new byte[TranscriptBinding.CONFIRMATION_LENGTH];
        Arrays.fill(providerOwned, (byte) 0x11);
        final ExtendedSSLSession session = new ControllableExportingSession(length -> providerOwned);

        final TranscriptBinding binding = TranscriptBinding.over(session, PROLOGUE_DIGEST);
        final byte[] beforeMutation = binding.confirmation();
        Arrays.fill(providerOwned, (byte) 0x22);

        assertThat(binding.confirmation())
                .as("the array over() received has to be copied at the boundary, or a provider that "
                        + "retains and later mutates what it returned would change this binding's own "
                        + "state after construction, falsifying \"immutable and safe to share\"")
                .isEqualTo(beforeMutation);
    }

    @Test
    void anSslSessionThatExportsNoKeyingMaterialAtAllIsRefusedNamingTheInterfaceItIsNot() {
        assertThatThrownBy(() -> TranscriptBinding.over(new NonExportingSession(), PROLOGUE_DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(NonExportingSession.class.getName())
                .hasMessageContaining("javax.net.ssl.ExtendedSSLSession");
    }

    @Test
    void aConfirmationOfTheWrongLengthIsRefusedAsTheMismatchItIs() {
        final TranscriptBinding binding =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST);
        final byte[] truncated =
                Arrays.copyOf(binding.confirmation(), TranscriptBinding.CONFIRMATION_LENGTH - 1);

        assertThatThrownBy(() -> binding.verify(truncated))
                .as("a short value is not this connection's confirmation either, and a code of its "
                        + "own would tell a peer which of its guesses had the right shape")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3005");
    }

    @Test
    void theViolationCarriesAc3005AndDisclosesNeitherTheExpectedNorTheReceivedValue() {
        final TranscriptBinding binding =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST);
        final byte[] expected = binding.confirmation();
        final byte[] offered = new byte[TranscriptBinding.CONFIRMATION_LENGTH];
        Arrays.fill(offered, (byte) 0x2b);

        final ProtocolViolationException violation = catchThrowableOfType(
                ProtocolViolationException.class, () -> binding.verify(offered));

        assertThat(violation.code())
                .as("the searchable token a developer reads out of a log line")
                .isEqualTo(new DiagnosticCode(3005))
                .isEqualTo(Diagnostics.PROLOGUE_BINDING_MISMATCH);
        assertThat(violation.getMessage())
                .as("the expected value is keying material exported from this session, and a log "
                        + "line carrying it hands the next peer the answer this one failed to give")
                .doesNotContain(HexFormat.of().formatHex(expected))
                .doesNotContain(HexFormat.of().formatHex(offered));
    }

    @Test
    void theConfirmationIsTheLengthTheWireFieldReservesForIt() {
        assertThat(TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation())
                .as("a reader takes exactly this many bytes off the wire before it has a binding to "
                        + "ask, so the published constant and the produced value cannot drift apart")
                .hasSize(TranscriptBinding.CONFIRMATION_LENGTH);
    }

    // Spelled out here rather than read off the production class, for the same reason the label
    // above is: every other length assertion in this file reads CONFIRMATION_LENGTH from the
    // production constant, so a change to that constant would still satisfy every one of them.
    @Test
    void theConfirmationLengthIsThirtyTwoBytes() {
        assertThat(TranscriptBinding.CONFIRMATION_LENGTH).isEqualTo(32);
    }

    @Test
    void theConfirmationIsExactlyThirtyTwoBytesLong() {
        assertThat(TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST).confirmation())
                .hasSize(32);
    }

    @Test
    void theConfirmationIsCopiedOnEveryCallSoOverwritingItCannotChangeTheBinding() {
        final TranscriptBinding binding =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST);
        final byte[] handedOut = binding.confirmation();
        Arrays.fill(handedOut, (byte) 0);

        assertThatCode(() -> binding.verify(
                TranscriptBinding.over(firstConnection.acceptor(), PROLOGUE_DIGEST).confirmation()))
                .as("a caller that wrote the value into a frame and then cleared its own copy would "
                        + "otherwise have cleared the binding's")
                .doesNotThrowAnyException();
    }

    // The class javadoc publishes MessageDigest.isEqual as the comparison verify uses, and nothing
    // else in the repository would notice that call being replaced by a hand-written loop: every test
    // above that exercises verify only checks whether it throws, and Arrays.equals agrees with
    // MessageDigest.isEqual on every input these tests construct. A source scan is the cheapest honest
    // gate against that - PipelineSlotsTest.theReservedSlotCodeIsNamedAtExactlyOneReportSite is the
    // precedent for reading a class's own source rather than its bytecode, which is what a rule about
    // which method is called for rather than what a call returns actually needs.
    @Test
    void verifyComparesWithMessageDigestIsEqualRatherThanAHandWrittenLoop() {
        assertThat(sourceOfTranscriptBinding())
                .as("a constant-time comparison is never written by hand where "
                        + "MessageDigest.isEqual already exists; this is the one place the class "
                        + "makes that promise good rather than merely stating it")
                .contains("MessageDigest.isEqual(");
    }

    private static String sourceOfTranscriptBinding() {
        final CodeSource codeSource = TranscriptBinding.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("the class must have been loaded from a location on disk").isNotNull();
        try {
            final Path classes = Path.of(codeSource.getLocation().toURI());
            final Path file = classes.resolveSibling("../src/main/java/de/splatgames/aether/connex/"
                    + "crypto/TranscriptBinding.java").normalize();
            assertThat(file).as("the class's own source must be where the module keeps it").exists();
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final URISyntaxException | IOException cause) {
            throw new AssertionError("The source of TranscriptBinding has to be readable.", cause);
        }
    }

    @Test
    void overRejectsANullSession() {
        assertThatThrownBy(() -> TranscriptBinding.over(null, PROLOGUE_DIGEST))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("session");
    }

    @Test
    void overRejectsANullPrologueDigest() {
        assertThatThrownBy(() -> TranscriptBinding.over(firstConnection.initiator(), null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("prologueDigest");
    }

    @Test
    void verifyRejectsANullConfirmation() {
        final TranscriptBinding binding =
                TranscriptBinding.over(firstConnection.initiator(), PROLOGUE_DIGEST);

        assertThatThrownBy(() -> binding.verify(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("received");
    }

    private record Session(ExtendedSSLSession initiator, ExtendedSSLSession acceptor) {
    }

    // A completed TLS 1.3 session survives the channel it was negotiated on: the exporter master
    // secret was captured during the handshake and stays readable, which is what lets the channels be
    // released here rather than held open for the whole class.
    @SuppressWarnings("deprecation")
    private static Session handshake() {
        final SslHandler initiator = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(new CryptoHandover(
                        null, HANDSHAKE, ACCEPTOR_ADDRESS, CryptoHandover.Role.INITIATOR));
        final SslHandler acceptor =
                (SslHandler) TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert())
                        .handoverAt(new CryptoHandover(
                                null, HANDSHAKE, INITIATOR_ADDRESS, CryptoHandover.Role.ACCEPTOR));

        final EmbeddedChannel initiatorChannel = new EmbeddedChannel(initiator);
        final EmbeddedChannel acceptorChannel = new EmbeddedChannel(acceptor);
        try {
            for (int round = 0; round < MAX_HANDSHAKE_ROUNDS; round++) {
                if (!(pass(initiatorChannel, acceptorChannel) | pass(acceptorChannel, initiatorChannel))) {
                    break;
                }
            }
            assertThat(initiator.handshakeFuture().isDone())
                    .as("every test below reads a session this handshake produced, so a handshake "
                            + "that never finished would leave them asserting about a placeholder")
                    .isTrue();
            assertThat(initiator.handshakeFuture().cause()).isNull();
            return new Session(
                    (ExtendedSSLSession) initiator.engine().getSession(),
                    (ExtendedSSLSession) acceptor.engine().getSession());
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
            } finally {
                record.release();
            }
        }
        return moved;
    }

    private static void release(final EmbeddedChannel channel) {
        // close() on a channel holding a live TLS session writes a close_notify record that
        // releaseOutbound() before the close never sees; finishAndReleaseAll() after it catches that
        // record along with anything else left.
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

    private static byte[] digestOf(final String prologue) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(prologue.getBytes(StandardCharsets.UTF_8));
        } catch (final NoSuchAlgorithmException impossibleOnAnySupportedRuntime) {
            throw new AssertionError(impossibleOnAnySupportedRuntime);
        }
    }

    private static byte[] flipOneBitOf(final byte[] digest) {
        final byte[] altered = digest.clone();
        altered[altered.length - 1] ^= (byte) 0x01;
        return altered;
    }

    // An SSLSession that is not an ExtendedSSLSession, which is what the session of an SSL provider
    // other than the platform's own looks like. Every method throws, so it can only ever be refused.
    private static final class NonExportingSession implements SSLSession {

        @Override
        public byte[] getId() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLSessionContext getSessionContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getCreationTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getLastAccessedTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void invalidate() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isValid() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void putValue(final String name, final Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object getValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] getValueNames() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getPeerCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getLocalCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getPeerPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getLocalPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getCipherSuite() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getProtocol() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getPeerHost() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPeerPort() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPacketBufferSize() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getApplicationBufferSize() {
            throw new UnsupportedOperationException();
        }
    }

    // An ExtendedSSLSession whose exportKeyingMaterialData is never overridden, so it runs the
    // abstract class's own default body, which throws UnsupportedOperationException. Nothing else on
    // this class is ever called by TranscriptBinding, so nothing else needs a body beyond one that
    // would fail the test loudly if that assumption ever stopped being true.
    private static final class UnsupportedExportingSession extends ExtendedSSLSession {

        @Override
        public String[] getLocalSupportedSignatureAlgorithms() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] getPeerSupportedSignatureAlgorithms() {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] getId() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLSessionContext getSessionContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getCreationTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getLastAccessedTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void invalidate() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isValid() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void putValue(final String name, final Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object getValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] getValueNames() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getPeerCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getLocalCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getPeerPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getLocalPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getCipherSuite() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getProtocol() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getPeerHost() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPeerPort() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPacketBufferSize() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getApplicationBufferSize() {
            throw new UnsupportedOperationException();
        }
    }

    // An ExtendedSSLSession whose exportKeyingMaterialData answers exactly what a test hands it,
    // which is what lets these tests reach the validation over() itself has to do at the boundary
    // rather than trust whatever an arbitrary ExtendedSSLSession implementation returns.
    private static final class ControllableExportingSession extends ExtendedSSLSession {

        private final IntFunction<byte[]> exporter;

        ControllableExportingSession(final IntFunction<byte[]> exporter) {
            this.exporter = exporter;
        }

        @Override
        public byte[] exportKeyingMaterialData(final String label, final byte[] context, final int length) {
            return this.exporter.apply(length);
        }

        @Override
        public String[] getLocalSupportedSignatureAlgorithms() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] getPeerSupportedSignatureAlgorithms() {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] getId() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLSessionContext getSessionContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getCreationTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getLastAccessedTime() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void invalidate() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isValid() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void putValue(final String name, final Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object getValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void removeValue(final String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String[] getValueNames() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getPeerCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Certificate[] getLocalCertificates() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getPeerPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getLocalPrincipal() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getCipherSuite() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getProtocol() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getPeerHost() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPeerPort() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getPacketBufferSize() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getApplicationBufferSize() {
            throw new UnsupportedOperationException();
        }
    }
}
