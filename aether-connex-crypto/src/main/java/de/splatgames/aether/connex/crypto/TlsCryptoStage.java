package de.splatgames.aether.connex.crypto;

import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.ChannelHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Objects;

/**
 * A {@link CryptoStage} that hands the channel over to TLS 1.3 at the connection's first boundary,
 * built entirely out of an audited implementation.
 *
 * <p>This is the default path: the connection is encrypted from its first byte, so no packet of any
 * phase is ever written in the clear. The handover is answered at the one boundary a connection
 * takes before it has read anything - {@link CryptoHandover#leaving()} answers {@code null} there
 * and at no other boundary - and every later boundary is answered with {@code null}. A protocol that
 * deliberately runs a prologue in the clear and switches later does not use this class; it writes
 * the {@link CryptoStage} lambda that says where its own switch point is.
 *
 * <p>Nothing cryptographic is written here. The handler this stage answers with is Netty's own
 * {@code SslHandler} over a {@code javax.net.ssl} engine, and the only decisions this class makes
 * are which end of the connection it is configuring, which name the peer's certificate is checked
 * against, and that the protocol is TLS 1.3.
 *
 * <h2>The peer's name is always checked</h2>
 *
 * <p>An initiator built by {@link #forInitiator(TrustManager)} checks that the certificate the
 * acceptor presents names the host actually being talked to, taken from
 * {@link CryptoHandover#remoteAddress()}. The endpoint identification algorithm that check runs on
 * is set to {@code "HTTPS"} explicitly rather than left to the builder's own default: that default
 * is read once, from a system property, in a static initializer this class does not control, so
 * inheriting it would let something outside this class turn the check off before this class ever
 * runs. There is no switch in this class that turns that off, and a peer address that carries no
 * host to check is refused rather than encrypted without it. That is what
 * {@link #forInitiator(TrustManager)} requiring a {@code javax.net.ssl.X509ExtendedTrustManager} is
 * about as well: only the extended interface is handed the engine that carries the peer's name, and
 * a plain {@code javax.net.ssl.X509TrustManager} is refused rather than quietly accepted, because on
 * this project's Java baseline the OpenSSL path lost hostname verification for exactly those
 * (GHSA-p85m-gvr3-788c, which is also why the build carries a Netty version floor). The refusal is
 * a project policy rather than a mechanism doing work on every provider this class might run on: on
 * the JDK provider, the only one this build ever reaches without {@code netty-tcnative} on the
 * classpath, JSSE wraps even a plain trust manager and performs the identity check regardless. The
 * refusal exists for the provider the policy is written against, not for the one it happens to run
 * on today.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and safe to share between every connection of a process: the audited context this
 * stage is built from is created once, in the factory method, and read afterwards without
 * coordination. {@link #handoverAt(CryptoHandover)} allocates a new handler on each call, because a
 * handler holding a TLS session belongs to one connection and Netty refuses to install one instance
 * in two pipelines.
 *
 * {@snippet lang=java :
 * // The certificates this client is willing to accept, and nothing else - a key store of its own
 * // rather than the machine's, so what is trusted is what this application chose to trust.
 * TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
 * trust.init(acceptedCertificates);
 *
 * // Built once and shared. A TrustManagerFactory hands back extended trust managers, which is what
 * // this stage requires; a plain X509TrustManager written by hand is refused here rather than
 * // accepted without hostname verification.
 * CryptoStage stage = TlsCryptoStage.forInitiator(trust.getTrustManagers()[0]);
 * }
 *
 * @author Erik Pförtner
 * @see CryptoStage
 * @see CryptoHandover
 * @since 0.1.0
 */
public final class TlsCryptoStage implements CryptoStage {

    private static final String TLS_1_3 = "TLSv1.3";

    // Set explicitly rather than left to SslContextBuilder.forClient()'s default: that default is
    // computed once, in a static initializer, from the io.netty.handler.ssl
    // .defaultEndpointVerificationAlgorithm system property, so an application cannot switch it off
    // later and this class must not depend on an application never having switched it off earlier.
    private static final String HTTPS = "HTTPS";

    private final SslContext context;

    private final CryptoHandover.Role role;

