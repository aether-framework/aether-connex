package de.splatgames.aether.connex.examples.roster;

import de.splatgames.aether.connex.api.packet.PacketListener;
import org.jetbrains.annotations.NotNull;

/**
 * What a roster entry is dispatched to, implemented by the end that accepted the connection.
 *
 * <p>A schema states a packet's wire form and nothing about where it is delivered, so this
 * interface has no counterpart in {@code roster.connex} and is written by hand like every listener
 * in this repository. It is what makes the generated codec's half of the example incomplete on
 * purpose: the codec decodes, this interface receives, and the registration that ties the two
 * together is a line the developer writes.
 *
 * {@snippet lang=java :
 * // One entry per participant, kept by the end that accepted the connection.
 * List<RosterEntryPacket> roster = new ArrayList<>();
 * ListenerFactory acceptor = (phase, connection) -> (RosterEntryListener) roster::add;
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public interface RosterEntryListener extends PacketListener {

    /**
     * Receives a roster entry.
     *
     * @param packet the entry that arrived
     */
    void onRosterEntry(@NotNull RosterEntryPacket packet);
}
