package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link Report}. */
public interface ReportListener extends PacketListener {

    void onReport(Report packet);
}
