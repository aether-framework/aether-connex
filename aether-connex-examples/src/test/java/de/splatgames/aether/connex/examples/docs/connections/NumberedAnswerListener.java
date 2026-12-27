package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the station does with the answer to a numbered reading. */
// @start region="reconnect-after-a-lost-connection-answer-listener"
public interface NumberedAnswerListener extends PacketListener {

    void onNumberedAnswer(NumberedAnswer answer);
}
// @end
