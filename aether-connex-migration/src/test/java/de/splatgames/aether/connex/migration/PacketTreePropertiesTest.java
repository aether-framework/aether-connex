package de.splatgames.aether.connex.migration;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.properties.Falsification;
import de.splatgames.aether.connex.api.properties.Generator;
import de.splatgames.aether.connex.api.properties.Generators;
import de.splatgames.aether.connex.api.properties.PropertyRunner;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;

class PacketTreePropertiesTest {

    private static final int TEXT_MAX_BYTES = 96;

    private static final int BYTES_MAX_LENGTH = 1024;

    private static final int VAR_INT_MAX_VALUE = 2_097_151;

    private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = 1_048_575;

    private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -1_048_576;

    // Borrowed for its shrinker alone: a counterexample here is a byte sequence, and the simpler
    // sequence that still breaks the tree is the one worth reporting.
    private static final Generator<byte[]> ARBITRARY_BYTES = Generators.byteArrays(1);

    // No surrogate, because an unpaired one is a broken string rather than a wire condition. Written
    // as escapes because this repository's sources are ASCII.
    private static final String WELL_FORMED_CHARACTERS =
            "abcXYZ019 -_" + charactersBetween('\u00a1', '\u017f');

    private static final List<Shape> EVERY_SHAPE = List.of(
            new Shape("BOOLEAN", EnumSet.of(PacketTree.WireForm.BOOLEAN),
                    (buffer, random) -> buffer.writeBoolean(random.nextBoolean()),
                    PacketTree::readBoolean),
            new Shape("BYTE", EnumSet.of(PacketTree.WireForm.BYTE),
                    (buffer, random) -> buffer.writeByte((byte) random.nextInt()),
                    PacketTree::readByte),
            new Shape("SHORT", EnumSet.of(PacketTree.WireForm.SHORT),
                    (buffer, random) -> buffer.writeShort((short) random.nextInt()),
                    PacketTree::readShort),
            new Shape("INT", EnumSet.of(PacketTree.WireForm.INT),
                    (buffer, random) -> buffer.writeInt(random.nextInt()),
                    PacketTree::readInt),
            new Shape("LONG", EnumSet.of(PacketTree.WireForm.LONG),
                    (buffer, random) -> buffer.writeLong(random.nextLong()),
                    PacketTree::readLong),
            new Shape("FLOAT", EnumSet.of(PacketTree.WireForm.FLOAT),
                    (buffer, random) -> buffer.writeFloat(Float.intBitsToFloat(random.nextInt())),
                    PacketTree::readFloat),
            new Shape("DOUBLE", EnumSet.of(PacketTree.WireForm.DOUBLE),
                    (buffer, random) -> buffer.writeDouble(Double.longBitsToDouble(random.nextLong())),
                    PacketTree::readDouble),
            new Shape("VAR_INT", EnumSet.of(PacketTree.WireForm.VAR_INT),
                    (buffer, random) -> buffer.writeVarInt(random.nextInt(0, VAR_INT_MAX_VALUE + 1)),
                    PacketTree::readVarInt),
            new Shape("VAR_INT_ZIG_ZAG", EnumSet.of(PacketTree.WireForm.VAR_INT_ZIG_ZAG),
                    (buffer, random) -> buffer.writeVarIntZigZag(
                            random.nextInt(ZIG_ZAG_VAR_INT_MIN_VALUE, ZIG_ZAG_VAR_INT_MAX_VALUE + 1)),
                    PacketTree::readVarIntZigZag),
            new Shape("VAR_LONG", EnumSet.of(PacketTree.WireForm.VAR_LONG),
                    (buffer, random) -> buffer.writeVarLong(random.nextLong()),
                    PacketTree::readVarLong),
            new Shape("VAR_LONG_ZIG_ZAG", EnumSet.of(PacketTree.WireForm.VAR_LONG_ZIG_ZAG),
                    (buffer, random) -> buffer.writeVarLongZigZag(random.nextLong()),
                    PacketTree::readVarLongZigZag),
            new Shape("ENUM_ORDINAL", EnumSet.of(PacketTree.WireForm.ENUM_ORDINAL),
                    (buffer, random) -> buffer.writeEnum(
                            TrafficLight.values()[random.nextInt(TrafficLight.values().length)]),
                    buffer -> PacketTree.readEnum(buffer, TrafficLight.class)),
            new Shape("TEXT", EnumSet.of(PacketTree.WireForm.TEXT),
                    (buffer, random) -> buffer.writeString(arbitraryText(random)),
                    buffer -> PacketTree.readString(buffer, TEXT_MAX_BYTES)),
            new Shape("BYTES", EnumSet.of(PacketTree.WireForm.BYTES),
                    (buffer, random) -> buffer.writeByteArray(arbitraryBytes(random)),
                    buffer -> PacketTree.readByteArray(buffer, BYTES_MAX_LENGTH)),
            new Shape("a group of five fields", EnumSet.of(
                    PacketTree.WireForm.TEXT, PacketTree.WireForm.VAR_INT,
                    PacketTree.WireForm.VAR_INT_ZIG_ZAG, PacketTree.WireForm.LONG,
                    PacketTree.WireForm.BOOLEAN),
                    PacketTreePropertiesTest::writeArbitraryGroup,
                    PacketTreePropertiesTest::readGroup));

