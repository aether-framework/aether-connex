public final class OnlineStations {

    private final ConcurrentMap<String, Connection> online =
            new ConcurrentHashMap<>();

    /** Called after the station has entered the phase {@code reporting}. */
    public void add(String station, Connection connection) {
        Connection before = this.online.put(station, connection);
        connection.onClose(ended -> this.online.remove(station, connection));
        if (before != null) {
            before.close();
        }
    }

    public void sendToAll(Packet<?> packet) {
        this.online.values().forEach(each -> each.send(packet));
    }

    public boolean sendTo(String station, Packet<?> packet) {
        Connection connection = this.online.get(station);
        if (connection == null) {
            return false;
        }
        connection.send(packet);
        return true;
    }
}
