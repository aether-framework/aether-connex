package de.splatgames.aether.connex.api.protocol;

/**
 * Which way a packet travels over a connection.
 *
 * <p>Packets are registered per phase and per direction, and one protocol definition describes both
 * halves of a conversation: the peer that opened the connection and the peer that accepted it read
 * the same definition and use opposite halves of it. A direction is therefore absolute rather than
 * relative to whoever is looking at it. {@code INBOUND} and {@code OUTBOUND} would name the same
 * packet differently on the two ends and make a shared definition ambiguous.
 *
 * <p>The two roles are the two a connection always has. The initiator opened it, the acceptor
 * accepted it, and that holds for a client talking to a server, for two peers talking to each
 * other and for a proxy in the middle, none of which the framework needs to know about.
 *
 * <h2>Looking one up by name</h2>
 *
 * <p>{@link #valueOf(String)} is the factory, and a name that is not one of these two is refused
 * with the JDK's own {@link IllegalArgumentException}. A bad argument is a mistake in a call rather
 * than a protocol definition error, so it is not collected into a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException}.
 *
 * {@snippet lang=java :
 * // A login request is sent by whoever opened the connection.
 * registry.register(login, PacketDirection.TO_ACCEPTOR, 0x00,
 *         LoginRequest.class, LoginListener.class, requestCodec);
 *
 * // Its answer travels the other way, and the same id is free again.
 * registry.register(login, PacketDirection.TO_INITIATOR, 0x00,
 *         LoginResponse.class, LoginResultListener.class, responseCodec);
 * }
 *
 * @author Erik Pförtner
 * @see PhaseId
 * @since 0.1.0
 */
public enum PacketDirection {

    /**
     * Sent by the peer that opened the connection and received by the peer that accepted it.
     */
    TO_ACCEPTOR,

    /**
     * Sent by the peer that accepted the connection and received by the peer that opened it.
     */
    TO_INITIATOR
}
