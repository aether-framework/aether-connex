package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link StartTls}. */
public interface StartTlsListener extends PacketListener {

    void onStartTls(StartTls packet);
}
