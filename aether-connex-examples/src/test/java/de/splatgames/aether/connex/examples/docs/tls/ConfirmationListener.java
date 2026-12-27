package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link Confirmation}. */
public interface ConfirmationListener extends PacketListener {

    void onConfirmation(Confirmation packet);
}
