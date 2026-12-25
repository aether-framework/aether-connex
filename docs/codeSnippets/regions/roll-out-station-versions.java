public final class StationVersions {

    private final ConcurrentMap<String, Integer> lastSeen =
            new ConcurrentHashMap<>();

    /** Called after a login that was accepted. */
    public void seen(String station, int version) {
        this.lastSeen.put(station, version);
    }

    /** The stations that still need an update, in the order of their names. */
    public List<String> stationsOn(int version) {
        return this.lastSeen.entrySet().stream()
                .filter(entry -> entry.getValue() == version)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }
}
