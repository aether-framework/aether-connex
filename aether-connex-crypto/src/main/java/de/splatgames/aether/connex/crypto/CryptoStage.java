package de.splatgames.aether.connex.crypto;

import io.netty.channel.ChannelHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Where in a connection's life encryption begins, expressed as one answer per phase boundary.
 *
 * <p>A connection sits in exactly one phase at a time and leaves it along a transition the protocol
 * declared. This interface is asked at each of those boundaries and answers with the handler that
 * is to take the channel over from that point on, or with {@code null} where the boundary is not
 * the one it cares about. Any boundary may be the one, including the very first: a protocol that
 * encrypts from the first byte answers at the boundary where a connection enters its initial phase,
 * which {@link CryptoHandover#leaving()} names by answering {@code null} rather than a phase, and a
 * protocol that runs a status exchange in the clear and encrypts everything after it answers at a
 * later boundary instead.
 *
 * <h2>What this interface deliberately does not carry</h2>
 *
 * <p>No cryptography is implemented in this module and none is described by this type. An
 * implementation returns a handler an audited library built - Netty's own SSL handler over a
 * {@code javax.net.ssl} engine is the intended one - and this framework never asks what algorithm,
 * what suite or what key exchange it holds. That is the whole of the division: this framework
 * decides <em>where</em>, an audited implementation decides <em>how</em>, and an interface that let
 * the two leak into each other would make the second one this project's problem.
 *
 * <p>Nothing here hands an implementation a {@code ChannelHandlerContext} or a pipeline: the one
 * argument this method takes is {@link CryptoHandover}, written entirely in this framework's own
 * vocabulary and the JDK's. What is returned is different from what is handed over. The handler
 * this method answers with belongs to Netty from the moment it is installed, and Netty calls its
 * {@code handlerAdded(ChannelHandlerContext)} exactly as it would for any handler added to any
 * pipeline - that context is real, and an implementation building on {@code SslHandler} needs
 * exactly this, because that is how an audited handler reaches the channel it protects. What this
 * framework refuses to do is hand a context over itself, or hand over anything this framework's own
 * code could use from the wrong thread; the escape hatch belongs to Netty's own object, not to
 * anything this interface passes in.
 *
 * <h2>What an implementation is required to do</h2>
 *
 * <p>Answer for the boundary it is given, and answer the same way for the same boundary every time.
 * {@link CryptoHandover#leaving()} and {@link CryptoHandover#entering()} are what a handover is keyed
 * to - a clock, a counter or a packet already seen would put the two peers' switch points in
 * different places, and the point of binding the switch to a phase boundary is that both peers
 * derive it identically from the protocol they share.
 *
 * <p>A returned handler belongs to one connection. Netty refuses to install one handler instance in
 * two pipelines unless it is {@code @Sharable}, and a handler holding a session is exactly the kind
 * that must not be, so an implementation builds a new one per call rather than caching one. What may
 * safely be shared, and normally is, is whatever configuration the handler is built from.
 *
 * <h2>Thread safety</h2>
 *
 * <p>{@link #handoverAt(CryptoHandover)} is called on the connection's own event loop, so an
 * implementation does not have to guard state it keeps per connection. It must not block: building
 * a handler is cheap, and reading a key store or opening a file to do it belongs in whatever
 * constructed the implementation rather than in this call. One implementation may be asked by many
 * connections at once, so anything it shares between them has to be safe to share.
 *
 * {@snippet lang=java :
 * // A stage that encrypts everything from the first byte. sslContext is built once, by an audited
 * // library, and shared; the handler it makes is new for every connection. A client context built
 * // through SslContextBuilder already has endpoint identification on, and peerHost and peerPort are
 * // the name the peer's certificate is checked against: the overload that takes only an allocator
 * // leaves that name undefined, which fails every handshake - one against a certificate genuinely
 * // valid for this peer included - rather than accepting a certificate valid for any name.
 * CryptoStage stage = handover -> {
 *     if (handover.leaving() != null) {
 *         return null;
 *     }
 *     InetSocketAddress peer = (InetSocketAddress) handover.remoteAddress();
 *     return sslContext.newHandler(ByteBufAllocator.DEFAULT, peer.getHostString(), peer.getPort());
 * };
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.protocol.SecurityLevel
 * @see CryptoHandover
 * @see TlsCryptoStage
 * @since 0.1.0
 */
@FunctionalInterface
public interface CryptoStage {

    /**
     * Returns the handler that is to take the channel over at the given phase boundary, or
     * {@code null} where this stage performs no handover there.
     *
     * <p>Called once per boundary a connection actually takes, on that connection's event loop, and
     * before any packet of the phase being entered is read or written. Returning {@code null} is
     * ordinary rather than an omission: most boundaries of most protocols are not the one where
     * encryption begins, and a stage that answers {@code null} everywhere is a connection that stays
     * as the transport left it.
     *
     * <p>The handler is returned rather than installed. What it is, and what it does to the bytes
     * passing through it, is not read by anything in this framework.
     *
     * <p>{@code null} is the only outcome this method describes for a boundary it does not encrypt
     * at. An implementation that cannot answer a boundary at all - because
     * {@link CryptoHandover#remoteAddress()} is not the kind of address the implementation checks a
     * certificate against, for one - may refuse it by throwing instead of guessing; such an
     * implementation names the transports it refuses in its own documentation, because a caller
     * only finds out by reading which transports were meant to reach this method in the first place.
     *
     * @param handover the boundary being taken, and what an implementation needs to answer it
     * @return the handler to install for the rest of this connection, or {@code null} if this
     * boundary is not one this stage hands over at
     */
    @Nullable ChannelHandler handoverAt(@NotNull CryptoHandover handover);
}
