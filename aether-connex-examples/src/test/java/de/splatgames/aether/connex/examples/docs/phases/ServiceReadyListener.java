package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link ServiceReady}. */
public interface ServiceReadyListener extends PacketListener {

    void onServiceReady(ServiceReady packet);
}
