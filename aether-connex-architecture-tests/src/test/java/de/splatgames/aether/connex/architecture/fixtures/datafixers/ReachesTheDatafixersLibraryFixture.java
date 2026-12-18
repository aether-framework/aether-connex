package de.splatgames.aether.connex.architecture.fixtures.datafixers;

import de.splatgames.aether.datafixers.api.DataVersion;

// A class outside the dialect module reaching the Aether Datafixers library anyway. Its package
// deliberately ends in datafixers without being de.splatgames.aether.connex.migration.datafixers, so
// a rule scoped by a package suffix rather than by the whole package would pass here and prove
// nothing.
public final class ReachesTheDatafixersLibraryFixture {

    private ReachesTheDatafixersLibraryFixture() {
    }

    public static DataVersion reach() {
        return new DataVersion(1);
    }
}
