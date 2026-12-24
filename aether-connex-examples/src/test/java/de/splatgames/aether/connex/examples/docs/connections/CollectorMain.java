package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.examples.docs.station.Login;

import java.io.IOException;
import java.net.InetSocketAddress;

/** Runs a collector as a program of its own. */
public final class CollectorMain {

    private CollectorMain() {
    }

    // @start region="start-and-stop-a-server-main"
    public static void main(String[] args) throws IOException {
        CollectorServer collector = new CollectorServer(
                new InetSocketAddress(4100),
                login -> login.equals(new Login("north-pier", "secret")),
                reading -> System.out.println("Stored " + reading));
        Runtime.getRuntime().addShutdownHook(new Thread(collector::close));
        System.out.println("Listening on " + collector.address());
    }
    // @end
}
