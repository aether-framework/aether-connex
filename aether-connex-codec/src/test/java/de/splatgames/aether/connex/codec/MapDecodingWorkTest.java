package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.properties.Generator;
import de.splatgames.aether.connex.api.properties.PropertyRunner;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * How much work decoding a map does when its keys share one hash code.
 *
 * <p>The keys here are records that are not {@link Comparable} and whose {@code hashCode} is the same
 * for every value, the shape a record of two small numbers comes close to. Every call to their
 * {@code equals} is counted, so the work of a decode is read as a number rather than as a time: a
 * decode that compares each new key with every earlier one makes about n * n / 2 calls, and one whose
 * work grows with the size of the map makes at most a fixed number per key.
 */
class MapDecodingWorkTest {

    /**
     * The most {@code equals} calls one decoded key may cost. Zero would also pass today; one is the
     * room a lookup that finds its key on the first try needs.
     */
    private static final int EQUALS_CALLS_PER_KEY = 1;

    private static final int LARGEST_MAP = 4_000;

    private static final Codec<Integer> NUMBER = CodecCombinators.declaring(Codecs.VAR_INT, 1);

    private static final Codec<Cell> CELL = CodecCombinators.record2(
            NUMBER, Cell::column, NUMBER, Cell::row, Cell::new);

    private static final Codec<Map<Cell, Integer>> CELLS = CodecCombinators.map(CELL, NUMBER, LARGEST_MAP);

    @Test
    void decodingAMapWhoseKeysShareOneHashCostsAFixedNumberOfComparisonsPerKey() {
        final Map<Cell, Integer> sent = cellsOfSize(LARGEST_MAP);

        final Decoded decoded = decode(encoded(sent));

        assertThat(decoded.map()).as("every entry arrives, in the order it was sent")
                .containsExactlyEntriesOf(sent);
        assertThat(decoded.equalsCalls())
                .as("comparisons made while decoding %d keys of one hash", sent.size())
                .isLessThanOrEqualTo((long) EQUALS_CALLS_PER_KEY * sent.size());
    }

    @Test
    void aKeyThatArrivesTwiceAmongKeysOfOneHashIsStillRefusedWithItsPosition() {
        final byte[] bytes = withRepeatedKey(cellsOfSize(50), 7, 41);

        final ProtocolViolationException refused = catchThrowableOfType(ProtocolViolationException.class,
                () -> decode(bytes));

        assertThat(refused.code()).isEqualTo(Diagnostics.DUPLICATE_MAP_KEY);
        assertThat(refused.getMessage()).contains("entry 42 of 51");
    }

    @Test
    void aDecodedMapOfSuchKeysAnswersLookupsAndChangesLikeAnyOtherMap() {
        final Map<Cell, Integer> sent = cellsOfSize(64);
        final Map<Cell, Integer> decoded = decode(encoded(sent)).map();

        assertThat(decoded.get(new Cell(5, 0))).isEqualTo(5);
        assertThat(decoded.containsKey(new Cell(64, 0))).isFalse();
        assertThat(decoded.put(new Cell(64, 0), 1000)).isNull();
        assertThat(decoded.put(new Cell(5, 0), 500)).isEqualTo(5);
        assertThat(decoded.remove(new Cell(0, 0))).isEqualTo(0);
        assertThat(decoded).hasSize(64).containsEntry(new Cell(5, 0), 500).containsEntry(new Cell(64, 0), 1000);
        assertThat(decoded.keySet()).first().isEqualTo(new Cell(1, 0));
        assertThat(decoded.keySet()).last().isEqualTo(new Cell(64, 0));
        assertThat(encoded(decoded)).as("what was changed encodes in the map's own order")
                .isEqualTo(encoded(copyOf(decoded)));
    }

    /**
     * For maps of every size up to the maximum, with a repeated key put at a random place in about
     * half of them: an intact map comes back entry for entry and in order, a repeated key is refused
     * at its own position, and neither costs more than the fixed number of comparisons per key.
     */
    @Test
    void forEveryMapOfKeysOfOneHashTheDecodeIsExactAndItsComparisonsGrowWithItsSize() {
        PropertyRunner.check(new Sample.Generated(), sample -> {
            final byte[] bytes = sample.repeatAt() < 0
                    ? encoded(sample.map())
                    : withRepeatedKey(sample.map(), sample.repeatOf(), sample.repeatAt());
            final int entries = sample.map().size() + (sample.repeatAt() < 0 ? 0 : 1);
            final long equalsCalls;
            if (sample.repeatAt() < 0) {
                final Decoded decoded = decode(bytes);
                equalsCalls = decoded.equalsCalls();
                assertThat(decoded.map()).containsExactlyEntriesOf(sample.map());
            } else {
                final ProtocolViolationException refused = catchThrowableOfType(
                        ProtocolViolationException.class, () -> decode(bytes));
                equalsCalls = Cell.EQUALS_CALLS.get();
                assertThat(refused.code()).isEqualTo(Diagnostics.DUPLICATE_MAP_KEY);
                assertThat(refused.getMessage())
                        .contains("entry " + (sample.repeatAt() + 1) + " of " + entries);
            }
            assertThat(equalsCalls).isLessThanOrEqualTo((long) EQUALS_CALLS_PER_KEY * entries);
        });
    }

