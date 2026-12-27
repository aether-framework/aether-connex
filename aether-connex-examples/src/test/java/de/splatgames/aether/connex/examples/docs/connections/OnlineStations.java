package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.packet.Packet;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** The stations that are logged in, by name. */
// @start region="send-to-many-connections-online"
public final class OnlineStations {

    private static final ConnectionAttributes.Key<Boolean> READY =
            ConnectionAttributes.Key.of("ready", Boolean.class);

    private final ConcurrentMap<String, Connection> online =
            new ConcurrentHashMap<>();

    /** Takes the name. Returns false if a connected station has it. */
    public boolean add(String station, Connection connection) {
        if (this.online.putIfAbsent(station, connection) != null) {
            return false;
        }
        connection.onClose(ended -> this.online.remove(station, connection));
        return true;
    }

    /** Call it after the answer to the login. */
    public void ready(Connection connection) {
        connection.attributes().set(READY, true);
    }

    public void sendToAll(Packet<?> packet) {
        this.online.keySet().forEach(station -> sendTo(station, packet));
    }

    public boolean sendTo(String station, Packet<?> packet) {
        Connection connection = this.online.get(station);
        if (connection == null
                || !connection.attributes().contains(READY)) {
            return false;
        }
        connection.send(packet);
        return true;
    }
}
// @end
