package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-reading-answer-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingAnswerListener extends PacketListener {

    void onReadingStored(ReadingStored answer);
}
// @end
