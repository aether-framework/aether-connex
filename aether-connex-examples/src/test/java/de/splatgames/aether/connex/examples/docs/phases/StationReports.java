package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** The station during {@code reporting}. */
public record StationReports(Consumer<String> log) implements ReadingAnswerListener {

    @Override
    public void onReadingStored(final ReadingStored answer) {
        this.log.accept("Reading " + answer.number() + " is stored");
    }
}
