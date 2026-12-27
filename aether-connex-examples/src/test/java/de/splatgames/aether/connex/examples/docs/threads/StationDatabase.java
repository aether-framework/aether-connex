package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;

/** A database whose calls block, each with a time limit of its own. Several threads call it at the same time. */
// @start region="run-slow-work-off-the-event-loop-database"
public interface StationDatabase {

    boolean knows(Login login);

    void insert(String station, Reading reading);
}
// @end