    // --- Every shape the wire format has is one this suite drives ------------------------------------

    @Test
    void everyWireFormIsCoveredByAShapeThisSuiteDrives() {
        final Set<PacketTree.WireForm> covered = EnumSet.noneOf(PacketTree.WireForm.class);
        for (final Shape shape : EVERY_SHAPE) {
            covered.addAll(shape.forms());
        }

        assertThat(covered)
                .as("a form no shape here drives is a form nothing proves the tree can round trip")
                .containsExactlyInAnyOrderElementsOf(Arrays.asList(PacketTree.WireForm.values()));
    }

    // --- The three properties ------------------------------------------------------------------------

    @Test
    void everyShapeWrittenBackFromItsTreeReproducesExactlyTheBytesItWasReadFrom() {
        for (final Shape shape : EVERY_SHAPE) {
            byteRoundTripHolds(shape);
        }
    }

    @Test
    void everyShapeReadsAnEqualTreeBackFromTheBytesThatTreeWrote() {
        for (final Shape shape : EVERY_SHAPE) {
            treeRoundTripHolds(shape);
        }
    }

    @Test
    void everyShapeAnswersArbitraryBytesWithATreeOrAViolationAndNothingElse() {
        PropertyRunner.check(Generators.byteArrays(24), frame -> {
            for (final Shape shape : EVERY_SHAPE) {
                assertThat(outcomeOf(shape, frame))
                        .as("%s given %d arbitrary bytes", shape.name(), frame.length)
                        .isIn("read", "refused");
            }
        });
    }

    @Test
    void everyShapesPerturbedSeedsReachAReadAtARateWorthReporting() {
        final Map<String, Double> perturbedReadRate = new LinkedHashMap<>();
        for (final Shape shape : EVERY_SHAPE) {
            perturbedReadRate.put(shape.name(), perturbedReadFractionOf(shape));
        }

        System.out.println("Perturbed-seed read rate per shape: " + perturbedReadRate);
        assertThat(perturbedReadRate)
                .as("every shape reports a rate, and every rate is a fraction")
                .hasSameSizeAs(EVERY_SHAPE)
                .allSatisfy((name, fraction) -> assertThat(fraction).as(name).isBetween(0.0, 1.0));
    }

    @Test
    void theByteSeededPropertyReachesANonMinimalVariableLengthGroupForEveryShapeCarryingOne() {
        final Set<String> shapesWithAVariableLengthGroup = Set.of(
                "VAR_INT", "VAR_INT_ZIG_ZAG", "VAR_LONG", "VAR_LONG_ZIG_ZAG", "ENUM_ORDINAL", "TEXT",
                "BYTES", "a group of five fields");
        for (final Shape shape : EVERY_SHAPE) {
            if (!shapesWithAVariableLengthGroup.contains(shape.name())) {
                continue;
            }
            assertThat(countAC2001Occurrences(shape, 20_000))
                    .as("%s: AC2001 is reachable from the byte-seeded property", shape.name())
                    .isGreaterThan(0);
        }
    }

    // --- The properties, written once each ------------------------------------------------------------

