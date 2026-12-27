package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link TlsReady}. */
public interface TlsReadyListener extends PacketListener {

    void onTlsReady(TlsReady packet);
}
