package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What a station does when the collector changes the interval. */
public interface NewIntervalListener extends PacketListener {

    void onNewInterval(NewInterval change);
}
