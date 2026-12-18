package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import org.jetbrains.annotations.NotNull;

/**
 * Turns one payload into one frame: a plain {@code VarInt} length of at most three bytes, followed by
 * exactly that many bytes of payload.
 *
 * <p>This is the write-side mirror of {@link FrameDecoder} and it reads the same grammar in the other
 * direction. A payload arrives as a {@link ByteBuf} whose readable bytes are the whole frame, and what
 * leaves is those bytes with their length in front of them. Nothing here knows what the payload means,
 * which packet it is or how it was built, and no codec is called from here.
 *
 * <h2>The limit is the same number the decoder was given</h2>
 *
 * <p>The largest frame this encoder will emit is a required constructor argument, and there is no
 * spelling of this encoder without one. That is not symmetry for its own sake: a frame is only worth
 * sending if the peer will accept it, and what the peer accepts is the maximum its own
 * {@link FrameDecoder} was built with - which is a required argument there too, has no default, and is
 * below the wire format's ceiling in every deployment that has thought about memory. An encoder that
 * framed everything the format can name would therefore hand the socket frames its own peer refuses,
 * on a write that reported success, and the first the sender would hear of it is the connection
 * closing. Refusing on the writer's side is the whole point, and it can only be done against the
 * number the reader was given.
 *
 * <p>{@link FrameDecoder#LARGEST_FRAME_LENGTH} is the ceiling the wire format itself imposes and the
 * most this constructor accepts. It is not a default, and passing it means only that this end has
 * decided to refuse nothing the format can spell.
 *
 * <h2>One buffer, sized before it is asked for</h2>
 *
 * <p>The length prefix is one, two or three bytes depending on the length it names, so the width has
 * to be known before the prefix is written. It is: a payload is a buffer and its readable count is
 * already there to be read, so the whole frame's size is arithmetic rather than a measurement. One
 * buffer of exactly that size is taken from the channel's allocator and both the prefix and the
 * payload go straight into it - the frame is never encoded into a scratch buffer and copied, and no
 * second {@link ByteBuf} is taken per frame.
 *
 * <p>The buffer is asked for with its maximum capacity equal to its initial capacity, so it cannot
 * grow. That is the point rather than a saving: a frame that needed one more byte than the size this
 * class computed would otherwise reallocate in silence, and the reallocation is invisible to the
 * channel's allocator because a buffer grows through its own array rather than through a fresh
 * allocation. Making it fail instead is what keeps "exactly one buffer, exactly this size" a fact
 * rather than an intention.
 *
 * <h2>What it refuses</h2>
 *
 * <p>A payload longer than the maximum this encoder was built with is refused with an
 * {@link IllegalArgumentException} naming the length and the limit. That is the calling application
 * handing the framework more bytes than this connection agreed to carry, which is the same mistake -
 * and therefore the same exception - that
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#writeVarInt(int)} refuses a too-large
 * value with. It is not a protocol violation, because no peer did anything, and it is not a definition
 * error, because a definition error surfaces when the protocol is built and this one depends on the
 * bytes in hand.
 *
 * <p>The refusal happens before the frame buffer is asked for, so a refused write allocates nothing at
 * all, and the payload is released before the exception leaves - a message this handler has accepted
 * is a message this handler owns, whether or not it becomes a frame.
 *
 * <p>The refusal fails the write's own {@link ChannelPromise}, and it does so as itself. A caller sees
 * it as the promise's failure cause rather than as something thrown out of {@code writeAndFlush},
 * because a pipeline turns an exception from an outbound handler into a failed promise; the throw
 * below is how it gets there and not how it arrives. That is the reason this class overrides
 * {@link #write} rather than extending {@link io.netty.handler.codec.MessageToByteEncoder}: that
 * superclass wraps anything thrown out of its encode in an
 * {@link io.netty.handler.codec.EncoderException} before the promise ever sees it, so a caller who
 * wanted to tell "my payload was too long" from any other failed write would have to unwrap a cause
 * and read what it found - which is the "tell the two error families apart by reading" this project
 * refuses, and which {@link FrameDecoder} refuses for the same reason on the read side. The other half
 * of the reason is that the superclass allocates its destination buffer outside the only block that
 * releases the message, so a refusal raised early enough to allocate nothing is also raised too early
 * to release the payload.
 *
 * <h2>Buffers</h2>
 *
 * <p>A payload written through this handler belongs to it from the moment it is accepted: it is
 * released once the frame has been built, released just the same when the frame is refused, and
 * released when the allocation of the frame itself fails. A caller that means to keep the bytes
 * retains them first, exactly as it would for any other write.
 *
 * <p>The frame is released too, whenever it is not handed downstream. The two releases are nested
 * rather than sequential, so that a payload whose release throws - which is what an application that
 * has already released it produces - cannot take the frame's release down with it.
 *
 * <p>Anything that is not a {@link ByteBuf} is passed on untouched to the next outbound handler,
 * neither framed nor released, because it was never this handler's to own.
 *
 * <h2>Thread safety</h2>
 *
 * <p>One instance per connection, and never shared. This class holds only its maximum, which never
 * changes, and a shared instance would work, but {@code @Sharable} is a promise about every later
 * version of it rather than about this one: it is cheap to add when something asks for it and breaking
 * to take back. Every call arrives on its connection's own event loop, so nothing here is coordinated
 * and nothing here may be.
 *
 * {@snippet lang=java :
 * // One instance per connection, and the same maximum at both ends of the same grammar. Each
 * // handler sits at its own named constant, never at a literal, so it can be addressed afterward.
 * int maxFrameLength = 64 * 1024;
 * channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(maxFrameLength));
 * channel.pipeline().addLast(PipelineSlots.FRAME_ENCODER, new FrameEncoder(maxFrameLength));
 *
 * // Write a payload and the frame is built around it. The buffer belongs to the pipeline afterwards.
 * ByteBuf payload = channel.alloc().buffer();
 * payload.writeBytes(bytes);
 * channel.writeAndFlush(payload);
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.PipelineSlots#FRAME_ENCODER
 * @since 0.1.0
 */