    private TlsCryptoStage(final @NotNull SslContext context, final @NotNull CryptoHandover.Role role) {
        this.context = context;
        this.role = role;
    }

    /**
     * Returns a stage for the end that opens connections, checking every acceptor's certificate
     * against the host being talked to.
     *
     * <p>The parameter is a {@code javax.net.ssl.TrustManager} rather than a
     * {@code javax.net.ssl.X509ExtendedTrustManager} so that passing the wrong kind is a rejection a
     * caller can see and handle, rather than a compile error in a signature; what is required is
     * still the extended interface, and anything else is refused here. A trust manager obtained from
     * a {@code javax.net.ssl.TrustManagerFactory} is always an extended one.
     *
     * @param trustManager the trust manager deciding which acceptor certificates are acceptable,
     *                     which must be a {@code javax.net.ssl.X509ExtendedTrustManager}
     * @return a stage that hands every connection it is asked about over to TLS 1.3 at that
     * connection's first phase boundary
     * @throws NullPointerException     if the trust manager is {@code null}
     * @throws IllegalArgumentException if the trust manager is not a
     *                                  {@code javax.net.ssl.X509ExtendedTrustManager}, or if no TLS
     *                                  context could be built from it
     */
    public static @NotNull TlsCryptoStage forInitiator(final @NotNull TrustManager trustManager) {
        Objects.requireNonNull(trustManager, "trustManager");
        if (!(trustManager instanceof X509ExtendedTrustManager)) {
            throw new IllegalArgumentException("Trust manager " + trustManager.getClass().getName()
                    + " is not a javax.net.ssl.X509ExtendedTrustManager. Only the extended interface"
                    + " is handed the engine that carries the name of the peer being talked to, so a"
                    + " plain trust manager is the one that loses hostname verification: on this"
                    + " project's Java baseline the OpenSSL path lost it for plain trust managers"
                    + " (GHSA-p85m-gvr3-788c). Obtain a trust manager from a"
                    + " javax.net.ssl.TrustManagerFactory, whose managers are extended ones.");
        }
        return new TlsCryptoStage(
                build(SslContextBuilder.forClient()
                                .trustManager(trustManager)
                                .endpointIdentificationAlgorithm(HTTPS),
                        "the given trust manager"),
                CryptoHandover.Role.INITIATOR);
    }

    /**
     * Returns a stage for the end that accepts connections, presenting the given certificate chain.
     *
     * <p>The acceptor is the end whose certificate is checked rather than the end doing the
     * checking, so it takes key material and no trust manager. The chain is presented as given: the
     * certificate naming this host comes first and each issuer follows it.
     *
     * @param privateKey       the private key belonging to the first certificate of the chain
     * @param certificateChain the certificate chain to present, this host's own certificate first
     * @return a stage that hands every connection it is asked about over to TLS 1.3 at that
     * connection's first phase boundary
     * @throws NullPointerException     if the private key or the chain is {@code null}, or if the
     *                                  chain holds a {@code null}
     * @throws IllegalArgumentException if the chain is empty, or if no TLS context could be built
     *                                  from the key and the chain
     */
    public static @NotNull TlsCryptoStage forAcceptor(final @NotNull PrivateKey privateKey,
                                                      final @NotNull X509Certificate... certificateChain) {
        Objects.requireNonNull(privateKey, "privateKey");
        Objects.requireNonNull(certificateChain, "certificateChain");
        if (certificateChain.length == 0) {
            throw new IllegalArgumentException("An acceptor presents at least one certificate, and "
                    + "an empty chain names none.");
        }
        for (final X509Certificate certificate : certificateChain) {
            Objects.requireNonNull(certificate, "certificateChain element");
        }
        return new TlsCryptoStage(
                build(SslContextBuilder.forServer(privateKey, certificateChain),
                        "the given private key and certificate chain"),
                CryptoHandover.Role.ACCEPTOR);
    }

