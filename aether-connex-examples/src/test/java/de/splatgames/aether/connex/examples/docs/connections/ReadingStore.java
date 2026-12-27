package de.splatgames.aether.connex.examples.docs.connections;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.SequencedSet;
import java.util.function.BiConsumer;

/** Saves each number of a station once. One object for the whole server. */
// @start region="reconnect-after-a-lost-connection-store"
public final class ReadingStore {

    private static final int REMEMBERED = 1_000;

    private final Map<String, SequencedSet<Long>> numbers = new HashMap<>();
    private final BiConsumer<String, NumberedReading> save;

    public ReadingStore(BiConsumer<String, NumberedReading> save) {
        this.save = save;
    }

    public synchronized void storeOnce(String station,
                                       NumberedReading reading) {
        SequencedSet<Long> stored = this.numbers.computeIfAbsent(station,
                name -> new LinkedHashSet<>());
        if (stored.contains(reading.number())) {
            return;
        }
        this.save.accept(station, reading);
        stored.add(reading.number());
        if (stored.size() > REMEMBERED) {
            stored.removeFirst();
        }
    }
}
// @end