public final class FrameEncoder extends ChannelOutboundHandlerAdapter {

    /**
     * The shortest payload whose length needs a second prefix byte, because seven bits carry
     * {@code 127}.
     */
    private static final int SMALLEST_TWO_BYTE_LENGTH = 128;

    /**
     * The shortest payload whose length needs a third prefix byte, because fourteen bits carry
     * {@code 16383}.
     */
    private static final int SMALLEST_THREE_BYTE_LENGTH = 16_384;

    /**
     * The largest payload this connection frames, in bytes, checked against the payload before
     * anything is allocated to hold a frame around it.
     */
    // What this connection sent before encryption began, or the disabled record for a protocol that
    // never asks for it. The outbound half of what the decoder feeds inbound.
    private final PrologueRecord prologue;

    private final int maxFrameLength;

    /**
     * Creates an encoder that refuses to frame any payload longer than the given maximum.
     *
     * @param maxFrameLength the largest payload this connection will send, in bytes, from {@code 1}
     *                       through {@link FrameDecoder#LARGEST_FRAME_LENGTH}, and normally the same
     *                       number the peer's {@link FrameDecoder} was built with
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than any
     *                                  length {@link FrameDecoder#LARGEST_FRAME_LENGTH} this wire
     *                                  format can spell
     */
    public FrameEncoder(final int maxFrameLength) {
        this(maxFrameLength, PrologueRecord.disabled());
    }