    private static Decoded decode(final byte @NotNull [] bytes) {
        final ByteBuf buffer = Unpooled.wrappedBuffer(bytes);
        try {
            Cell.EQUALS_CALLS.set(0L);
            final Map<Cell, Integer> map = CELLS.decode(PacketBuffer.wrapping(buffer));
            final long calls = Cell.EQUALS_CALLS.get();
            assertThat(buffer.readableBytes()).as("the decode read every byte").isZero();
            return new Decoded(map, calls);
        } finally {
            buffer.release();
        }
    }

    private static byte @NotNull [] encoded(final @NotNull Map<Cell, Integer> map) {
        final ByteBuf buffer = Unpooled.buffer();
        try {
            CELLS.encode(PacketBuffer.wrapping(buffer), map);
            final byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } finally {
            buffer.release();
        }
    }

    /**
     * Writes the map's entries with one more entry inserted at {@code position}, whose key is the key
     * of entry {@code original}, written by hand because no map can hold a key twice.
     */
    private static byte @NotNull [] withRepeatedKey(final @NotNull Map<Cell, Integer> map,
                                                   final int original,
                                                   final int position) {
        final List<Map.Entry<Cell, Integer>> entries = new ArrayList<>(map.entrySet());
        entries.add(position, Map.entry(entries.get(original).getKey(), 0));
        final ByteBuf buffer = Unpooled.buffer();
        try {
            final PacketBuffer out = PacketBuffer.wrapping(buffer);
            out.writeVarInt(entries.size());
            for (final Map.Entry<Cell, Integer> entry : entries) {
                CELL.encode(out, entry.getKey());
                NUMBER.encode(out, entry.getValue());
            }
            final byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } finally {
            buffer.release();
        }
    }

    private static Map<Cell, Integer> cellsOfSize(final int size) {
        final Map<Cell, Integer> cells = new LinkedHashMap<>();
        for (int column = 0; column < size; column++) {
            cells.put(new Cell(column, 0), column);
        }
        return cells;
    }

    private static Map<Cell, Integer> copyOf(final Map<Cell, Integer> map) {
        return new LinkedHashMap<>(map);
    }

    /**
     * A key that is not {@link Comparable} and hashes every value to the same number, counting the
     * calls made to its {@code equals}. The counter is static because the codec builds the instances.
     */
    record Cell(int column, int row) {

        static final java.util.concurrent.atomic.AtomicLong EQUALS_CALLS = new java.util.concurrent.atomic.AtomicLong();

        @Override
        public boolean equals(final Object other) {
            EQUALS_CALLS.incrementAndGet();
            return other instanceof final Cell cell && cell.column == this.column && cell.row == this.row;
        }

        @Override
        public int hashCode() {
            return 42;
        }
    }

    private record Decoded(Map<Cell, Integer> map, long equalsCalls) {
    }

    /**
     * One map and, when {@code repeatAt} is not negative, the position of an extra entry that repeats
     * the key of entry {@code repeatOf}.
     */
    private record Sample(Map<Cell, Integer> map, int repeatOf, int repeatAt) {

        private static final class Generated implements Generator<Sample> {

            @Override
            public @NotNull Sample generate(final @NotNull RandomGenerator random) {
                final int size = random.nextInt(4) == 0 ? LARGEST_MAP - 1 : random.nextInt(1, 300);
                final Map<Cell, Integer> map = new LinkedHashMap<>();
                while (map.size() < size) {
                    map.put(new Cell(random.nextInt(0, 100_000), random.nextInt(0, 100_000)), random.nextInt(0, 1000));
                }
                if (random.nextBoolean()) {
                    return new Sample(map, -1, -1);
                }
                final int repeatOf = random.nextInt(size);
                return new Sample(map, repeatOf, random.nextInt(repeatOf + 1, size + 1));
            }

            @Override
            public @NotNull List<Sample> shrink(final @NotNull Sample value) {
                if (value.map().size() <= 2) {
                    return List.of();
                }
                final int keep = value.map().size() / 2;
                if (value.repeatAt() >= 0 && value.repeatAt() > keep) {
                    return List.of();
                }
                final Map<Cell, Integer> half = new LinkedHashMap<>();
                for (final Map.Entry<Cell, Integer> entry : value.map().entrySet()) {
                    if (half.size() == keep) {
                        break;
                    }
                    half.put(entry.getKey(), entry.getValue());
                }
                if (value.repeatAt() >= 0 && value.repeatOf() >= keep) {
                    return List.of();
                }
                return List.of(new Sample(half, value.repeatOf(), value.repeatAt()));
            }
        }
    }
}
