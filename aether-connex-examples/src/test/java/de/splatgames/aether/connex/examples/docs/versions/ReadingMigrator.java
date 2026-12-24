package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.PacketMigrator;
import de.splatgames.aether.connex.migration.PacketTree.NamedField;
import de.splatgames.aether.connex.migration.PacketTree;

import java.util.ArrayList;
import java.util.List;

/** The step between version 1 and version 2 of a reading, in both directions. */
// @start region="older-version-migrator"
public final class ReadingMigrator extends PacketMigrator<PacketTree> {

    @Override
    protected boolean supportsDirection(MigrationDirection direction) {
        return true;
    }

    @Override
    protected PacketTree migrateSupported(PacketTree reading,
                                          MigrationDirection direction) {
        List<NamedField> fields =
                new ArrayList<>(((PacketTree.Fields) reading).fields());
        switch (direction) {
            case FORWARD -> fields.add(new NamedField("sensor",
                    new PacketTree.Text("main", Reading.MAX_SENSOR_BYTES)));
            case BACKWARD -> fields.removeIf(
                    field -> field.name().equals("sensor"));
        }
        return new PacketTree.Fields(fields);
    }
}
// @end
