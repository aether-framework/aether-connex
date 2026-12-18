package de.splatgames.aether.connex.testkit.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.Objects;
import java.util.Random;
import java.util.random.RandomGenerator;

/**
 * The four properties this framework holds its own codecs to, over a codec somebody else wrote.
 *
 * <p>A codec is checked over generated values rather than over a handful of examples, because the
 * defects that matter here are not the ones an example reaches: a length field that is trusted, a
 * read that accepts two spellings of one value, a decode that behaves differently when the bytes
 * arrive in pieces. Each of the four is a separate claim, and each is checked on its own so that a
 * failure says which one broke.
 *
 * <h2>The four</h2>
 *
 * <ul>
 *   <li>{@linkplain #roundTrip Round trip} - decoding an encoded value returns that value, and
 *       consumes exactly the bytes the encode wrote.</li>
 *   <li>{@linkplain #canonicity Canonicity} - re-encoding a decoded byte sequence reproduces those
 *       bytes exactly. Without it a value has more than one valid encoding, which quietly
 *       invalidates transcript hashes, deduplication and signatures alike.</li>
 *   <li>{@linkplain #splitInvariance Split invariance} - an encoding delivered in fragments decodes
 *       to what the same encoding decodes to in one contiguous run.</li>
 *   <li>{@linkplain #progress Progress} - a decode either consumes at least one byte or fails with
 *       {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, and never
 *       does neither.</li>
 * </ul>
 *
 * <h2>Canonicity is seeded from bytes, and that is not a detail</h2>
 *
 * <p>The seeds handed to the decoder are encodings this codec produced, half of them perturbed
 * first: one byte replaced, one inserted, one deleted, or one variable-length group re-spelled a
 * byte longer. The tempting form of the property is the other one - generate a value, encode,
 * decode, re-encode, compare - and it is strictly weaker rather than merely different. Every byte
 * sequence it hands the decoder came out of the matching encoder, so an encoding the encoder would
 * never emit is unreachable and a read that accepts two spellings of one value passes untouched.
 *
 * <p>Replacement alone would not do either, because a byte replaced in place never changes a
 * sequence's length, so it can never turn the one-byte minimal spelling of a small number - every
 * list count, map count, union tag, presence byte and enum ordinal a protocol is likely to carry -
 * into the longer spelling of the same number that a decoder must refuse.
 *
 * <p>The group that gets re-spelled is drawn from every candidate in the seed rather than being the
 * leading one. A codec whose first field is strict and whose second reads permissively is only
 * reachable by lengthening a group that is not the first, and a move that always grew the front
 * would certify exactly that codec.
 *
 * <p>A seed the codec answers with a violation is skipped rather than failed. Canonicity is a claim
 * about byte sequences that are encodings, and says nothing about bytes that are not. A run in which
 * no seed at all reached a decode proves nothing, and is reported as such rather than passing: for a
 * codec whose frames carry a wide fixed header, that is the difference between a check and a
 * formality.
 *
 * <h2>The seed is fixed, and what that costs</h2>
 *
 * <p>Every check starts from {@link #DEFAULT_SEED} over {@link #DEFAULT_TRIALS} values, so a
 * property that fails on a build machine fails identically on a desk. The price is exactly as large
 * as the benefit: the same values are checked every time, so a fixed-seed run stops finding new
 * cases the moment it has run once. Set {@link #SEED_PROPERTY} to another number or to
 * {@link #RANDOM_SEED}, and {@link #TRIALS_PROPERTY} to a larger count up to {@link #MAX_TRIALS}, to
 * search instead; a failure found that way reports the seed and the trial count it ran with, which
 * turns the finding back into a fixed case.
 *
 * <h2>An error is not a falsified property</h2>
 *
 * <p>A check converts an exception, and an {@link AssertionError} raised by its own comparisons, into
 * a {@link Falsification}. Any other {@link Error} is raised as itself. An
 * {@link OutOfMemoryError} or a {@link StackOverflowError} says the run could not continue rather
 * than that the property is false, and the check allocates on its own account - buffers, fragments,
 * seed arrays - so reporting one as a counterexample would certify a correct codec as broken and
 * hide the real cause.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method here is static and keeps no state between calls. Two threads may check two codecs
 * at once, and each call draws its own randomness. Whether the codec under check tolerates that is
 * the codec's own business, and a codec that does not is already a defect this framework's
 * {@link de.splatgames.aether.connex.api.codec.Codec} contract forbids.
 *
 * {@snippet lang=java :
 * record Greeting(String name, int repeat) { }
 *
 * final class GreetingCodec implements Codec<Greeting> {
 *
 *     @Override
 *     public void encode(PacketBuffer buffer, Greeting value) {
 *         buffer.writeString(value.name());
 *         buffer.writeVarInt(value.repeat());
 *     }
 *
 *     @Override
 *     public Greeting decode(PacketBuffer buffer) {
 *         return new Greeting(buffer.readString(64), buffer.readVarInt());
 *     }
 * }
 *
 * // In a test, where a broken property fails the test it is called from:
 * void theGreetingCodecSatisfiesTheFourProperties() {
 *     CodecProperties.checkAll(new GreetingCodec(),
 *             random -> new Greeting("name" + random.nextInt(1000), random.nextInt(1 << 16)));
 * }
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class CodecProperties {

    /**
     * The system property that overrides the seed every check starts from: a decimal {@code long},
     * or {@link #RANDOM_SEED} for a fresh one on every run.
     */
    public static final String SEED_PROPERTY = "aether.connex.testkit.seed";

    /**
     * The system property that overrides how many values each check runs over: a decimal
     * {@code int}, at least one and at most {@link #MAX_TRIALS}.
     */
    public static final String TRIALS_PROPERTY = "aether.connex.testkit.trials";

    /**
     * The value of {@link #SEED_PROPERTY} that asks for a fresh seed on every run.
     */
    public static final String RANDOM_SEED = "random";

    /**
     * The seed every check starts from unless overridden. An arbitrary constant: its only property
     * is that it does not change between runs.
     */
    public static final long DEFAULT_SEED = 20260101L;

    /**
     * The number of values each check runs over unless overridden.
     */
    public static final int DEFAULT_TRIALS = 1000;

    /**
     * The largest trial count {@link #TRIALS_PROPERTY} accepts.
     *
     * <p>A maximum rather than none, for the same reason every length-bearing read in this framework
     * carries one: the count is read from outside and drives work. A thousand times the default is
     * three orders of magnitude beyond any run a build waits for, and it leaves the counter that
     * walks the trials three orders of magnitude short of the overflow that would restart it at
     * {@link Integer#MIN_VALUE} and never terminate.
     */
    public static final int MAX_TRIALS = 1_000_000;

    /**
     * How many bytes beyond an encoding's own length an arbitrary frame may reach.
     *
     * <p>Arbitrary frames are sized against the codec's own encodings rather than against a constant,
     * so a codec whose values are two bytes long is not checked exclusively with frames it has no
     * chance of reading past, and a codec whose values are eighty bytes long is not checked
     * exclusively with frames that end before its first field does.
     */
    private static final int ARBITRARY_FRAME_HEADROOM = 8;

    /**
     * How many pieces an encoding is delivered in at most, when split invariance fragments it.
     *
     * <p>One piece per byte for anything smaller, which is every encoding a packet field is likely to
     * have. Past that the pieces grow instead of multiplying, because the count is driven by a length
     * the caller's values choose and a buffer per byte of a megabyte-sized value is an allocation this
     * check has no business making.
     */
    private static final int MAX_FRAGMENTS = 256;

    /**
     * How many elements of an array a report renders before it says how many there were.
     */
    private static final int RENDERED_ELEMENTS = 32;

    /**
     * How many characters of anything else a report renders before it says how many there were.
     */
    private static final int RENDERED_CHARACTERS = 256;

    private CodecProperties() {
    }

    /**
     * Checks all four properties over the codec, in the order round trip, canonicity, split
     * invariance, progress, and stops at the first one that does not hold.
     *
     * <p>The order is the order in which a failure explains the others: a codec that cannot decode
     * its own output fails the remaining three for that one reason, and reporting four failures
     * would report one defect four times. A caller who wants the later properties checked anyway
     * calls them directly.
     *
     * @param codec  the codec to check
     * @param values the source of values to check it over
     * @param <T>    the type of value the codec carries
     * @throws NullPointerException     if either argument is {@code null}, or if the value source
     *                                  returns {@code null}
     * @throws Falsification            if one of the four properties does not hold, naming which one
     *                                  and the input that broke it
     * @throws IllegalArgumentException if the value source produces a value the codec refuses to
     *                                  encode, or if {@link #SEED_PROPERTY} or
     *                                  {@link #TRIALS_PROPERTY} is set to something outside what it
     *                                  accepts
     */
    public static <T> void checkAll(final @NotNull Codec<T> codec, final @NotNull Values<T> values) {
        roundTrip(codec, values);
        canonicity(codec, values);
        splitInvariance(codec, values);
        progress(codec, values);
    }

    /**
     * Checks that decoding an encoded value returns that value and consumes exactly the bytes the
     * encode wrote.
     *
     * <p>A {@link Float} or a {@link Double} is compared bit for bit rather than through
     * {@link Object#equals(Object)}, because {@link Float#equals(Object)} folds every {@code NaN}
     * payload together and a codec that lost one would pass a round trip written the obvious way.
     * Everything else is compared with {@link java.util.Objects#deepEquals(Object, Object)}, so a
     * codec over an array is compared by its contents rather than by identity.
     *
     * @param codec  the codec to check
     * @param values the source of values to check it over
     * @param <T>    the type of value the codec carries
     * @throws NullPointerException     if either argument is {@code null}, or if the value source
     *                                  returns {@code null}
     * @throws Falsification            if some value does not survive an encode and a decode
     * @throws IllegalArgumentException if the value source produces a value the codec refuses to
     *                                  encode
     */
    public static <T> void roundTrip(final @NotNull Codec<T> codec, final @NotNull Values<T> values) {
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(values, "values");
        run(Property.ROUND_TRIP, random -> nextValue(values, random), value -> {
            final byte[] encoded = encodedBy(codec, value);
            final ByteBuf bytes = Unpooled.wrappedBuffer(encoded);
            try {
                final T decoded = codec.decode(PacketBuffer.wrapping(bytes));

                requireSameValue("a decode returned", decoded, value);
                if (bytes.readableBytes() != 0) {
                    throw new AssertionError("a decode left " + bytes.readableBytes() + " of the " + encoded.length
                            + " bytes the matching encode wrote unread");
                }
            } finally {
                bytes.release();
            }
        });
    }

    /**
     * Checks that re-encoding a decoded byte sequence reproduces exactly the bytes the decode
     * consumed, over encodings this codec produced and over perturbations of them.
     *
     * <p>The comparison is against the consumed prefix of the seed rather than against the whole of
     * it, because a length-bearing encoding legitimately makes a shorter value out of a longer seed.
     * A seed the codec answers with a
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} is skipped: it is
     * not an encoding, and canonicity says nothing about bytes that are not.
     *
     * <p>A skipped seed still spends a trial, so a codec that refuses most of what it is handed is
     * checked over fewer sequences than the trial count suggests. A run in which every seed was
     * refused is reported as proving nothing rather than as holding.
     *
     * @param codec  the codec to check
     * @param values the source of values whose encodings seed the check
     * @param <T>    the type of value the codec carries
     * @throws NullPointerException     if either argument is {@code null}, or if the value source
     *                                  returns {@code null}
     * @throws Falsification            if some byte sequence the codec accepts re-encodes as
     *                                  different bytes, which means the value it decoded to has two
     *                                  encodings
     * @throws AssertionError           if no seed in the whole run reached a decode, so the property
     *                                  held over nothing at all
     * @throws IllegalArgumentException if the value source produces a value the codec refuses to
     *                                  encode
     */
    public static <T> void canonicity(final @NotNull Codec<T> codec, final @NotNull Values<T> values) {
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(values, "values");
        final int[] decodes = new int[1];
        final int trials = run(Property.CANONICITY, random -> seedFrom(codec, values, random, false), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed);
            final ByteBuf reEncoded = Unpooled.buffer();
            try {
                final T decoded;
                try {
                    decoded = codec.decode(PacketBuffer.wrapping(source));
                } catch (final ProtocolViolationException notAnEncoding) {
                    return;
                }
                decodes[0]++;
                codec.encode(PacketBuffer.wrapping(reEncoded), decoded);

                final byte[] consumed = Arrays.copyOf(seed, source.readerIndex());
                final byte[] written = toArray(reEncoded);
                if (!Arrays.equals(written, consumed)) {
                    throw new AssertionError("a decode of " + render(consumed) + " re-encoded as "
                            + render(written) + ", so one value has two encodings");
                }
            } finally {
                source.release();
                reEncoded.release();
            }
        });
        if (decodes[0] == 0) {
            throw new AssertionError("Canonicity was seeded with " + trials + " byte sequences and this codec "
                    + "refused every one of them, so the property held over nothing and proved nothing. Check a "
                    + "codec whose own encodings it accepts, or narrow the value source until the seeds built from "
                    + "it are frames this codec can read.");
        }
    }

    /**
     * Checks that an encoding delivered in fragments decodes to what it decodes to in one contiguous
     * run, and leaves no fragment unread.
     *
     * <p>What this buys is smaller than it looks, and saying so is worth more than the claim it
     * replaces. A {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} publishes no backing
     * array, no {@link java.nio.ByteBuffer} and no {@link io.netty.buffer.ByteBuf}, so a codec
     * written against it has no way to ask whether two neighboring bytes sit in the same allocation
     * and no way to behave differently when they do not. Against today's buffer this property
     * therefore cannot fail for a reason {@link #roundTrip} does not also fail.
     *
     * <p>What it does check is the buffer underneath the codec: every read the codec makes is served
     * across component boundaries by that buffer's own composite handling, and a defect there is a
     * defect in every codec at once. It is kept for that, and for the day a read that can tell the
     * difference is published.
     *
     * <p>The values are drawn from the same seed through the same source as {@link #roundTrip}, so
     * the two checks run over the identical sequence of values. That is deliberate: a value reported
     * by one at trial {@code n} is the value the other reports at trial {@code n}, which is what
     * makes "it only breaks when fragmented" answerable by running both.
     *
     * <p>One component per byte, up to a bound; past that the components grow rather than multiply,
     * because their number would otherwise be chosen by the length of whatever the value source
     * produces.
     *
     * @param codec  the codec to check
     * @param values the source of values to check it over
     * @param <T>    the type of value the codec carries
     * @throws NullPointerException     if either argument is {@code null}, or if the value source
     *                                  returns {@code null}
     * @throws Falsification            if some value decodes differently, or not at all, when its
     *                                  encoding arrives in pieces
     * @throws IllegalArgumentException if the value source produces a value the codec refuses to
     *                                  encode
     */
    public static <T> void splitInvariance(final @NotNull Codec<T> codec, final @NotNull Values<T> values) {
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(values, "values");
        run(Property.SPLIT_INVARIANCE, random -> nextValue(values, random), value -> {
            final byte[] encoded = encodedBy(codec, value);
            final CompositeByteBuf fragmented = fragmentsOf(encoded);
            try {
                final T decoded = codec.decode(PacketBuffer.wrapping(fragmented));

                requireSameValue("a decode from fragments returned", decoded, value);
                if (fragmented.readableBytes() != 0) {
                    throw new AssertionError("a decode from fragments left " + fragmented.readableBytes()
                            + " of " + encoded.length + " bytes unread");
                }
            } finally {
                fragmented.release();
            }
        });
    }

    /**
     * Checks that a decode either consumes at least one byte or refuses the frame, over this codec's
     * own encodings, perturbations of them, and frames of arbitrary bytes.
     *
     * <p>"Consumes bytes or asks for more" is what progress means for a decoder that can see a
     * partial buffer. A {@link de.splatgames.aether.connex.api.codec.Codec} cannot ask for more - it
     * is handed a frame that has already arrived in full - so what stands in that half's place here
     * is the refusal: a frame is answered with a value, having consumed something, or with a
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, and with nothing
     * else. A decode that reports success having consumed nothing is an infinite loop the moment a
     * caller decodes in a loop, and an exception outside that family is an undeclared failure mode
     * reachable from the network.
     *
     * <p>A codec whose encoding of some value is empty cannot satisfy this, and that is the claim
     * rather than an oversight: such a codec is indistinguishable from one that read nothing.
     *
     * @param codec  the codec to check
     * @param values the source of values whose encodings seed the check
     * @param <T>    the type of value the codec carries
     * @throws NullPointerException     if either argument is {@code null}, or if the value source
     *                                  returns {@code null}
     * @throws Falsification            if some frame is answered with a value the codec read no bytes
     *                                  for, or with anything other than a declared violation
     * @throws IllegalArgumentException if the value source produces a value the codec refuses to
     *                                  encode
     */
    public static <T> void progress(final @NotNull Codec<T> codec, final @NotNull Values<T> values) {
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(values, "values");
        run(Property.PROGRESS, random -> seedFrom(codec, values, random, true), frame -> {
            final ByteBuf bytes = Unpooled.wrappedBuffer(frame);
            try {
                final int before = bytes.readerIndex();
                try {
                    codec.decode(PacketBuffer.wrapping(bytes));
                } catch (final ProtocolViolationException rejected) {
                    return;
                }
                if (bytes.readerIndex() == before) {
                    throw new AssertionError("a decode reported success having consumed no bytes, which is an "
                            + "infinite loop for any caller that decodes in a loop");
                }
            } finally {
                bytes.release();
            }
        });
    }

    // --- The trial loop ---------------------------------------------------------------------------

    private static <I> int run(final @NotNull Property property,
                               final @NotNull Inputs<I> inputs,
                               final @NotNull Check<I> check) {
        final long seed = configuredSeed();
        final int trials = configuredTrials();
        final RandomGenerator random = new Random(seed);
        for (int trial = 1; trial <= trials; trial++) {
            final I input;
            try {
                input = inputs.next(random);
            } catch (final EncodeRefusedTheValue refused) {
                throw refused.asTheCallersMistake();
            }
            try {
                check.check(input);
            } catch (final EncodeRefusedTheValue refused) {
                throw refused.asTheCallersMistake();
            } catch (final AssertionError | Exception failure) {
                throw new Falsification(property, input, seed, trials, trial, failure);
            }
        }
        return trials;
    }

    private static <T> @NotNull T nextValue(final @NotNull Values<T> values, final @NotNull RandomGenerator random) {
        return Objects.requireNonNull(values.next(random), "a value source returned null");
    }

    private static long configuredSeed() {
        final String configured = System.getProperty(SEED_PROPERTY);
        if (configured == null) {
            return DEFAULT_SEED;
        }
        if (RANDOM_SEED.equals(configured)) {
            return RandomGenerator.getDefault().nextLong();
        }
        try {
            return Long.parseLong(configured.trim());
        } catch (final NumberFormatException notANumber) {
            throw new IllegalArgumentException(
                    SEED_PROPERTY + " must be a decimal long or \"" + RANDOM_SEED + "\", not \"" + configured + "\"",
                    notANumber);
        }
    }

    private static int configuredTrials() {
        final String configured = System.getProperty(TRIALS_PROPERTY);
        if (configured == null) {
            return DEFAULT_TRIALS;
        }
        final int trials;
        try {
            trials = Integer.parseInt(configured.trim());
        } catch (final NumberFormatException notANumber) {
            throw new IllegalArgumentException(
                    TRIALS_PROPERTY + " must be a decimal int, not \"" + configured + "\"", notANumber);
        }
        if (trials < 1) {
            throw new IllegalArgumentException("a property checked over " + trials + " values proves nothing");
        }
        if (trials > MAX_TRIALS) {
            throw new IllegalArgumentException("a property checked over " + trials + " values is a run no build "
                    + "waits for, and the counter that walks the trials has an end; the maximum is " + MAX_TRIALS);
        }
        return trials;
    }

    // --- Seeds, and the four moves that perturb them ------------------------------------------------

    /**
     * Encodes a generated value and, half the time, perturbs the result; for {@code progress}, one
     * frame in three is arbitrary bytes instead.
     *
     * <p>Half rather than all, because both halves are needed. The unperturbed half is what keeps the
     * check reaching a decode at all for a codec whose values occupy a thin slice of what a byte can
     * spell; the perturbed half is the only one that can present bytes this codec's own encoder would
     * never emit.
     */
    private static <T> byte @NotNull [] seedFrom(final @NotNull Codec<T> codec,
                                                 final @NotNull Values<T> values,
                                                 final @NotNull RandomGenerator random,
                                                 final boolean withArbitraryFrames) {
        final byte[] valid = encodedBy(codec, nextValue(values, random));
        if (withArbitraryFrames && random.nextInt(3) == 0) {
            return arbitraryBytes(valid.length + ARBITRARY_FRAME_HEADROOM, random);
        }
        if (valid.length == 0 || random.nextBoolean()) {
            return valid;
        }
        return mutate(valid, random);
    }

    private static byte @NotNull [] arbitraryBytes(final int maxLength, final @NotNull RandomGenerator random) {
        final byte[] bytes = new byte[random.nextInt(maxLength + 1)];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte @NotNull [] mutate(final byte @NotNull [] valid, final @NotNull RandomGenerator random) {
        return switch (random.nextInt(4)) {
            case 0 -> replaceOneByte(valid, random);
            case 1 -> insertOneByte(valid, random);
            case 2 -> deleteOneByte(valid, random);
            default -> padOneVariableLengthGroup(valid, 1 + random.nextInt(2), random);
        };
    }

    private static byte @NotNull [] replaceOneByte(final byte @NotNull [] valid,
                                                   final @NotNull RandomGenerator random) {
        final byte[] result = valid.clone();
        result[random.nextInt(result.length)] = (byte) random.nextInt(1 << Byte.SIZE);
        return result;
    }

    private static byte @NotNull [] insertOneByte(final byte @NotNull [] valid, final @NotNull RandomGenerator random) {
        final int index = random.nextInt(valid.length + 1);
        final byte[] result = new byte[valid.length + 1];
        System.arraycopy(valid, 0, result, 0, index);
        result[index] = (byte) random.nextInt(1 << Byte.SIZE);
        System.arraycopy(valid, index, result, index + 1, valid.length - index);
        return result;
    }

    private static byte @NotNull [] deleteOneByte(final byte @NotNull [] valid, final @NotNull RandomGenerator random) {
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
     * Grows one variable-length group by a byte per step, which spells the same number the long way.
     *
     * <p>A group's terminator is a byte whose continuation bit ({@code 0x80}) is clear; setting that
     * bit and inserting a {@code 0x00} after it grows the group by one byte without changing the
     * number it decodes to.
     *
     * <p>The terminator is drawn from every candidate in the encoding rather than being the first
     * one. Padding the front reaches only a codec whose <em>first</em> field reads permissively; a
     * codec that validates its first field and reads its second one loosely is untouched by it, and
     * that codec passes canonicity for as long as this move never looks past the leading group. An
     * encoding with no terminator at all has nothing to pad and is returned as it stands rather than
     * corrupted.
     */
    private static byte @NotNull [] padOneVariableLengthGroup(final byte @NotNull [] valid,
                                                              final int times,
                                                              final @NotNull RandomGenerator random) {
        byte[] result = valid.clone();
        for (int step = 0; step < times; step++) {
            final int terminator = someTerminator(result, random);
            if (terminator < 0) {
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

    private static int someTerminator(final byte @NotNull [] bytes, final @NotNull RandomGenerator random) {
        final int[] terminators = new int[bytes.length];
        int found = 0;
        for (int index = 0; index < bytes.length; index++) {
            if ((bytes[index] & 0x80) == 0) {
                terminators[found] = index;
                found++;
            }
        }
        return found == 0 ? -1 : terminators[random.nextInt(found)];
    }

    // --- Buffers and comparisons --------------------------------------------------------------------

    private static <T> byte @NotNull [] encodedBy(final @NotNull Codec<T> codec, final @NotNull T value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            try {
                codec.encode(PacketBuffer.wrapping(bytes), value);
            } catch (final IllegalArgumentException refused) {
                throw new EncodeRefusedTheValue(value, refused);
            }
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    /**
     * Splits the encoding into as many components as it has bytes, up to {@code MAX_FRAGMENTS},
     * releasing what it has built if it cannot finish.
     */
    private static @NotNull CompositeByteBuf fragmentsOf(final byte @NotNull [] encoded) {
        final int fragments = Math.min(encoded.length, MAX_FRAGMENTS);
        final CompositeByteBuf fragmented = Unpooled.compositeBuffer(Math.max(1, fragments));
        boolean built = false;
        try {
            int start = 0;
            for (int fragment = 0; fragment < fragments; fragment++) {
                final int remaining = fragments - fragment;
                final int size = (encoded.length - start + remaining - 1) / remaining;
                fragmented.addComponent(true, Unpooled.wrappedBuffer(Arrays.copyOfRange(encoded, start, start + size)));
                start += size;
            }
            built = true;
            return fragmented;
        } finally {
            if (!built) {
                fragmented.release();
            }
        }
    }

    private static byte @NotNull [] toArray(final @NotNull ByteBuf buffer) {
        final byte[] copy = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), copy);
        return copy;
    }

    private static void requireSameValue(final @NotNull String what,
                                         final @NotNull Object decoded,
                                         final @NotNull Object value) {
        if (sameValue(decoded, value)) {
            return;
        }
        throw new AssertionError(what + " " + render(decoded) + " from an encoding of " + render(value));
    }

    private static boolean sameValue(final @NotNull Object decoded, final @NotNull Object value) {
        if (value instanceof Float expected) {
            return decoded instanceof Float actual
                    && Float.floatToRawIntBits(actual) == Float.floatToRawIntBits(expected);
        }
        if (value instanceof Double expected) {
            return decoded instanceof Double actual
                    && Double.doubleToRawLongBits(actual) == Double.doubleToRawLongBits(expected);
        }
        return Objects.deepEquals(decoded, value);
    }

    /**
     * Renders a value for a report, cut short past a bound.
     *
     * <p>The bound is not cosmetic. The value is whatever the caller's source produced, its length is
     * whatever the caller chose, and a report is built at the exact moment something has already gone
     * wrong - including when what went wrong was an allocation. A megabyte of elements spelled out in
     * full costs several megabytes of characters and can lose the diagnosis it was written to carry.
     */
    private static @NotNull String render(final @NotNull Object value) {
        if (value instanceof byte[] bytes) {
            return bytes.length <= RENDERED_ELEMENTS
                    ? Arrays.toString(bytes)
                    : elided(Arrays.toString(Arrays.copyOf(bytes, RENDERED_ELEMENTS)), bytes.length, "bytes");
        }
        if (value instanceof Object[] array) {
            return array.length <= RENDERED_ELEMENTS
                    ? Arrays.deepToString(array)
                    : elided(Arrays.deepToString(Arrays.copyOf(array, RENDERED_ELEMENTS)), array.length, "elements");
        }
        if (value instanceof String text) {
            return text.length() <= RENDERED_CHARACTERS
                    ? "\"" + text + "\""
                    : "\"" + text.substring(0, RENDERED_CHARACTERS) + "\" (" + text.length() + " characters in all)";
        }
        final String rendered = String.valueOf(value);
        return rendered.length() <= RENDERED_CHARACTERS
                ? rendered
                : rendered.substring(0, RENDERED_CHARACTERS) + " (" + rendered.length() + " characters in all)";
    }

    private static @NotNull String elided(final @NotNull String prefix, final int length, final @NotNull String unit) {
        return prefix.substring(0, prefix.length() - 1) + ", ...] (" + length + " " + unit + " in all)";
    }

    /**
     * A source of values for a codec under check.
     *
     * <p>The values come from the caller because they have to: a property over an opaque
     * {@link de.splatgames.aether.connex.api.codec.Codec} cannot invent a value of a type it knows
     * nothing about, and a codec is only checked as thoroughly as the values it is checked over. A
     * source that never reaches the maximum a codec was built with leaves that maximum unchecked.
     *
     * <p>Produce values the codec can encode. A codec refuses a value its wire format cannot carry
     * with an {@link IllegalArgumentException}, and that is the calling application's mistake by this
     * framework's own contract, so a check reports it against this source rather than as a property
     * the codec failed.
     *
     * <p>Draw from the {@link java.util.random.RandomGenerator} that is passed in rather than from
     * one of your own, or from anything else that varies between runs. It is seeded by the check, and
     * reproducing a reported failure from its seed depends on nothing else.
     *
     * {@snippet lang=java :
     * CodecProperties.Values<Greeting> greetings =
     *         random -> new Greeting("name" + random.nextInt(1000), random.nextInt(1 << 16));
     * }
     *
     * @param <T> the type of value produced
     * @author Erik Pförtner
     * @since 0.1.0
     */
    @FunctionalInterface
    public interface Values<T> {

        /**
         * Produces one value from the given source of randomness.
         *
         * @param random the source of randomness, already seeded by the check
         * @return the value, never {@code null}
         */
        @NotNull
        T next(final @NotNull RandomGenerator random);
    }

    /**
     * Which of the four properties a {@link Falsification} came from.
     *
     * <p>Carried as a value rather than left to the message, so that a test asserting a codec fails
     * exactly one of the four can say which one without reading prose.
     *
     * {@snippet lang=java :
     * try {
     *     CodecProperties.checkAll(codec, values);
     * } catch (CodecProperties.Falsification falsified) {
     *     boolean twoSpellingsOfOneValue = falsified.property() == CodecProperties.Property.CANONICITY;
     *     throw falsified;
     * }
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public enum Property {

        /**
         * Decoding an encoded value returns that value and consumes exactly its bytes.
         */
        ROUND_TRIP,

        /**
         * Re-encoding a decoded byte sequence reproduces the bytes the decode consumed.
         */
        CANONICITY,

        /**
         * An encoding delivered in fragments decodes as it does in one contiguous run.
         */
        SPLIT_INVARIANCE,

        /**
         * A decode consumes at least one byte or refuses the frame, and never does neither.
         */
        PROGRESS
    }

    /**
     * What a check throws when a property did not hold: which of the four it was, the input that
     * broke it, and the seed and trial count that produced that input.
     *
     * <p>An {@link AssertionError} rather than a returned result, because a returned result is a
     * result a caller can ignore, and a check whose outcome is ignored is a test that asserts
     * nothing. The seed and the trial count are here rather than only in the message because
     * together they are the whole of what a reader needs to see the same failure again on their own
     * machine - a failure at trial 8089 reproduces at neither the default seed nor the default count.
     *
     * {@snippet lang=java :
     * try {
     *     CodecProperties.checkAll(codec, values);
     * } catch (CodecProperties.Falsification falsified) {
     *     throw new AssertionError("this codec is not ready to register: " + falsified.property()
     *             + " broke on " + falsified.input(), falsified);
     * }
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public static final class Falsification extends AssertionError {

        /**
         * Which of the four properties did not hold.
         */
        private final Property property;

        /**
         * The input that broke it. Whatever the value source produced or whatever bytes the check
         * seeded itself with, so it is as serializable as the codec's own values are and no more.
         */
        private final Object input;

        /**
         * The seed the run started from.
         */
        private final long seed;

        /**
         * How many values the run was configured for, so a trial number has something to be out of
         * and a reproduction has the count it needs.
         */
        private final int trials;

        /**
         * The one-based index of the trial that failed.
         */
        private final int trial;

        private Falsification(final @NotNull Property property,
                              final @NotNull Object input,
                              final long seed,
                              final int trials,
                              final int trial,
                              final @NotNull Throwable failure) {
            super(describe(property, input, seed, trials, trial, failure), failure);
            this.property = property;
            this.input = input;
            this.seed = seed;
            this.trials = trials;
            this.trial = trial;
        }

        /**
         * Returns which of the four properties did not hold.
         *
         * @return the property
         */
        @NotNull
        public Property property() {
            return this.property;
        }

        /**
         * Returns the input that broke it: the generated value for round trip and split invariance,
         * and the seed byte sequence for canonicity and progress.
         *
         * @return the input, never {@code null}
         */
        @NotNull
        public Object input() {
            return this.input;
        }

        /**
         * Returns the seed the run started from, which reproduces it through
         * {@link CodecProperties#SEED_PROPERTY} together with {@link #trials()}.
         *
         * @return the seed
         */
        public long seed() {
            return this.seed;
        }

        /**
         * Returns how many values the run was configured for, which reproduces it through
         * {@link CodecProperties#TRIALS_PROPERTY} together with {@link #seed()}.
         *
         * @return the number of trials
         */
        public int trials() {
            return this.trials;
        }

        /**
         * Returns the one-based index of the trial that failed.
         *
         * @return the failing trial
         */
        public int trial() {
            return this.trial;
        }

        private static @NotNull String describe(final @NotNull Property property,
                                                final @NotNull Object input,
                                                final long seed,
                                                final int trials,
                                                final int trial,
                                                final @NotNull Throwable failure) {
            return "Codec property " + property + " falsified on trial " + trial + " of " + trials + "."
                    + System.lineSeparator()
                    + "  input:   " + render(input)
                    + System.lineSeparator()
                    + "  failure: " + failure
                    + System.lineSeparator()
                    + "  reproduce with -D" + SEED_PROPERTY + "=" + seed
                    + " -D" + TRIALS_PROPERTY + "=" + trials;
        }
    }

    /**
     * Reports that the codec refused a value the source produced, so the refusal is attributed to
     * the source that made the value rather than to the codec that would not carry it.
     */
    private static final class EncodeRefusedTheValue extends RuntimeException {

        private final Object value;

        private EncodeRefusedTheValue(final @NotNull Object value, final @NotNull Throwable cause) {
            super(cause);
            this.value = value;
        }

        private @NotNull IllegalArgumentException asTheCallersMistake() {
            return new IllegalArgumentException("a value source produced " + render(this.value)
                    + ", which this codec refuses to encode. A codec refuses a value its wire format cannot carry, "
                    + "and that is a mistake in the calling code rather than a property the codec fails; draw "
                    + "values this codec can carry.", getCause());
        }
    }

    @FunctionalInterface
    private interface Inputs<I> {

        @NotNull
        I next(final @NotNull RandomGenerator random);
    }

    @FunctionalInterface
    private interface Check<I> {

        void check(final @NotNull I input);
    }
}
