package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.datafixers.api.dynamic.Dynamic;

/** A new field that does not stand at the end of the packet. */
final class FieldOrder {

    private FieldOrder() {
    }

    // @start region="migrate-datafixers-order"
    static Dynamic<PacketTree> sensorBeforeTenths(Dynamic<PacketTree> reading) {
        Dynamic<PacketTree> tenths = reading.get("tenths");
        return reading.remove("tenths")
                .set("sensor", new Dynamic<>(reading.ops(),
                        new PacketTree.Text("main", 32)))
                .set("tenths", tenths);
    }
    // @end
}
