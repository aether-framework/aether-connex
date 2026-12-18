package de.splatgames.aether.connex.compression;

import com.github.luben.zstd.ZstdCompressCtx;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.properties.Generator;
import de.splatgames.aether.connex.api.properties.Generators;
import de.splatgames.aether.connex.api.properties.PropertyRunner;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Round trip and canonicity over whole frames, seeded from bytes rather than from packets - the same
 * discipline {@code CodecsPropertiesTest} in {@code aether-connex-codec} applies to a single value,
 * applied here to a whole frame body instead.
 *
 * <p>Split invariance and progress are not among these properties. Both are claims about a decode
 * that can be handed its input in pieces or asked to stop partway through, and neither has anything to
 * refer to here: {@link CompressionStage} is handed a frame that has already arrived in full, and its
 * grammar has no notion of a frame continuing past the bytes it was given.
 */
class CompressionStagePropertiesTest {

    private static final int THRESHOLD = 64;

    private static final int CEILING = 64 * 1024;

    /**
     * Packets on both sides of the threshold, long enough above it that a repetitive one is worth
     * compressing - the shape that let an unbounded fallback slip past every existing test before this
     * property existed.
     */
    private static final Generator<byte[]> PACKETS = Generators.byteArrays(4096);

    /**
     * Borrowed for its shrinker alone: a counterexample to canonicity is a byte sequence, and the
     * simpler sequence that still breaks it is the one worth reporting.
     */
    private static final Generator<byte[]> ARBITRARY_BYTES = Generators.byteArrays(1);

