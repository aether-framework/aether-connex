package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns a checked protocol definition into the frozen table the engine reads per packet.
 *
 * <p>The one place a {@link ProtocolTable} comes into being, and the place a phase is given the
 * index it is addressed by for the rest of that table's life. Everything below happens once, at
 * startup, and nothing it produces is ever written to again.
 *
 * <h2>Why no map is built for the phase index</h2>
 *
 * <p>A {@link de.splatgames.aether.connex.api.registry.Protocol} publishes its phases in name order
 * and its registrations in phase, direction and id order - the same phase order, by construction.
 * So the two lists are walked in step, one pointer each, and every registration's phase index falls
 * out of the walk. Building a {@code Map<PhaseId, Integer>} to answer the same question would box
 * every index, hash every name and leave a structure behind that the table would then have to
 * promise never to read on a lookup. Not building it is cheaper and shorter than promising not to
 * use it.
 *
 * <h2>The one map, and where it stops</h2>
 *
 * <p>Grouping the registrations by packet class has no such order to fall out of, so that one is a
 * map, built here and read here. What it produces is the reverse half of the table - for one packet
 * class, the id it carries in each row - and that half is attached to the classes themselves rather
 * than kept in the map, because a class has no dense integer an array could be indexed by and the
 * map must not be what an encode consults. Every registered class's answer is computed before the
 * table is returned, so a connection reads a value that was already there.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances and no mutable state. The table it returns is immutable and safe to
 * publish to every connection.
 *
 * {@snippet lang=java :
 * Protocol protocol = new PacketRegistry()
 *         .declarePhase(PhaseId.of("login"))
 *         .declareInitialPhase(PhaseId.of("login"))
 *         .register(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 0x00,
 *                 LoginRequest.class, LoginListener.class, LoginRequest.CODEC)
 *         .build();
 *
 * ProtocolTable table = ProtocolTables.of(protocol);
 * }
 *
 * @author Erik Pförtner
 * @see ProtocolTable
 * @since 0.1.0
 */
public final class ProtocolTables {

    /**
     * The row every phase and direction with nothing registered in it shares. Zero-length and
     * therefore unwritable, so sharing one instance across a whole table is a saving with no
     * aliasing to reason about.
     */
    private static final Codec<?>[] NO_CODECS = new Codec<?>[0];

    /**
     * {@link #NO_CODECS} for the listener rows, shared for the same reason.
     */
    private static final Class<?>[] NO_LISTENERS = new Class<?>[0];

    /**
     * Prevents instantiation.
     *
     * <p>A factory is called, never constructed: an instance would hold nothing that the protocol
     * handed in does not already say.
     */
    private ProtocolTables() {
    }

