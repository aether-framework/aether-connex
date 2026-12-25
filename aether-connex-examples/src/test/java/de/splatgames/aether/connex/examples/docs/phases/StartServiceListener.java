package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link StartService}. */
public interface StartServiceListener extends PacketListener {

    void onStartService(StartService packet);
}
