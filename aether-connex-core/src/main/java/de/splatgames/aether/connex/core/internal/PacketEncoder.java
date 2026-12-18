package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Turns one packet into one payload: the id this phase and direction registers it under, followed
 * by the body its registered codec writes.
 *
 * <p>The mirror of {@link PacketDispatcher} and the whole of what sending a packet costs before the
 * framing layer sees it: find the packet's id in the frozen table for the phase this connection is
 * in and the direction it writes, write the id, and let the codec write the body into the same
 * buffer. What comes back is a payload in the sense {@link FrameEncoder} means one - a
 * {@link ByteBuf} whose readable bytes, taken whole, are one frame's contents - and the caller owns
 * it from that moment.
 *
 * <h2>Not a handler, and no slot of its own</h2>
 *
 * <p>This is a plain object something calls, not a {@code ChannelOutboundHandler}. {@link FrameEncoder}
 * is already the outbound handler a payload passes through and there is nothing for a second slot
 * to name: a handler here would only turn a packet into the same buffer one position further down
 * the pipeline, and it would need a {@code ChannelHandlerContext} to do it. Whatever holds a
 * connection calls {@link #encode} and writes what it gets back, which is also why the allocator is
 * a constructor argument rather than something taken off a context.
 *
 * <h2>The direction is the one this connection writes</h2>
 *
 * <p>A direction is absolute rather than relative to whoever is looking at it, so a connection's
 * encoder and its dispatcher hold opposite ones: a peer that reads {@code TO_ACCEPTOR} writes
 * {@code TO_INITIATOR}. Which of the two this instance was given is decided where both are built
 * and is fixed for this encoder's life, exactly as it is for the dispatcher.
 *
 * <h2>The codec writes the body, not the packet</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.packet.Packet#write} carries a write side too, and it
 * is deliberately not the one used here. {@link Codec#encode} and {@link Codec#decode} are the only
 * pair this framework requires to round-trip with each other; a packet's own {@code write} has no
 * such tie to whichever codec its registration happens to name, and the bytes this class produces
 * are read back by that codec's {@code decode} in the dispatcher. Using anything else would make a
 * round trip depend on an agreement nothing checks.
 *
 * <h2>What it refuses</h2>
 *
 * <p>A packet the current phase and direction registers nothing for is refused with an
 * {@link IllegalArgumentException} at the calling line. That is the application asking this
 * connection to send something this phase does not have on the wire, which is the same mistake -
 * and therefore the same exception - that {@link FrameEncoder} refuses an over-long payload with
 * and that {@link PacketDispatcher#enterPhase} refuses an unknown phase with. It carries no
 * {@code AC####} code: a diagnostic is collected while a protocol is being built, and nothing on
 * the per-packet path reports one. The build-time half of the same question - one class registered
 * under two ids in one phase and direction, which would leave this class with two answers - is
 * {@code AC1013}, reported by
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#register} where the line that made
 * it can still be named.
 *
 * <p>The class is matched by identity: a subclass of a registered packet is a different class and
 * is registered nowhere, so it is refused rather than sent under its superclass's id.
 *
 * <h2>Buffers</h2>
 *
 * <p>A refusal happens before anything is allocated, so a refused packet costs no buffer at all.
 * Once a buffer has been taken it is released on every path out of this class except the one that
 * returns it: a codec that throws part-way through a body leaves the buffer holding a partial write
 * and this class releases it, because {@link Codec#encode} has no undo and a half-written payload
 * is not something a caller can use.
 *
 * <p>The buffer this class returns is the caller's. Writing it into a pipeline hands it to
 * {@link FrameEncoder}, which owns it from there and releases it whether or not it becomes a frame.
 *
 * <p>No limit is enforced here and none may be. What one frame may carry is the framing layer's
 * number, held once by {@link FrameEncoder} and by the peer's {@link FrameDecoder}; a second copy
 * of it here would be a second place for it to drift.
 *
 * <h2>Performance</h2>
 *
 * <p>The per-packet path consults no map for a class this protocol registers, and allocates nothing
 * but the payload buffer and the view the id is written through. Finding the id is one read of the
 * value the frozen table attached to the packet's own class and one array read into it; finding the
 * codec is a second array read at the id that came back. The qualifier is not decoration: a class
 * this protocol never registers is not cached until the first time it is asked about, and that one
 * miss is answered by {@link ClassValue} calling a real {@code Map.getOrDefault} inside the table's
 * own {@link ClassValue#computeValue}, once, before the answer - {@code -1} in every row - is
 * remembered forever after. Nothing on this path calls that method or that map directly; it sits
 * behind {@link ProtocolTable#packetId(int, PacketDirection, Class)}'s call into
 * {@code ClassValue.get}, which this class cannot see into and does not try to.
 *
 * <h2>Thread safety</h2>
 *
 * <p>One instance per connection, and never shared. The phase and the index it resolves to are
 * written only by {@link #enterPhase} on that connection's own event loop, so neither is
 * {@code volatile} and neither may become so - the frozen table behind them is published once and
 * read without coordination.
 *
 * <p>Neither field is safely published on its own. {@link #phase} and {@link #phaseIndex} are
 * plain, non-{@code volatile} fields written by ordinary stores, so handing this instance to
 * another thread without a happens-before edge of the caller's own making - a lock, a
 * {@code volatile} reference, a handoff through a queue, or the event loop's own task-submission
 * guarantee - risks that thread observing this instance half-constructed or seeing a phase without
 * yet seeing the index {@link #enterPhase} resolved it to. This is not a gap this class can close by
 * adding coordination: doing so would be exactly the {@code volatile} field or the lock the whole
 * shape exists to avoid on a path read once per packet. What closes it is the same discipline
 * {@code core.internal}'s wiring already owes every per-connection object - construct it and publish
 * it to its own event loop before anything reads it there - documented here because {@link ProtocolTable}
 * documents its own publication with the same care and this class's did not.
 *
 * {@snippet lang=java :
 * // One table per protocol, shared by every connection; one encoder per connection, holding the
 * // direction this end writes - the opposite of the one its dispatcher reads.
 * ProtocolTable table = ProtocolTables.of(protocol);
 * PacketEncoder encoder = new PacketEncoder(
 *         table, channel.alloc(), PacketDirection.TO_ACCEPTOR, protocol.initialPhase());
 *
 * // Per packet, on the connection's own event loop. The frame encoder takes the payload from here.
 * ByteBuf payload = encoder.encode(new LoginRequest("ada"));
 * channel.writeAndFlush(payload);
 *
 * // Later, on the same event loop and from nowhere else.
 * encoder.enterPhase(PhaseId.of("play"));
 * }
 *
 * @author Erik Pförtner
 * @see PacketDispatcher
 * @see ProtocolTable#packetId(int, PacketDirection, Class)
 * @since 0.1.0
 */
public final class PacketEncoder {

    /**
     * The frozen table every lookup reads, shared by every connection speaking this protocol.
     */
    private final ProtocolTable table;

    /**
     * Where the payload comes from. The channel's own allocator in every real wiring, which is what
     * makes a leak here visible to Netty's detector.
     */
    private final ByteBufAllocator allocator;

    /**
     * The direction this connection writes, fixed for its life because a direction is a role of the
     * connection rather than something a packet carries.
     */
    private final PacketDirection direction;

    /**
     * The phase this connection is in. Written only by {@link #enterPhase}, on this connection's own
     * event loop, and read per packet only to name the phase in a refusal.
     */
    private PhaseId phase;

    /**
     * {@link #phase} as the table addresses it, resolved once on entry so that the per-packet path
     * starts from an {@code int} rather than from a name that has to be scanned for.
     */
    private int phaseIndex;

    /**
     * Creates the encoder one connection writes through.
     *
     * <p>The initial phase is translated into the table's index here, so a phase this table does not
     * hold is refused while the connection is being built rather than on the first packet it tries
     * to send. {@link PacketDispatcher}'s own constructor checks a fourth thing this one cannot:
     * that its initial phase agrees with {@link de.splatgames.aether.connex.api.registry.Protocol#initialPhase()}.
     * This class is never handed a {@link de.splatgames.aether.connex.api.registry.Protocol} at all,
     * only the frozen {@link ProtocolTable}, so it has nothing to check that agreement against -
     * whoever builds a dispatcher and an encoder for the same connection is the one place that
     * disagreement can be caught, by passing both of them the same {@code protocol.initialPhase()}.
     *
     * @param table        the frozen table for this protocol, shared by every connection
     * @param allocator    where each payload buffer comes from, normally the channel's own
     * @param direction    the direction this connection writes, which is the opposite of the one
     *                     its dispatcher reads
     * @param initialPhase the phase this connection starts in
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if the initial phase is not one the table holds
     */
    public PacketEncoder(final @NotNull ProtocolTable table,
                         final @NotNull ByteBufAllocator allocator,
                         final @NotNull PacketDirection direction,
                         final @NotNull PhaseId initialPhase) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(allocator, "allocator");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(initialPhase, "initialPhase");
        this.table = table;
        this.allocator = allocator;
        this.direction = direction;
        enterPhase(initialPhase);
    }

    /**
     * Returns the phase this connection is in.
     *
     * @return the phase every lookup is currently made in
     */
    public @NotNull PhaseId phase() {
        return this.phase;
    }

    /**
     * Moves this connection into another phase, resolving the index the per-packet path will read.
     *
     * <p>Called on the connection's own event loop and from nowhere else: nothing here is
     * coordinated, so a call from another thread would publish a phase some event loop may never
     * see. Nothing is written until the index has been resolved, so a phase this table does not hold
     * leaves the connection in the phase it was already in.
     *
     * @param phase the phase to enter
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this connection's table holds no such phase, which is a
     *                                  mistake in the code asking for the change rather than
     *                                  anything a peer can provoke
     */
    public void enterPhase(final @NotNull PhaseId phase) {
        Objects.requireNonNull(phase, "phase");
        final int index = this.table.phaseIndex(phase);
        this.phase = phase;
        this.phaseIndex = index;
    }

    /**
     * Writes one packet as one payload: its id, then its body.
     *
     * <p>The buffer that comes back holds the whole of the packet and nothing else, so the framing
     * layer's length prefix is the only thing left to add. The caller owns it.
     *
     * @param packet the packet to write, registered in the phase this connection is in and the
     *               direction it writes
     * @return the payload, whose readable bytes are one frame's contents
     * @throws NullPointerException     if the packet is {@code null}
     * @throws IllegalArgumentException if this phase and direction registers nothing for that
     *                                  packet's class, which is this connection being asked to send
     *                                  something it has no id for
     */
    public @NotNull ByteBuf encode(final @NotNull Packet<?> packet) {
        Objects.requireNonNull(packet, "packet");
        final int packetId = this.table.packetId(this.phaseIndex, this.direction, packet.getClass());
        if (packetId == ProtocolTable.NOT_REGISTERED) {
            throw new IllegalArgumentException(
                    "Phase " + this.phase.name() + " registers no id for "
                            + packet.getClass().getName() + " in direction " + this.direction
                            + ", so this connection has nothing to send it as.");
        }
        // Non-null by construction: the id came out of the same registration the codec did, and the
        // two halves of a row are written by one pair of statements when the table is frozen.
        final Codec<? extends Packet<?>> codec =
                this.table.codec(this.phaseIndex, this.direction, packetId);
        ByteBuf payload = this.allocator.ioBuffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(payload);
            buffer.writeVarInt(packetId);
            write(codec, buffer, packet);
            final ByteBuf written = payload;
            payload = null;
            return written;
        } finally {
            if (payload != null) {
                payload.release();
            }
        }
    }

    /**
     * Lets a registered codec write the packet it was registered for.
     *
     * <p>The write side's one unchecked cast, concentrated here on purpose. It is sound because the
     * id was found from this packet's own class and the codec was read at that id, which is the
     * registration that named both;
     * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#build()} refuses a codec that
     * decodes a type the registered class is not, so the pairing this cast relies on is the one that
     * was checked when the protocol was built.
     *
     * @param codec  the codec registered under the id being written
     * @param buffer the payload, already holding the id
     * @param packet the packet to write the body of
     */
    @SuppressWarnings("unchecked")
    private static void write(final @NotNull Codec<? extends Packet<?>> codec,
                              final @NotNull PacketBuffer buffer,
                              final @NotNull Packet<?> packet) {
        ((Codec<Packet<?>>) codec).encode(buffer, packet);
    }
}
