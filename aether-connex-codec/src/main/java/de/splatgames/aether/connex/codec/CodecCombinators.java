package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.CollectedProblems;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Codecs built out of other codecs: a list, a map, an optional, a union of tagged cases and a record
 * of fixed fields.
 *
 * <p>Everything here takes the codecs for its parts as arguments and gives back one codec for the
 * whole. Nothing is re-encoded on the way through - apart from the keys of some maps, see
 * {@link #map(Codec, Codec, int)} - and no exception is caught and rethrown, so a
 * composed codec fails exactly where one of its parts failed and in the same family.
 *
 * <h2>The arithmetic happens before a connection exists</h2>
 *
 * <p>A list of at most a thousand lists of at most a thousand elements is a packet that can
 * materialize a million values, and neither of those two limits looks wrong on its own. That
 * multiplication is done here, when the composition is built, and a composition whose product
 * exceeds {@link #MAX_COMPOSED_ELEMENTS} is refused with a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} carrying {@code AC2009},
 * naming both limits and the product. It is refused before any connection exists rather than
 * discovered when a peer sends the frame, which is the entire point: a budget that is only checked
 * at decode time has already been described to somebody as safe.
 *
 * <p>What {@link #MAX_COMPOSED_ELEMENTS} actually bounds is the product of the bounds this class was
 * told or worked out for itself - nothing more. Every codec this class composed reports a number it
 * worked out by counting, so that half of the product is sound. A hand-written codec cannot be
 * counted, only asserted, so its half is only as sound as the number its caller passed to
 * {@link #declaring(Codec, int)}; a caller who understates that number - passing one for a codec that
 * really yields a hundred - hands this class an arithmetic that is technically within the ceiling and
 * actually is not, and nothing here can tell the difference. The ceiling is a guarantee about the
 * numbers stated to it, not a guarantee about what a peer can make a hand-written codec actually
 * decode.
 *
 * <p>The ceiling counts decoded values only: the boxed numbers, strings, records and other objects a
 * decode hands back, one count per element as {@link #declaring(Codec, int)} and the shapes below it
 * state. It does not count what sits on top of a decoded value to hold it - the {@link ArrayList} a
 * list allocates, the map and its entry nodes a map allocates, one node per entry in
 * addition to the key and the value it holds. A map at the ceiling therefore costs two to three times
 * {@link #MAX_COMPOSED_ELEMENTS} in live objects once its entries and their nodes are counted, and
 * {@code list(optional(x), 65_536)} costs up to twice its declared count, one object for the element
 * and one for the {@link Optional} wrapping it. The ceiling is on the order of a megabyte of live
 * objects for one frame by the count it actually keeps, which is smaller than what a decode at the
 * ceiling actually allocates by that same factor; bulk data belongs in {@link Codecs#byteArray(int)},
 * which costs one element whatever its length and carries its own limit in bytes rather than in
 * count.
 *
 * <h2>A composition that refers to itself is bounded in depth as well as in width</h2>
 *
 * <p>{@link #MAX_COMPOSED_ELEMENTS} bounds how much one decode allocates. It says nothing about how
 * deep one decode goes, and those are different resources: a composition that reaches itself again -
 * a list of nodes whose elements are nodes - decodes by calling itself, so a byte of payload buys a
 * level of recursion and a few kilobytes buy more levels than the thread's stack has. What arrives
 * then is a {@link StackOverflowError}, an {@link Error} raised by peer input, in neither of this
 * framework's two families and on whichever thread was reading.
 *
 * <p>{@link #MAX_DECODE_DEPTH} is therefore checked twice, in the two places the two kinds of depth
 * become visible.
 *
 * <p><b>The depth a composition spells out is refused when it is built</b>, with a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} carrying
 * {@code AC2013}. Every shape here knows how deeply its parts nest, so it knows its own depth
 * without decoding anything, and a composition spelled out past the limit is a composition that
 * encodes a value its own decoder refuses. That refusal used to arrive on the wire, in the family
 * that says a peer misbehaved, about a frame this side produced; it now arrives at the composition
 * site, in the family that says a developer built something wrong, before any connection exists -
 * which is the same reason {@code AC2009} is checked there.
 *
 * <p><b>The depth the bytes bring is refused while decoding</b>, with a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} carrying
 * {@code AC2012}. A cycle has no depth of its own to measure: the codec that closes one is assigned
 * to a holder after the composition exists, so there is nothing for a factory to see, and how deep
 * one decode goes is whatever the frame says. Every codec this class builds counts how deep the
 * decode it is part of already is, and refuses the level past the limit. The count is kept per
 * thread for the duration of one decode and is not a parameter, so there is no call site that can
 * leave it out and no composition that has to opt in.
 *
 * <p><b>What it does not cover, and why that is stated rather than implied:</b> the count is
 * incremented by the codecs this class builds and by nothing else. A {@link Codec} written by hand
 * whose {@code decode} calls itself - directly, or through a field it was assigned after
 * construction - never passes through one of them, so nothing here sees that recursion and nothing
 * here can bound it. It is not an oversight this class can close: the only lever it has over a codec
 * it did not build is the call it makes into it, and a codec that recurses inside its own
 * {@code decode} never returns to give this class one. A self-referential composition that closes
 * its cycle through {@link #declaring(Codec, int)}, or through any of the shapes below, is bounded;
 * one that closes it inside a single hand-written {@code decode} is the author's to bound, and the
 * way to do it is to route the recursive step through a combinator rather than to count by hand.
 *
 * <p><b>Encoding is not covered either.</b> Both checks are about a decode: one refuses a
 * composition that would decode too deeply, the other refuses a frame that does. An
 * {@link Codec#encode encode} of a value nested thousands deep - which is a value the calling
 * application built, not one a peer sent - still walks that value recursively and still ends in a
 * {@link StackOverflowError}. It is left uncovered because a peer cannot reach it: what a peer sends
 * is bytes, and the deepest value those bytes can produce is what the two checks above allow.
 *
 * <h2>A codec written by hand has to be told what it yields</h2>
 *
 * <p>Every codec this class returns knows the largest number of elements a decode of it can produce,
 * because this class worked it out. A {@link Codec} written by hand cannot say, so composing one
 * requires {@link #declaring(Codec, int)} at the composition site: the caller states the bound and
 * the composition uses it. There is no default and there is no unbounded case - a default would be
 * exactly the unbounded read this project does not have, wearing a number - so a codec composed
 * without a stated bound is refused with the same {@code AC2009} and a message saying what to pass.
 *
 * <p>{@code declaring} is also the only way a bound enters this class from outside, and it refuses a
 * codec that already declares one. Restating a bound that was worked out would let a composition
 * understate itself and walk straight past the ceiling.
 *
 * <h2>A child codec is passed, never looked up from a type</h2>
 *
 * <p>Every factory takes the already-built codec for its element, key, value, case or field. None of
 * them takes a {@link Class} and finds a codec for it, and that is deliberate: {@code int} is the
 * Java type of a {@link Codecs#VAR_INT} field and of a {@link Codecs#VAR_INT_ZIG_ZAG} field alike,
 * so a type-driven lookup would have to guess between two encodings that are not interchangeable on
 * the wire. Picking the wrong one is the worst kind of wire bug, because it round-trips perfectly
 * against itself and fails against every other implementation of the protocol.
 *
 * <h2>A failed decode does not rewind</h2>
 *
 * <p>{@link Codec#encode} says that a composed encode failing on a later field leaves the earlier
 * field's bytes in the buffer. The decode side is the same and is worth saying: a decode that fails
 * on the fourth element of a list has already consumed the count and the three elements before it,
 * and there is no undo. {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} exposes no reader index
 * to remember or restore, so a caller that catches a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} out of a decode has to discard
 * the frame rather than read anything else out of it. That is not a limitation to work around: a
 * frame a peer got wrong is a frame with nothing left in it worth reading.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances. Everything a factory returns is immutable, holds only its parts and
 * the numbers worked out when it was built, and is safe to share across threads without
 * coordination.
 *
 * <h2>Performance</h2>
 *
 * <p>A composed decode allocates the structure it builds and the boxes {@link Codec} explains, and
 * nothing else. A composed encode allocates one iterator per list and one per map, because the
 * alternative - walking a list by index - is quadratic on a list that is not random access, and a
 * per-element cost is a worse trade than one allocation per field.
 *
 * <p>Every check a factory makes is made when the codec is built, and neither the element budget nor
 * the depth a composition spells out is re-derived while decoding. One check is not of that kind and
 * cannot be: the depth a cycle reaches is a property of the bytes rather than of the composition, so
 * {@link #MAX_DECODE_DEPTH} is also enforced on the decode path, at one {@link ThreadLocal} lookup
 * and an increment for every composed decode. It allocates one counter per thread for the lifetime
 * of that thread and nothing per decode.
 *
 * <p><b>Per composed decode is per element, not per packet</b>, and that is where the cost actually
 * lands: the element codec of a list is entered once per element, so a list of ten thousand pays ten
 * thousand lookups rather than one. Measured on a 64-bit JVM, decoding a list of 10,000 numbers
 * whose element codec is {@code declaring(Codecs.VAR_INT, 1)}, best of 25 rounds of 200 decodes:
 * 5.4 to 6.3 nanoseconds an element, against 3.3 to 3.7 with the count taken out of
 * {@link #declaring(Codec, int)} alone. That is about two nanoseconds an element and about half
 * again as much as the decode costs without it - some twenty microseconds on a list of ten thousand
 * and some hundred and thirty at {@link #MAX_COMPOSED_ELEMENTS}. It is time rather than allocation,
 * and it is the price of the guarantee above rather than something a caller can turn off.
 *
 * {@snippet lang=java :
 * // A codec written by hand, or one of the catalog's, states what it yields once.
 * Codec<String> name = CodecCombinators.declaring(Codecs.string(32), 1);
 * Codec<Integer> score = CodecCombinators.declaring(Codecs.VAR_INT, 1);
 *
 * // 64 names is 64 elements; 64 entries of a name and a score is 128.
 * Codec<List<String>> roster = CodecCombinators.list(name, 64);
 * Codec<Map<String, Integer>> scores = CodecCombinators.map(name, score, 64);
 *
 * // 64 rosters of 64 names is 4096, which is within the ceiling.
 * Codec<List<List<String>>> divisions = CodecCombinators.list(roster, 64);
 *
 * // A record of fixed fields, with the codec and the accessor of each field side by side.
 * record Team(String name, List<String> members) { }
 * Codec<Team> team = CodecCombinators.record2(name, Team::name, roster, Team::members, Team::new);
 * }
 *
 * @author Erik Pförtner
 * @see Codec
 * @see Codecs
 * @since 0.1.0
 */
public final class CodecCombinators {

    /**
     * The largest number of elements one decode of a codec composed here may ever yield.
     *
     * <p>Not a limit on bytes and not a limit on any one count: it is what a nesting multiplies out
     * to, so a list of at most 256 lists of at most 256 elements sits exactly on it and a list of at
     * most 1024 of the same does not. A composition above it is refused when it is built, with
     * {@code AC2009}.
     *
     * <p>The number is where a single packet's decode stops being a message and starts being a tool.
     * One decoded element is a boxed value or a small object plus the reference that holds it,
     * somewhere around twenty bytes on a 64-bit virtual machine, so this ceiling is on the order of a
     * megabyte of live objects for one frame - multiplied by every frame in flight on every
     * connection. That count is of decoded values only, not of the containers a list or a map
     * allocates to hold them; see the class-level documentation for the factor that adds. Data that
     * genuinely runs to more than this belongs in {@link Codecs#byteArray(int)}, which is one element
     * whatever its length.
     */
    public static final int MAX_COMPOSED_ELEMENTS = 65_536;

    /**
     * The largest number of composed decodes that may be nested inside one another while one frame is
     * read.
     *
     * <p>Not a limit on bytes and not a limit on elements: it is how many of the codecs this class
     * builds may be on the stack at once. Each of them counts one, so a shape a reader thinks of as a
     * single level of nesting may spend two or three counts - a list whose element is a hand-written
     * codec wrapped by {@link #declaring(Codec, int)} spends two per level, one for the list and one
     * for the wrapper.
     *
     * <p>It is applied twice against the same number. A composition that spells out more levels than
     * this is refused when it is built, with {@code AC2013}, because its depth is a property of the
     * composition and is known there. A decode that reaches the level past this number is refused
     * with {@code AC2012}, because a cycle's depth is a property of the frame and is known nowhere
     * else.
     *
     * <h4>Where the number comes from</h4>
     *
     * <p>It was measured, because the depth at which a stack gives out is the one figure here that no
     * amount of reading the source produces, and a number nobody measured is a claim rather than a
     * limit. The measurement was taken on a 64-bit JVM with the default one-megabyte thread stack, in
     * stack frames rather than in levels, so that the two shapes being compared are compared in the
     * same unit:
     *
     * <ul>
     *   <li>A decode that recurses one frame per level runs out of stack between 4,213 and 11,802
     *       frames deep, depending on how much of it the virtual machine has compiled. The low end is
     *       the one that counts: a server's first deeply nested frame arrives before anything has been
     *       compiled, and that is also the first frame an attacker sends.</li>
     *   <li>A self-referential composition of the shape this class can express - a list whose element
     *       is a hand-written codec passed through {@link #declaring(Codec, int)} that reaches the list
     *       again - spends two of these counts and five stack frames per level of nesting, so 64
     *       counts stop it 160 frames deep.</li>
     * </ul>
     *
     * <p>That is a margin of about twenty-six against the worst of the measurements and about seventy
     * against the best. The margin is deliberately an order of magnitude rather than a percentage: a
     * stack is exhausted by bytes and this is counted in frames, a deployment may give its threads a
     * quarter of the stack this was measured on - where the same probe reaches between 952 and 1,152
     * frames and the margin is six - and neither the stack size nor the frame layout of a future JVM
     * is something a constant compiled today can see.
     *
     * <p><b>The two shapes are different shapes, so the ratio is a proxy rather than a division of
     * like by like.</b> Only one of them can be driven to a real {@link StackOverflowError} while this
     * limit is in force, which is why the ceiling is measured on the other; a frame of the recursing
     * probe and a frame of the composition are both counted as one, and nothing says they occupy the
     * same number of bytes. Measured once with this limit raised locally, they do not: the same
     * composition reaches 1,645 levels before overflowing, three runs out of three, which is about
     * 8,200 of its own frames against the probe's 4,051 - so the composition's frames are the smaller
     * ones and the proxy understates the margin it reports. That direction is not guaranteed either,
     * which is what the order of magnitude is for.
     *
     * <p>The measurement is not a memory. It is repeated on whatever machine builds this module:
     * {@code SelfReferentialDepthTest} drives a decode to a real {@link StackOverflowError} on a fresh
     * thread with the default stack, measures the frames per level of both shapes with one instrument,
     * and fails the build if the margin between them ever falls below ten.
     *
     * <p>Sixty-four counts is thirty-two levels of a composition that refers to itself, and a protocol
     * whose messages nest more deeply than that is describing a tree rather than a message.
     */
    public static final int MAX_DECODE_DEPTH = 64;

    /**
     * How deep the decode running on this thread already is.
     *
     * <p>Per thread rather than per codec, because a codec is one shared instance read by every
     * connection on every event loop and {@link Codec} says so: a counter in a field there is a data
     * race with as many participants as the server has connections. Per thread rather than a parameter,
     * because a depth a caller passes is a depth the one call site that forgot can leave out, and
     * because {@link Codec#decode} has no parameter to put it in and is not getting one.
     *
     * <p>It is sound because a decode is synchronous: one thread is inside exactly one top-level
     * decode at a time, every increment is paired with a decrement in a {@code finally}, and the
     * counter is therefore back at zero by the time the outermost decode returns or throws. That
     * pairing is the whole correctness argument - a decode that failed part-way and left a level
     * behind would turn the first violation a connection sees into a permanent one for its event loop.
     *
     * <p>The holder is allocated once per thread and lives as long as the thread does, which is the
     * lifetime of an event loop. Nothing is allocated per decode. Nothing removes it either: an entry
     * stays in the thread's map until the thread ends, so a thread pool that outlives the application
     * holding this class keeps one holder, and through it this class loader, alive per thread. It is
     * two fields and a header, and removing it would mean a second lookup on the way out of every
     * outermost decode.
     *
     * <p>A plain {@link ThreadLocal} rather than Netty's {@code FastThreadLocal}, measured rather than
     * assumed. On a {@code FastThreadLocalThread} - which is what an event loop runs on - the fast one
     * decodes at 4.6 to 5.1 nanoseconds an element against 5.3 to 5.8 for this one; on any other
     * thread it falls back to a map of its own behind a {@link ThreadLocal} and costs 6.0 to 6.6
     * against 5.4 to 6.3. A decode offloaded from an event loop, and every caller who reaches for a
     * codec directly, runs on the second kind of thread, so the faster choice on one is the slower
     * choice on the other - and it would put {@code netty-common} into a module that depends on
     * {@code netty-buffer} and nothing else for it.
     */
    private static final ThreadLocal<NestingDepth> DECODE_NESTING = ThreadLocal.withInitial(NestingDepth::new);

    /**
     * Returns the given codec, stating the largest number of elements one decode of it can ever
     * yield, so that it can be composed.
     *
     * <p>This is how a codec written by hand joins a composition. A codec over a single value - a
     * number, a string, an enum constant, a record of fixed fields written by hand - yields one
     * element; a codec that reads a count of its own yields as many as that count allows, times
     * whatever each of those costs. The number is the caller's statement about their own code, and it
     * is what every enclosing composition multiplies.
     *
     * <p>There is no overload without the bound, and no default. A default would be a limit nobody
     * chose sitting underneath a composition that looks bounded, which is the shape of every
     * unbounded read this project refuses to have.
     *
     * <p>A codec this class composed is refused here: it already declares a bound that was worked out
     * rather than asserted, and replacing that with a smaller number would walk a nesting straight
     * past the ceiling. Pass such a codec to the next combinator directly.
     *
     * <p>This is also the seam a self-referential composition is tied through - a hand-written codec
     * that reaches back to the composition it is part of, wrapped here - and the codec returned counts
     * a level of {@link #MAX_DECODE_DEPTH} for every decode it makes, so a cycle closed through this
     * call is bounded even when nothing else stands between its two ends. A hand-written
     * {@code decode} that calls itself without coming back through here is not: see the class-level
     * documentation for what that does and does not cover.
     *
     * <p>The codec returned nests one level, whatever the codec inside it does, because what a codec
     * written by hand does inside its own {@code decode} cannot be seen from here. That is why the
     * count on the decode path is kept as well as the check every composition gets when it is built:
     * the number a composition states about itself is exact right up to this call and a lower bound
     * past it.
     *
     * @param codec       the codec to state a bound for
     * @param maxElements the largest number of elements one decode of it can yield, greater than zero
     *                    and no larger than {@link #MAX_COMPOSED_ELEMENTS}
     * @param <T>         the type of value the codec carries
     * @return the same codec, carrying that statement
     * @throws NullPointerException     if the codec is {@code null}
     * @throws IllegalArgumentException if the bound is not greater than zero
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the codec already
     *                                  declares a bound, or the stated bound exceeds
     *                                  {@link #MAX_COMPOSED_ELEMENTS} ({@code AC2009})
     */
    @NotNull
    public static <T> Codec<T> declaring(final @NotNull Codec<T> codec, final int maxElements) {
        Objects.requireNonNull(codec, "codec");
        requirePositiveLimit(maxElements, "maxElements");
        if (codec instanceof Bounded<?> alreadyDeclared) {
            throw compositionRefused("The codec passed to declaring(...) was composed by CodecCombinators "
                            + "and already yields at most " + alreadyDeclared.declaredElements()
                            + " elements, so a second statement of " + maxElements + " would replace a number "
                            + "that was worked out with one that was asserted.",
                    "Pass the composed codec to the next combinator directly, and keep declaring(...) for a "
                            + "codec written by hand.");
        }
        requireWithinCeiling(maxElements, "A codec stated to yield at most " + maxElements + " elements");
        return new DeclaredCodec<>(codec, maxElements);
    }

    /**
     * Returns a codec for a list of at most the given number of elements.
     *
     * <p>The wire form is a plain {@code VarInt} count followed by that many elements, each written
     * by the element codec. The maximum is bound here and compared against the count a peer declares
     * before the list exists, so a peer announcing a million elements for a sixteen-element field is
     * refused with {@code AC2007} for the price of the exception rather than of the list.
     *
     * <p>The maximum bounds the encode side exactly as well, the way {@link Codecs#byteArray(int)}
     * does and unlike {@link Codecs#string(int)}: {@link List#size()} already is the number this codec
     * would write, so a longer list is refused with {@link IllegalArgumentException} rather than
     * written and left for the peer to reject as if it had misbehaved.
     *
     * <p>The list a decode returns is a fresh mutable list the caller owns. The largest one a peer can
     * ask for is {@code maxElements}, which is what makes that allocation something the protocol's
     * author chose rather than something the frame did.
     *
     * @param element     the codec for one element, which must declare its own bound - see
     *                    {@link #declaring(Codec, int)}
     * @param maxElements the largest number of elements a decode will accept, greater than zero
     * @param <T>         the type of element
     * @return a codec for lists of that element, bound to that maximum
     * @throws NullPointerException     if the element codec is {@code null}
     * @throws IllegalArgumentException if the maximum is not greater than zero
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the element codec
     *                                  declares no bound, or the product of the two exceeds
     *                                  {@link #MAX_COMPOSED_ELEMENTS} ({@code AC2009}), or the
     *                                  composition nests deeper than {@link #MAX_DECODE_DEPTH}
     *                                  ({@code AC2013})
     */
    @NotNull
    public static <T> Codec<List<T>> list(final @NotNull Codec<T> element, final int maxElements) {
        Objects.requireNonNull(element, "element");
        requirePositiveLimit(maxElements, "maxElements");
        final Bounded<?> bounds = boundsOf(element, "element");
        final int perElement = bounds.declaredElements();
        final long declared = (long) maxElements * perElement;
        requireWithinCeiling(declared, "A list of at most " + maxElements
                + " elements over a codec that yields at most " + perElement);
        final int depth = bounds.declaredDepth() + 1;
        requireDepthWithinCeiling(depth, "A list over a codec " + bounds.declaredDepth() + " levels deep");
        return new ListCodec<>(element, maxElements, (int) declared, depth);
    }

    /**
     * Returns a codec for a map of at most the given number of entries.
     *
     * <p>The wire form is a plain {@code VarInt} count followed by that many entries, each a key
     * written by the key codec and then a value written by the value codec. The count is compared
     * against the maximum before the map exists, with {@code AC2007} for a count above it.
     *
     * <p>Entries are written in the order the map iterates and read back into a map that iterates in
     * the order they arrived, so a decode followed by an encode reproduces the bytes it was decoded
     * from. A key that arrives twice is refused with {@code AC2008} rather than resolved: whichever
     * of the two entries won, one run of bytes would have collapsed into a map that re-encodes as a
     * different, shorter run, and the peer and this side would no longer agree about what was sent.
     *
     * <p>Decoding takes time linear in the size of the map, whatever the hash codes of its keys. Keys
     * that are strings, boxed primitives, {@link java.util.UUID}s, {@link java.math.BigInteger}s or
     * enum constants, all of one class, are read into a {@link LinkedHashMap}. Any other key - a
     * record, a list, a type of the application's own - is written once more with the key codec, two
     * keys count as the same key when they write the same bytes, and the entries are read into a map
     * of this module's own that keeps their order and is built without comparing the keys with one
     * another. A {@code LinkedHashMap} would compare each such key with every earlier key of the same
     * hash code, which for keys that share one hash code is time quadratic in the size of the map. For
     * a key codec whose encoding is canonical, which is one of the properties every codec is held to,
     * the same bytes and {@code equals} are the same answer. The map handed back is mutable either
     * way, and looks keys up by {@code hashCode} and {@code equals} like any other.
     *
     * <p>The budget counts a key and a value separately, because a decode allocates both: a map of at
     * most 100 entries over a key that yields one element and a value that yields four yields 500.
     *
     * @param key        the codec for a key, which must declare its own bound - see
     *                   {@link #declaring(Codec, int)}
     * @param value      the codec for a value, which must declare its own bound
     * @param maxEntries the largest number of entries a decode will accept, greater than zero
     * @param <K>        the type of key
     * @param <V>        the type of value
     * @return a codec for maps of those keys and values, bound to that maximum
     * @throws NullPointerException     if either codec is {@code null}
     * @throws IllegalArgumentException if the maximum is not greater than zero
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if either codec declares no
     *                                  bound, or the total exceeds {@link #MAX_COMPOSED_ELEMENTS}
     *                                  ({@code AC2009}), or the composition nests deeper than
     *                                  {@link #MAX_DECODE_DEPTH} ({@code AC2013})
     */
    @NotNull
    public static <K, V> Codec<Map<K, V>> map(final @NotNull Codec<K> key,
                                              final @NotNull Codec<V> value,
                                              final int maxEntries) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        requirePositiveLimit(maxEntries, "maxEntries");
        final Bounded<?> keyBounds = boundsOf(key, "key");
        final Bounded<?> valueBounds = boundsOf(value, "value");
        final int perKey = keyBounds.declaredElements();
        final int perValue = valueBounds.declaredElements();
        final long declared = (long) maxEntries * ((long) perKey + perValue);
        requireWithinCeiling(declared, "A map of at most " + maxEntries
                + " entries over a key that yields at most " + perKey + " and a value that yields at most "
                + perValue);
        final int deepestPart = Math.max(keyBounds.declaredDepth(), valueBounds.declaredDepth());
        requireDepthWithinCeiling(deepestPart + 1,
                "A map whose deeper of key and value is " + deepestPart + " levels deep");
        return new MapCodec<>(key, value, maxEntries, (int) declared, deepestPart + 1);
    }

    /**
     * Returns a codec for a value that may be absent.
     *
     * <p>The wire form is one byte of presence - the buffer's own boolean - followed by the value
     * when it is there and by nothing when it is not. This factory takes no maximum, and that is not
     * an omission: a presence flag is not a count, it is one or none, and a maximum beside it would
     * bound nothing while implying that it did.
     *
     * <p>The presence byte is read by
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readBoolean()}: {@code 0x01} means
     * present and {@code 0x00} means absent, and any other byte is refused there with {@code AC2010}
     * before this codec ever sees it.
     *
     * @param element the codec for the value when it is there, which must declare its own bound - see
     *                {@link #declaring(Codec, int)}
     * @param <T>     the type of value
     * @return a codec for that value, present or absent
     * @throws NullPointerException if the element codec is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the element codec
     *                              declares no bound ({@code AC2009}), or the composition nests deeper
     *                              than {@link #MAX_DECODE_DEPTH} ({@code AC2013})
     */
    @NotNull
    public static <T> Codec<Optional<T>> optional(final @NotNull Codec<T> element) {
        Objects.requireNonNull(element, "element");
        // An optional's budget is the budget of the value it may carry, which is already within the
        // ceiling because nothing above it can be declared. There is nothing to multiply here.
        final Bounded<?> bounds = boundsOf(element, "element");
        final int depth = bounds.declaredDepth() + 1;
        requireDepthWithinCeiling(depth,
                "An optional over a codec " + bounds.declaredDepth() + " levels deep");
        return new OptionalCodec<>(element, bounds.declaredElements(), depth);
    }

    /**
     * Returns a codec for a value that is one of several cases, tagged on the wire by a constant of
     * the given enum.
     *
     * <p>The wire form is the discriminator's ordinal followed by the case's own encoding. The
     * ordinal is written and read by
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readEnum(Class)}, so a tag naming no
     * constant is refused there with {@code AC2006}, and reordering or removing a constant of the
     * discriminator is a wire-breaking change to every protocol that uses this codec.
     *
     * <p>Every constant of the discriminator must have a case. A protocol with a tag no case can
     * decode is a protocol with a hole in it, and it is much cheaper to find here than as a decode
     * with nothing to decode into.
     *
     * <p>The classifier picks the case and the case's class checks the pick. A classifier that names
     * a constant whose case cannot carry the value is refused with {@link IllegalArgumentException}
     * naming both types, rather than becoming a {@link ClassCastException} thrown from inside
     * somebody else's codec. The check is an {@code instanceof}, so a subclass of a case's type is
     * carried by that case and written the way that case's codec writes it - a subclass with fields
     * of its own loses them on the wire, which is a property of the case the classifier chose rather
     * than something this codec can decide.
     *
     * <p>A union's budget is the largest of its cases, because exactly one of them is decoded.
     *
     * <p>No two cases may carry the same Java type. A discriminator naming two cases of one type
     * gives a decoded value two valid tags - the wire form {@code [tagA, 7]} and {@code [tagB, 7]}
     * both decode to the same {@code 7} and re-encode as whichever tag was read, so a transcript hash
     * over the frame is not a hash over its meaning, which is exactly the failure canonicity exists to
     * prevent. It is refused at construction with {@link IllegalArgumentException} naming both
     * constants and the type they share: a union whose two tags carry one Java type is expressible as
     * one tag plus a field, not two cases.
     *
     * @param discriminator the enum whose constants name the cases
     * @param caseOf        which case a value belongs to, called once per encode
     * @param cases         the case for each constant of the discriminator, all of them
     * @param <T>           the type the union carries
     * @param <E>           the enum that names the cases
     * @return a codec for that union
     * @throws NullPointerException     if any argument, or any key or value of the map, is {@code null}
     * @throws IllegalArgumentException if the discriminator is not an enum type, declares no
     *                                  constants, has a constant the map gives no case for, or has two
     *                                  cases carrying the same Java type
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if a case's codec declares
     *                                  no bound ({@code AC2009}), or the composition nests deeper than
     *                                  {@link #MAX_DECODE_DEPTH} ({@code AC2013})
     */
    @NotNull
    public static <T, E extends Enum<E>> Codec<T> union(
            final @NotNull Class<E> discriminator,
            final @NotNull Function<? super T, E> caseOf,
            final @NotNull Map<E, ? extends UnionCase<? extends T>> cases) {
        Objects.requireNonNull(discriminator, "discriminator");
        Objects.requireNonNull(caseOf, "caseOf");
        final Map<E, UnionCase<? extends T>> byTag = Map.copyOf(cases);
        // Map.copyOf refuses a null key or value, so nothing below has to check for one.
        final E[] constants = discriminator.getEnumConstants();
        if (constants == null) {
            throw new IllegalArgumentException("A union's discriminator has to be an enum type, and "
                    + discriminator.getName() + " is not one. A constant with a body reports such a type from "
                    + "getClass(); pass getDeclaringClass() instead.");
        }
        if (constants.length == 0) {
            throw new IllegalArgumentException("A union needs at least one case, and " + discriminator.getName()
                    + " declares no constants to name one with.");
        }
        int declared = 0;
        int deepestCase = 0;
        final Map<Class<?>, E> constantByCaseType = new HashMap<>();
        for (final E constant : constants) {
            final UnionCase<? extends T> unionCase = byTag.get(constant);
            if (unionCase == null) {
                throw new IllegalArgumentException("A union needs a case for every constant of its "
                        + "discriminator, and " + discriminator.getSimpleName() + "." + constant.name()
                        + " has none. A tag that arrives with no case behind it is a decode with nothing to "
                        + "decode into.");
            }
            final E previousConstant = constantByCaseType.putIfAbsent(unionCase.type(), constant);
            if (previousConstant != null) {
                throw new IllegalArgumentException("A union's cases " + discriminator.getSimpleName() + "."
                        + previousConstant.name() + " and " + discriminator.getSimpleName() + "."
                        + constant.name() + " both carry " + unionCase.type().getName() + ", so both tags "
                        + "decode to the same Java type and two different frames could carry one "
                        + "indistinguishable value. A union whose two tags carry one Java type is a tag plus "
                        + "a field, not two cases: fold them into one case, or give the second case a type of "
                        + "its own.");
            }
            final Bounded<?> bounds = boundsOf(unionCase.codec(), "the codec of case " + constant.name());
            declared = Math.max(declared, bounds.declaredElements());
            deepestCase = Math.max(deepestCase, bounds.declaredDepth());
        }
        requireDepthWithinCeiling(deepestCase + 1,
                "A union whose deepest case is " + deepestCase + " levels deep");
        return new UnionCodec<>(discriminator, caseOf, byTag, declared, deepestCase + 1);
    }

    /**
     * Returns a codec for a value made of exactly two fields.
     *
     * <p>The wire form is the first field followed by the second, with nothing between them and no
     * count anywhere: the shape is fixed by the codec, so there is nothing to read a length of. Each
     * field is given as its codec and the accessor that reaches it, side by side, so that a
     * composition which reads its fields in a different order than it writes them is visible in one
     * line rather than in two lists that have to be lined up by eye.
     *
     * <p>A record's budget is the sum of its fields, because a decode allocates all of them.
     *
     * @param first       the codec for the first field, which must declare its own bound - see
     *                    {@link #declaring(Codec, int)}
     * @param firstField  how to reach the first field of a value
     * @param second      the codec for the second field, which must declare its own bound
     * @param secondField how to reach the second field of a value
     * @param constructor how to build a value from the two decoded fields
     * @param <T>         the type of value
     * @param <F1>        the type of the first field
     * @param <F2>        the type of the second field
     * @return a codec for that value
     * @throws NullPointerException if any argument is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if a field's codec declares
     *                              no bound, or the sum exceeds {@link #MAX_COMPOSED_ELEMENTS}
     *                              ({@code AC2009}), or the composition nests deeper than
     *                              {@link #MAX_DECODE_DEPTH} ({@code AC2013})
     */
    @NotNull
    public static <T, F1, F2> Codec<T> record2(
            final @NotNull Codec<F1> first,
            final @NotNull Function<? super T, ? extends F1> firstField,
            final @NotNull Codec<F2> second,
            final @NotNull Function<? super T, ? extends F2> secondField,
            final @NotNull BiFunction<? super F1, ? super F2, ? extends T> constructor) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(firstField, "firstField");
        Objects.requireNonNull(second, "second");
        Objects.requireNonNull(secondField, "secondField");
        Objects.requireNonNull(constructor, "constructor");
        final Bounded<?> firstBounds = boundsOf(first, "first");
        final Bounded<?> secondBounds = boundsOf(second, "second");
        final int perFirst = firstBounds.declaredElements();
        final int perSecond = secondBounds.declaredElements();
        final long declared = (long) perFirst + perSecond;
        requireWithinCeiling(declared, "A record whose two fields yield at most " + perFirst + " and "
                + perSecond + " elements");
        final int deepestField = Math.max(firstBounds.declaredDepth(), secondBounds.declaredDepth());
        requireDepthWithinCeiling(deepestField + 1,
                "A record whose deeper of two fields is " + deepestField + " levels deep");
        return new Record2Codec<>(first, firstField, second, secondField, constructor, (int) declared,
                deepestField + 1);
    }

    /**
     * Returns a codec for a value made of exactly three fields, written and read in the order given.
     *
     * <p>Two and three are the arities this class offers, and the line is drawn rather than
     * discovered: every further arity is another overload with another set of type parameters, and a
     * value with four fields composes out of these two without a byte changing, because a record
     * writes its fields end to end and a record nested inside one is indistinguishable on the wire
     * from its fields written in place. A value whose shape suits neither is a {@link Codec} written
     * by hand, which is a dozen lines and is what {@link #declaring(Codec, int)} exists for.
     *
     * @param first       the codec for the first field, which must declare its own bound - see
     *                    {@link #declaring(Codec, int)}
     * @param firstField  how to reach the first field of a value
     * @param second      the codec for the second field, which must declare its own bound
     * @param secondField how to reach the second field of a value
     * @param third       the codec for the third field, which must declare its own bound
     * @param thirdField  how to reach the third field of a value
     * @param constructor how to build a value from the three decoded fields
     * @param <T>         the type of value
     * @param <F1>        the type of the first field
     * @param <F2>        the type of the second field
     * @param <F3>        the type of the third field
     * @return a codec for that value
     * @throws NullPointerException if any argument is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if a field's codec declares
     *                              no bound, or the sum exceeds {@link #MAX_COMPOSED_ELEMENTS}
     *                              ({@code AC2009}), or the composition nests deeper than
     *                              {@link #MAX_DECODE_DEPTH} ({@code AC2013})
     */
    @NotNull
    public static <T, F1, F2, F3> Codec<T> record3(
            final @NotNull Codec<F1> first,
            final @NotNull Function<? super T, ? extends F1> firstField,
            final @NotNull Codec<F2> second,
            final @NotNull Function<? super T, ? extends F2> secondField,
            final @NotNull Codec<F3> third,
            final @NotNull Function<? super T, ? extends F3> thirdField,
            final @NotNull Constructor3<? super F1, ? super F2, ? super F3, ? extends T> constructor) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(firstField, "firstField");
        Objects.requireNonNull(second, "second");
        Objects.requireNonNull(secondField, "secondField");
        Objects.requireNonNull(third, "third");
        Objects.requireNonNull(thirdField, "thirdField");
        Objects.requireNonNull(constructor, "constructor");
        final Bounded<?> firstBounds = boundsOf(first, "first");
        final Bounded<?> secondBounds = boundsOf(second, "second");
        final Bounded<?> thirdBounds = boundsOf(third, "third");
        final int perFirst = firstBounds.declaredElements();
        final int perSecond = secondBounds.declaredElements();
        final int perThird = thirdBounds.declaredElements();
        final long declared = (long) perFirst + perSecond + perThird;
        requireWithinCeiling(declared, "A record whose three fields yield at most " + perFirst + ", "
                + perSecond + " and " + perThird + " elements");
        final int deepestField = Math.max(firstBounds.declaredDepth(),
                Math.max(secondBounds.declaredDepth(), thirdBounds.declaredDepth()));
        requireDepthWithinCeiling(deepestField + 1,
                "A record whose deepest of three fields is " + deepestField + " levels deep");
        return new Record3Codec<>(first, firstField, second, secondField, third, thirdField, constructor,
                (int) declared, deepestField + 1);
    }

    /**
     * One case of a union: the class of the values it carries and the codec that carries them.
     *
     * <p>The class is here for one job. A union encodes by asking its classifier which case a value
     * belongs to, and a classifier that answers wrongly would hand a value to a codec written for a
     * different type; with the class, that is an {@link IllegalArgumentException} naming both, and
     * without it, it is a {@link ClassCastException} raised inside somebody else's {@code encode}
     * with nothing in its message about which case was wrong.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Immutable, and as safe to share as the codec inside it.
     *
     * {@snippet lang=java :
     * enum ShapeKind { CIRCLE, SQUARE }
     *
     * Map<ShapeKind, CodecCombinators.UnionCase<? extends Shape>> cases = Map.of(
     *         ShapeKind.CIRCLE, new CodecCombinators.UnionCase<>(Circle.class, circleCodec),
     *         ShapeKind.SQUARE, new CodecCombinators.UnionCase<>(Square.class, squareCodec));
     *
     * Codec<Shape> shape = CodecCombinators.union(ShapeKind.class, Shape::kind, cases);
     * }
     *
     * @param type  the class of the values this case carries
     * @param codec the codec for those values, which must declare its own bound
     * @param <S>   the type of value this case carries
     * @author Erik Pförtner
     * @see CodecCombinators#union(Class, Function, Map)
     * @since 0.1.0
     */
    public record UnionCase<S>(@NotNull Class<S> type, @NotNull Codec<S> codec) {

        /**
         * Creates a case from the class of its values and the codec for them.
         *
         * @param type  the class of the values this case carries
         * @param codec the codec for those values
         * @throws NullPointerException if either argument is {@code null}
         */
        public UnionCase {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(codec, "codec");
        }

        /**
         * Writes a value of this case, having checked that it really is one.
         *
         * @param buffer the buffer to write into
         * @param value  the value the union was asked to encode
         * @throws IllegalArgumentException if the value is not of this case's type
         */
        void encodeValue(final @NotNull PacketBuffer buffer, final @NotNull Object value) {
            if (!this.type.isInstance(value)) {
                throw new IllegalArgumentException("A union classified a " + value.getClass().getName()
                        + " into the case carrying " + this.type.getName()
                        + ", whose codec cannot write it. The classifier and the cases disagree.");
            }
            this.codec.encode(buffer, this.type.cast(value));
        }
    }

    /**
     * How to build a value out of three decoded fields.
     *
     * <p>The JDK has {@link java.util.function.Function} and {@link java.util.function.BiFunction}
     * and stops there, so this exists for
     * {@link CodecCombinators#record3(Codec, Function, Codec, Function, Codec, Function, Constructor3)}
     * and for nothing else. It is a functional interface, so the constructor of a three-component
     * record is written as a method reference and no lambda is allocated per decode.
     *
     * {@snippet lang=java :
     * record Placement(String name, int x, int y) { }
     *
     * CodecCombinators.Constructor3<String, Integer, Integer, Placement> constructor = Placement::new;
     * }
     *
     * @param <F1> the type of the first field
     * @param <F2> the type of the second field
     * @param <F3> the type of the third field
     * @param <T>  the type of value built from them
     * @author Erik Pförtner
     * @see CodecCombinators#record3(Codec, Function, Codec, Function, Codec, Function, Constructor3)
     * @since 0.1.0
     */
    @FunctionalInterface
    public interface Constructor3<F1, F2, F3, T> {

        /**
         * Builds one value from the three fields that were decoded, in the order they were read.
         *
         * @param first  the first field
         * @param second the second field
         * @param third  the third field
         * @return the value, never {@code null}
         */
        @NotNull
        T construct(final @NotNull F1 first, final @NotNull F2 second, final @NotNull F3 third);
    }

    /**
     * Refuses a maximum that is not a usable bound, at the moment the codec is built rather than at
     * the moment it first reads.
     *
     * <p>Zero forbids even the empty value and a negative number forbids everything, so neither is a
     * limit anyone meant to write. It is refused with the same exception {@link Codecs} and
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} refuse it with, because it is the same
     * mistake: an argument that is not a bound at all, caught before the composition arithmetic has
     * anything to work with.
     *
     * @param maximum the maximum the caller passed in
     * @param name    the parameter's name, for the message
     * @throws IllegalArgumentException if the maximum is not greater than zero
     */
    private static void requirePositiveLimit(final int maximum, final @NotNull String name) {
        if (maximum <= 0) {
            throw new IllegalArgumentException("A codec's " + name
                    + " is the bound on what its decode will allocate and must be greater than zero, but was "
                    + maximum + ".");
        }
    }

    /**
     * Returns what the given codec says about itself - what it yields and how deeply it nests - and
     * refuses the composition when it says nothing.
     *
     * @param codec the codec being composed
     * @param name  what the codec is to the composition, for the message
     * @return the codec's own declaration
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the codec declares no
     *                                                                    bound ({@code AC2009})
     */
    @NotNull
    private static Bounded<?> boundsOf(final @NotNull Codec<?> codec, final @NotNull String name) {
        if (codec instanceof Bounded<?> bounded) {
            return bounded;
        }
        throw compositionRefused("The codec given as " + name + " (" + codec.getClass().getName()
                        + ") does not say how many elements one decode of it can yield, so the budget of the "
                        + "composition around it cannot be worked out.",
                "Wrap it as CodecCombinators.declaring(codec, maxElements), stating the largest number of "
                        + "elements one decode of it can ever yield - one, for a codec over a single value.");
    }

    /**
     * Refuses a composition that can yield more elements than one packet may allocate.
     *
     * <p>The single place the ceiling is applied, so that every shape refuses in the same words and
     * against the same number.
     *
     * @param declaredElements what the composition works out to, held as a {@code long} because the
     *                         product of two acceptable {@code int} maximums is not always one
     * @param subject          the composition, in words, naming the limits that were multiplied
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the total exceeds
     *                                                                    {@link #MAX_COMPOSED_ELEMENTS}
     *                                                                    ({@code AC2009})
     */
    private static void requireWithinCeiling(final long declaredElements, final @NotNull String subject) {
        if (declaredElements > MAX_COMPOSED_ELEMENTS) {
            throw compositionRefused(subject + " can yield " + declaredElements
                            + " elements out of one packet, and the ceiling is " + MAX_COMPOSED_ELEMENTS + ".",
                    "Lower the maximum of one of the parts until the total is at most " + MAX_COMPOSED_ELEMENTS
                            + ", or carry the bulk as a byte array, which is one element whatever its length "
                            + "and bounds itself in bytes.");
        }
    }

    /**
     * Refuses a composition that spells out more nested decodes than one may perform. The one place
     * {@code AC2013} is reported.
     *
     * <p>The width of a composition and its depth are refused in the same breath and for the same
     * reason: both are properties of the shape rather than of the bytes, so both are answerable before
     * a connection exists. A composition deeper than this would encode a value its own decoder refuses
     * with {@code AC2012}, which says a peer misbehaved about a frame the developer's own encoder
     * produced.
     *
     * @param declaredDepth how many composed decodes the composition puts on top of one another
     * @param subject       the composition, in words, naming the shape and the depth of its parts
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException if the depth exceeds
     *                                                                    {@link #MAX_DECODE_DEPTH}
     *                                                                    ({@code AC2013})
     */
    private static void requireDepthWithinCeiling(final int declaredDepth, final @NotNull String subject) {
        if (declaredDepth > MAX_DECODE_DEPTH) {
            throw refused(Diagnostics.COMPOSED_NESTING_REFUSED,
                    subject + " would nest " + declaredDepth + " composed decodes inside one another, and at "
                            + "most " + MAX_DECODE_DEPTH + " may be on the stack at once.",
                    "Flatten the composition until it nests at most " + MAX_DECODE_DEPTH + " levels. A shape "
                            + "deeper than that encodes without complaint and is then refused by its own "
                            + "decoder, which is a frame this side built and this side will not read.");
        }
    }

    /**
     * Raises the element-budget definition error, {@code AC2009}, from the one place it is reported.
     *
     * <p>Declared as returning the exception so that every call site can be written as a
     * {@code throw}, which is what makes the code after it unreachable to a reader and to the
     * compiler alike. Nothing is ever actually returned.
     *
     * @param description what is wrong, as a sentence
     * @param action      what to do instead, as a sentence
     * @return never, and the value exists only so that the call can be thrown
     */
    @NotNull
    private static RuntimeException compositionRefused(final @NotNull String description,
                                                       final @NotNull String action) {
        return refused(Diagnostics.COMPOSED_ELEMENT_BUDGET_REFUSED, description, action);
    }

    /**
     * Reports one definition error and raises it, which is the whole of the machinery both of this
     * class's definition errors share.
     *
     * <p>Declared as returning the exception for the same reason
     * {@link #compositionRefused(String, String)} is. Nothing is ever actually returned:
     * {@link CollectedProblems#throwIfAny()} has a problem to raise by then.
     *
     * @param code        the code the mistake is catalogd under
     * @param description what is wrong, as a sentence
     * @param action      what to do instead, as a sentence
     * @return never, and the value exists only so that the call can be thrown
     */
    @NotNull
    private static RuntimeException refused(final @NotNull DiagnosticCode code,
                                            final @NotNull String description,
                                            final @NotNull String action) {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(code, description, action);
        problems.throwIfAny();
        return new IllegalStateException("A reported problem was not raised.");
    }

    /**
     * Refuses a count larger than the maximum the codec reading it was built with, before anything is
     * allocated for it. One of two places {@code AC2007} is reported: the other is the source
     * {@code de.splatgames.aether.connex.apt.PacketProcessor} generates, which raises the same code
     * against a count it read itself, for a hand-written codec built through this class and a
     * generated one having nothing to disagree about.
     *
     * @param count   the count the peer declared
     * @param maximum the maximum this codec was built with
     * @param shape   what was being read, for the message
     * @throws ProtocolViolationException if the count exceeds the maximum ({@code AC2007})
     */
    private static void requireCountWithinMaximum(final int count, final int maximum, final @NotNull String shape) {
        if (count > maximum) {
            throw new ProtocolViolationException(Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT,
                    "A " + shape + " declared " + count + " elements and this codec accepts at most "
                            + maximum + ".");
        }
    }

    /**
     * Returns how large a structure to pre-size for a declared count, without trusting the count on
     * its own.
     *
     * <p>The count has already passed {@link #requireCountWithinMaximum(int, int, String)}, so it is
     * no larger than the maximum a codec was built with - but a maximum bounds what a well-formed peer
     * may send, not what this particular frame actually holds. Every element this class composes costs
     * at least one byte on the wire, so a declared count larger than the buffer's own readable bytes is
     * already known to be false before a single element is read. Sizing by the smaller of the two
     * means a three-byte frame claiming the ceiling allocates a structure for the bytes it actually
     * carries, not for the count it merely wrote down.
     *
     * @param count  the count the peer declared, already checked against the maximum
     * @param buffer the buffer the elements will be read from
     * @return the smaller of {@code count} and {@link PacketBuffer#readableBytes()}
     */
    private static int cappedInitialCapacity(final int count, final @NotNull PacketBuffer buffer) {
        return Math.min(count, buffer.readableBytes());
    }

    /**
     * Counts this thread one level deeper into a composed decode, refusing the level that would go
     * past {@link #MAX_DECODE_DEPTH}. The one place {@code AC2012} is reported.
     *
     * <p>The check happens before the counter moves, so a refusal leaves the counter exactly where it
     * was and the caller has nothing to undo. Every caller that gets a counter back owes it a
     * {@code finally} that decrements it; the counter is returned rather than looked up again for that
     * purpose, so one composed decode costs one {@link ThreadLocal} lookup rather than two.
     *
     * <p>The shape is named the way {@link #requireCountWithinMaximum(int, int, String)} names it,
     * because a protocol of a hundred compositions otherwise reports a depth and a limit with nothing
     * saying which composition reached them. Nothing is said about intent: this level was reached
     * through a codec written by hand, since a composition this class built is refused at that depth
     * when it is built, but whether that codec is a cycle or a nesting its author did not count is
     * not something the count can tell apart.
     *
     * @param shape what is being read, with its article, for the message
     * @return the counter for this thread, already incremented, to be decremented in a {@code finally}
     * @throws ProtocolViolationException if the decode is already {@link #MAX_DECODE_DEPTH} levels deep
     *                                    ({@code AC2012})
     */
    @NotNull
    private static NestingDepth enterNestedDecode(final @NotNull String shape) {
        final NestingDepth depth = DECODE_NESTING.get();
        if (depth.level >= MAX_DECODE_DEPTH) {
            throw new ProtocolViolationException(Diagnostics.DECODE_NESTING_EXCEEDS_LIMIT,
                    shape + " is being read " + (depth.level + 1) + " composed decodes deep and this "
                            + "codec decodes at most " + MAX_DECODE_DEPTH + " nested levels.");
        }
        depth.level++;
        return depth;
    }

    /**
     * Prevents instantiation.
     *
     * <p>A set of combinators is called, never constructed: every one of them is a factory on the
     * class itself, so an instance would hold nothing and mean nothing.
     */
    private CodecCombinators() {
    }

    /**
     * How deep one thread's decode currently is, held in a mutable holder so that the counter can be
     * looked up once per composed decode rather than twice.
     */
    private static final class NestingDepth {

        /**
         * How many composed decodes are on this thread's stack right now.
         *
         * <p>Not {@code volatile} and not atomic, and neither is missing: one instance belongs to one
         * thread and is never handed to another, so the only reader is the only writer.
         */
        private int level;
    }

    /**
     * A codec that knows the largest number of elements one decode of it can yield.
     *
     * <p>Not public and not implementable from outside: a declaration a caller could write themselves
     * is a declaration a caller could understate, and the ceiling would then be checked against a
     * claim rather than against the composition. The only way in is
     * {@link CodecCombinators#declaring(Codec, int)}, which refuses to restate a bound this class
     * worked out.
     *
     * @param <T> the type of value the codec carries
     */
    private interface Bounded<T> extends Codec<T> {

        /**
         * Returns the largest number of elements one decode of this codec can yield.
         *
         * @return the declared bound, always greater than zero
         */
        int declaredElements();

        /**
         * Returns how many composed decodes this codec puts on the stack on top of one another,
         * counting itself.
         *
         * <p>One more than the deepest of its parts, and one for a codec written by hand, which is
         * opaque past the call into it. It is what the composition spells out, so it is a lower bound
         * on what a decode of it reaches and an exact one whenever no codec written by hand reaches
         * back into a composition: a cycle is closed by assigning a holder after the composition
         * exists, so nothing here can see it while the factory runs.
         *
         * @return the depth the composition spells out, always greater than zero and never more than
         *         {@link CodecCombinators#MAX_DECODE_DEPTH}
         */
        int declaredDepth();
    }

    /**
     * A codec written by hand, carrying the bound its caller stated for it.
     *
     * @param delegate         the codec doing the work
     * @param declaredElements what the caller said one decode of it can yield
     * @param <T>              the type of value
     */
    private record DeclaredCodec<T>(@NotNull Codec<T> delegate, int declaredElements) implements Bounded<T> {

        /**
         * {@inheritDoc}
         *
         * <p>One, always: what a codec written by hand does inside its own {@code decode} is opaque
         * from here, so the level it is entered through is the only one that can be counted. That is
         * what makes this number a lower bound rather than a measurement, and it is why the count on
         * the decode path is kept as well.
         *
         * @return one
         */
        @Override
        public int declaredDepth() {
            return 1;
        }

        /**
         * {@inheritDoc}
         *
         * <p>Passed straight to the wrapped codec: a stated bound is a fact about that codec, never a
         * change to what it writes.
         *
         * @param buffer the buffer to write into
         * @param value  the value to write
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the wrapped codec refuses the value
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
            this.delegate.encode(buffer, value);
        }

        /**
         * {@inheritDoc}
         *
         * <p>This is where a codec written by hand joins a composition, so it is also where such a
         * codec's own recursion is counted: a cycle that closes through here is bounded even when no
         * other shape stands between the two ends of it.
         *
         * @param buffer the buffer to read from
         * @return the value the wrapped codec read
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), or the wrapped codec refuses the bytes
         */
        @Override
        public @NotNull T decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A codec passed through declaring(...)");
            try {
                return this.delegate.decode(buffer);
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * A list codec carrying the maximum it was built with and the budget worked out from it.
     *
     * @param element          the codec for one element
     * @param maxElements      the largest number of elements a decode accepts
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <T>              the type of element
     */
    private record ListCodec<T>(@NotNull Codec<T> element, int maxElements, int declaredElements,
                                int declaredDepth) implements Bounded<List<T>> {

        /**
         * Refuses a list longer than the maximum before writing anything, and then writes the count
         * followed by the elements.
         *
         * <p>The check is exact, the way {@link Codecs#byteArray(int)} is: {@link List#size()} already
         * is the number this codec would write, so a list the decode side would refuse never reaches
         * the wire.
         *
         * @param buffer the buffer to write into
         * @param value  the list to write, as a count and then that many elements
         * @throws NullPointerException     if the buffer or the list is {@code null}
         * @throws IllegalArgumentException if the list is longer than the maximum, or the element codec
         *                                  refuses an element
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull List<T> value) {
            if (value.size() > this.maxElements) {
                throw new IllegalArgumentException("A list of " + value.size()
                        + " elements cannot encode within a maximum of " + this.maxElements + ".");
            }
            buffer.writeVarInt(value.size());
            for (final T item : value) {
                this.element.encode(buffer, item);
            }
        }

        /**
         * {@inheritDoc}
         *
         * <p>The count is compared against the maximum before the list is allocated, and the list is
         * sized by the smaller of that count and the bytes actually readable.
         *
         * @param buffer the buffer to read from
         * @return a fresh mutable list the caller owns
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), the declared count exceeds the maximum
         *                                    ({@code AC2007}), the count is itself malformed
         *                                    ({@code AC2000}, {@code AC2001}, {@code AC2004}), or the
         *                                    element codec refuses an element
         */
        @Override
        public @NotNull List<T> decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A list");
            try {
                final int count = buffer.readVarInt();
                requireCountWithinMaximum(count, this.maxElements, "list");

                final List<T> values = new ArrayList<>(cappedInitialCapacity(count, buffer));
                for (int index = 0; index < count; index++) {
                    values.add(this.element.decode(buffer));
                }
                return values;
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * A map codec carrying the maximum it was built with and the budget worked out from it.
     *
     * @param key              the codec for a key
     * @param value            the codec for a value
     * @param maxEntries       the largest number of entries a decode accepts
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <K>              the type of key
     * @param <V>              the type of value
     */
    private record MapCodec<K, V>(@NotNull Codec<K> key, @NotNull Codec<V> value, int maxEntries,
                                  int declaredElements, int declaredDepth) implements Bounded<Map<K, V>> {

        /**
         * Refuses a map larger than the maximum before writing anything, and then writes the count
         * followed by each key and value in the order the map iterates.
         *
         * <p>That order is what a decode reproduces, which is what makes the encoding of a decoded map
         * the bytes it was decoded from.
         *
         * @param buffer the buffer to write into
         * @param value  the map to write, as a count and then that many key and value pairs
         * @throws NullPointerException     if the buffer or the map is {@code null}
         * @throws IllegalArgumentException if the map holds more entries than the maximum, or the key or
         *                                  value codec refuses one
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Map<K, V> value) {
            if (value.size() > this.maxEntries) {
                throw new IllegalArgumentException("A map of " + value.size()
                        + " entries cannot encode within a maximum of " + this.maxEntries + ".");
            }
            buffer.writeVarInt(value.size());
            for (final Map.Entry<K, V> entry : value.entrySet()) {
                this.key.encode(buffer, entry.getKey());
                this.value.encode(buffer, entry.getValue());
            }
        }

        /**
         * {@inheritDoc}
         *
         * <p>A key that arrives twice is refused rather than resolved: one of the two entries would be
         * lost, and the map would then re-encode as a shorter run of bytes than the one it was read
         * from.
         *
         * <p>The work grows linearly with the number of entries: keys {@link OrderedKeys} lets through
         * go into a {@link LinkedHashMap}, and every other key is told apart from the earlier ones by
         * its encoding in {@link KeysByEncoding}, which needs no {@code equals} between keys.
         *
         * @param buffer the buffer to read from
         * @return a fresh mutable map the caller owns, iterating in the order the entries arrived
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), the declared count exceeds the maximum
         *                                    ({@code AC2007}), a key arrives twice ({@code AC2008}),
         *                                    the count is itself malformed ({@code AC2000},
         *                                    {@code AC2001}, {@code AC2004}), or the key or value codec
         *                                    refuses what it read
         * @throws IllegalArgumentException   if the key codec cannot write a key it has just read, which
         *                                    breaks the round trip every codec owes
         */
        @Override
        public @NotNull Map<K, V> decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A map");
            try {
                final int count = buffer.readVarInt();
                requireCountWithinMaximum(count, this.maxEntries, "map");

                final int capacity = cappedInitialCapacity(count, buffer);
                final Map<K, V> entries = LinkedHashMap.newLinkedHashMap(capacity);
                KeysByEncoding<K, V> byEncoding = null;
                Class<?> orderedType = null;
                try {
                    for (int index = 0; index < count; index++) {
                        final int readableBeforeKey = buffer.readableBytes();
                        final K decodedKey = this.key.decode(buffer);
                        final int keyEncodedBytes = readableBeforeKey - buffer.readableBytes();
                        final V decodedValue = this.value.decode(buffer);
                        final boolean added;
                        if (byEncoding == null && OrderedKeys.holdsFor(decodedKey, orderedType)) {
                            orderedType = decodedKey.getClass();
                            added = !entries.containsKey(decodedKey);
                            if (added) {
                                entries.put(decodedKey, decodedValue);
                            }
                        } else {
                            if (byEncoding == null) {
                                byEncoding = new KeysByEncoding<>(this.key, entries, capacity);
                            }
                            added = byEncoding.add(decodedKey, decodedValue);
                        }
                        if (!added) {
                            throw new ProtocolViolationException(Diagnostics.DUPLICATE_MAP_KEY,
                                    "A map carries a duplicate key in entry " + (index + 1) + " of " + count
                                            + ", " + keyEncodedBytes + " bytes long, so one of the two entries "
                                            + "would be lost.");
                        }
                    }
                    return byEncoding == null ? entries : byEncoding.map();
                } finally {
                    if (byEncoding != null) {
                        byEncoding.release();
                    }
                }
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * Decides whether a map's keys can go into a {@link LinkedHashMap} without making a decode slow.
     *
     * <p>A {@link java.util.HashMap} finds a key among keys of the same hash code in logarithmic time
     * when the keys are of one class that orders itself consistently with {@code equals}, and in time
     * linear in their number otherwise - so a map of a few thousand keys of the second kind that all
     * share one hash code takes a quadratic number of {@code equals} calls to build. The types named
     * here are the ones known to be of the first kind: the JDK's strings, boxed primitives,
     * {@link java.util.UUID} and {@link java.math.BigInteger}, all final and ordered consistently with
     * {@code equals}. An enum is let through as well, because its hash code is its identity and no
     * byte on the wire chooses it. A type of the application's own, even one that implements
     * {@link Comparable}, is not trusted to order itself consistently with {@code equals}, and its keys
     * go to {@link KeysByEncoding} instead.
     *
     * @author Erik Pförtner
     * @since 0.1.1
     */
    private static final class OrderedKeys {

        /**
         * The final JDK types whose order agrees with {@code equals}.
         */
        private static final Set<Class<?>> ORDERED = Set.of(String.class, Integer.class, Long.class,
                Short.class, Byte.class, Character.class, Boolean.class, Float.class, Double.class,
                UUID.class, BigInteger.class);

        /**
         * Not instantiated.
         */
        private OrderedKeys() {
        }

        /**
         * Answers whether a key may go into a {@link LinkedHashMap} that holds only keys this method
         * let through, without making the decode slow.
         *
         * @param key        the key just decoded
         * @param typeSoFar  the class of the keys let through so far, or {@code null} for the first
         * @return {@code true} if the key is of an ordered type and of the same class as the keys
         *         let through before it, {@code false} otherwise
         */
        static boolean holdsFor(final @Nullable Object key, final @Nullable Class<?> typeSoFar) {
            if (key == null) {
                return false;
            }
            final Class<?> type = key.getClass();
            if (!ORDERED.contains(type) && !(key instanceof Enum<?>)) {
                return false;
            }
            return typeSoFar == null || typeSoFar == type;
        }
    }

    /**
     * Tells a map's keys apart by their encodings, and collects the entries into a map that is built
     * without comparing the keys with one another.
     *
     * <p>Used for keys {@link OrderedKeys} does not let into a {@link LinkedHashMap}. Each key is
     * written once more with its own codec, and two keys are the same key when they write the same
     * bytes. For a codec whose encoding is canonical - one value, one run of bytes, which is one of the
     * properties every codec in this module is held to - that is the same answer {@code equals} gives,
     * and it is found in time that does not depend on the keys' hash codes: the encodings order
     * themselves, so a set of them finds one among others of the same hash in logarithmic time. The
     * entries go into an {@link ArrivalOrderMap}, which takes them on that answer without asking
     * {@code equals} again.
     *
     * @param <K> the type of key
     * @param <V> the type of value
     * @author Erik Pförtner
     * @since 0.1.1
     */
    private static final class KeysByEncoding<K, V> {

        /**
         * The codec the keys are written with.
         */
        private final Codec<K> keyCodec;

        /**
         * The encodings of the keys added so far.
         */
        private final Set<Encoding> seen;

        /**
         * The entries added so far, in the order they arrived.
         */
        private final ArrivalOrderMap<K, V> entries;

        /**
         * Where a key is written before its bytes are taken, reused for every key.
         */
        private final ByteBuf scratch = Unpooled.buffer();

        /**
         * Whether a {@code null} key has been added, which has no encoding to compare.
         */
        private boolean sawNull;

        /**
         * Takes over the entries decoded so far, which are distinct already.
         *
         * @param keyCodec the codec the keys are written with
         * @param earlier  the entries decoded before this was needed
         * @param capacity how many entries are expected in all
         */
        KeysByEncoding(final @NotNull Codec<K> keyCodec, final @NotNull Map<K, V> earlier, final int capacity) {
            this.keyCodec = keyCodec;
            this.seen = HashSet.newHashSet(capacity);
            this.entries = new ArrivalOrderMap<>(capacity);
            try {
                for (final Map.Entry<K, V> entry : earlier.entrySet()) {
                    add(entry.getKey(), entry.getValue());
                }
            } catch (final RuntimeException failure) {
                release();
                throw failure;
            }
        }

        /**
         * Adds an entry unless a key with the same encoding has been added before.
         *
         * @param key   the key just decoded
         * @param value its value
         * @return {@code true} if the entry was added, {@code false} if its key was there already
         */
        boolean add(final @Nullable K key, final @Nullable V value) {
            if (key == null) {
                if (this.sawNull) {
                    return false;
                }
                this.sawNull = true;
            } else {
                this.scratch.clear();
                this.keyCodec.encode(PacketBuffer.wrapping(this.scratch), key);
                final byte[] bytes = new byte[this.scratch.readableBytes()];
                this.scratch.readBytes(bytes);
                if (!this.seen.add(new Encoding(bytes))) {
                    return false;
                }
            }
            this.entries.appendDistinct(key, value);
            return true;
        }

        /**
         * Returns the map the entries were collected into.
         *
         * @return the map, which the caller owns from now on
         */
        @NotNull Map<K, V> map() {
            return this.entries;
        }

        /**
         * Gives back the buffer keys were written into.
         */
        void release() {
            if (this.scratch.refCnt() > 0) {
                this.scratch.release();
            }
        }
    }

    /**
     * The encoding of one key, compared byte for byte and ordered the same way, so that a hash set of
     * encodings finds one among many of the same hash code in logarithmic time.
     *
     * @author Erik Pförtner
     * @since 0.1.1
     */
    private static final class Encoding implements Comparable<Encoding> {

        /**
         * The bytes, owned by this object.
         */
        private final byte[] bytes;

        /**
         * The hash code of the bytes, worked out once.
         */
        private final int hash;

        /**
         * Wraps bytes nothing else holds.
         *
         * @param bytes the encoding
         */
        Encoding(final byte @NotNull [] bytes) {
            this.bytes = bytes;
            this.hash = Arrays.hashCode(bytes);
        }

        /**
         * {@inheritDoc}
         *
         * @param other the encoding to compare with
         * @return the order of the two byte runs, compared as unsigned bytes
         */
        @Override
        public int compareTo(final @NotNull Encoding other) {
            return Arrays.compareUnsigned(this.bytes, other.bytes);
        }

        /**
         * {@inheritDoc}
         *
         * @param other the object to compare with
         * @return whether it is an encoding of the same bytes
         */
        @Override
        public boolean equals(final @Nullable Object other) {
            return other instanceof final Encoding encoding && Arrays.equals(this.bytes, encoding.bytes);
        }

        /**
         * {@inheritDoc}
         *
         * @return the hash code of the bytes
         */
        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    /**
     * An optional codec: one byte of presence and then the value, or nothing.
     *
     * @param element          the codec for the value when it is there
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <T>              the type of value
     */
    private record OptionalCodec<T>(@NotNull Codec<T> element, int declaredElements, int declaredDepth)
            implements Bounded<Optional<T>> {

        /**
         * {@inheritDoc}
         *
         * <p>One presence byte, and the value after it only when there is one.
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, present or absent
         * @throws NullPointerException     if the buffer or the optional is {@code null}
         * @throws IllegalArgumentException if the element codec refuses a value that is present
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Optional<T> value) {
            buffer.writeBoolean(value.isPresent());
            if (value.isPresent()) {
                this.element.encode(buffer, value.get());
            }
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read, or {@link Optional#empty()} when the presence byte says
         *         there is none
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), no presence byte is readable
         *                                    ({@code AC2004}), it is neither {@code 0} nor {@code 1}
         *                                    ({@code AC2010}), or the element codec refuses the value
         *                                    behind it
         */
        @Override
        public @NotNull Optional<T> decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("An optional");
            try {
                if (!buffer.readBoolean()) {
                    return Optional.empty();
                }
                return Optional.of(this.element.decode(buffer));
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * A union codec: an enum ordinal naming the case, and then the case's own encoding.
     *
     * @param discriminator    the enum whose constants name the cases
     * @param caseOf           which case a value belongs to
     * @param cases            the case for each constant, complete because the factory checked
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <T>              the type the union carries
     * @param <E>              the enum that names the cases
     */
    private record UnionCodec<T, E extends Enum<E>>(@NotNull Class<E> discriminator,
                                                    @NotNull Function<? super T, E> caseOf,
                                                    @NotNull Map<E, UnionCase<? extends T>> cases,
                                                    int declaredElements,
                                                    int declaredDepth) implements Bounded<T> {

        /**
         * Asks the classifier which case the value belongs to, writes that constant's ordinal and then
         * lets the case write the value.
         *
         * <p>A classifier that answers with nothing, or that names a case whose codec cannot carry the
         * value, is the calling application's mistake and is refused here naming both types - rather
         * than surfacing as a {@link ClassCastException} raised inside somebody else's codec.
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as a tag and then the case's own encoding
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the classifier names no case for the value, names one
         *                                  that cannot carry it, or the case's codec refuses it
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
            final E tag = this.caseOf.apply(value);
            if (tag == null) {
                throw new IllegalArgumentException("A union's classifier named no case for a "
                        + value.getClass().getName() + ", and every value has to belong to one.");
            }
            // Never absent: the factory refused a discriminator with a constant no case answered to.
            final UnionCase<? extends T> unionCase = this.cases.get(tag);
            buffer.writeEnum(tag);
            unionCase.encodeValue(buffer, value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value the tagged case read
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), the tag names no constant of the
         *                                    discriminator ({@code AC2006}), the tag is itself
         *                                    malformed ({@code AC2000}, {@code AC2001},
         *                                    {@code AC2004}), or the case's codec refuses the bytes
         *                                    behind it
         */
        @Override
        public @NotNull T decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A union");
            try {
                return this.cases.get(buffer.readEnum(this.discriminator)).codec().decode(buffer);
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * A record codec over two fields, written and read in the order they were given.
     *
     * @param first            the codec for the first field
     * @param firstField       how to reach the first field
     * @param second           the codec for the second field
     * @param secondField      how to reach the second field
     * @param constructor      how to build a value from the decoded fields
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <T>              the type of value
     * @param <F1>             the type of the first field
     * @param <F2>             the type of the second field
     */
    private record Record2Codec<T, F1, F2>(@NotNull Codec<F1> first,
                                           @NotNull Function<? super T, ? extends F1> firstField,
                                           @NotNull Codec<F2> second,
                                           @NotNull Function<? super T, ? extends F2> secondField,
                                           @NotNull BiFunction<? super F1, ? super F2, ? extends T> constructor,
                                           int declaredElements,
                                           int declaredDepth) implements Bounded<T> {

        /**
         * {@inheritDoc}
         *
         * <p>The two fields end to end, with nothing between them and no count anywhere: the shape is
         * fixed by the codec, so there is nothing to write a length of.
         *
         * @param buffer the buffer to write into
         * @param value  the value whose two fields are written
         * @throws NullPointerException     if the buffer or the value is {@code null}, or an accessor
         *                                  returns {@code null}
         * @throws IllegalArgumentException if a field's codec refuses the field it was handed
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
            this.first.encode(buffer, this.firstField.apply(value));
            this.second.encode(buffer, this.secondField.apply(value));
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value the constructor built from the two decoded fields
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), or a field's codec refuses the bytes it
         *                                    was given
         */
        @Override
        public @NotNull T decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A record of two fields");
            try {
                return this.constructor.apply(this.first.decode(buffer), this.second.decode(buffer));
            } finally {
                depth.level--;
            }
        }
    }

    /**
     * A record codec over three fields, written and read in the order they were given.
     *
     * @param first            the codec for the first field
     * @param firstField       how to reach the first field
     * @param second           the codec for the second field
     * @param secondField      how to reach the second field
     * @param third            the codec for the third field
     * @param thirdField       how to reach the third field
     * @param constructor      how to build a value from the decoded fields
     * @param declaredElements the largest number of elements one decode can yield
     * @param declaredDepth    how many composed decodes it puts on the stack at once
     * @param <T>              the type of value
     * @param <F1>             the type of the first field
     * @param <F2>             the type of the second field
     * @param <F3>             the type of the third field
     */
    private record Record3Codec<T, F1, F2, F3>(
            @NotNull Codec<F1> first,
            @NotNull Function<? super T, ? extends F1> firstField,
            @NotNull Codec<F2> second,
            @NotNull Function<? super T, ? extends F2> secondField,
            @NotNull Codec<F3> third,
            @NotNull Function<? super T, ? extends F3> thirdField,
            @NotNull Constructor3<? super F1, ? super F2, ? super F3, ? extends T> constructor,
            int declaredElements,
            int declaredDepth) implements Bounded<T> {

        /**
         * {@inheritDoc}
         *
         * <p>The three fields end to end, in the order they were given, with no count anywhere.
         *
         * @param buffer the buffer to write into
         * @param value  the value whose three fields are written
         * @throws NullPointerException     if the buffer or the value is {@code null}, or an accessor
         *                                  returns {@code null}
         * @throws IllegalArgumentException if a field's codec refuses the field it was handed
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
            this.first.encode(buffer, this.firstField.apply(value));
            this.second.encode(buffer, this.secondField.apply(value));
            this.third.encode(buffer, this.thirdField.apply(value));
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value the constructor built from the three decoded fields
         * @throws NullPointerException       if the buffer is {@code null}
         * @throws ProtocolViolationException if the decode is already
         *                                    {@link CodecCombinators#MAX_DECODE_DEPTH} levels deep
         *                                    ({@code AC2012}), or a field's codec refuses the bytes it
         *                                    was given
         */
        @Override
        public @NotNull T decode(final @NotNull PacketBuffer buffer) {
            final NestingDepth depth = enterNestedDecode("A record of three fields");
            try {
                return this.constructor.construct(this.first.decode(buffer), this.second.decode(buffer),
                        this.third.decode(buffer));
            } finally {
                depth.level--;
            }
        }
    }
}
