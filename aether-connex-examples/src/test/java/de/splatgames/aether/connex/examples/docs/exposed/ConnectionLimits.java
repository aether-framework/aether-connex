package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** How many connections a server accepts, in total and from one network. */
// @start region="put-server-connection-limits"
public final class ConnectionLimits {

    /** Set behind a load balancer, where the peer is the balancer. */
    public static final ConnectionAttributes.Key<InetAddress> STATION_ADDRESS =
            ConnectionAttributes.Key.of("station-address", InetAddress.class);

    private final int maxTotal;
    private final int maxPerNetwork;
    private final Map<Connection, String> admitted = new HashMap<>();
    private final Map<String, Integer> open = new HashMap<>();

    public ConnectionLimits(int maxTotal, int maxPerNetwork) {
        this.maxTotal = maxTotal;
        this.maxPerNetwork = maxPerNetwork;
    }

    /** Counts the connection until it ends, or answers false. */
    public synchronized boolean admit(Connection connection) {
        String from = network(address(connection));
        if (this.admitted.size() >= this.maxTotal
                || this.open.getOrDefault(from, 0) >= this.maxPerNetwork) {
            return false;
        }
        this.admitted.put(connection, from);
        this.open.merge(from, 1, Integer::sum);
        connection.onClose(this::release);
        return true;
    }

    /** Can be called more than once for a connection. */
    public synchronized void release(Connection connection) {
        String from = this.admitted.remove(connection);
        if (from != null) {
            this.open.computeIfPresent(from, (key, n) -> n == 1 ? null : n - 1);
        }
    }

    private static InetAddress address(Connection connection) {
        InetAddress station = connection.attributes().get(STATION_ADDRESS);
        return station != null ? station
                : ((InetSocketAddress) connection.remoteAddress()).getAddress();
    }

    /** An IPv4 address, or the first 64 bits of an IPv6 address. */
    private static String network(InetAddress address) {
        byte[] bytes = address.getAddress();
        return HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 8));
    }
}
// @end
