package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.connection.Connection;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

/** How many connections a server accepts, in total and from one address. */
// @start region="put-server-connection-limits"
public final class ConnectionLimits {

    private final int maxTotal;
    private final int maxPerAddress;
    private final Map<InetAddress, Integer> open = new HashMap<>();
    private int total;

    public ConnectionLimits(int maxTotal, int maxPerAddress) {
        this.maxTotal = maxTotal;
        this.maxPerAddress = maxPerAddress;
    }

    /** Counts the connection until it ends, or answers false. */
    public synchronized boolean admit(Connection connection) {
        InetAddress from =
                ((InetSocketAddress) connection.remoteAddress()).getAddress();
        if (this.total >= this.maxTotal
                || this.open.getOrDefault(from, 0) >= this.maxPerAddress) {
            return false;
        }
        this.total++;
        this.open.merge(from, 1, Integer::sum);
        connection.onClose(closed -> release(from));
        return true;
    }

    private synchronized void release(InetAddress from) {
        this.total--;
        this.open.computeIfPresent(from, (key, n) -> n == 1 ? null : n - 1);
    }
}
// @end
