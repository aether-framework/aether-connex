package de.splatgames.aether.connex.compression;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdException;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * Compression that turns on at a threshold, and the refusals that make a declared length safe to
 * believe.
 *
 * <p>One payload goes in and one payload comes out, in both directions. What travels between the two
 * ends is a plain {@code VarInt} followed by the bytes it describes: the value {@code 0} means the
 * bytes behind it are the payload itself, and any other value is the number of bytes the Zstandard
 * payload behind it decompresses to. A packet shorter than the threshold is not compressed, because
 * compressing forty bytes costs more than it saves, and it says so by naming {@code 0} rather than by
 * looking small.
 *
 * <h2>The declared length is attacker-controlled input</h2>
 *
 * <p>A compressed frame names how large it becomes, and that number is what a destination buffer is
 * sized from. Two kilobytes of Zstandard can name two megabytes and hold sixty-four of them, which is
 * why every check below is about the declared length rather than about the bytes that arrived:
 *
 * <ul>
 *   <li>{@code AC3000} - the declared length is above the ceiling this stage was built with. The
 *       comparison happens before any destination exists: the array the payload decompresses into is
 *       created after this check and is sized to the number this check accepted, never to a size read
 *       out of the payload's own header. A frame naming two megabytes on a connection that accepts
 *       sixty-four kilobytes therefore costs the bytes it arrived in and nothing more.</li>
 *   <li>{@code AC3001} - the payload decompressed to a different number of bytes than it declared,
 *       in either direction. The count is compared here rather than left to the compression library,
 *       which raises an error for a payload that outgrows its destination and returns quietly with a
 *       shorter result for one that falls short of it.</li>
 *   <li>{@code AC3002} - a frame's spelling does not match whether its packet is at or above the
 *       threshold, in either direction: a frame marked compressed whose declared length is below the
 *       threshold, or a frame marked uncompressed whose carried length is at or above it. Below the
 *       threshold a payload has exactly one spelling and above it a payload has the other one, and
 *       either arriving in the spelling the grammar does not assign it would give that packet two.</li>
 *   <li>{@code AC3003} - the payload is not something Zstandard can read at all: corrupt, truncated,
 *       carrying no content behind a frame that declared some, or never compressed to begin with.</li>
 * </ul>
 *
 * <p>The length prefix itself is read as this framework reads every other one, so a prefix that runs
 * past a fourth byte, spells its value in more bytes than it needs, or is not there at all is refused
 * with {@code AC2000}, {@code AC2001} or {@code AC2004} before any of the above is reached.
 *
 * <p>Both limits are required constructor arguments and neither has a default. They are the same two
 * numbers the peer's own stage was built with: a threshold both ends agree on is what makes
 * {@code AC3002} mean anything, and a ceiling this end chooses is what bounds the memory a peer can
 * ask for. Nothing here consults a limit of the compression library's own, because a limit that
 * belongs to a codec is a limit that is enforced in some of the places it matters.
 *
 * <p>What this stage does not do is close anything. A refusal is a
 * {@link ProtocolViolationException}, which is what ends a connection wherever this stage is driven
 * from, and raising one is the whole of what this layer owes.
 *
 * <h2>Buffers</h2>
 *
 * <p>A buffer handed to either method belongs to this stage from that moment: it is released when it
 * has been transformed, released when it is refused, and released when the refusal came from the
 * compression library. A caller that means to keep the bytes retains them first. What comes back is a
 * new buffer the caller owns, with two exceptions: an uncompressed frame is passed through without a
 * copy, so the buffer it arrived in stays alive as a retained slice until that slice is released; and
 * an uncompressed frame carrying nothing at all comes back as {@link Unpooled#EMPTY_BUFFER}, a shared
 * buffer this stage does not own and whose {@code release()} is a no-op that returns {@code false}
 * rather than a signal that something was freed.
 *
 * <p>Neither direction holds a native compression context between calls, so there is nothing here to
 * close and nothing to leak. One context is created and destroyed inside each call instead, which is
 * a cost per packet rather than a resource with a lifetime; a stage that keeps one is an optimization
 * with an ownership question attached, and this one does not answer it yet.
 *
 * <h2>Thread safety</h2>
 *
 * <p>One instance per connection, and never shared. This class holds only its two limits, which never
 * change, so a shared instance would work - but every call arrives on its connection's own event loop,
 * nothing here is coordinated, and nothing here may be.
 *
 * {@snippet lang=java :
 * // The same two numbers at both ends of the same grammar: compress at 256 bytes and up, and never
 * // hold more than 64 KiB of packet for one frame.
 * CompressionStage stage = new CompressionStage(256, 64 * 1024);
 *
 * // Outbound: a packet's bytes become a frame body. The payload belongs to the stage afterwards.
 * ByteBuf body = stage.compress(payload);
 *
 * // Inbound: the frame body becomes the packet's bytes again, or the peer hears about it.
 * try {
 *     ByteBuf packet = stage.decompress(body);
 *     try {
 *         dispatch(packet);
 *     } finally {
 *         packet.release();
 *     }
 * } catch (ProtocolViolationException violation) {
 *     close(violation);
 * }
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.diagnostic.Diagnostics#UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT
 * @since 0.1.0
 */
public final class CompressionStage {

    /**
     * The largest byte length the length-prefixed framing grammar this whole framework shares can
     * carry at all: a plain {@code VarInt} is at most three bytes, and three bytes span at most this
     * many values. Every frame this stage produces travels inside one more length prefix of that same
     * shape, laid down by the layer beneath this one, so this stage's own output has to fit inside it
     * too.
     */
    private static final int WIRE_FRAME_LENGTH_CEILING = 2_097_151;

    /**
     * The largest length this stage's ceiling may be configured to.
     *
     * <p>Naming {@link #WIRE_FRAME_LENGTH_CEILING} itself here would be a mistake rather than a
     * generous limit: that number is the most a plain {@code VarInt} can spell, but a payload at the
     * threshold or above does not travel as itself, it travels as {@code Zstd.compressBound(length)}
     * bytes behind a prefix of its own, and Zstandard's worst case is never smaller than the input -
     * an incompressible packet costs roughly one extra byte per two hundred and fifty-six of input
     * plus a fixed per-block and frame overhead. A ceiling of {@link #WIRE_FRAME_LENGTH_CEILING} paired
     * with an incompressible packet of that size therefore compresses into a frame wider than the very
     * grammar that has to carry it - measured at sixty bytes over, for a repetitive-but-incompressible
     * packet of exactly {@code 2_097_151} bytes compressed at this stage's fixed level.
     *
     * <p>This value is instead the largest length {@code L} for which
     * {@code prefixWidth(L) + Zstd.compressBound(L)} still fits within
     * {@link #WIRE_FRAME_LENGTH_CEILING}, found once at class initialization by searching against the
     * Zstandard binding this module was actually built with, rather than a number carried over from its
     * formula by hand and left to drift the next time that formula changes. Measured against Zstandard
     * {@code 1.5.7-16}: {@code 2_088_988} bytes.
     */
    public static final int LARGEST_UNCOMPRESSED_LENGTH = computeLargestUncompressedLength();

    /**
     * The declared length that means "the bytes behind this are the payload".
     *
     * <p>Zero is free for it: a compressed frame declares at least the threshold, and the threshold is
     * at least one, so no compressed frame can name this value.
     */
    private static final int UNCOMPRESSED = 0;

    /**
     * The Zstandard level everything above the threshold is compressed at.
     *
     * <p>Three is the library's own default, and it is fixed here rather than configurable because a
     * level is a trade between this end's processor and this end's bandwidth that nothing on the wire
     * depends on - a peer reads a frame the same way whatever level produced it.
     */
    private static final int COMPRESSION_LEVEL = 3;

    /**
     * The payload length at which compression begins, in bytes, greater than zero.
     */
    private final int threshold;

    /**
     * The largest packet this connection will hold, in bytes, checked against the declared length
     * before anything is allocated on the strength of it.
     */
    private final int maxUncompressedLength;

    /**
     * Creates a stage that compresses at the given threshold and holds nothing larger than the given
     * ceiling.
     *
     * <p>Both numbers belong to the connection rather than to this class, and both ends of it are
     * built with the same pair: a peer compressing at a lower threshold has its frames refused with
     * {@code AC3002}, and a peer sending packets above this ceiling has them refused with
     * {@code AC3000}.
     *
     * @param threshold             the payload length at which compression begins, in bytes, from
     *                              {@code 1} through the ceiling; a payload shorter than this travels
     *                              uncompressed
     * @param maxUncompressedLength the largest packet this connection will accept, in bytes, from the
     *                              threshold through {@link #LARGEST_UNCOMPRESSED_LENGTH}
     * @throws IllegalArgumentException if the threshold is not greater than zero, if the ceiling is
     *                                  below the threshold, or if the ceiling is larger than
     *                                  {@link #LARGEST_UNCOMPRESSED_LENGTH}
     */
    public CompressionStage(final int threshold, final int maxUncompressedLength) {
        if (threshold <= 0) {
            throw new IllegalArgumentException("A threshold is the length at which compression begins and must be "
                    + "greater than zero, because a length of zero is what an uncompressed frame declares, but was "
                    + threshold + ".");
        }
        if (maxUncompressedLength > LARGEST_UNCOMPRESSED_LENGTH) {
            throw new IllegalArgumentException("A ceiling of " + maxUncompressedLength + " is above "
                    + LARGEST_UNCOMPRESSED_LENGTH + ", the largest length an incompressible packet can be and still "
                    + "compress into a frame this framework's own framing grammar can carry.");
        }
        if (maxUncompressedLength < threshold) {
            throw new IllegalArgumentException("A ceiling of " + maxUncompressedLength + " bytes is below the "
                    + "threshold of " + threshold + ", which would refuse every frame that is compressed and every "
                    + "frame that is not.");
        }
        this.threshold = threshold;
        this.maxUncompressedLength = maxUncompressedLength;
    }

    /**
     * Turns a packet's bytes into a frame body, compressing them if there are enough of them to be
     * worth it.
     *
     * <p>A payload at or above the threshold is compressed and the frame names its uncompressed
     * length. A payload below the threshold is copied behind a {@code 0}, which is cheap precisely
     * because the threshold is what makes it short. Either way the frame this method returns is
     * exactly as large as the bytes it carries - a compressed payload is worked out into a
     * destination sized to Zstandard's own worst case and copied down to its actual size before this
     * method returns, so nothing larger than the frame itself is kept alive behind it, in an outbound
     * queue or anywhere else.
     *
     * @param payload the packet's bytes, whose readable region is the whole payload; owned by this
     *                stage from the moment it is passed, and released before this method returns or
     *                throws
     * @return the frame body, owned by the caller
     * @throws NullPointerException     if the payload is {@code null}
     * @throws IllegalArgumentException if the payload holds more bytes than the ceiling this stage was
     *                                  built with, which is this application handing the framework
     *                                  more than the connection agreed to carry rather than anything a
     *                                  peer did
     */
    public @NotNull ByteBuf compress(final @NotNull ByteBuf payload) {
        Objects.requireNonNull(payload, "payload");
        try {
            final int length = payload.readableBytes();
            if (length > this.maxUncompressedLength) {
                throw new IllegalArgumentException("A payload of " + length + " bytes is longer than the "
                        + this.maxUncompressedLength + " bytes this connection carries in one packet.");
            }
            if (length < this.threshold) {
                return verbatimFrame(payload, length);
            }
            return compressedFrame(payload, length);
        } finally {
            payload.release();
        }
    }

    /**
     * Turns a frame body back into a packet's bytes, refusing everything the declared length cannot be
     * trusted for.
     *
     * <p>The order of what happens here is the substance of it. The declared length is read first;
     * a frame that declares {@code 0} is passed through without a copy; otherwise the declared length
     * is compared against the ceiling and then against the threshold, and only after both have been
     * passed is an array created - sized to the declared length, never to the size the payload's own
     * header claims. What the payload actually produced is counted afterwards and compared against
     * what was declared, because the compression library reports only the direction where the payload
     * outgrows its destination.
     *
     * @param frame the frame body, whose readable region is the length prefix and the payload behind
     *              it; owned by this stage from the moment it is passed, and released before this
     *              method returns or throws
     * @return the packet's bytes: a new buffer, a retained slice of {@code frame} for an uncompressed
     *         packet, or {@link Unpooled#EMPTY_BUFFER} for an uncompressed packet that carried nothing
     * @throws NullPointerException       if the frame is {@code null}
     * @throws ProtocolViolationException if the declared or carried length is above this stage's
     *                                    ceiling ({@code AC3000}), the payload decompressed to a
     *                                    different length than it declared ({@code AC3001}), the
     *                                    frame's spelling does not match whether its packet is at or
     *                                    above the threshold ({@code AC3002}), the payload is not a
     *                                    Zstandard payload at all ({@code AC3003}), or the length
     *                                    prefix is itself malformed or missing ({@code AC2000},
     *                                    {@code AC2001}, {@code AC2004})
     */
    public @NotNull ByteBuf decompress(final @NotNull ByteBuf frame) {
        Objects.requireNonNull(frame, "frame");
        try {
            final int declaredLength = PacketBuffer.wrapping(frame).readVarInt();
            if (declaredLength == UNCOMPRESSED) {
                final int carried = frame.readableBytes();
                requireWithinCeiling(carried, "carrying");
                requireCanonicalSpelling(false, carried);
                return carried == 0 ? Unpooled.EMPTY_BUFFER : frame.readRetainedSlice(carried);
            }

            requireWithinCeiling(declaredLength, "declaring");
            requireCanonicalSpelling(true, declaredLength);
            return Unpooled.wrappedBuffer(inflate(frame, declaredLength));
        } finally {
            frame.release();
        }
    }

    /**
     * Refuses a length above this stage's ceiling, and is the one place {@code AC3000} is reported.
     *
     * <p>Both branches of the grammar reach it, because both arrive at a number of packet bytes this
     * connection would have to hold: one that a compressed frame declared, and one that an
     * uncompressed frame simply carries.
     *
     * @param length          the number of packet bytes the frame amounts to
     * @param howItWasLearned the participle describing how the frame produced that number, either
     *                        {@code declaring} or {@code carrying}, read into the message
     * @throws ProtocolViolationException if the length is above the ceiling ({@code AC3000})
     */
    private void requireWithinCeiling(final int length, final @NotNull String howItWasLearned) {
        if (length <= this.maxUncompressedLength) {
            return;
        }
        throw new ProtocolViolationException(Diagnostics.UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT,
                "The peer sent a frame " + howItWasLearned + " " + length
                        + " bytes of packet, and this connection accepts " + this.maxUncompressedLength
                        + " at most.");
    }

    /**
     * Refuses a frame whose spelling does not match whether its packet is at or above the threshold,
     * and is the one place {@code AC3002} is reported, for either direction of the mismatch.
     *
     * <p>Below the threshold a packet travels uncompressed and says so; at or above it a packet is
     * compressed and names its uncompressed length. Both directions arrive here with a number of
     * packet bytes already established - one a compressed frame declared, one an uncompressed frame
     * simply carries - and whichever spelling that number does not belong to is refused the same way.
     *
     * @param compressed whether the frame this check is looking at was marked compressed
     * @param length     the number of packet bytes the frame amounts to
     * @throws ProtocolViolationException if the frame's spelling does not match its length
     *                                    ({@code AC3002})
     */
    private void requireCanonicalSpelling(final boolean compressed, final int length) {
        if (compressed == (length >= this.threshold)) {
            return;
        }
        final String description = compressed
                ? "compressed a frame declaring " + length + " bytes"
                : "sent a frame carrying " + length + " bytes uncompressed";
        throw new ProtocolViolationException(Diagnostics.COMPRESSED_BELOW_THRESHOLD,
                "The peer " + description + ", and this connection compresses from " + this.threshold
                        + " bytes upwards, so that packet has one spelling and this is not it.");
    }

    /**
     * Decompresses a frame's payload into an array sized to the length the frame declared, and counts
     * what actually came out.
     *
     * <p>The array is created here, after both of {@link #decompress}'s checks on the declared length
     * and never before them, and the compression library is given its exact size as the destination's
     * capacity. That is what makes a payload's own idea of how large it is worth nothing: a bomb
     * naming sixty-four megabytes fills this array, finds no more room and is refused, having cost the
     * declared length rather than its own.
     *
     * <p>A frame carrying no payload behind its declared length is refused before that array exists at
     * all, because there is nothing for the declared length itself to say - the same reason a
     * declared length is checked against the ceiling before an allocation, applied to the one input
     * this method can look at for free.
     *
     * @param frame          the frame, positioned at the first byte of the compressed payload
     * @param declaredLength the length the frame declared, already within the ceiling
     * @return the packet's bytes, exactly {@code declaredLength} of them
     * @throws ProtocolViolationException if the frame carries no payload, the payload decompresses to
     *                                    a different length than it declared or to nothing at all
     *                                    ({@code AC3001} for the length mismatch, {@code AC3003} for
     *                                    the rest), or is not a Zstandard payload ({@code AC3003})
     */
    private byte @NotNull [] inflate(final @NotNull ByteBuf frame, final int declaredLength) {
        if (frame.readableBytes() == 0) {
            throw malformedPayload("declared " + declaredLength + " bytes but sent no payload behind them", null);
        }
        final byte[] packet = new byte[declaredLength];
        final int produced;
        try {
            produced = inflateInto(packet, frame);
        } catch (final ZstdException failure) {
            if (failure.getErrorCode() == Zstd.errDstSizeTooSmall()) {
                throw decompressedLengthMismatch(declaredLength, "more than that", failure);
            }
            throw malformedPayload("sent " + frame.readableBytes() + " bytes that are not a Zstandard payload",
                    failure);
        }
        if (produced == 0) {
            throw malformedPayload("declared " + declaredLength + " bytes and sent a payload that decompresses to "
                    + "nothing", null);
        }
        if (produced != declaredLength) {
            throw decompressedLengthMismatch(declaredLength, String.valueOf(produced), null);
        }
        return packet;
    }

    /**
     * Builds the one message shape a decompressed-length mismatch is reported with, and is the one
     * place {@code AC3001} is constructed, for either direction of the mismatch.
     *
     * @param declaredLength the length the frame declared
     * @param actual         how the actual byte count is described: a number, or a phrase for the
     *                       direction the library reports only as an error rather than as a count
     * @param cause          the library's own failure, when the mismatch was learned from one, or
     *                       {@code null} when it was learned by counting
     * @return the violation, not yet thrown
     */
    private static @NotNull ProtocolViolationException decompressedLengthMismatch(final int declaredLength,
                                                                                   final @NotNull String actual,
                                                                                   final @Nullable Throwable cause) {
        final String message = "The peer declared " + declaredLength + " bytes and sent a payload that decompresses "
                + "to " + actual + ".";
        return cause == null
                ? new ProtocolViolationException(Diagnostics.DECOMPRESSED_LENGTH_MISMATCH, message)
                : new ProtocolViolationException(Diagnostics.DECOMPRESSED_LENGTH_MISMATCH, message, cause);
    }

    /**
     * Builds the one message shape a malformed compressed payload is reported with, and is the one
     * place {@code AC3003} is constructed.
     *
     * @param reason a phrase completing "The peer marked a frame compressed and ..."
     * @param cause  the library's own failure, when there was one, or {@code null} when the payload
     *               decompressed without complaint into something this stage refuses anyway
     * @return the violation, not yet thrown
     */
    private static @NotNull ProtocolViolationException malformedPayload(final @NotNull String reason,
                                                                         final @Nullable Throwable cause) {
        final String message = "The peer marked a frame compressed and " + reason + ".";
        return cause == null
                ? new ProtocolViolationException(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED, message)
                : new ProtocolViolationException(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED, message, cause);
    }

    /**
     * Hands the compressed bytes to the library the cheapest way the buffer allows.
     *
     * <p>What is read where it lies is everything backed by an array, and everything that is a direct
     * buffer with exactly one {@code ByteBuffer} view behind it - which a read-only wrapper of one
     * direct buffer is, because it forwards {@code isDirect()} and {@code nioBufferCount()} to what it
     * wraps rather than hiding either, and which a composite buffer is too whenever its components
     * still collapse to one such view. What is copied once is only what is neither: a buffer genuinely
     * spread over more than one backing view, and a read-only wrapper of a heap buffer, which hides
     * its array without offering a direct view in its place. Either of those is already in memory and
     * bounded by the frame that carried it, so the copy is a cost rather than an exposure.
     *
     * @param packet the destination, whose length is the capacity the library is given
     * @param frame  the frame, positioned at the first byte of the compressed payload
     * @return the number of bytes the payload produced
     */
    private static int inflateInto(final byte @NotNull [] packet, final @NotNull ByteBuf frame) {
        final int length = frame.readableBytes();
        if (frame.hasArray()) {
            return (int) Zstd.decompressByteArray(packet, 0, packet.length,
                    frame.array(), frame.arrayOffset() + frame.readerIndex(), length);
        }
        if (frame.isDirect() && frame.nioBufferCount() == 1) {
            // The internal view rather than a fresh one: nioBuffer duplicates, which is an object
            // per packet on the decode path, and the library only reads through what it is handed.
            return Zstd.decompress(packet, frame.internalNioBuffer(frame.readerIndex(), length));
        }
        final byte[] compressed = new byte[length];
        frame.getBytes(frame.readerIndex(), compressed);
        return (int) Zstd.decompressByteArray(packet, 0, packet.length, compressed, 0, length);
    }

    /**
     * Builds the frame for a payload that is not worth compressing: a {@code 0} and the bytes behind
     * it.
     *
     * @param payload the packet's bytes
     * @param length  how many of them there are, below the threshold
     * @return the frame body, owned by the caller
     */
    private static @NotNull ByteBuf verbatimFrame(final @NotNull ByteBuf payload, final int length) {
        final byte[] framed = new byte[1 + length];
        payload.getBytes(payload.readerIndex(), framed, 1, length);
        return Unpooled.wrappedBuffer(framed);
    }

    /**
     * Builds the frame for a payload worth compressing: its uncompressed length and the Zstandard
     * payload behind it.
     *
     * <p>The prefix is one, two or three bytes wide depending on the length it names, and the length is
     * known before anything is written, so the destination is built as one array sized to Zstandard's
     * own worst case, prefix included, and written into once. That array is not what this method
     * returns, though: it is sized to the worst case rather than to what this payload actually
     * produced, so it is copied down to its real size before this method returns - a payload that
     * barely reaches the threshold has this cost every time and a payload that compresses tenfold
     * pays it once for a buffer that otherwise outlives the frame it was building.
     *
     * @param payload the packet's bytes
     * @param length  how many of them there are, at or above the threshold
     * @return the frame body, owned by the caller, exactly as large as it needs to be
     */
    private static @NotNull ByteBuf compressedFrame(final @NotNull ByteBuf payload, final int length) {
        final int prefix = prefixWidth(length);
        final byte[] worstCase = new byte[prefix + (int) Zstd.compressBound(length)];
        final ByteBuf scratch = Unpooled.wrappedBuffer(worstCase).clear();
        PacketBuffer.wrapping(scratch).writeVarInt(length);
        final int compressedSize = deflateInto(worstCase, prefix, payload, length);
        scratch.release();

        final int frameSize = prefix + compressedSize;
        final byte[] exact = frameSize == worstCase.length ? worstCase : Arrays.copyOf(worstCase, frameSize);
        return Unpooled.wrappedBuffer(exact);
    }

    /**
     * Compresses a payload into the room behind a frame's prefix.
     *
     * <p>A payload backed by an array is read where it lies, and anything else is copied once: the
     * library has no call taking a direct source and an array destination, and a frame this class is
     * building is an array because its prefix was written into one.
     *
     * <p>The destination is exactly {@code Zstd.compressBound(length)} bytes behind the prefix, which
     * is the library's own guarantee of enough room for any input at this length - so the catch below
     * is defensive rather than a documented outcome: nothing in this class can produce a payload,
     * level or length that makes the library refuse a destination sized to its own worst case, and no
     * test in this module claims otherwise. It stays because a defensive translation costs nothing and
     * a library that ever changed that guarantee would otherwise let a {@link ZstdException} - neither
     * of this framework's two error families - escape from a call this application makes on its own
     * behalf.
     *
     * @param framed  the frame's array, sized to the prefix plus Zstandard's own worst-case bound
     * @param prefix  how many bytes of it the prefix took
     * @param payload the packet's bytes
     * @param length  how many of them there are
     * @return the number of bytes the compressed payload occupies behind the prefix
     */
    private static int deflateInto(final byte @NotNull [] framed,
                                   final int prefix,
                                   final @NotNull ByteBuf payload,
                                   final int length) {
        try {
            if (payload.hasArray()) {
                return (int) Zstd.compressByteArray(framed, prefix, framed.length - prefix,
                        payload.array(), payload.arrayOffset() + payload.readerIndex(), length, COMPRESSION_LEVEL);
            }
            final byte[] plain = new byte[length];
            payload.getBytes(payload.readerIndex(), plain);
            return (int) Zstd.compressByteArray(framed, prefix, framed.length - prefix,
                    plain, 0, length, COMPRESSION_LEVEL);
        } catch (final ZstdException failure) {
            throw new IllegalStateException("Zstandard refused to compress " + length
                    + " bytes into a destination sized to its own compression bound.", failure);
        }
    }

    /**
     * Returns how many bytes a plain {@code VarInt} spells the given length in.
     *
     * <p>The frame is written into one array, so its size has to be arithmetic rather than a
     * measurement taken after the prefix was written somewhere else.
     *
     * @param length the length the prefix will name, from {@code 1} through
     *               {@link #WIRE_FRAME_LENGTH_CEILING}
     * @return {@code 1}, {@code 2} or {@code 3}
     */
    private static int prefixWidth(final int length) {
        if (length < 1 << 7) {
            return 1;
        }
        if (length < 1 << 14) {
            return 2;
        }
        return 3;
    }

    /**
     * Searches for {@link #LARGEST_UNCOMPRESSED_LENGTH}, once, at class initialization.
     *
     * <p>Both terms of {@code prefixWidth(length) + Zstd.compressBound(length)} are non-decreasing in
     * {@code length}, so the largest length that still fits within
     * {@link #WIRE_FRAME_LENGTH_CEILING} is found by binary search rather than by walking every value
     * up to it - twenty-one calls into the library instead of two million.
     *
     * @return the largest length an incompressible packet can be and still compress into a frame this
     *         framework's own framing grammar can carry
     */
    private static int computeLargestUncompressedLength() {
        int low = 1;
        int high = WIRE_FRAME_LENGTH_CEILING;
        int largest = 0;
        while (low <= high) {
            final int mid = low + (high - low) / 2;
            if (prefixWidth(mid) + Zstd.compressBound(mid) <= WIRE_FRAME_LENGTH_CEILING) {
                largest = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return largest;
    }
}
