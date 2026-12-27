package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Writes the test vectors of the page "Wire format" for single values, and those of values that are refused. */
class ValueVectorsTest {

    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");
    private static final Codec<Integer> NUMBER = CodecCombinators.declaring(Codecs.VAR_INT, 1);
    private static final Codec<String> TEXT = CodecCombinators.declaring(Codecs.string(16), 1);

    private static final Codec<Pair> RECORD = CodecCombinators.record2(NUMBER, Pair::first,
            CodecCombinators.declaring(Codecs.VAR_INT_ZIG_ZAG, 1), Pair::second, Pair::new);
    private static final Codec<Object> UNION = CodecCombinators.union(Kind.class,
            value -> value instanceof String ? Kind.TEXT : Kind.NUMBER,
            Map.of(Kind.TEXT, new CodecCombinators.UnionCase<>(String.class, TEXT),
                    Kind.NUMBER, new CodecCombinators.UnionCase<>(Integer.class, NUMBER)));

    @Test
    void everyValueHasTheBytesOfTheVectors() throws Exception {
        List<String> lines = new ArrayList<>();
        value(lines, "boolean true", out -> out.writeBoolean(true));
        value(lines, "byte -1", out -> out.writeByte((byte) -1));
        value(lines, "short -2", out -> out.writeShort((short) -2));
        value(lines, "int 258", out -> out.writeInt(258));
        value(lines, "long -2", out -> out.writeLong(-2));
        value(lines, "float 1.0", out -> out.writeFloat(1));
        value(lines, "double -2.5", out -> out.writeDouble(-2.5));
        value(lines, "VarInt 0", out -> out.writeVarInt(0));
        value(lines, "VarInt 127", out -> out.writeVarInt(127));
        value(lines, "VarInt 128", out -> out.writeVarInt(128));
        value(lines, "VarInt 300", out -> out.writeVarInt(300));
        value(lines, "VarInt 2097151", out -> out.writeVarInt(2_097_151));
        value(lines, "zigzag VarInt -1", out -> out.writeVarIntZigZag(-1));
        value(lines, "zigzag VarInt 1", out -> out.writeVarIntZigZag(1));
        value(lines, "zigzag VarInt -125", out -> out.writeVarIntZigZag(-125));
        value(lines, "zigzag VarInt -1048576", out -> out.writeVarIntZigZag(-1_048_576));
        value(lines, "VarLong 4294967296", out -> out.writeVarLong(4_294_967_296L));
        value(lines, "VarLong -1", out -> out.writeVarLong(-1));
        value(lines, "zigzag VarLong -1", out -> out.writeVarLongZigZag(-1));
        value(lines, "string \"h\\u00e9\"", out -> out.writeString("h\u00e9"));
        value(lines, "string \"\"", out -> out.writeString(""));
        value(lines, "byte array 0a 0b", out -> out.writeByteArray(new byte[] {10, 11}));
        value(lines, "enum, third constant", out -> out.writeEnum(DayOfWeek.WEDNESDAY));
        value(lines, "list of strings \"a\", \"bc\"",
                out -> CodecCombinators.list(TEXT, 4).encode(out, List.of("a", "bc")));
        value(lines, "map \"a\" to VarInt 5",
                out -> CodecCombinators.map(TEXT, NUMBER, 4).encode(out, Map.of("a", 5)));
        value(lines, "optional VarInt 300",
                out -> CodecCombinators.optional(NUMBER).encode(out, Optional.of(300)));
        value(lines, "optional without a value",
                out -> CodecCombinators.optional(NUMBER).encode(out, Optional.empty()));
        value(lines, "record, VarInt 1, zigzag -125", out -> RECORD.encode(out, new Pair(1, -125)));
        value(lines, "union, second case, VarInt 5", out -> UNION.encode(out, 5));
        Vectors.assertEqualToResource("values.txt", lines);
    }

    @Test
    void everyRefusedValueHasTheCodeOfTheVectors() throws Exception {
        List<String> lines = new ArrayList<>();
        refused(lines, "boolean", "02", PacketBuffer::readBoolean);
        refused(lines, "VarInt", "81 00", PacketBuffer::readVarInt);
        refused(lines, "VarInt", "80 80 80 01", PacketBuffer::readVarInt);
        refused(lines, "VarInt", "80", PacketBuffer::readVarInt);
        refused(lines, "VarLong", "ff ff ff ff ff ff ff ff ff 02", PacketBuffer::readVarLong);
        refused(lines, "string, at most 2 bytes", "03 61 62 63", in -> in.readString(2));
        refused(lines, "string", "02 c3 28", in -> in.readString(16));
        refused(lines, "string", "03 61 62", in -> in.readString(16));
        refused(lines, "enum of 7 constants", "07", in -> in.readEnum(DayOfWeek.class));
        refused(lines, "list, at most 2 elements", "03 01 02 03",
                in -> CodecCombinators.list(NUMBER, 2).decode(in));
        refused(lines, "map, key 5 twice", "02 05 01 05 02",
                in -> CodecCombinators.map(NUMBER, NUMBER, 4).decode(in));
        Vectors.assertEqualToResource("refused-values.txt", lines);
    }

    private static void value(List<String> lines, String name, Consumer<PacketBuffer> write) {
        ByteBuf bytes = Unpooled.buffer();
        try {
            write.accept(PacketBuffer.wrapping(bytes));
            lines.add("%-30s %s".formatted(name, HEX.formatHex(ByteBufUtil.getBytes(bytes))));
        } finally {
            bytes.release();
        }
    }

    private static void refused(List<String> lines, String name, String hex, Consumer<PacketBuffer> read) {
        PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(HEX.parseHex(hex)));
        ProtocolViolationException refusal =
                catchThrowableOfType(ProtocolViolationException.class, () -> read.accept(in));
        assertThat(refusal).as(name + " " + hex).isNotNull();
        lines.add("%-26s %-31s %s".formatted(name, hex, refusal.code()));
    }

    private enum Kind { TEXT, NUMBER }

    private record Pair(int first, int second) {
    }
}
