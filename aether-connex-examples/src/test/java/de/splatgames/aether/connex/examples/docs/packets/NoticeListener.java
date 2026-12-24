package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link Notice}. */
public interface NoticeListener extends PacketListener {

    void onNotice(Notice packet);
}
