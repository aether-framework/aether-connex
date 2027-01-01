package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Cuts a stream of bytes into frames: a plain {@code VarInt} length of at most three bytes, followed
 * by exactly that many bytes of payload.
 *
 * <p>This is the first thing a peer's bytes reach, and everything above it is written as though a
 * frame arrives whole because this class is what makes that true. It hands the payload downstream and
 * nothing else: what the payload means, which packet it is and how it decodes belongs to the layer
 * above, and no codec is called from here.
 *
 * <h2>The limit is the whole point</h2>
 *
 * <p>The length prefix is attacker-controlled input that decides how many bytes this connection will
 * hold before it has anything to show for them, so the maximum is a required constructor argument and
 * there is no spelling of this decoder without one. A declared length above it is refused the moment
 * it has been read, before a byte of payload has been waited for and before anything has been
 * allocated to hold one.
 *
 * <p>The maximum bounds a frame, and a connection that waits for the rest of one costs about twice
 * it. Bytes that have arrived but do not yet make a frame wait in the cumulation buffer
 * {@link ByteToMessageDecoder} keeps, and that buffer grows by doubling while a frame arrives, to at
 * most about twice the maximum. After every read, bytes left waiting in a buffer much larger than they
 * need - the first bytes of a frame at the end of a large read, or one byte after a frame that filled
 * the maximum - are moved into a buffer of about their own size and the large one is handed back, so a
 * few waiting bytes keep a buffer of their own size, however large the read was that brought them. The
 * exact bound after a read is twice the waiting bytes plus {@link #SPARE_CAPACITY}. Budget two times
 * the maximum for every connection, not one.
 *
 * <p>{@link #LARGEST_FRAME_LENGTH} is the ceiling the wire format itself imposes, and it is the most a
 * caller may ask for. It is not a default: four million bytes per idle connection is a limit only in
 * the sense that it is finite.
 *
 * <h2>What a peer can provoke, and what it costs</h2>
 *
 * <p>Three refusals are terminal, and each of them ends the connection:
 *
 * <ul>
 *   <li>{@code AC2000} - the length prefix did not end within three bytes. The fourth byte is never
 *       read: three bytes with the continuation bit set are already a violation.</li>
 *   <li>{@code AC2001} - the length prefix spelled its value in more bytes than the value needs, so
 *       one frame length would have had several encodings.</li>
 *   <li>{@code AC2011} - the length is larger than the maximum this decoder was built with.</li>
 * </ul>
 *
 * <p>A terminal refusal does not resynchronise. A peer that has just been told its frame is malformed
 * has no standing to say where the next one begins, so this decoder interprets nothing further and
 * delivers nothing further: the bytes it was holding are discarded on the spot, the connection stops
 * reading, and the channel is closed. Everything that still arrives is discarded as it arrives.
 * Closing is done here rather than left to the pipeline because nothing in Netty does it: an exception
 * thrown out of a decoder is wrapped and reported, and the channel is auto-closed only at end of
 * stream, on an {@link java.io.IOException} or on an {@link OutOfMemoryError}.
 *
 * <p>A read that fails while it is being taken in ends the connection the same way, without a code:
 * a cumulation buffer that cannot be grown has lost the bytes of that read, and the stream behind
 * them has lost its place just as surely as after a malformed length. Netty's own close on an
 * {@link OutOfMemoryError} does not reach this case, because a handler's failure is turned into an
 * exception event and never into a failed read of the channel.
 *
 * <p>Discarding matters because closing is not immediate and this decoder does not get to decide how
 * long it takes. A handler nearer the head of the pipeline may defer the close - Netty's SSL handler
 * flushes its {@code close_notify} and waits out its own timeouts, and a socket with a positive linger
 * does the same - and until the close completes, bytes keep arriving at a decoder that has already
 * given up on them. Holding them would make a refusal the cheapest way to spend this connection's
 * memory: the maximum frame length bounds a frame, and nothing bounds a stream nobody is parsing.
 *
 * <p>The violation is reported through
 * {@link io.netty.channel.ChannelHandlerContext#fireExceptionCaught(Throwable)} as itself rather than
 * thrown out of the decode. Throwing would hand the pipeline an
 * {@link io.netty.handler.codec.DecoderException} wrapping it, and a handler that catches this
 * framework's peer-misbehaved family by type would not catch it - which is exactly the "tell the two
 * error families apart by reading a message" this project refuses.
 *
 * <p>A prefix that is merely incomplete is not a violation at all, and it is not read as one. The
 * length is taken with
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarIntIfComplete()}, which answers
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#VAR_INT_INCOMPLETE} when the bytes have
 * not all arrived instead of refusing with {@code AC2004}; the answer is to leave the reader index
 * where it stood and wait. This is the ordinary case on a socket rather than an exceptional one - any
 * peer whose prefix spans two reads arrives here - and it is the reason that read exists.
 *
 * <p>A frame that declares no payload is not refused here. An empty frame carries no packet id and is
 * of no use to anything above, but this layer has nothing to judge that with, and a single byte is
 * neither an allocation nor a stream that has lost its place. It is delivered as
 * {@link io.netty.buffer.Unpooled#EMPTY_BUFFER} and refused where a packet id is expected.
 *
 * <h2>Buffers</h2>
 *
 * <p>Each frame is delivered as a retained slice of the bytes that carried it, so no payload is
 * copied - and a slice keeps the whole buffer it was cut from alive, which for this decoder is the
 * connection's cumulation buffer. One frame of a hundred bytes held past its dispatch therefore holds
 * the two-times-the-maximum buffer described above. Handlers downstream are written to take a frame,
 * use it and release it within the read that delivered it; anything that means to outlive that copies
 * what it needs and releases the frame.
 *
 * <p>An empty frame is the exception, and it is delivered as
 * {@link io.netty.buffer.Unpooled#EMPTY_BUFFER} rather than as a zero-length slice. A slice of no
 * bytes still pins its parent, and a handler looking at a buffer with nothing readable is the handler
 * most likely to skip the release - so a peer sending nothing but empty frames would otherwise buy one
 * pinned cumulation buffer per byte it sent. The shared empty buffer pins nothing and ignores a
 * release.
 *
 * <p>Bytes that have arrived but do not yet make a frame stay in the cumulation buffer that
 * {@link ByteToMessageDecoder} owns and releases, including when the connection closes mid-frame. One
 * consequence belongs to whoever swaps this handler out rather than to this class, because
 * {@link ByteToMessageDecoder} makes it final and unreachable from here: removing the decoder while a
 * frame is half-arrived sends the bytes it was holding downstream as one read, length prefix and all,
 * to handlers that expect a payload. A swap - a compression stage arriving, an encryption switch -
 * belongs on a frame boundary. After a refusal there is nothing left to send, which is the other half
 * of why the refusal discards.
 *
 * <h2>Thread safety</h2>
 *
 * <p>One instance per connection, and never shared. The decoder carries the state of a stream that is
 * half-read - which is why {@link ByteToMessageDecoder} refuses to be {@code @Sharable} - and every
 * call arrives on that connection's own event loop, so nothing here is coordinated and nothing here
 * may be.
 *
 * {@snippet lang=java :
 * // One instance per connection, with the largest frame this application is willing to hold. The
 * // handler sits at its own named constant, never at a literal, so it can be addressed afterward.
 * channel.pipeline().addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(64 * 1024));
 *
 * // What arrives downstream is one frame's payload, and whoever takes it owns it.
 * ByteBuf frame = (ByteBuf) message;
 * try {
 *     dispatch(frame);
 * } finally {
 *     frame.release();
 * }
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.PipelineSlots#FRAME_DECODER
 * @since 0.1.0
 */
public final class FrameDecoder extends ByteToMessageDecoder {

    /**
     * The largest frame the wire format can name: {@code 2097151} bytes.
     *
     * <p>A length prefix is a plain {@code VarInt} of at most three bytes, and three bytes carry
     * twenty-one bits. A maximum above this is above every length a peer can spell, so the constructor
     * refuses one rather than accepting a number that reads as a decision and is not. This value
     * itself is accepted and refuses nothing either, which is the point of naming it: a caller who
     * passes it has asked for the wire format's own ceiling, and a caller who passes one more has
     * arrived at it by arithmetic.
     */
    public static final int LARGEST_FRAME_LENGTH = 2_097_151;

    /**
     * How many bytes more than twice what waits in it the buffer of a half-arrived frame may have
     * before the waiting bytes are moved into a buffer of their own size: {@code 64}.
     *
     * <p>Small, so that a few waiting bytes keep a buffer of about their own size, and not zero, so
     * that bytes already in a small buffer are not copied for the sake of a few dozen bytes.
     */
    static final int SPARE_CAPACITY = 64;

    /**
     * The largest payload this connection accepts, in bytes, checked against the declared length
     * before anything is held on the strength of it.
     */
    private final int maxFrameLength;

    /**
     * Whether a terminal violation has already ended this connection.
     *
     * <p>Read and written on one event loop and never shared, so it is a plain field. It exists
     * because closing a channel is not instantaneous, and a handler nearer the head may make it slow:
     * {@link ByteToMessageDecoder} calls back into {@link #decode} for every read that arrives while
     * the close is in flight, and every one of those calls must find a decoder that throws the bytes
     * away rather than one looking for the next frame.
     */
    // What this connection exchanged before encryption began, or the disabled record for a protocol
    // that never asks for it. Fed here rather than by the dispatcher because this is the layer that
    // sees a whole frame, and the payload is what both ends agree on: a length prefix is this
    // framework's own bookkeeping and how a payload was split across reads is the network's.
    private final PrologueRecord prologue;

    private boolean refused;

    // Set while this decoder is delivering a read. Netty never re-enters channelRead on one handler,
    // so seeing this already set means something ahead of this decoder decoded what the hand-on
    // fired and forwarded it synchronously out of the same call - the one shape that can release the
    // cumulation the outer call is still holding.
    private boolean delivering;

    // How many frames this decoder handed on out of the read it is delivering, or out of the last
    // read that formed a frame at all. A handover made after that read has ended can no longer see
    // what the peer coalesced behind its own packet - the loop has already passed those frames on -
    // and this is what is left to see it by.
    private int framesInTheRead;

    // Set when a read begins and cleared by the first frame decoded out of it, which is when the
    // count above starts over. A read that forms no frame - a few bytes of a record still on its
    // way - leaves the count of the read before it standing, so a handover made after both still
    // asks about the read that carried its own packet.
    private boolean countStartsOver;

    // Set by the first read that carries bytes, which is when firstBytesCameThroughTls is decided.
    private boolean sawBytes;

    // Whether a handler that refuses anything but TLS records was ahead of this decoder when the first
    // bytes reached it. Asked at an uninstall: a pipeline that held a TLS handler at the install does
    // not prove that this connection reads through TLS, because an OptionalSslHandler leaves again for
    // a peer that starts none. What was ahead when the first bytes arrived does.
    private boolean firstBytesCameThroughTls;

    // Set while keepWaitingBytesInABufferOfTheirOwnSize hands Netty the empty read that makes the
    // cumulator copy the waiting bytes rather than add to them.
    private boolean compacting;

    /**
     * Creates a decoder that refuses any frame longer than the given maximum.
     *
     * @param maxFrameLength the largest payload this connection will accept, in bytes, from {@code 1}
     *                       through {@link #LARGEST_FRAME_LENGTH}
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than any
     *                                  length {@link #LARGEST_FRAME_LENGTH} a peer can spell
     */
    public FrameDecoder(final int maxFrameLength) {
        this(maxFrameLength, PrologueRecord.disabled());
    }


    /**
     * Builds a decoder that also records what arrives before encryption begins.
     *
     * @param maxFrameLength the bound on one frame
     * @param prologue       the record to feed, or {@link PrologueRecord#disabled()} for a protocol
     *                       that never encrypts anything
     * @throws NullPointerException     if the record is {@code null}
     * @throws IllegalArgumentException if the bound is outside what a frame length can spell
     */
    public FrameDecoder(final int maxFrameLength, final @NotNull PrologueRecord prologue) {
        this.prologue = java.util.Objects.requireNonNull(prologue, "prologue");
        if (maxFrameLength <= 0) {
            throw new IllegalArgumentException("A frame limit is the bound on what a connection will hold for "
                    + "one frame and must be greater than zero, but was " + maxFrameLength + ".");
        }
        if (maxFrameLength > LARGEST_FRAME_LENGTH) {
            throw new IllegalArgumentException("A frame length is a three-byte VarInt and spans at most "
                    + LARGEST_FRAME_LENGTH + " bytes, so a limit of " + maxFrameLength
                    + " is above every length a peer can spell.");
        }
        this.maxFrameLength = maxFrameLength;
        setCumulator(this::cumulateOrCompact);
    }

    /**
     * Refuses a read that arrives while this decoder is still delivering the previous one.
     *
     * <p>Netty never re-enters {@code channelRead} on a single handler, so this cannot happen by
     * itself. It happens when a handler an application placed between the head of the pipeline and
     * this decoder decodes what {@link #takeCumulation()}'s hand-on fired at it and forwards the
     * result synchronously, out of that same call. The outer call is then still holding a reference
     * to a cumulation the re-entrant one is about to release and replace, and it resumes on a buffer
     * whose count is on its way to zero - {@code readableBytes()} performs no accessibility check, so
     * a re-issued pooled buffer would be parsed as somebody else's frame.
     *
     * <p>The window cannot be closed from here: {@code ByteToMessageDecoder}'s own {@code cumulation}
     * field is package-private to Netty, so nothing in this class can clear it ahead of the fire. It
     * can be seen, though, which is what this does - the alternative was to document the constraint
     * and leave a violation of it silent, and a silent one is decoded bytes from another allocation
     * delivered as a packet.
     *
     * <p>This is the calling application's mistake and carries no code, the same way a call made
     * from the wrong thread does. The refused message is released before the exception is thrown:
     * it was handed to this decoder, so nothing upstream releases it once this call has failed.
     *
     * <p>Anything that fails while the read is taken in - a cumulation buffer that cannot be grown,
     * among them - ends the connection rather than leaving it to read on, as
     * {@link #refuseAfterAFailedRead} describes, and is announced through the pipeline rather than
     * thrown out of this call.
     *
     * @param ctx     this decoder's context
     * @param message the inbound message
     * @throws IllegalStateException if this call re-entered the decoder while it was still delivering
     *                               the read before it
     */
    @Override
    public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
        if (this.delivering) {
            // The message is this decoder's from the moment it was handed over, so refusing it
            // without releasing it would leave a buffer that nobody else will ever release.
            ReferenceCountUtil.release(message);
            throw new IllegalStateException(
                    "A handler ahead of the framing layer decoded what it was handed and forwarded "
                            + "it synchronously out of the same read, which re-entered the framing "
                            + "layer while it was still delivering the read before it. The buffer "
                            + "that read is being decoded out of is released and replaced by the "
                            + "re-entrant call, and the outer one would carry on parsing memory that "
                            + "no longer belongs to it. A handler positioned ahead of the framing "
                            + "layer must not decode and forward inbound data synchronously out of "
                            + "its own read; hand it on from the event loop instead.");
        }
        if (!this.sawBytes && message instanceof final ByteBuf bytes && bytes.isReadable()) {
            // Decided once, on the first bytes: a field read on every later read and nothing else.
            this.sawBytes = true;
            this.firstBytesCameThroughTls = EncryptionGate.refusesPlaintextAheadOf(ctx.pipeline(), ctx.name());
        }
        this.delivering = true;
        this.countStartsOver = true;
        try {
            super.channelRead(ctx, message);
            keepWaitingBytesInABufferOfTheirOwnSize(ctx);
        } catch (final Throwable failure) {
            refuseAfterAFailedRead(ctx, failure);
        } finally {
            this.delivering = false;
        }
    }

    /**
     * Ends the connection on anything that failed while a read was being taken in, instead of reading
     * on.
     *
     * <p>A read that fails part-way - the cumulation buffer could not be grown, or the copy that keeps
     * it small could not be allocated - has lost bytes or may have lost them, and this decoder cannot
     * tell which. Reading on would take the next bytes as the continuation of a frame whose middle is
     * missing, and a frame whose fields accept any byte would be delivered with content the peer never
     * sent. So the stream is given up on exactly as {@link #refuse} gives it up: what is cumulated is
     * dropped, reading stops, the failure is announced as it is, and the channel is closed.
     *
     * <p>The failure carries no code: it is not something the peer did, and it is announced as the
     * {@link Throwable} it was, so that an {@link OutOfMemoryError} reads as one in the log.
     *
     * @param ctx     this decoder's context
     * @param failure what left {@link ByteToMessageDecoder#channelRead}
     */
    private void refuseAfterAFailedRead(final @NotNull ChannelHandlerContext ctx,
                                        final @NotNull Throwable failure) {
        this.refused = true;
        final ByteBuf waiting = internalBuffer();
        if (waiting.refCnt() > 0) {
            waiting.skipBytes(waiting.readableBytes());
        }
        ctx.channel().config().setAutoRead(false);
        ctx.fireExceptionCaught(failure);
        ctx.close();
    }

    /**
     * Moves the bytes still waiting after a read into a buffer of about their own size, when the
     * buffer they wait in is much larger.
     *
     * <p>The buffer {@link ByteToMessageDecoder} cumulates into is whatever the last read needed: the
     * read buffer itself when nothing was waiting, or a buffer grown to hold everything that arrived
     * in one go. Netty releases it once nothing in it is readable and keeps it whole otherwise, so
     * without this the first bytes of a frame that arrive at the end of a large read keep the whole
     * large buffer for as long as the rest of that frame takes - forever, if it never comes.
     *
     * <p>The cumulation buffer is Netty's own field and cannot be replaced from a subclass, so the
     * move is made through the one door Netty offers: one more call of its {@code channelRead}, with
     * nothing in it, whose cumulator ({@link #cumulateOrCompact}) answers with a copy of the waiting
     * bytes and releases the large buffer. That call decodes nothing, because the waiting bytes are
     * not a frame - this method runs only after the read has decoded every frame it could.
     *
     * <p>The copy is made only when the buffer is more than {@link #SPARE_CAPACITY} bytes larger than
     * twice what waits in it, so a frame that keeps growing towards its full length is not copied on
     * every read: Netty grows a buffer by doubling, and a doubled buffer is never more than twice
     * what it holds.
     *
     * @param ctx this decoder's context
     * @throws Exception whatever {@link ByteToMessageDecoder#channelRead} throws
     */
    private void keepWaitingBytesInABufferOfTheirOwnSize(final @NotNull ChannelHandlerContext ctx)
            throws Exception {
        if (this.refused || ctx.isRemoved()) {
            return;
        }
        final ByteBuf waiting = internalBuffer();
        final int waitingBytes = waiting.readableBytes();
        if (waitingBytes == 0 || waiting.capacity() - waitingBytes <= waitingBytes + SPARE_CAPACITY) {
            return;
        }
        this.compacting = true;
        try {
            super.channelRead(ctx, Unpooled.EMPTY_BUFFER);
        } finally {
            this.compacting = false;
        }
    }

    /**
     * Adds a read to the bytes waiting, as {@link ByteToMessageDecoder#MERGE_CUMULATOR} does, or -
     * when {@link #keepWaitingBytesInABufferOfTheirOwnSize} asks for it - copies the waiting bytes
     * into a buffer of their own size and releases the one they were in.
     *
     * @param allocator  the channel's allocator
     * @param cumulation the bytes waiting, released here once copied
     * @param in         the read, the empty buffer when compacting
     * @return the buffer the bytes now wait in
     */
    private @NotNull ByteBuf cumulateOrCompact(final @NotNull ByteBufAllocator allocator,
                                               final @NotNull ByteBuf cumulation,
                                               final @NotNull ByteBuf in) {
        if (!this.compacting) {
            return MERGE_CUMULATOR.cumulate(allocator, cumulation, in);
        }
        in.release();
        final ByteBuf compact = allocator.buffer(cumulation.readableBytes());
        try {
            compact.writeBytes(cumulation, cumulation.readerIndex(), cumulation.readableBytes());
        } catch (final Throwable failure) {
            compact.release();
            throw failure;
        }
        cumulation.release();
        return compact;
    }

    /**
     * Reads one frame if one has arrived in full, leaves the buffer exactly as it was found if one has
     * not, and gives the bytes up entirely if the stream cannot be trusted any more.
     *
     * <p>The reader index is restored around the whole attempt rather than around the length prefix
     * alone. A prefix that has been read successfully still names a payload that may not have arrived,
     * and returning with the prefix consumed would lose it: {@link ByteToMessageDecoder} releases a
     * cumulation buffer that has become unreadable, and the frame's own length would go with it, after
     * which the payload bytes would be read as the beginning of another frame.
     *
     * <p>Once a violation has ended the connection, every later call throws away whatever has arrived
     * instead, so that a close a handler nearer the head is still working on cannot be spent
     * cumulating a stream nothing will read.
     *
     * @param ctx the context of this decoder's own connection, never handed outside the framework
     * @param in  the bytes cumulated so far, owned by {@link ByteToMessageDecoder}
     * @param out where a decoded frame's payload is added, as a retained slice the next handler owns
     */
    @Override
    protected void decode(final @NotNull ChannelHandlerContext ctx,
                          final @NotNull ByteBuf in,
                          final @NotNull List<Object> out) {
        if (this.refused) {
            in.skipBytes(in.readableBytes());
            return;
        }

        final int start = in.readerIndex();
        final int length;
        try {
            // Wrapped per call rather than kept in a field: the cumulation buffer is replaced as it
            // grows, and a view held across that would read a buffer this decoder no longer owns. The
            // view costs sixteen bytes when C2 cannot inline the VarInt read into this method and
            // nothing when it can, and neither is this decoder's to choose - the reading, both ways,
            // is in aether-connex-api's PacketBufferViewCostTest.
            //
            // The read that answers "not all here yet" rather than throwing it, because here it is
            // the ordinary case: a peer sending one byte per read drives one of those answers per
            // byte, and while the answer was an exception each of those bytes cost 1384 bytes of
            // allocation. It now costs the view above and nothing else, and a payload that has not
            // arrived cost that before and costs it after. Both readings are in
            // FrameDecoderUnderrunCostTest.
            length = PacketBuffer.wrapping(in).readVarIntIfComplete();
        } catch (final ProtocolViolationException violation) {
            refuse(ctx, in, violation);
            return;
        }

        if (length == PacketBuffer.VAR_INT_INCOMPLETE) {
            // That read leaves the reader index where it found it, so the bytes stay for the next one.
            return;
        }

        if (length > this.maxFrameLength) {
            refuse(ctx, in, new ProtocolViolationException(Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT,
                    "The peer declared a frame of " + length + " bytes, and this connection accepts "
                            + this.maxFrameLength + " at most."));
            return;
        }

        if (in.readableBytes() < length) {
            in.readerIndex(start);
            return;
        }

        if (this.countStartsOver) {
            this.countStartsOver = false;
            this.framesInTheRead = 0;
        }
        this.framesInTheRead++;
        final ByteBuf frame = length == 0 ? Unpooled.EMPTY_BUFFER : in.readRetainedSlice(length);
        this.prologue.add(frame);
        out.add(frame);
    }

    /**
     * Returns how many frames this decoder handed on out of the read it is delivering, or out of the
     * last read that formed at least one frame if no read is in progress.
     *
     * <p>What this answers is a question a handover cannot answer for itself. A handover reads the
     * cumulation to find what the peer coalesced behind the packet the handover is bound to, and
     * that works while the read carrying that packet is still being delivered. Once it is over, this
     * decoder's own loop has already handed on every further frame those bytes formed, the
     * cumulation is empty, and a handover made afterwards cannot tell "the peer sent nothing else"
     * from "the peer's plaintext was passed on several steps ago". The count can: one frame out of
     * that read is a peer that sent one packet, and more than one is a peer that coalesced.
     *
     * <p>This is why the count is per read rather than cumulative. It starts over with the first
     * frame of a read, so it describes the read a handover is asking about and not the connection's
     * history. A read that forms no frame at all does not start it over: the first bytes of a TLS
     * record, or of any frame whose length has not arrived in full, can reach this decoder in a read
     * of their own between the read that carried the switch packet and a handover made after it, and
     * a count wiped by those bytes would answer "one packet, or none" about a read that carried more.
     *
     * <p>While a read is still being delivered the count says only how many frames have been handed
     * on so far, the switch packet among them, and it is no measure of what followed it - that is
     * still waiting in the cumulation. {@link #isDeliveringARead()} tells the two moments apart.
     *
     * <p>Package-private and read on the connection's own event loop, exactly as
     * {@link #cumulatedBytes()} is.
     *
     * @return the number of frames handed on out of the current read, or out of the most recent read
     *         that formed one
     */
    int framesInTheRead() {
        return this.framesInTheRead;
    }

    /**
     * Returns whether this decoder is delivering a read at this moment, that is, whether the caller
     * is reached from inside this decoder's own {@code channelRead}.
     *
     * <p>A handover asks this to know which of its two measures applies. Made during the read that
     * carried its packet, everything behind that packet is still in the cumulation and
     * {@link #cumulatedBytes()} is the measure; a switch packet that came behind other frames of
     * the same read is ordinary and {@link #framesInTheRead()} counts those frames too, so the count
     * must not be read. Made after the read, the cumulation no longer shows what the loop has passed
     * on, and the count is the measure.
     *
     * <p>Package-private and read on the connection's own event loop.
     *
     * @return {@code true} while this decoder's {@code channelRead} is on the call stack
     */
    boolean isDeliveringARead() {
        return this.delivering;
    }

    /**
     * Returns whether what this decoder has read came through TLS, judged by what stood ahead of it
     * when the first bytes reached it: {@code true} if a handler that refuses anything which is not a
     * TLS record - {@code SslHandler}, or {@code SniHandler} - was ahead of it then.
     *
     * <p>Asked at an uninstall, for a connection whose pipeline held a TLS handler at the install.
     * With an {@code SslHandler} or a {@code SniHandler} there, the first bytes arrive behind an
     * {@code SslHandler}. With an {@code OptionalSslHandler} there, they arrive behind the
     * {@code SslHandler} it replaced itself by if the peer started TLS, and behind nothing if the
     * peer did not: that connection reads in the clear, and a TLS handler the application puts ahead
     * of it later did not read what it holds.
     *
     * <p>A decoder that has read no bytes yet answers for the pipeline as it is now. Package-private
     * and called on the connection's own event loop.
     *
     * @param pipeline the pipeline this decoder is installed in
     * @param ownSlot  the slot this decoder is installed under
     * @return whether the bytes this decoder has read, or would read now, came through TLS
     * @since 0.1.3
     */
    boolean readsThroughTls(final @NotNull ChannelPipeline pipeline, final @NotNull String ownSlot) {
        return this.sawBytes
                ? this.firstBytesCameThroughTls
                : EncryptionGate.refusesPlaintextAheadOf(pipeline, ownSlot);
    }

    /**
     * Returns how many bytes have arrived but do not yet make a frame this decoder has handed on.
     *
     * <p>The one route to the cumulation buffer anything beside this class has.
     * {@link ByteToMessageDecoder#internalBuffer()} is {@code protected} and declared in Netty's own
     * package, so only a direct subclass can reach it, and this decoder is the only one this
     * framework has - a sibling in this package cannot call it however close it sits. That is why
     * this method exists rather than the caller reading the buffer for itself, and it is why the
     * count is answered instead of the buffer: a caller holding the cumulation could read it, slice
     * it or release it, and none of those is anything but this decoder's to do.
     *
     * <p>Zero is the ordinary answer between frames and the answer before a single byte has arrived,
     * because a decoder that has cumulated nothing has no buffer at all. A non-zero answer says only
     * that bytes are waiting - it does not say whether they make a frame, and reading it as "a frame
     * is pending" would be wrong for the one byte of a length prefix whose payload is still in
     * flight.
     *
     * <p>Package-private and called on the connection's own event loop, which is the only thread the
     * cumulation buffer is safe to read from.
     *
     * @return the number of readable bytes cumulated so far, never negative
     */
    int cumulatedBytes() {
        return actualReadableBytes();
    }

    /**
     * Returns the capacity of the buffer the bytes counted by {@link #cumulatedBytes()} wait in, or
     * zero when nothing waits and this decoder holds no buffer.
     *
     * <p>What a connection that has stopped sending keeps is this many bytes, and after every read it
     * is at most twice {@link #cumulatedBytes()} plus {@link #SPARE_CAPACITY}. Package-private and
     * called on the connection's own event loop, exactly as {@link #cumulatedBytes()} is.
     *
     * @return the capacity in bytes, never negative
     */
    int cumulationCapacity() {
        return internalBuffer().capacity();
    }

    /**
     * Hands out everything this decoder has cumulated, as a buffer of its own, and leaves the
     * cumulation empty.
     *
     * <p>Called by {@link CumulationCheck} on the one handover it lets through, and only once
     * {@link #cumulatedBytes()} has answered non-zero. The bytes waiting here are then the first
     * record of a channel that is now protected, and they belong to the handler that took the
     * channel over rather than to this decoder. Nothing is interpreted on the way out and no frame
     * boundary is claimed: what leaves is the run of bytes exactly as it arrived.
     *
     * <p>The cumulation buffer itself never leaves. {@link ByteToMessageDecoder} owns that object,
     * replaces it as it grows and releases it once it reads empty, so a handler downstream that
     * released what it was handed would release the decoder's own buffer a second time. What leaves
     * is a retained slice instead, exactly as an ordinary frame does: it carries a reference of its
     * own on the buffer it was cut from, the reader index is left at the writer index so
     * {@link ByteToMessageDecoder} sees nothing readable and releases its reference on its own
     * schedule, and the bytes stay alive on the slice until whoever was handed it releases it.
     *
     * <p>This decoder is not latched into anything by the hand-out, unlike
     * {@link #discardCumulationAndRefuse()}: the connection carries on, and what reaches this
     * decoder afterwards is what the handler ahead of it decrypted.
     *
     * <h2>A constraint this method cannot enforce itself</h2>
     *
     * <p>{@link CumulationCheck}'s caller fires the returned buffer back into the pipeline from its
     * head while this decoder's own {@code channelRead} may still be on the call stack - reached
     * through a frame this decoder itself just handed downstream. If a handler positioned between
     * the head of the pipeline and this decoder decodes what it is handed and forwards the result
     * synchronously, out of that same call, the result can reach this decoder's {@code channelRead}
     * a second time before the first call has returned. {@link ByteToMessageDecoder}'s own
     * {@code cumulation} field is package-private to {@code io.netty.handler.codec} and therefore
     * unreachable from this class, so nothing here can null it out ahead of the fire the way the
     * outer, still-running call would need in order to notice its own reference has gone stale - the
     * one fix that would close this window is not available from a subclass in another package.
     * Netty's own re-entrancy guard in {@code ByteToMessageDecoder.channelRead} does not help either:
     * it only applies while {@code decodeState} reads {@code STATE_CALLING_CHILD_DECODE}, and the
     * frame that carries the hand-on downstream is fired after {@link #decode} has already returned
     * and that state has already been reset, which is exactly the ordinary, non-reentrant path the
     * guard is not needed for. No handler this framework installs is on that path - the shipped
     * {@link io.netty.handler.ssl.SslHandler} does not decode and forward inbound data synchronously
     * out of its own {@code channelRead} - so this window is not reachable through this framework's
     * own pipeline. It is reachable if an application places its own decode-and-forward handler ahead
     * of this decoder, which nothing prevents once a raw {@link io.netty.channel.ChannelPipeline} is
     * being edited directly. A handler positioned there must not decode and forward inbound data
     * synchronously out of its own read.
     *
     * <p>Package-private and called on the connection's own event loop, exactly as
     * {@link #cumulatedBytes()} is.
     *
     * @return the cumulated bytes, as a buffer whoever it is handed to owns and releases
     */
    @NotNull ByteBuf takeCumulation() {
        final ByteBuf buf = internalBuffer();
        return buf.readRetainedSlice(buf.readableBytes());
    }

    /**
     * Discards whatever this decoder has cumulated and latches it into the same refused state a
     * terminal decode-path violation reaches, without touching the channel.
     *
     * <p>Called by {@link CumulationCheck} once its own caller has already decided to close the
     * channel over bytes this decoder was holding at a handover it took no part in detecting.
     * Setting {@link #refused} alone would not be enough: {@link ByteToMessageDecoder} re-runs
     * {@link #decode} over a readable cumulation from {@code channelInputClosed} once the close this
     * caller is about to make completes, and that call would find the latch and discard on its own -
     * but {@link ByteToMessageDecoder#handlerRemoved(ChannelHandlerContext)} reads {@code cumulation}
     * directly and never asks {@link #decode} at all, so it fires whatever is still readable
     * downstream as one raw read the moment this decoder is removed instead of the channel closing
     * outright. Discarding here, the same way a terminal decode-path violation already does in
     * {@link #refuse}, is what keeps a removal from having anything left to fire.
     *
     * <p>Package-private and called on the connection's own event loop, exactly as
     * {@link #cumulatedBytes()} is.
     */
    void discardCumulationAndRefuse() {
        this.refused = true;
        final ByteBuf buf = internalBuffer();
        buf.skipBytes(buf.readableBytes());
    }

    /**
     * Ends the connection on a violation the stream cannot be recovered from.
     *
     * <p>The one place {@code AC2011} is reported, and the one place this decoder closes anything.
     * Three things happen before the violation is reported, in this order and for this reason: the
     * cumulated bytes are dropped, so that nothing remains to be replayed downstream if the pipeline
     * is rearranged while the close is in flight; reading stops, so that the connection asks for no
     * more; and only then is the violation announced, because announcing it is what may rearrange the
     * pipeline.
     *
     * <p>Dropping here is not the same as consuming. Nothing is interpreted, nothing is delivered and
     * no frame boundary is claimed - the bytes are given up on, which is the only reading of "the
     * stream ends here" that also holds when the close takes a while.
     *
     * @param ctx       the context of the connection to close
     * @param in        the bytes cumulated so far, discarded rather than parsed or kept
     * @param violation what the peer did wrong, carrying the code that names it
     */
    private void refuse(final @NotNull ChannelHandlerContext ctx,
                        final @NotNull ByteBuf in,
                        final @NotNull ProtocolViolationException violation) {
        this.refused = true;
        in.skipBytes(in.readableBytes());
        ctx.channel().config().setAutoRead(false);
        ctx.fireExceptionCaught(violation);
        ctx.close();
    }
}