    /**
     * Builds an encoder that also records what leaves before encryption begins.
     *
     * @param maxFrameLength the bound on one write
     * @param prologue       the record to feed, or {@link PrologueRecord#disabled()} for a protocol
     *                       that never encrypts anything
     * @throws NullPointerException     if the record is {@code null}
     * @throws IllegalArgumentException if the bound is outside what a frame length can spell
     */
    public FrameEncoder(final int maxFrameLength, final @NotNull PrologueRecord prologue) {
        this.prologue = java.util.Objects.requireNonNull(prologue, "prologue");
        if (maxFrameLength <= 0) {
            throw new IllegalArgumentException("A frame limit is the bound on what one write may put on the wire "
                    + "and must be greater than zero, but was " + maxFrameLength + ".");
        }
        if (maxFrameLength > FrameDecoder.LARGEST_FRAME_LENGTH) {
            throw new IllegalArgumentException("A frame length is a three-byte VarInt and spans at most "
                    + FrameDecoder.LARGEST_FRAME_LENGTH + " bytes, so a limit of " + maxFrameLength
                    + " is above every length this wire format can spell.");
        }
        this.maxFrameLength = maxFrameLength;
    }

    /**
     * Frames one payload into one exactly-sized buffer and passes it on.
     *
     * <p>A message that is not a {@link ByteBuf} is forwarded as it stands: this handler frames
     * payloads and claims nothing else.
     *
     * <p>The exception below reaches the application as the write promise's failure cause. A pipeline
     * catches what an outbound handler throws and fails the promise with it, so a caller reads it from
     * the future rather than from a {@code try} around the write.
     *
     * @param ctx     the context of this encoder's own connection, never handed outside the framework
     * @param msg     the payload to frame, owned by this handler once it is accepted
     * @param promise the promise for this write, failed as itself if the payload cannot be framed
     * @throws IllegalArgumentException if the payload is longer than the maximum this encoder was
     *                                  built with and therefore longer than one frame can carry
     */
    @Override
    public void write(final @NotNull ChannelHandlerContext ctx,
                      final @NotNull Object msg,
                      final @NotNull ChannelPromise promise) {
        if (!(msg instanceof final ByteBuf payload)) {
            ctx.write(msg, promise);
            return;
        }

        final int length = payload.readableBytes();
        if (length > this.maxFrameLength) {
            payload.release();
            throw new IllegalArgumentException("A frame carries at most " + this.maxFrameLength
                    + " bytes on this connection, so a payload of " + length
                    + " bytes is more than one frame can carry.");
        }

        final int capacity = prefixWidth(length) + length;
        ByteBuf frame = null;
        try {
            // Nested rather than sequential, and the allocation is inside: an allocator that throws -
            // a pooled one out of direct memory is the realistic way - must not walk past the release
            // of a payload this handler already owns, and a payload whose own release throws must not
            // walk past the release of the frame.
            try {
                frame = ctx.alloc().ioBuffer(capacity, capacity);
                // Wrapped rather than open-coded so that the canonical spelling of a length has one
                // writer, which is the same one the decoder's canonicity rule was written against. A
                // view is sixteen bytes, and whether it is allocated at all is C2's decision about
                // inlining the VarInt call into this method: the read side of the same view was
                // measured both ways in aether-connex-api's PacketBufferViewCostTest, and what
                // decides which way it goes is how readily the VarInt call inlines rather than
                // anything this class can write.
                PacketBuffer.wrapping(frame).writeVarInt(length);
                // Before the copy and off the payload rather than off the frame: the record covers
                // payloads, so that what this end digests is the same thing the other end's decoder
                // digests rather than this framework's own length prefix.
                this.prologue.add(payload);
                frame.writeBytes(payload, payload.readerIndex(), length);
            } finally {
                payload.release();
            }
            ctx.write(frame, promise);
            frame = null;
        } finally {
            if (frame != null) {
                frame.release();
            }
        }
    }

    /**
     * Returns how many bytes the canonical {@code VarInt} spelling of the given length occupies.
     *
     * <p>Called only for a length already known to fit three bytes, so three is the last answer.
     *
     * @param length the payload length the prefix will name, from {@code 0} through
     *               {@link FrameDecoder#LARGEST_FRAME_LENGTH}
     * @return one, two or three
     */
    private static int prefixWidth(final int length) {
        if (length < SMALLEST_TWO_BYTE_LENGTH) {
            return 1;
        }
        if (length < SMALLEST_THREE_BYTE_LENGTH) {
            return 2;
        }
        return 3;
    }
}
