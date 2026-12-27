package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.connection.Connection;

import java.util.concurrent.BlockingQueue;

/** The client end of an upload: hands each answer to the thread that waits for it. */
// @start region="send-data-larger-than-a-frame-sender"
public final class PhotoSender implements PhotoAnswerListener {

    public static final int CLOSED = -1;
    private final Connection connection;
    private final BlockingQueue<Integer> answers;

    public PhotoSender(Connection connection,
                       BlockingQueue<Integer> answers) {
        this.connection = connection;
        this.answers = answers;
        connection.onClose(closed -> answers.offer(CLOSED));
    }

    @Override
    public void onPartStored(PartStored answer) {
        if (!this.answers.offer(answer.index())) {
            this.connection.close();
        }
    }
}
// @end
