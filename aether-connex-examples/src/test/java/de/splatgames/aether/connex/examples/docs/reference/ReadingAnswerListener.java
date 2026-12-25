package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-reading-answer-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingAnswerListener extends PacketListener {

    void onReadingStored(ReadingStored answer);
}
// @end