    /**
     * Freezes a protocol into the table the engine indexes by phase, direction and wire id.
     *
     * <p>Each phase takes the index of its position in
     * {@link de.splatgames.aether.connex.api.registry.Protocol#phases()}, so the indexes are dense
     * and the table has no unused row. Each phase and direction takes a pair of arrays as long as
     * the highest id registered in it - which is the cost {@link ProtocolTable} documents. Each
     * distinct packet class takes one array of its own beside that, as long as the table has rows,
     * holding the id that class carries in each of them.
     *
     * <p>Nothing is refused here and nothing needs to be. A {@code Protocol} exists only as what
     * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#build()} returns, and that
     * call has already refused an id no plain {@code VarInt} can carry with {@code AC1010} and a
     * definition whose rows add up to more slots than one protocol may reserve with {@code AC1011}.
     * Both belong there rather than here because that is the only layer that can name the lines
     * that wrote them, and repeating either check would be a second place for the number to live.
     *
     * @param protocol the checked definition to freeze
     * @return the frozen table, which nothing can change afterwards
     * @throws NullPointerException if the protocol is {@code null}
     */
    public static @NotNull ProtocolTable of(final @NotNull Protocol protocol) {
        Objects.requireNonNull(protocol, "protocol");

        final List<PhaseId> declared = protocol.phases();
        final List<Protocol.Registration> registrations = protocol.registrations();
        final PhaseId[] phases = declared.toArray(new PhaseId[0]);
        final int rowCount = phases.length * ProtocolTable.DIRECTIONS;

        final int[] rowOfRegistration = new int[registrations.size()];
        final int[] highestId = new int[rowCount];
        Arrays.fill(highestId, -1);
        assignRows(phases, registrations, rowOfRegistration, highestId);

        final Codec<? extends Packet<?>>[][] codecs = codecRows(highestId);
        final Class<? extends PacketListener>[][] listeners = listenerRows(highestId);
        final Map<Class<?>, int[]> idsByPacketType = new LinkedHashMap<>();
        for (int index = 0; index < registrations.size(); index++) {
            final Protocol.Registration registration = registrations.get(index);
            final int row = rowOfRegistration[index];
            codecs[row][registration.packetId()] = registration.codec();
            listeners[row][registration.packetId()] = registration.listenerType();
            final int[] idsPerRow = idsByPacketType.computeIfAbsent(
                    registration.packetType(), type -> emptyIdsPerRow(rowCount));
            // Unreachable through the public surface, for the reason assignRows states about its
            // own guard: AC1013 refuses a class registered twice in one phase and direction, and a
            // definition carrying it never builds. Kept because without it the second registration
            // would overwrite the first in silence and this table would answer one of two ids with
            // nothing left to say which one it picked.
            if (idsPerRow[row] != ProtocolTable.NOT_REGISTERED) {
                throw new IllegalArgumentException(
                        "This protocol registers " + registration.packetType().getName()
                                + " twice in phase \"" + registration.phase().name() + "\" "
                                + registration.direction() + ", under ids " + idsPerRow[row]
                                + " and " + registration.packetId() + ". A protocol that builds "
                                + "cannot be in this state, so whatever produced this one did not "
                                + "go through PacketRegistry.build().");
            }
            idsPerRow[row] = registration.packetId();
        }
        return new ProtocolTable(phases, codecs, listeners, packetIdsOf(idsByPacketType, rowCount));
    }

    /**
     * Returns one packet class's ids with every row still empty.
     *
     * @param rowCount how many rows the table has, which is every row a class could carry an id in
     * @return an array of that length holding nothing but {@link ProtocolTable#NOT_REGISTERED}
     */
    private static int[] emptyIdsPerRow(final int rowCount) {
        final int[] ids = new int[rowCount];
        Arrays.fill(ids, ProtocolTable.NOT_REGISTERED);
        return ids;
    }

    /**
     * Returns the reverse half of the table: for one packet class, the id it carries in each row.
     *
     * <p>A class has no dense integer identity, so this is the one part of the table an array
     * cannot be indexed by directly. It is attached to the class itself instead, the way a static
     * field would be, and every registered class's answer is computed here rather than on the path
     * a packet takes - which is what the loop below does, and the only reason it exists.
     *
     * <p>The map is read once per class and never again for a class already asked about, so no
     * encode reaches it: every class this protocol registers has been asked about before the table
     * is returned, and the only class that can still reach it is one this protocol registers
     * nowhere - which is answered once, remembered like any other, and refused by the caller.
     *
     * @param idsByPacketType the id each registered class carries in each row
     * @param rowCount        how many rows the table has, which is the length of every array above
     * @return the reverse half, already computed for every class the protocol registers
     */
    private static @NotNull ClassValue<int[]> packetIdsOf(
            final @NotNull Map<Class<?>, int[]> idsByPacketType,
            final int rowCount) {
        final int[] registeredNowhere = new int[rowCount];
        Arrays.fill(registeredNowhere, ProtocolTable.NOT_REGISTERED);
        final ClassValue<int[]> packetIds = new ClassValue<>() {
            @Override
            protected int[] computeValue(final Class<?> type) {
                return idsByPacketType.getOrDefault(type, registeredNowhere);
            }
        };
        for (final Class<?> packetType : idsByPacketType.keySet()) {
            packetIds.get(packetType);
        }
        return packetIds;
    }

