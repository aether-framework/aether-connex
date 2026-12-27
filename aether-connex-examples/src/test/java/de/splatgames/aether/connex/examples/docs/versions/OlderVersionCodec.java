package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.migration.PacketMigrator;
import de.splatgames.aether.connex.migration.PacketTree;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.util.function.Consumer;
import java.util.function.Function;

import static de.splatgames.aether.connex.migration.MigrationDirection.BACKWARD;
import static de.splatgames.aether.connex.migration.MigrationDirection.FORWARD;

/**
 * Reads a packet in the bytes of an older version and writes it in them, with a migrator in between.
 *
 * @param <P>          the packet of today
 * @param current      how the packet of today is read and written
 * @param olderShape   how the bytes of the older version are read field by field
 * @param currentShape how the bytes of today are read field by field
 * @param migrator     what turns one shape into the other
 */
// @start region="older-version-migrating-codec"
public record OlderVersionCodec<P>(
        Codec<P> current,
        Function<PacketBuffer, PacketTree> olderShape,
        Function<PacketBuffer, PacketTree> currentShape,
        PacketMigrator<PacketTree> migrator) implements Codec<P> {

    @Override
    public P decode(PacketBuffer in) {
        PacketTree older = this.olderShape.apply(in);
        PacketTree today = this.migrator.migrate(older, FORWARD);
        return rewritten(today::write, this.current::decode);
    }

    @Override
    public void encode(PacketBuffer out, P packet) {
        PacketTree today = rewritten(
                bytes -> this.current.encode(bytes, packet), this.currentShape);
        this.migrator.migrate(today, BACKWARD).write(out);
    }

    private static <R> R rewritten(Consumer<PacketBuffer> writer,
                                   Function<PacketBuffer, R> reader) {
        ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            writer.accept(buffer);
            R result = reader.apply(buffer);
            if (buffer.readableBytes() > 0) {
                throw new IllegalStateException("The shape does not match: "
                        + buffer.readableBytes() + " bytes left");
            }
            return result;
        } finally {
            bytes.release();
        }
    }
}
// @end