    // A seed the read refuses is skipped rather than failed: this property is a claim about byte
    // sequences that are encodings, and says nothing about bytes that are not.
    private static void byteRoundTripHolds(final Shape shape) {
        PropertyRunner.check(new Seeds(shape), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf rewritten = Unpooled.buffer();
            try {
                final PacketTree tree;
                try {
                    tree = shape.read().apply(PacketBuffer.wrapping(source));
                } catch (final ProtocolViolationException notAnEncoding) {
                    return;
                }
                tree.write(PacketBuffer.wrapping(rewritten));

                assertThat(toArray(rewritten))
                        .as("%s written back, seeded from %s", shape.name(), Arrays.toString(seed.bytes()))
                        .isEqualTo(Arrays.copyOf(seed.bytes(), source.readerIndex()));
            } finally {
                source.release();
                rewritten.release();
            }
        });
    }

    private static void treeRoundTripHolds(final Shape shape) {
        PropertyRunner.check(new Seeds(shape), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf rewritten = Unpooled.buffer();
            try {
                final PacketTree tree;
                try {
                    tree = shape.read().apply(PacketBuffer.wrapping(source));
                } catch (final ProtocolViolationException notAnEncoding) {
                    return;
                }
                tree.write(PacketBuffer.wrapping(rewritten));

                assertThat(shape.read().apply(PacketBuffer.wrapping(rewritten)))
                        .as("%s read back from its own bytes", shape.name())
                        .isEqualTo(tree);
                assertThat(rewritten.readableBytes())
                        .as("%s left a byte of its own encoding unread", shape.name())
                        .isZero();
            } finally {
                source.release();
                rewritten.release();
            }
        });
    }

    // The unperturbed half is excluded on purpose: it always reads for a well-behaved writer, so
    // folding it in would report a rate about the generator rather than about the read.
    private static double perturbedReadFractionOf(final Shape shape) {
        final int[] counts = {0, 0};
        final Optional<Falsification<Seed>> outcome = PropertyRunner.falsify(new Seeds(shape), seed -> {
            if (!seed.perturbed()) {
                return;
            }
            counts[0]++;
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            try {
                shape.read().apply(PacketBuffer.wrapping(source));
                counts[1]++;
            } catch (final ProtocolViolationException refused) {
                // Counted by omission: this seed is not an encoding of anything.
            } finally {
                source.release();
            }
        }, PropertyRunner.DEFAULT_SEED, PropertyRunner.DEFAULT_TRIALS);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return counts[0] == 0 ? 0.0 : (double) counts[1] / counts[0];
    }

    private static int countAC2001Occurrences(final Shape shape, final int trials) {
        final int[] count = {0};
        final Optional<Falsification<Seed>> outcome = PropertyRunner.falsify(new Seeds(shape), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            try {
                shape.read().apply(PacketBuffer.wrapping(source));
            } catch (final ProtocolViolationException violation) {
                if (violation.code().equals(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL)) {
                    count[0]++;
                }
            } finally {
                source.release();
            }
        }, PropertyRunner.DEFAULT_SEED, trials);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return count[0];
    }

    private static String outcomeOf(final Shape shape, final byte[] frame) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(frame.clone());
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            try {
                shape.read().apply(buffer);
            } catch (final ProtocolViolationException refused) {
                return "refused";
            } catch (final Throwable escaped) {
                return "escaped as " + escaped.getClass().getName();
            }
            if (frame.length > 0) {
                assertThat(bytes.readerIndex())
                        .as("an accepted read consumed at least one byte rather than looping on none")
                        .isPositive();
            }
            return "read";
        } finally {
            bytes.release();
        }
    }

    // --- The seeds --------------------------------------------------------------------------------------

    private record Seed(byte @NotNull [] bytes, boolean perturbed) {
    }

    // A valid encoding of an arbitrary value of this shape, half the time mutated by one of four
    // moves: one byte replaced, one inserted, one deleted, or the leading variable-length group
    // re-spelled longer. Both halves are needed. The unperturbed half is what keeps a shape like
    // BOOLEAN, where 254 of 256 bytes are not an encoding, reaching a read at all; the perturbed half
    // is the only one that can present bytes this wire format's own writers would never emit, and
    // replacement alone would not do it, because it never changes a seed's length and so can never
    // turn a one-byte minimal VarInt into the longer spelling AC2001 exists to catch.
    private record Seeds(@NotNull Shape shape) implements Generator<Seed> {

        @Override
        public @NotNull Seed generate(final @NotNull RandomGenerator random) {
            final byte[] valid = encodedBy(this.shape, random);
            if (valid.length == 0 || random.nextBoolean()) {
                return new Seed(valid, false);
            }
            return new Seed(mutate(valid, random), true);
        }

        @Override
        public @NotNull List<Seed> shrink(final @NotNull Seed value) {
            return ARBITRARY_BYTES.shrink(value.bytes()).stream()
                    .map(bytes -> new Seed(bytes, value.perturbed()))
                    .toList();
        }
    }

    private static byte[] encodedBy(final Shape shape, final RandomGenerator random) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            shape.writeArbitrary().accept(PacketBuffer.wrapping(bytes), random);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] mutate(final byte[] valid, final RandomGenerator random) {
        return switch (random.nextInt(4)) {
            case 0 -> replaceOneByte(valid, random);
            case 1 -> insertOneByte(valid, random);
            case 2 -> deleteOneByte(valid, random);
            default -> padLeadingVariableLengthGroup(valid);
        };
    }

    private static byte[] replaceOneByte(final byte[] valid, final RandomGenerator random) {
        final byte[] result = valid.clone();
        result[random.nextInt(result.length)] = (byte) random.nextInt(1 << Byte.SIZE);
        return result;
    }

    private static byte[] insertOneByte(final byte[] valid, final RandomGenerator random) {
        final int index = random.nextInt(valid.length + 1);
        final byte[] result = new byte[valid.length + 1];
        System.arraycopy(valid, 0, result, 0, index);
        result[index] = (byte) random.nextInt(1 << Byte.SIZE);
        System.arraycopy(valid, index, result, index + 1, valid.length - index);
        return result;
    }

    private static byte[] deleteOneByte(final byte[] valid, final RandomGenerator random) {
        if (valid.length == 1) {
            return new byte[0];
        }
        final int index = random.nextInt(valid.length);
        final byte[] result = new byte[valid.length - 1];
        System.arraycopy(valid, 0, result, 0, index);
        System.arraycopy(valid, index + 1, result, index, valid.length - index - 1);
        return result;
    }

    // The group's terminator is the first byte, scanning from the front, whose continuation bit is
    // clear; setting that bit and inserting a zero after it grows the group by one byte without
    // changing the value it decodes to.
    private static byte[] padLeadingVariableLengthGroup(final byte[] valid) {
        int terminator = 0;
        while (terminator < valid.length && (valid[terminator] & 0x80) != 0) {
            terminator++;
        }
        if (terminator >= valid.length) {
            return valid;
        }
        final byte[] padded = new byte[valid.length + 1];
        System.arraycopy(valid, 0, padded, 0, terminator);
        padded[terminator] = (byte) (valid[terminator] | 0x80);
        padded[terminator + 1] = 0x00;
        System.arraycopy(valid, terminator + 1, padded, terminator + 2, valid.length - terminator - 1);
        return padded;
    }

    // --- The shapes ---------------------------------------------------------------------------------------

    private record Shape(@NotNull String name,
                         @NotNull Set<PacketTree.WireForm> forms,
                         @NotNull BiConsumer<PacketBuffer, RandomGenerator> writeArbitrary,
                         @NotNull Function<PacketBuffer, PacketTree> read) {
    }

    // One length-bearing field, the two int forms that share a Java type, a fixed-width long and a
    // boolean: the smallest group that can get both a field boundary and a form wrong.
    private static void writeArbitraryGroup(final PacketBuffer buffer, final RandomGenerator random) {
        buffer.writeString(arbitraryText(random));
        buffer.writeVarInt(random.nextInt(0, VAR_INT_MAX_VALUE + 1));
        buffer.writeVarIntZigZag(random.nextInt(ZIG_ZAG_VAR_INT_MIN_VALUE, ZIG_ZAG_VAR_INT_MAX_VALUE + 1));
        buffer.writeLong(random.nextLong());
        buffer.writeBoolean(random.nextBoolean());
    }

    private static PacketTree readGroup(final PacketBuffer buffer) {
        return new PacketTree.Fields(List.of(
                new PacketTree.NamedField("name", PacketTree.readString(buffer, TEXT_MAX_BYTES)),
                new PacketTree.NamedField("entityId", PacketTree.readVarInt(buffer)),
                new PacketTree.NamedField("temperature", PacketTree.readVarIntZigZag(buffer)),
                new PacketTree.NamedField("timestamp", PacketTree.readLong(buffer)),
                new PacketTree.NamedField("alive", PacketTree.readBoolean(buffer))));
    }

    private static String arbitraryText(final RandomGenerator random) {
        final int length = random.nextInt(0, 33);
        final StringBuilder text = new StringBuilder(length);
        for (int character = 0; character < length; character++) {
            text.append(WELL_FORMED_CHARACTERS.charAt(random.nextInt(WELL_FORMED_CHARACTERS.length())));
        }
        return text.toString();
    }

    private static byte[] arbitraryBytes(final RandomGenerator random) {
        final byte[] bytes = new byte[random.nextInt(0, 33)];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte[] toArray(final ByteBuf buffer) {
        final byte[] copy = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), copy);
        return copy;
    }

    private static String charactersBetween(final char first, final char last) {
        final StringBuilder characters = new StringBuilder(last - first + 1);
        for (char character = first; character <= last; character++) {
            characters.append(character);
        }
        return characters.toString();
    }

    // More than two constants, so an ordinal is worth encoding rather than indistinguishable from a
    // boolean.
    private enum TrafficLight {
        RED,
        AMBER,
        GREEN,
        FLASHING_AMBER
    }
}