    @Test
    void everyPacketComesBackByteForByteFromTheFrameItWasCompressedInto() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        PropertyRunner.check(PACKETS, packet -> {
            final ByteBuf decompressed = stage.decompress(stage.compress(payload(packet)));
            try {
                assertThat(bytesOf(decompressed)).isEqualTo(packet);
            } finally {
                decompressed.release();
            }
        });
    }

    /**
     * Seeded from bytes rather than from packets: a seed the stage refuses is skipped rather than
     * failed, because canonicity is a claim about byte sequences that are frames, and only a decode
     * can raise a violation here.
     */
    @Test
    void reCompressingADecodedFrameReproducesTheBytesItWasDecodedFrom() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        PropertyRunner.check(new FrameSeeds(PACKETS, stage), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf decompressed;
            try {
                decompressed = stage.decompress(source);
            } catch (final ProtocolViolationException notAnEncoding) {
                return;
            }
            final byte[] packet;
            try {
                packet = bytesOf(decompressed);
            } finally {
                decompressed.release();
            }

            final ByteBuf reEncoded = stage.compress(payload(packet));
            try {
                assertThat(bytesOf(reEncoded))
                        .as("canonicity, seeded from %s", Arrays.toString(seed.bytes()))
                        .isEqualTo(seed.bytes());
            } finally {
                reEncoded.release();
            }
        });
    }

    private static ByteBuf payload(final byte[] packet) {
        return Unpooled.directBuffer(Math.max(1, packet.length)).writeBytes(packet);
    }

    private static byte[] bytesOf(final ByteBuf buffer) {
        final byte[] bytes = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), bytes);
        return bytes;
    }

    /**
     * The {@code perturbed} flag is not read by either property above; it is carried for the same
     * reason {@code CodecsPropertiesTest} carries one on its own seed record, so a later property
     * measuring how often a perturbed seed still decodes has something to filter on without this
     * record needing to change shape.
     */
    private record Seed(byte @NotNull [] bytes, boolean perturbed) {
    }

    /**
     * A frame from one of two sources, chosen independently every draw.
     *
     * <p>A third of the time it is a shape this encoder would never write but the grammar's own rules
     * describe: a verbatim frame carrying at or above the threshold, a compressed frame declaring
     * below it, or a length prefix {@code AC2000}/{@code AC2001} exist to refuse. Seeding only from
     * this test's own encoder would prove nothing about those - a seed the encoder never writes is a
     * seed the property never sees, which is exactly the gap that let an accepted-both-spellings
     * defect through the reviews naming canonicity as the property that should have caught it.
     *
     * <p>The rest of the time it is a frame this test's own stage produced, compressing a generated
     * packet - half of those further mutated by one of four moves: one byte replaced, one inserted,
     * one deleted, or the leading variable-length group re-spelled longer. The four moves are what
     * {@code CodecsPropertiesTest} uses for the same reason: replacement alone never changes a seed's
     * length, so it can never turn a one-byte minimal length prefix into the longer, non-minimal
     * spelling {@code AC2001} exists to catch.
     */
    private record FrameSeeds(@NotNull Generator<byte[]> packets, @NotNull CompressionStage stage)
            implements Generator<Seed> {

        private static final int ADVERSARIAL_SHAPES = 3;

        @Override
        public @NotNull Seed generate(final @NotNull RandomGenerator random) {
            if (random.nextInt(ADVERSARIAL_SHAPES) == 0) {
                return new Seed(adversarialFrame(random), true);
            }
            final byte[] valid = frameBytes(this.stage, this.packets.generate(random));
            if (random.nextBoolean()) {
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

    private static byte[] frameBytes(final CompressionStage stage, final byte[] packet) {
        final ByteBuf frame = stage.compress(payload(packet));
        try {
            return bytesOf(frame);
        } finally {
            frame.release();
        }
    }

    /**
     * One of four hand-built shapes, none of which {@link CompressionStage#compress} would ever write,
     * that the grammar this stage decodes still has an opinion about.
     */
    private static byte[] adversarialFrame(final RandomGenerator random) {
        return switch (random.nextInt(4)) {
            case 0 -> verbatimFrameAtOrAboveTheThreshold(random);
            case 1 -> compressedFrameDeclaringBelowTheThreshold(random);
            case 2 -> NON_CANONICAL_ZERO_LENGTH_PREFIX.clone();
            default -> LENGTH_PREFIX_PAST_A_FOURTH_BYTE.clone();
        };
    }

    /**
     * A frame marked uncompressed ({@code 0x00}) carrying at least the threshold's worth of bytes -
     * the exact shape {@code AC3002}'s uncompressed direction exists to refuse, and the one this
     * test's own encoder never writes because it always compresses a packet this long.
     */
    private static byte[] verbatimFrameAtOrAboveTheThreshold(final RandomGenerator random) {
        final byte[] packet = new byte[THRESHOLD + random.nextInt(256)];
        random.nextBytes(packet);
        final byte[] frame = new byte[1 + packet.length];
        System.arraycopy(packet, 0, frame, 1, packet.length);
        return frame;
    }

    /**
     * A frame marked compressed whose declared length is below the threshold, built so that removing
     * the check would let it decode cleanly: the packet compressed really is {@code declaredLength}
     * bytes long, so an implementation that stopped enforcing the threshold here would decompress it
     * without complaint - the exact shape {@code AC3002}'s compressed direction exists to refuse, and
     * the one this test's own encoder never writes because it always sends a packet this short
     * verbatim.
     */
    private static byte[] compressedFrameDeclaringBelowTheThreshold(final RandomGenerator random) {
        final int declaredLength = 1 + random.nextInt(THRESHOLD - 1);
        final byte[] packet = new byte[declaredLength];
        random.nextBytes(packet);
        final byte[] compressed;
        try (ZstdCompressCtx compressor = new ZstdCompressCtx()) {
            compressor.setLevel(3);
            compressed = compressor.compress(packet);
        }
        // declaredLength is below THRESHOLD (64), so it always spells as one byte with no
        // continuation bit set - the value and the byte are the same number.
        final byte[] frame = new byte[1 + compressed.length];
        frame[0] = (byte) declaredLength;
        System.arraycopy(compressed, 0, frame, 1, compressed.length);
        return frame;
    }

    /**
     * Zero, spelled in two bytes instead of the one it needs: a continuation byte carrying no value of
     * its own, then the terminator. {@code AC2001} refuses this before {@link CompressionStage} ever
     * sees a declared length.
     */
    private static final byte[] NON_CANONICAL_ZERO_LENGTH_PREFIX = {(byte) 0x80, 0x00};

    /**
     * A {@code VarInt} that reaches a fourth byte. {@code AC2000} refuses this the same way.
     */
    private static final byte[] LENGTH_PREFIX_PAST_A_FOURTH_BYTE =
            {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01};

    private static byte[] mutate(final byte[] valid, final RandomGenerator random) {
        if (valid.length == 0) {
            return valid;
        }
        return switch (random.nextInt(4)) {
            case 0 -> replaceOneByte(valid, random);
            case 1 -> insertOneByte(valid, random);
            case 2 -> deleteOneByte(valid, random);
            default -> padLeadingVariableLengthGroup(valid, 1 + random.nextInt(2));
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

    /**
     * The group's terminator is the first byte, scanning from the front, whose continuation bit
     * ({@code 0x80}) is clear; setting that bit and inserting a {@code 0x00} after it grows the group
     * by one byte without changing the value it decodes to. An encoding with no such byte has nothing
     * to pad and is returned unchanged rather than corrupted.
     */
    private static byte[] padLeadingVariableLengthGroup(final byte[] valid, final int times) {
        byte[] result = valid.clone();
        for (int step = 0; step < times; step++) {
            int terminator = 0;
            while (terminator < result.length && (result[terminator] & 0x80) != 0) {
                terminator++;
            }
            if (terminator >= result.length) {
                break;
            }
            final byte[] padded = new byte[result.length + 1];
            System.arraycopy(result, 0, padded, 0, terminator);
            padded[terminator] = (byte) (result[terminator] | 0x80);
            padded[terminator + 1] = 0x00;
            System.arraycopy(result, terminator + 1, padded, terminator + 2, result.length - terminator - 1);
            result = padded;
        }
        return result;
    }
}
