package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.SocketAddress;
import java.util.Objects;

/**
 * One phase boundary a connection is taking, and what {@link CryptoStage#handoverAt(CryptoHandover)}
 * is answering for.
 *
 * <p>A parameter object rather than a pair of phases, for two reasons neither phase can carry on its
 * own. First, a connection is placed into its initial phase without ever leaving one - encrypting
 * from the first byte, TLS's own default, has no phase to name as {@code leaving} - so that field is
 * the one place in this type allowed to be absent rather than a phase of its own.
 * {@link #leaving()} answers {@code null} for exactly that boundary and for no other.
 *
 * <p>Second, an audited implementation of {@link CryptoStage} that builds on
 * {@code SslContext.newHandler(ByteBufAllocator, String, int)} needs the peer's host and port to
 * pass to it - that overload is what makes Netty perform endpoint identification at all, and the
 * one that takes only an allocator wires none. Without {@link #remoteAddress()} an implementation
 * cannot reach that overload, and the allocator-only overload leaves the peer's name undefined
 * rather than accepting any name: every handshake through it fails, including one against a
 * certificate genuinely valid for this peer, with {@code Hostname or IP address is undefined}.
 * {@link #role()} exists for the same failure class from the other side:
 * endpoint identification is the initiator's job - the acceptor's certificate is what is being
 * checked, not the initiator's - so an implementation has to be told which end it is answering for
 * before it can decide whether to configure it at all.
 *
 * <p>New fields are added to this type rather than to {@link CryptoStage#handoverAt(CryptoHandover)}
 * itself, which is what keeps a later one from breaking every lambda written against the interface.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and safe to share between threads and to hold across the call it was made for.
 *
 * @param leaving       the phase the connection is leaving, or {@code null} where this boundary is
 *                      the connection entering its initial phase and there is no phase to leave
 * @param entering      the phase the connection is entering
 * @param remoteAddress the address of the peer this connection is talking to
 * @param role          which end of the connection this is
 * @author Erik Pförtner
 * @see CryptoStage
 * @since 0.1.0
 */
public record CryptoHandover(@Nullable PhaseId leaving,
                              @NotNull PhaseId entering,
                              @NotNull SocketAddress remoteAddress,
                              @NotNull Role role) {

    /**
     * Validates the fields that are never absent.
     *
     * @throws NullPointerException if the entering phase, the remote address or the role is
     *                              {@code null}
     */
    public CryptoHandover {
        Objects.requireNonNull(entering, "entering");
        Objects.requireNonNull(remoteAddress, "remoteAddress");
        Objects.requireNonNull(role, "role");
    }

    /**
     * Which end of the connection a {@link CryptoHandover} is being answered for.
     *
     * <p>The initiator opened the connection and the acceptor accepted it, exactly as
     * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} names the same two roles for
     * a packet's own direction. Endpoint identification - checking that a certificate names the peer
     * actually being talked to - is the initiator's job: the initiator is the one that knows which
     * host it meant to reach, and the acceptor's certificate is what is being checked, not its own.
     *
     * @author Erik Pförtner
     * @see CryptoHandover
     * @since 0.1.0
     */
    public enum Role {

        /**
         * This end opened the connection.
         */
        INITIATOR,

        /**
         * This end accepted the connection.
         */
        ACCEPTOR
    }
}
