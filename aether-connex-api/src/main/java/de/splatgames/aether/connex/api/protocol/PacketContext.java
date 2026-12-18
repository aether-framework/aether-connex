package de.splatgames.aether.connex.api.protocol;

import org.jetbrains.annotations.NotNull;

import java.io.Serializable;
import java.util.Objects;

/**
 * Which packet: its phase, its direction and its id.
 *
 * <p>The three travel together or not at all. An id is registered per phase and per direction, so
 * none of the three identifies a packet on its own, and there is no point in a report that knows
 * two of them. Bundling them into one value is what lets
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException#context()} answer
 * "which packet" with a single present-or-absent value instead of three accessors that would each
 * have to admit to knowing nothing.
 *
 * <h2>Two readers, one value</h2>
 *
 * <p>A violation names the packet it was raised for, and an {@link UnexpectedPacketPolicy} callback
 * is told about the packet no phase expected. Those are the same three values asked for by two
 * questions, which is why this type lives here rather than beside either of them: {@code protocol}
 * is the package that reaches none of the others, so a value declared here can be named from
 * anywhere in the module, and a value declared anywhere else could not be named from a policy
 * callback at all.
 *
 * <h2>When there is no context</h2>
 *
 * <p>A violation raised while a frame is still being taken apart has no context to carry. The first
 * variable-length integer in a frame is the packet id itself, so a buffer that rejects an over-long
 * or non-canonical one has not learned an id yet and cannot invent one: a phase named
 * {@code unknown} and an id of {@code -1} are both values a reader would have to know to distrust.
 * Such a violation is built without a context and reports
 * {@link java.util.Optional#empty()} instead. A policy callback is never in that position, because
 * the id is what established the packet was unexpected in the first place.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * PacketContext context = new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);
 *
 * context.phase().name();  // "login"
 * context.packetId();      // 7
 * context.toString();      // "phase login, TO_ACCEPTOR, packet id 7"
 * }
 *
 * @param phase     the phase the connection was in when the packet arrived
 * @param direction the direction the packet was traveling
 * @param packetId  the id the packet was registered or received under, as it appeared on the wire
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException
 * @see UnexpectedPacketPolicy
 * @see PhaseId
 * @see PacketDirection
 * @since 0.1.0
 */
public record PacketContext(@NotNull PhaseId phase,
                            @NotNull PacketDirection direction,
                            int packetId) implements Serializable {

    /**
     * Creates the context of one packet.
     *
     * @param phase     the phase the connection was in when the packet arrived
     * @param direction the direction the packet was traveling
     * @param packetId  the id the packet was registered or received under
     * @throws NullPointerException if the phase or the direction is {@code null}
     */
    public PacketContext {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(direction, "direction");
    }

    /**
     * Returns the context as the fragment a violation message quotes, such as
     * {@code phase login, TO_ACCEPTOR, packet id 7}.
     *
     * <p>The record's generated rendering names the components rather than reading as a sentence,
     * and this value exists to be read inside a log line. Rendering it the way
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException#getMessage()}
     * needs it keeps one spelling of the context in the whole framework rather than one here and
     * another at every place that formats it.
     *
     * @return the phase, the direction and the packet id, in that order, as one readable fragment
     */
    @Override
    public @NotNull String toString() {
        return "phase " + this.phase.name() + ", " + this.direction + ", packet id " + this.packetId;
    }
}
