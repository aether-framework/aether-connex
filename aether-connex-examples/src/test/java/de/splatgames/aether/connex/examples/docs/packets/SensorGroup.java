package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.CodecCombinators;

import java.util.List;

/** A group of sensors that can contain further groups: a tree. */
// @start region="send-nested-and-alternative-values-tree"
public record SensorGroup(String name, List<SensorGroup> groups)
        implements Writable {

    public static final Codec<SensorGroup> CODEC =
            Codec.decoding(SensorGroup.class, SensorGroup::read);

    private static final Codec<List<SensorGroup>> GROUPS =
            CodecCombinators.list(CodecCombinators.declaring(CODEC, 1), 8);

    private static SensorGroup read(PacketBuffer in) {
        return new SensorGroup(in.readString(16), GROUPS.decode(in));
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.name);
        GROUPS.encode(out, this.groups);
    }
}
// @end