    /**
     * Walks the registrations in step with the phases, recording which row each registration belongs
     * to and how far that row has to reach.
     *
     * <p>Both lists are in phase name order, so the phase pointer only ever moves forward: a
     * registration whose phase is not the one under the pointer belongs to a later phase, never an
     * earlier one. That is the whole reason no lookup structure is needed here.
     *
     * @param phases            the declared phases in the order their indexes are assigned
     * @param registrations     the registrations in phase, direction and id order
     * @param rowOfRegistration filled with the row each registration belongs to, by position
     * @param highestId         filled with the highest id in each row, left at {@code -1} for a row
     *                          nothing is registered in
     */
    private static void assignRows(final @NotNull PhaseId[] phases,
                                   final @NotNull List<Protocol.Registration> registrations,
                                   final int[] rowOfRegistration,
                                   final int[] highestId) {
        int phaseIndex = 0;
        for (int index = 0; index < registrations.size(); index++) {
            final Protocol.Registration registration = registrations.get(index);
            while (phaseIndex < phases.length && !phases[phaseIndex].equals(registration.phase())) {
                phaseIndex++;
            }
            // Unreachable through the public surface: Protocol's constructor is package-private in
            // another module, build() is its only caller, and AC1000 refuses a definition that
            // registers into a phase it did not declare. It is kept because the invariant it
            // defends is another module's - one change to the canonical order and this walk starts
            // running off the end - and because deleting it does not remove the failure, only its
            // name: the row index below would then index the arrays out of bounds, which is an
            // ArrayIndexOutOfBoundsException from a private helper instead of a sentence naming the
            // phase and the module boundary it came from.
            if (phaseIndex == phases.length) {
                throw new IllegalArgumentException(
                        "This protocol registers " + registration.packetType().getName()
                                + " in phase \"" + registration.phase().name()
                                + "\", which it does not declare. A protocol that builds cannot be "
                                + "in this state, so whatever produced this one did not go through "
                                + "PacketRegistry.build().");
            }
            final int row = phaseIndex * ProtocolTable.DIRECTIONS + registration.direction().ordinal();
            rowOfRegistration[index] = row;
            if (registration.packetId() > highestId[row]) {
                highestId[row] = registration.packetId();
            }
        }
    }

    /**
     * Allocates one codec row per phase and direction, each as long as its highest registered id.
     *
     * <p>The cast is unchecked because {@code Codec<? extends Packet<?>>[]} is not a reifiable type
     * and no array of it can be created directly. It is sound: this method is the only thing that
     * ever creates one of these arrays and {@link #of} is the only thing that ever writes into one,
     * from {@code Registration#codec()}, which is typed as exactly that.
     *
     * @param highestId the highest id in each row, {@code -1} where nothing is registered
     * @return the empty rows, ready to be filled
     */
    @SuppressWarnings("unchecked")
    private static @NotNull Codec<? extends Packet<?>>[][] codecRows(final int[] highestId) {
        final Codec<? extends Packet<?>>[][] rows =
                (Codec<? extends Packet<?>>[][]) new Codec<?>[highestId.length][];
        for (int row = 0; row < highestId.length; row++) {
            rows[row] = highestId[row] < 0
                    ? (Codec<? extends Packet<?>>[]) NO_CODECS
                    : (Codec<? extends Packet<?>>[]) new Codec<?>[highestId[row] + 1];
        }
        return rows;
    }

    /**
     * Allocates one listener row per phase and direction, laid out exactly as the codec rows are.
     *
     * <p>Unchecked for the same reason {@link #codecRows(int[])} is, and sound for the same reason:
     * every element written comes from {@code Registration#listenerType()}.
     *
     * @param highestId the highest id in each row, {@code -1} where nothing is registered
     * @return the empty rows, ready to be filled
     */
    @SuppressWarnings("unchecked")
    private static @NotNull Class<? extends PacketListener>[][] listenerRows(final int[] highestId) {
        final Class<? extends PacketListener>[][] rows =
                (Class<? extends PacketListener>[][]) new Class<?>[highestId.length][];
        for (int row = 0; row < highestId.length; row++) {
            rows[row] = highestId[row] < 0
                    ? (Class<? extends PacketListener>[]) NO_LISTENERS
                    : (Class<? extends PacketListener>[]) new Class<?>[highestId[row] + 1];
        }
        return rows;
    }
}
