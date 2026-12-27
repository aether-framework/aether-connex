package de.splatgames.aether.connex.examples.docs.tutorial.part4;

import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingListener extends PacketListener {

    void onReading(Reading reading);

    void onReport(Report report);
}
