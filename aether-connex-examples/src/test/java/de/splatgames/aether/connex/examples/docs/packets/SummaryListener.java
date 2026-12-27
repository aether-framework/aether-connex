package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link DailySummary}. */
public interface SummaryListener extends PacketListener {

    void onSummary(DailySummary packet);
}
