package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.datafixers.api.DataVersion;
import de.splatgames.aether.datafixers.api.TypeReference;
import de.splatgames.aether.datafixers.api.dynamic.Dynamic;
import de.splatgames.aether.datafixers.api.fix.DataFix;
import de.splatgames.aether.datafixers.api.fix.DataFixerContext;

/** Version 2 of a reading names the sensor. */
// @start region="migrate-datafixers-fix"
public final class ReadingGetsItsSensor implements DataFix<PacketTree> {

    @Override
    public String name() {
        return "reading_gets_its_sensor";
    }

    @Override
    public DataVersion fromVersion() {
        return new DataVersion(1);
    }

    @Override
    public DataVersion toVersion() {
        return new DataVersion(2);
    }

    @Override
    public Dynamic<PacketTree> apply(TypeReference type,
                                     Dynamic<PacketTree> reading,
                                     DataFixerContext context) {
        return reading.set("sensor", new Dynamic<>(reading.ops(),
                new PacketTree.Text("main", 32)));
    }
}
// @end
