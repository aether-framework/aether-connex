package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;

import java.net.InetSocketAddress;
import java.nio.file.Path;

/** Starts the collector with TLS. Arguments: the file with the key, and the port. */
// @start region="encrypt-a-server-with-tls-program"
public final class SecureCollectorProgram {

    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("STOREPASS").toCharArray();
        ServerKey key = ServerKey.read(Path.of(args[0]), "server", password);
        Login known = new Login("north-pier", "secret");
        ListenerFactory listeners = (phase, connection) -> new Collector(
                connection, known::equals,
                reading -> System.out.println("Stored " + reading));
        SecureCollector server = new SecureCollector(
                new InetSocketAddress(Integer.parseInt(args[1])),
                new CollectorChannel(key.tls(), listeners,
                        line -> System.out.println("Refused: " + line)));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        System.out.println("Listening on port " + server.port());
    }
}
// @end
