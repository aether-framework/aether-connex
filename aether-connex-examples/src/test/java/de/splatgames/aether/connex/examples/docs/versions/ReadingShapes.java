package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.migration.PacketTree.NamedField;
import de.splatgames.aether.connex.migration.PacketTree;

import java.util.List;

/** The fields of a reading in each version, in the order in which they stand in the packet. */
// @start region="older-version-shapes"
public final class ReadingShapes {

    public static final Codec<Reading> VERSION_1 = new OlderVersionCodec<>(
            Reading.CODEC, ReadingShapes::version1, ReadingShapes::version2,
            new ReadingMigrator());

    private ReadingShapes() {
    }

    static PacketTree version1(PacketBuffer in) {
        return new PacketTree.Fields(List.of(
                new NamedField("number", PacketTree.readVarInt(in)),
                new NamedField("tenths", PacketTree.readVarIntZigZag(in))));
    }

    static PacketTree version2(PacketBuffer in) {
        return new PacketTree.Fields(List.of(
                new NamedField("number", PacketTree.readVarInt(in)),
                new NamedField("tenths", PacketTree.readVarIntZigZag(in)),
                new NamedField("sensor",
                        PacketTree.readString(in, Reading.MAX_SENSOR_BYTES))));
    }
}
// @end
