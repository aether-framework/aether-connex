package de.splatgames.aether.connex.examples.roster;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/**
 * One entry of a roster: a seat, and the roles claimed with it.
 *
 * <p>This packet is the one a schema declares. {@code roster.connex}, beside this file in the
 * module's resources, states its package, its name, the phase and direction it travels in, and the
 * two components below in exactly this order; running
 * {@code de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator} over that schema produces the
 * decode half. What no schema states is the listener a packet is dispatched to, so this type - the
 * record, its {@link #write(PacketBuffer) write} and its {@link #handle(RosterEntryListener)
 * handle} - stays hand-written, and the two halves have to agree component for component or the
 * generated file does not compile beside it.
 *
 * <p>The write half is this method and never a generated one, which is why the order here is the
 * order the schema lists: a seat as a variable-length integer, then the number of roles, then each
 * role as a length-prefixed string. A seat is never negative, so it is written as a {@code VAR_INT}
 * rather than as a zig-zag one and costs a single byte for every seat a hall is likely to have.
 *
 * <p>Neither bound the schema states is enforced here. Five roles, or a role of a hundred bytes,
 * are written in full by this method and refused by the peer's generated decode with
 * {@code AC2007} for the count and {@code AC2003} for the role; that is the schema's own statement
 * about what a reader accepts, and repeating it on the write side would put the same number in two
 * places that could then disagree. The seat is a different kind of bound: {@code 0} through
 * {@code 2097151} is not a limit the schema states, it is the whole range a plain {@code VAR_INT}
 * can encode, so the canonical constructor below refuses a seat outside it - that check belongs to
 * the encoding this component declares, not to the schema's read.
 *
 * {@snippet lang=java :
 * // Travels TO_ACCEPTOR, which the schema states and the generated codec reports back.
 * connection.send(new RosterEntryPacket(3, List.of("scribe", "timekeeper")));
 * }
 *
 * @param seat  the seat this entry claims
 * @param roles the roles claimed with that seat, in the order they are written
 * @author Erik Pförtner
 * @since 0.1.0
 */
public record RosterEntryPacket(int seat, @NotNull List<String> roles)
        implements Packet<RosterEntryListener> {

    /**
     * A plain {@code VAR_INT}'s reader refuses a fourth byte, so this is the widest value
     * {@link PacketBuffer#writeVarInt(int)} accepts. This bound belongs to the encoding a {@code seat}
     * declares in {@code roster.connex} - unlike {@link #roles} below, whose bound belongs to the
     * schema's read and is deliberately not enforced here.
     */
    private static final int LARGEST_SEAT = 2_097_151;

    /**
     * Creates a roster entry over a seat and the roles claimed with it.
     *
     * <p>The roles are copied, so a list a caller keeps writing to afterwards does not change what
     * this packet writes.
     *
     * <p>The seat is checked here, and this is not the schema bound the class javadoc above says is
     * deliberately not enforced: {@code 0} through {@code 2097151} is not a limit {@code roster.connex}
     * states, it is the whole range a plain {@code VAR_INT} can encode, the same range
     * {@link PacketBuffer#writeVarInt(int)} enforces on the write side. That is a property of the
     * encoding this component declares, not a limit the schema states, so it belongs to this
     * constructor rather than to the read.
     *
     * @param seat  the seat this entry claims, between {@code 0} and {@code 2097151}
     * @param roles the roles claimed with that seat
     * @throws NullPointerException     if the roles are {@code null} or hold a {@code null} role
     * @throws IllegalArgumentException if the seat is negative or larger than {@code 2097151}
     */
    public RosterEntryPacket {
        Objects.requireNonNull(roles, "roles");
        if (seat < 0 || seat > LARGEST_SEAT) {
            throw new IllegalArgumentException("A seat spans 0 to " + LARGEST_SEAT
                    + " because it is written as a plain VarInt, but was " + seat + ".");
        }
        roles = List.copyOf(roles);
    }

    @Override
    public void write(final @NotNull PacketBuffer buffer) {
        buffer.writeVarInt(this.seat);
        buffer.writeVarInt(this.roles.size());
        for (final String role : this.roles) {
            buffer.writeString(role);
        }
    }

    @Override
    public void handle(final @NotNull RosterEntryListener listener) {
        listener.onRosterEntry(this);
    }
}
