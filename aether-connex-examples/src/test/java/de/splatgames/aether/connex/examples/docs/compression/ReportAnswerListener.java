package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link ReportStored}. */
public interface ReportAnswerListener extends PacketListener {

    void onReportStored(ReportStored packet);
}
