package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;

/** A database whose calls block the calling thread, each with a time limit of its own. */
public interface StationDatabase {

    boolean knows(Login login);

    void insert(Reading reading);
}