    /**
     * Returns a new TLS handler where the given boundary is the connection entering its initial
     * phase, and {@code null} at every later boundary.
     *
     * <p>The handler is new on every call and belongs to the one connection the boundary was taken
     * by. Nothing about the connection is remembered here.
     *
     * <p><strong>This stage does not start TLS partway through a connection.</strong> A boundary
     * that names a phase being left - a connection that has been speaking in the clear and is now
     * switching - is answered with {@code null}, and a protocol built on this stage therefore cannot
     * begin in the clear and encrypt afterwards. That is a decision rather than an omission: the
     * switch is where the published attacks on STARTTLS live, and a stage that offers the shape
     * offers it to every caller, including the ones who never read this far. An application that
     * genuinely needs it writes its own {@link CryptoStage} answering at a later boundary, and owns
     * the reasoning that goes with it.
     *
     * <p>An initiator checks the acceptor's certificate against
     * {@link CryptoHandover#remoteAddress()} read as a {@code java.net.InetSocketAddress}, so a
     * boundary whose remote address is not one - {@code io.netty.channel.local.LocalAddress} from
     * {@code io.netty.channel.local.LocalChannel}, or
     * {@code io.netty.channel.embedded.EmbeddedSocketAddress} from
     * {@code io.netty.channel.embedded.EmbeddedChannel}, both of which this repository's own
     * testkit hands out - is refused rather than guessed at.
     *
     * @param handover the boundary being taken
     * @return a TLS handler for this connection, or {@code null} where the boundary is not the
     * connection's first
     * @throws NullPointerException     if the handover is {@code null}
     * @throws IllegalArgumentException if the handover is for the end of the connection this stage
     *                                  was not configured for, or if an initiator's peer address
     *                                  carries no host to check a certificate against - which is
     *                                  what happens for a {@code LocalAddress} or an
     *                                  {@code EmbeddedSocketAddress}
     */
    @Override
    public @Nullable ChannelHandler handoverAt(final @NotNull CryptoHandover handover) {
        Objects.requireNonNull(handover, "handover");
        if (handover.role() != this.role) {
            throw new IllegalArgumentException("This stage was configured for the " + this.role
                    + " and was asked to answer for the " + handover.role() + ". The two ends of a "
                    + "connection are configured with different material, and answering with "
                    + "nothing here would leave this end in the clear.");
        }
        // This stage encrypts a connection from its first byte and does not start TLS partway
        // through one. A handover that names a phase being left is a later boundary - a connection
        // that has been speaking in the clear and is now switching - and answering it is what
        // STARTTLS is. That is deliberately not offered here, and the consequence is stated rather
        // than left as a null for a caller to discover: a protocol built on this stage cannot begin
        // in the clear and encrypt afterwards.
        //
        // The reason is not that it cannot be written. It is that the boundary is where the
        // published attacks on STARTTLS live - a man in the middle appending plaintext ahead of the
        // handshake, buffered across the switch and then treated as though it had arrived inside the
        // encrypted channel, which is CVE-2011-0411 and the 2021 NO STARTTLS family. This framework
        // has the check that refuses those bytes, and it is reached only through a CryptoStage an
        // application wrote itself. Offering the shape from here would be offering it to every user
        // of this class, including the ones who never read this far.
        //
        // An application that genuinely needs it writes its own CryptoStage answering at a later
        // boundary, and owns the reasoning that goes with it.
        if (handover.leaving() != null) {
            return null;
        }
        if (this.role == CryptoHandover.Role.ACCEPTOR) {
            return this.context.newHandler(ByteBufAllocator.DEFAULT);
        }
        final SocketAddress remoteAddress = handover.remoteAddress();
        if (!(remoteAddress instanceof InetSocketAddress peer)) {
            throw new IllegalArgumentException("The peer address " + remoteAddress.getClass().getName()
                    + " carries no host, and an initiator checks the acceptor's certificate against "
                    + "the host it meant to reach. This stage does not encrypt without that check.");
        }
        return this.context.newHandler(ByteBufAllocator.DEFAULT, peer.getHostString(), peer.getPort());
    }

    private static @NotNull SslContext build(final @NotNull SslContextBuilder builder,
                                             final @NotNull String material) {
        try {
            return builder.protocols(TLS_1_3).build();
        } catch (final SSLException e) {
            throw new IllegalArgumentException("No TLS 1.3 context could be built from " + material
                    + ".", e);
        }
    }
}
