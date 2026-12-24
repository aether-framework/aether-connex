package de.splatgames.aether.connex.examples.docs.tutorial.part4;

import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingAnswerListener extends PacketListener {

    void onReadingStored(ReadingStored answer);
}
