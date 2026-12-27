package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-reading-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingListener extends PacketListener {

    void onReading(Reading reading);
}
// @end
