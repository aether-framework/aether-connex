package com.example.slow;

import java.io.IOException;
import java.net.Socket;

// Outside de.splatgames.aether.connex for the reason BlockingWork is, and blocking in socket IO
// rather than in a sleep because that is where an application handler actually stops: the wait is
// reported inside sun.nio.ch or jdk.internal rather than under java., so a frame filter that skipped
// only the framework, Netty and java. would name the JDK's own poll instead of the code that called
// it.
public final class BlockingSocketRead {

    private BlockingSocketRead() {
    }

    public static void readUntilTheOtherEndSendsSomething(final Socket socket) {
        try {
            socket.getInputStream().read();
        } catch (final IOException endedWhileWaiting) {
            // Closing the socket is one of the two ways a test ends this wait, and it arrives here.
        }
    }
}
