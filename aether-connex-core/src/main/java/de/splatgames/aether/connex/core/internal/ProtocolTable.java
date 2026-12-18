package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * The frozen lookup structure the engine reads on every packet: one row per phase and direction,
 * each row a pair of arrays indexed by wire id.
 *
 * <p>A protocol is a definition and this is what a definition becomes once it is never going to
 * change again. It is built by {@link ProtocolTables} and by nothing else, from a
 * {@link de.splatgames.aether.connex.api.registry.Protocol} that has already been checked, and no
 * method here writes to it afterwards.
 *
 * <h2>The out-of-phase check is the bounds check</h2>
 *
 * <p>Asking whether a packet is legal in the current phase is not a question this class answers
 * separately. A row is as long as the highest id registered in it, an id past its end is out of
 * bounds, and an id inside it that nothing was registered under holds {@code null} - so the read
 * that fetches the codec is also the whole of the test, and there is no second one to keep in step
 * with the first.
 *
 * <p>That has a consequence worth stating rather than leaving to be noticed: <b>an id registered in
 * some other phase is answered exactly as an id registered nowhere at all is.</b> Both come back
 * {@code null}, from the same read of the same row, having consulted no other row. Nothing here
 * looks for a better answer on a miss, because looking would take longer for an id that exists
 * elsewhere than for one that exists nowhere, and a peer timing the two replies could map a
 * protocol it was never shown. The helpful rejection - naming which phases do accept an id - is a
 * separate, cold path that runs after this one has already said no.
 *
 * <h2>Both directions of one registration</h2>
 *
 * <p>A registration is read two ways. A packet arriving carries an id and the engine wants the
 * codec, which is {@link #codec(int, PacketDirection, int)}; a packet being sent is an object and
 * the engine wants the id, which is {@link #packetId(int, PacketDirection, Class)}. Both are frozen
 * here, at the same moment, out of the same registration, so the two cannot disagree about what an
 * id means - an id this table answers for a class is an id that answers that class's codec.
 *
 * <p>The second is why {@code AC1013} exists one module in: a class registered under two ids in one
 * phase and direction has one answer going in and two coming out, and the definition is refused
 * when it is built rather than resolved by a rule a peer could not also apply.
 *
 * <h2>The phase index is this table's, not the phase's</h2>
 *
 * <p>Rows are addressed by an {@code int} assigned here, when the protocol is frozen, and dense from
 * {@code 0} to {@link #phaseCount()} minus one. A {@link de.splatgames.aether.connex.api.protocol.PhaseId}
 * is a name a developer chose and the same name may appear in two unrelated protocols; a counter
 * that tried to be both an identity and a position would make every table as large as the number of
 * phases the whole JVM has ever declared. {@link #phaseIndex(PhaseId)} translates once, when a
 * connection enters a phase, and is a scan of a handful of names rather than a map lookup - there is
 * no map here to turn an identity into a position on the per-packet path or off it.
 *
 * <p>Because the index belongs to this table, an index this table did not assign is refused rather
 * than answered - including one another protocol's table assigned, and including one that would
 * wrap onto a real row if the row arithmetic were done before the bounds check. Every method taking
 * a phase index raises {@link IndexOutOfBoundsException} for it, which is a defect in the caller
 * rather than anything a peer can provoke.
 *
 * <h2>What a sparse definition costs</h2>
 *
 * <p>A row is an array as long as the highest id registered in it, so its memory is proportional to
 * that id and not to how many packets the phase actually has. A definition numbering one packet
 * {@code 2000} and the rest {@code 0} through {@code 9} pays for two thousand and one slots in that
 * row, of which eleven hold anything; on a 64-bit JVM with compressed references that is roughly
 * sixteen kilobytes for the pair of arrays, per direction, held for the lifetime of the process.
 *
 * <p>A gap is not refused, and that is not an accident. How a protocol numbers its packets is the
 * developer's decision - a gap may be a version boundary, a reserved block or a range a peer
 * already speaks - and a framework that refused it would be refusing a legal protocol to save
 * memory nobody asked it to save.
 *
 * <p>The total is refused. A table indexes at most {@code 2097152} id slots across every phase and
 * both directions, which is {@code AC1010}'s range spent once rather than once per row, and it is
 * reported as {@code AC1011} by
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#build()} - the only place a
 * {@link de.splatgames.aether.connex.api.registry.Protocol} comes from, and therefore the only way
 * to reach {@link ProtocolTables#of}. That is what bounds this table's memory: {@code AC1010} bounds
 * one row and would let a definition pay for that row once per phase and direction, which is how
 * sixteen legal registrations turned into a quarter of a gigabyte before {@code AC1011} existed.
 * Below the ceiling, {@link #idsIndexed(int, PacketDirection)} is how a definition's actual cost can
 * be looked at rather than guessed.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to publish to every connection and read from every event loop
 * without coordination of this class's own making. Every field is {@code final} and set once in the
 * constructor, no accessor hands out an array or anything that can be written through, and nothing
 * this class declares is {@code volatile}, locked or {@code synchronized} - which {@code LookupPathTest}
 * checks rather than a reader, and which holds for {@link #codec(int, PacketDirection, int)} and
 * {@link #listener(int, PacketDirection, int)} without qualification: both are array reads and
 * nothing else.
 *
 * <p>{@link #packetId(int, PacketDirection, Class)} is not that cheap, and this is the one place
 * this class must not claim otherwise. The id a packet class carries lives on the class itself
 * rather than in a field here, behind a {@link ClassValue}, and {@code ClassValue.get} is a
 * {@code volatile} read of the class's own generation counter followed by, on the miss every class
 * this protocol registers pays exactly once, a monitor acquired inside the JDK's own
 * {@code ClassValue} machinery for the length of one {@code computeValue} call. {@link ProtocolTables}
 * pays every one of those misses before the table is handed to anybody, so no connection's own read
 * ever takes the monitor - but the coordination is real, it is the JDK's rather than this class's own,
 * and it is one {@code volatile} read per lookup and one monitor per miss rather than none of
 * either. A class this protocol never registered is the one case that can still take the monitor
 * after publication, on whichever connection first asks about it, and the answer computed there -
 * {@code -1} in every row - is then cached by {@link ClassValue} forever, so it costs at most once
 * per class rather than once per packet.
 *
 * {@snippet lang=java :
 * ProtocolTable table = ProtocolTables.of(protocol);
 *
 * // Once, when the connection enters a phase.
 * int login = table.phaseIndex(PhaseId.of("login"));
 *
 * // Per packet, after the id has been read off the frame.
 * Codec<? extends Packet<?>> codec = table.codec(login, PacketDirection.TO_ACCEPTOR, packetId);
 * if (codec == null) {
 *     // Not registered here. Whether it is registered anywhere else is not asked on this path.
 *     return;
 * }
 *
 * // Per packet, the other way round, before the id is written onto one.
 * int id = table.packetId(login, PacketDirection.TO_ACCEPTOR, packet.getClass());
 * if (id == ProtocolTable.NOT_REGISTERED) {
 *     // This phase and direction sends no such packet.
 *     return;
 * }
 * }
 *
 * @author Erik Pförtner
 * @see ProtocolTables
 * @see de.splatgames.aether.connex.api.registry.Protocol
 * @since 0.1.0
 */
public final class ProtocolTable {

    /**
     * How many rows one phase occupies, which is how many directions a packet can travel. Held as a
     * constant because {@link de.splatgames.aether.connex.api.protocol.PacketDirection#values()}
     * hands out a fresh clone on every call.
     */
    static final int DIRECTIONS = PacketDirection.values().length;

    /**
     * What {@link #packetId(int, PacketDirection, Class)} answers for a class this phase and
     * direction registers nothing for, which is the same answer for a class registered in some
     * other row and for one registered nowhere at all. Negative because every legal id is zero or
     * more, so no id can ever collide with it.
     */
    public static final int NOT_REGISTERED = -1;

    /**
     * The declared phases in the order the protocol publishes them, which is also the order their
     * indexes are assigned in. Position {@code i} is the phase index {@code i} addresses.
     */
    private final PhaseId[] phases;

    /**
     * The codec registered under each id, one array per phase and direction, addressed by
     * {@link #rowOf(int, PacketDirection)}. A row is as long as its highest registered id plus one
     * and holds {@code null} at every id nothing was registered under.
     */
    private final Codec<? extends Packet<?>>[][] codecs;

    /**
     * The listener interface each id dispatches to, laid out exactly as {@link #codecs} is, so that
     * one id addresses both without a second index being computed.
     */
    private final Class<? extends PacketListener>[][] listeners;

    /**
     * The other direction of the same table: for one packet class, the id it carries in each row,
     * or {@link #NOT_REGISTERED} in a row it is registered in nowhere.
     *
     * <p>The value is an array addressed by {@link #rowOf(int, PacketDirection)}, exactly as
     * {@link #codecs} and {@link #listeners} are, so that reading it is the same arithmetic and the
     * same single load. What differs is only how the array is reached: a class has no dense integer
     * identity an array could be indexed by, and a {@link java.util.Map} keyed by one is the lookup
     * this whole shape exists to avoid, so the array is attached to the class itself the way a
     * static field would be. {@link ProtocolTables} fills every registered class in at freeze, so
     * nothing is computed while a connection is running unless it is asked about a class this
     * protocol never registered - which is the answer {@code -1} in every row, computed once and
     * remembered like any other.
     */
    private final ClassValue<int[]> idsByPacketType;

    /**
     * Binds a frozen table to its rows.
     *
     * <p>Package-private because {@link ProtocolTables} is the only caller and the only place the
     * arrays below have been laid out to agree with each other. Every array handed in is one this
     * table now owns: nothing else holds a reference to any of them, which is what lets every read
     * afterwards happen without a copy.
     *
     * <p>The layout is checked rather than assumed, because it is produced by two methods rather
     * than one: the codec rows and the listener rows are allocated separately and could drift apart
     * without anything in either method looking wrong. A pair of rows of different lengths would
     * answer a codec and a {@code null} listener for the same id, which is a
     * {@link NullPointerException} in whatever dispatches the packet rather than a fault reported
     * here. What is <em>not</em> checked is which slots hold something: a codec and its listener are
     * written by one pair of statements in {@link ProtocolTables#of}, and re-walking every slot to
     * confirm that would be this class checking that one loop above it ran.
     *
     * @param phases          the declared phases, indexed by the position each one is addressed by
     * @param codecs          the codec rows, one per phase and direction, none of them {@code null}
     * @param listeners       the listener rows, laid out as the codec rows are
     * @param idsByPacketType the id each packet class carries in each row, already filled in for
     *                        every class this protocol registers
     * @throws IllegalArgumentException if there is not exactly one codec row and one listener row
     *                                  per phase and direction, or if a codec row and the listener
     *                                  row beside it index different numbers of ids
     */
    ProtocolTable(final @NotNull PhaseId[] phases,
                  final @NotNull Codec<? extends Packet<?>>[][] codecs,
                  final @NotNull Class<? extends PacketListener>[][] listeners,
                  final @NotNull ClassValue<int[]> idsByPacketType) {
        if (codecs.length != phases.length * DIRECTIONS || listeners.length != codecs.length) {
            throw new IllegalArgumentException(
                    "A table over " + phases.length + " phases holds " + phases.length * DIRECTIONS
                            + " rows per array, not " + codecs.length + " codec rows and "
                            + listeners.length + " listener rows.");
        }
        for (int row = 0; row < codecs.length; row++) {
            if (codecs[row].length != listeners[row].length) {
                throw new IllegalArgumentException(
                        "Row " + row + " indexes " + codecs[row].length + " codecs and "
                                + listeners[row].length + " listeners. One id addresses both, so a "
                                + "row that reaches further in one array than in the other would "
                                + "answer half a registration.");
            }
        }
        this.phases = phases;
        this.codecs = codecs;
        this.listeners = listeners;
        this.idsByPacketType = idsByPacketType;
    }

    /**
     * Returns how many phases this table holds, which is one past the largest valid phase index.
     *
     * @return the number of declared phases, zero if the protocol declared none
     */
    public int phaseCount() {
        return this.phases.length;
    }

    /**
     * Returns the phase a given index addresses.
     *
     * @param phaseIndex the index to name, from zero to {@link #phaseCount()} minus one
     * @return the phase that index was assigned to
     * @throws IndexOutOfBoundsException if the index is not one this table assigned
     */
    public @NotNull PhaseId phase(final int phaseIndex) {
        return this.phases[phaseIndex];
    }

    /**
     * Returns the index this table addresses the given phase by.
     *
     * <p>Called once when a connection enters a phase, never per packet, which is why a scan over a
     * handful of names is the right shape here: it costs nothing a connection notices and it keeps
     * a hash map out of a structure that would otherwise be entirely arrays.
     *
     * @param phase the phase to translate into this table's own index
     * @return the index that phase is addressed by, from zero to {@link #phaseCount()} minus one
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this table holds no such phase, which is a question about
     *                                  a phase that does not exist here rather than a packet that
     *                                  arrived in the wrong one
     */
    public int phaseIndex(final @NotNull PhaseId phase) {
        Objects.requireNonNull(phase, "phase");
        for (int index = 0; index < this.phases.length; index++) {
            if (this.phases[index].equals(phase)) {
                return index;
            }
        }
        throw new IllegalArgumentException(
                "This table holds no phase named \"" + phase.name() + "\". It holds "
                        + Arrays.toString(this.phases) + ".");
    }

    /**
     * Returns how many ids a phase and direction indexes, which is one more than the highest id
     * registered in it.
     *
     * <p>This is what the row costs: the number of slots, not the number of packets. A phase whose
     * ids run {@code 0} through {@code 9} answers {@code 10}; one that also numbers a packet
     * {@code 2000} answers {@code 2001}, and the difference is memory this table holds for the
     * lifetime of the process. A phase with nothing registered in that direction answers zero.
     *
     * @param phaseIndex the phase to measure, from zero to {@link #phaseCount()} minus one
     * @param direction  the direction to measure
     * @return the number of id slots that row indexes
     * @throws NullPointerException      if the direction is {@code null}
     * @throws IndexOutOfBoundsException if the phase index is not one this table assigned
     */
    public int idsIndexed(final int phaseIndex, final @NotNull PacketDirection direction) {
        return this.codecs[rowOf(phaseIndex, direction)].length;
    }

    /**
     * Returns the codec registered under an id in a phase and direction, or {@code null} if nothing
     * is.
     *
     * <p>The whole of the legality test. An id past the end of the row and an id inside it that
     * nothing was registered under are one answer, and so is an id registered only in some other
     * phase: no other row is read, so none of the three can be told apart by how long the answer
     * took.
     *
     * @param phaseIndex the phase to read, from zero to {@link #phaseCount()} minus one
     * @param direction  the direction to read
     * @param packetId   the id the frame carried, which may be anything a peer chose to send
     * @return the codec that reads that packet, or {@code null} if this phase and direction
     * registers nothing under that id
     * @throws NullPointerException      if the direction is {@code null}
     * @throws IndexOutOfBoundsException if the phase index is not one this table assigned, which is
     *                                   a defect in the caller rather than anything a peer can
     *                                   provoke
     */
    public @Nullable Codec<? extends Packet<?>> codec(final int phaseIndex,
                                                      final @NotNull PacketDirection direction,
                                                      final int packetId) {
        final Codec<? extends Packet<?>>[] row = this.codecs[rowOf(phaseIndex, direction)];
        return packetId >= 0 && packetId < row.length ? row[packetId] : null;
    }

    /**
     * Returns the listener interface an id dispatches to in a phase and direction, or {@code null}
     * if nothing is registered under it.
     *
     * <p>The other half of the pair {@link #codec(int, PacketDirection, int)} reads, indexed
     * identically, so an id that answers a codec answers a listener and an id that answers neither
     * answers neither.
     *
     * @param phaseIndex the phase to read, from zero to {@link #phaseCount()} minus one
     * @param direction  the direction to read
     * @param packetId   the id the frame carried, which may be anything a peer chose to send
     * @return the listener interface a decoded packet is handed to, or {@code null} if this phase
     * and direction registers nothing under that id
     * @throws NullPointerException      if the direction is {@code null}
     * @throws IndexOutOfBoundsException if the phase index is not one this table assigned, which is
     *                                   a defect in the caller rather than anything a peer can
     *                                   provoke
     */
    public @Nullable Class<? extends PacketListener> listener(final int phaseIndex,
                                                              final @NotNull PacketDirection direction,
                                                              final int packetId) {
        final Class<? extends PacketListener>[] row = this.listeners[rowOf(phaseIndex, direction)];
        return packetId >= 0 && packetId < row.length ? row[packetId] : null;
    }

    /**
     * Returns the id a packet class carries in a phase and direction, or {@link #NOT_REGISTERED} if
     * it carries none there.
     *
     * <p>{@link #codec(int, PacketDirection, int)} read backwards, and the whole of the legality
     * test on the write side exactly as that method is on the read side: a class registered only in
     * some other phase, one registered only in the other direction, and one registered nowhere at
     * all are one answer, reached without asking about any other row.
     *
     * <p>The class is matched by identity and never by assignability. A subclass of a registered
     * packet class is a different class and is registered nowhere: it has no id of its own, and
     * answering with its superclass's id would be this table choosing which of a packet's ancestors
     * a peer is going to see.
     *
     * @param phaseIndex the phase to read, from zero to {@link #phaseCount()} minus one
     * @param direction  the direction to read
     * @param packetType the class of the packet about to be written
     * @return the id that class carries in that phase and direction, or {@link #NOT_REGISTERED}
     * @throws NullPointerException      if the direction or the packet class is {@code null}
     * @throws IndexOutOfBoundsException if the phase index is not one this table assigned, which is
     *                                   a defect in the caller rather than anything a peer can
     *                                   provoke
     */
    public int packetId(final int phaseIndex,
                        final @NotNull PacketDirection direction,
                        final @NotNull Class<?> packetType) {
        // rowOf first, exactly as codec(int, PacketDirection, int) and
        // listener(int, PacketDirection, int) call it first: all three agree on which complaint
        // comes first for a bad direction or a bad phase index, and packetType is checked only once
        // that much is settled.
        final int row = rowOf(phaseIndex, direction);
        Objects.requireNonNull(packetType, "packetType");
        return this.idsByPacketType.get(packetType)[row];
    }

    /**
     * Returns the table as the three numbers a reader wants when a definition turns out to cost
     * more than expected.
     *
     * <p>Counting the registrations means reading every slot, so this walks the whole table rather
     * than a summary of it. That is bounded by the same {@code 2097152} slots {@code AC1011} caps
     * the definition at and by nothing else, which puts it several orders of magnitude above every
     * other method here - it belongs in a log line or a debugger, never on a path a packet takes.
     *
     * @return the number of phases, the number of registrations and the number of id slots those
     * registrations reserved
     */
    @Override
    public @NotNull String toString() {
        int registrations = 0;
        int slots = 0;
        for (final Codec<? extends Packet<?>>[] row : this.codecs) {
            slots += row.length;
            for (final Codec<? extends Packet<?>> codec : row) {
                if (codec != null) {
                    registrations++;
                }
            }
        }
        return "ProtocolTable[" + this.phases.length + " phases, " + registrations
                + " registrations, " + slots + " id slots]";
    }

    /**
     * Returns which row a phase and direction address.
     *
     * <p>Directions are laid out inside a phase rather than beside it, so that the two rows one
     * phase owns sit next to each other and a phase's whole table is one contiguous stretch.
     *
     * <p>The bounds check happens here, before the multiplication, and it is the reason this is one
     * shared helper rather than the same expression written three times. {@code int} multiplication
     * wraps silently: {@code Integer.MIN_VALUE * 2} is {@code 0}, so the whole band from
     * {@code Integer.MIN_VALUE} upward maps onto row indexes a table really has, and an index
     * checked only by the array access it produces would answer some other phase's row instead of
     * refusing. That would also make an index assigned by one protocol usable against another
     * protocol's table whenever the second happens to be large enough, which is exactly what
     * assigning the index per table rather than per phase identity exists to prevent.
     *
     * @param phaseIndex the phase to address
     * @param direction  the direction to address
     * @return the row index into {@link #codecs} and {@link #listeners}
     * @throws NullPointerException      if the direction is {@code null}
     * @throws IndexOutOfBoundsException if the phase index is not one this table assigned
     */
    private int rowOf(final int phaseIndex, final @NotNull PacketDirection direction) {
        Objects.requireNonNull(direction, "direction");
        Objects.checkIndex(phaseIndex, this.phases.length);
        return phaseIndex * DIRECTIONS + direction.ordinal();
    }
}
