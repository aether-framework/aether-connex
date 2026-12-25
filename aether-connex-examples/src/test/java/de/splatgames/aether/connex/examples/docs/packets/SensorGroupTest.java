package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class SensorGroupTest {

    // @start region="send-nested-and-alternative-values-tree-test"
    @Test
    void aTreeThatIsTooDeepIsRefused() {
        assertThat(SensorGroup.CODEC.decode(tree(32)).name())
                .isEqualTo("group");
        assertThat(catchThrowableOfType(ProtocolViolationException.class,
                () -> SensorGroup.CODEC.decode(tree(33))).code().id())
                .isEqualTo("AC2012");
    }

    private static PacketBuffer tree(int levels) {
        SensorGroup group = new SensorGroup("group", List.of());
        for (int level = 1; level < levels; level++) {
            group = new SensorGroup("group", List.of(group));
        }
        PacketBuffer bytes = PacketBuffer.wrapping(Unpooled.buffer());
        group.write(bytes);
        return bytes;
    }
    // @end

    @Test
    void aFrameFullOfLevelsIsRefusedAsWell() {
        final ByteBuf bytes = Unpooled.buffer();
        for (int level = 0; level < 500_000; level++) {
            bytes.writeByte(0).writeByte(1);
        }
        assertThat(catchThrowableOfType(ProtocolViolationException.class,
                () -> SensorGroup.CODEC.decode(PacketBuffer.wrapping(bytes))).code().id()).isEqualTo("AC2012");
    }

    @Test
    void aTreeWithTwoBranchesComesBack() {
        final SensorGroup tree = new SensorGroup("pier", List.of(new SensorGroup("mast", List.of()),
                new SensorGroup("water", List.of(new SensorGroup("deep", List.of())))));
        final PacketBuffer bytes = PacketBuffer.wrapping(Unpooled.buffer());
        SensorGroup.CODEC.encode(bytes, tree);
        assertThat(SensorGroup.CODEC.decode(bytes)).isEqualTo(tree);
    }
}
