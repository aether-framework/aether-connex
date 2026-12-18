/**
 * Encryption, and where in a connection's life it begins.
 *
 * <p>What is configurable here is the placement: a protocol may run its status and handshake phases in
 * the clear and switch to an encrypted channel at a point of its choosing. What is not configurable,
 * and not present, is cryptography written for this project. Every primitive and every handshake comes
 * from an audited, maintained implementation.
 *
 * <p>{@link de.splatgames.aether.connex.crypto.CryptoStage} is where that placement is written down:
 * it is asked at a phase boundary, through a {@link de.splatgames.aether.connex.crypto.CryptoHandover}
 * carrying nothing from Netty's own pipeline, and answers with the handler that takes the channel
 * over from there, which {@link de.splatgames.aether.connex.crypto.CryptoInstaller CryptoInstaller}
 * installs - not the engine, which never names a type from this module at all; that is why the
 * bridge stands on this side of the module boundary rather than the other. The framework hands the
 * implementation no
 * {@code ChannelHandlerContext} and no pipeline itself - but the handler returned is Netty's own
 * object, and once installed it receives its own context from Netty exactly as any handler would.
 * That is the deliberate escape hatch an audited {@code SslHandler} needs, not an oversight in what
 * this interface passes in; nothing that asks a stage for a handler learns what that handler does
 * with the context it is given.
 *
 * <h2>The handover is the dangerous part</h2>
 *
 * <p>Several things protect it. The switch point is bound to a packet, so it sits in the byte stream
 * rather than in time and both peers derive it identically. The handler is installed with
 * {@code addFirst} rather than a replace, because a connection is handed over at most once and there
 * is nothing occupying the head of the pipeline before that happens for a replace to act on. It
 * happens only on the channel's event loop. The frame decoder's cumulation is read on the switch
 * itself, and anything still waiting there arrived in the clear before the handler was installed:
 * the peer sent more than the packet the switch was bound to, so the connection is closed with
 * {@code AC3006} and nothing made out of those bytes is decoded or delivered. And the plaintext
 * prologue is confirmed over the encrypted channel afterwards.
 *
 * <h2>Why the prologue confirmation is bound to the session</h2>
 *
 * <p>TLS authenticates its own handshake, not the bytes exchanged before it. Those are exactly the
 * bytes a late switch leaves exposed. The confirmation therefore carries a value keyed to this
 * specific TLS session, derived through the RFC 5705 exporter that Java 25 exposes on
 * {@code ExtendedSSLSession}. A bare transcript hash would not do: a relay that rewrites the prologue
 * but forwards one shared handshake unchanged could forward that hash too, and the two ends would
 * still agree. Keying the value to the session catches that shape, and also a confirmation replayed
 * from a different session; it does not catch a relay that terminates TLS separately with each end,
 * because that relay holds two genuine sessions and can recompute a valid confirmation on either
 * side over whatever prologue that side saw.
 */
package de.splatgames.aether.connex.crypto;
