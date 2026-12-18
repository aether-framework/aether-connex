package de.splatgames.aether.connex.api.connection;

import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;

/**
 * Builds the listener one phase of one connection dispatches to.
 *
 * <p>A listener almost always needs the connection it is going to answer on, and a connection cannot
 * exist before the engine that holds its listeners - so the connection is handed over here, before
 * the engine behind it has been built, and the ordering that looks circular is not. What the
 * connection can do at that moment is set out by whatever installs it: everything except
 * {@link Connection#send(Packet)}.
 *
 * <p>Called once per declared phase, on the channel's own event loop, while an install is running.
 * One instance may serve several phases, and it has to: a phase's listener must implement every
 * listener interface an id registered in that phase and direction was declared against, and an
 * instance that implements all of them is free to be the answer for all of them.
 *
 * {@snippet lang=java :
 * // One handler for both phases, because it implements both phases' listener interfaces.
 * connex.install(channel, (phase, connection) -> new SessionHandler(connection));
 *
 * // Or one per phase, chosen by name.
 * connex.install(channel, (phase, connection) -> switch (phase.name()) {
 *     case "login" -> new LoginHandler(connection);
 *     case "play" -> new PlayHandler(connection);
 *     default -> throw new IllegalStateException("No listener for phase " + phase.name() + ".");
 * });
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
@FunctionalInterface
public interface ListenerFactory {

    /**
     * Returns the listener packets decoded in the given phase are handed to.
     *
     * @param phase      the phase this listener serves
     * @param connection the connection being installed, usable for everything but
     *                   {@link Connection#send(Packet)} until the install has returned
     * @return the listener for that phase, never {@code null}
     */
    @NotNull PacketListener listenerFor(@NotNull PhaseId phase, @NotNull Connection connection);
}
