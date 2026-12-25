package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with the first packet. */
public interface HelloListener extends PacketListener {

    void onHello(Hello hello);
}
