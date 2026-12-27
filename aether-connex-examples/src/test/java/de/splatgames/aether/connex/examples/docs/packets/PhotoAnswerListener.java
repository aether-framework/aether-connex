package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link PartStored}. */
public interface PhotoAnswerListener extends PacketListener {

    void onPartStored(PartStored packet);
}
