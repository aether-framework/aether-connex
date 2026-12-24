package de.splatgames.aether.connex.examples.docs.versions;


import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Which version each known station spoke at its last login. */
// @start region="roll-out-station-versions"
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
// @end
