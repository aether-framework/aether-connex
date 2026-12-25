package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link PhotoPart}. */
public interface PhotoListener extends PacketListener {

    void onPhotoPart(PhotoPart packet);
}
