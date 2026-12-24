package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.connex.migration.PacketTree.NamedField;
import de.splatgames.aether.connex.migration.datafixers.DatafixersMigrator;
import de.splatgames.aether.datafixers.api.DataVersion;
import de.splatgames.aether.datafixers.api.TypeReference;
import de.splatgames.aether.datafixers.core.fix.DataFixerBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.util.List;

/** The codec for the phase of version 1: it reads the older bytes and gives the reading of today. */
// @start region="migrate-datafixers-codec"
public final class OlderReadings {

    static final TypeReference READING = new TypeReference("reading");

    static final DatafixersMigrator MIGRATOR = new DatafixersMigrator(
            new DataFixerBuilder(new DataVersion(2))
                    .addFix(READING, new ReadingGetsItsSensor())
                    .build(),
            READING, new DataVersion(1), new DataVersion(2));

    public static final Codec<Reading> VERSION_1 =
            Codec.decoding(Reading.class, OlderReadings::read);

    private OlderReadings() {
    }

    // @end
    // @start region="migrate-datafixers-read"
    private static Reading read(PacketBuffer in) {
        PacketTree older = new PacketTree.Fields(List.of(
                new NamedField("number", PacketTree.readVarInt(in)),
                new NamedField("tenths", PacketTree.readVarIntZigZag(in))));
        PacketTree today = MIGRATOR.migrate(older, MigrationDirection.FORWARD);
        ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            today.write(buffer);
            Reading reading = Reading.CODEC.decode(buffer);
            if (buffer.readableBytes() > 0) {
                throw new IllegalStateException(
                        "The fixes do not end in the fields of today");
            }
            return reading;
        } finally {
            bytes.release();
        }
    }
    // @end
}
