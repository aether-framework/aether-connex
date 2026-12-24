package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What a station does when the collector changes the interval. */
// @start region="send-to-many-connections-listener"
public interface NewIntervalListener extends PacketListener {

    void onNewInterval(NewInterval change);
}
// @end
