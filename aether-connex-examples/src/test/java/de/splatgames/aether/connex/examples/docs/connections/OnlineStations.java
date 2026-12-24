package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** The stations that are logged in, by name. */
// @start region="send-to-many-connections-online"
public final class OnlineStations {

    private final ConcurrentMap<String, Connection> online =
            new ConcurrentHashMap<>();

    /** Returns false if a station with this name is connected. */
    public boolean add(String station, Connection connection) {
        if (this.online.putIfAbsent(station, connection) != null) {
            return false;
        }
        connection.onClose(ended -> this.online.remove(station, connection));
        return true;
    }

    public void sendToAll(Packet<?> packet) {
        this.online.keySet().forEach(station -> sendTo(station, packet));
    }

    public boolean sendTo(String station, Packet<?> packet) {
        Connection connection = this.online.get(station);
        if (connection == null
                || !connection.phase().equals(StationProtocol.REPORTING)) {
            return false;
        }
        connection.send(packet);
        return true;
    }
}
// @end
