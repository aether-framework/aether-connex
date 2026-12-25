package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-stranger"
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

public final class Stranger {

    public static void main(String[] args) throws IOException {
        run(new InetSocketAddress("localhost", 7070));
    }

    static void run(InetSocketAddress address) throws IOException {
        byte[] reading = {4, 1, 1, (byte) 0xf9, 1};
        try (Socket collector = new Socket()) {
            collector.connect(address, 5000);
            collector.setSoTimeout(5000);
            collector.getOutputStream().write(reading);
            int answer = collector.getInputStream().read();
            System.out.println(answer == -1
                    ? "Closed without an answer." : "Answered.");
        }
    }
}
// @end
