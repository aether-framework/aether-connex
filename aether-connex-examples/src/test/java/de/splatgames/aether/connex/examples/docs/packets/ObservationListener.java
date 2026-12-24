package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link Observation}. */
public interface ObservationListener extends PacketListener {

    void onObservation(Observation packet);
}
