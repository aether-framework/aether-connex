package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the station does with the answer to a reading. */
public interface ReadingAnswerListener extends PacketListener {

    void onReadingStored(ReadingStored answer);
}
