package de.splatgames.aether.connex.api.annotation;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import org.jetbrains.annotations.NotNull;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares that a type is a packet, and names the phase and the direction its registration belongs
 * to.
 *
 * <p>The type this is written on is the packet; the two elements say where it is filed. Both are
 * mandatory and neither has a default, so a declaration that leaves one out does not compile: a
 * packet without a phase or without a direction is not a packet, and a default would file it
 * somewhere nobody chose rather than say so.
 *
 * <h2>The phase is a name, the direction is the enum itself</h2>
 *
 * <p>An annotation element may be a primitive, a {@link String}, a {@link Class}, an enum type, an
 * annotation type or an array of one of those.
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} is already an enum, so
 * {@link #direction()} names it directly and no value outside the two it declares can be written
 * here at all.
 *
 * <p>{@link de.splatgames.aether.connex.api.protocol.PhaseId} is none of those things - it is a
 * final class with a validating factory - so {@link #phase()} is the name rather than the identity,
 * and the identity is produced by
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)} where the
 * registration is generated. That call is also where a name {@code PhaseId} refuses is refused: an
 * empty name, or one carrying whitespace, a control character, a format character or an unpaired
 * surrogate. No annotation element can refuse those at the declaration, which is a property of
 * {@code PhaseId} rather than a gap here.
 *
 * <h2>What this annotation does not name</h2>
 *
 * <p>A registration has six parts: a phase, a direction, an id, the packet type, the listener
 * interface and a codec. This annotation names the phase, the direction and - by sitting on it -
 * the packet type. The id, the listener and the codec are not here, and nothing in this package
 * assigns an id: whatever builds the registration from this declaration has to supply one by some
 * means outside this annotation's own element list, because no element here is a candidate for it.
 *
 * <h2>Retention</h2>
 *
 * <p>{@link RetentionPolicy#SOURCE}. This is a declaration a processor reads during a compilation
 * round, not state a packet carries: a compiled packet class holds no trace of it, and nothing
 * looks it up reflectively at runtime. That keeps the statement in
 * {@code de.splatgames.aether.connex.api.packet}'s own documentation true - which phase and
 * direction a packet belongs to is settled where it is registered, and this annotation is read to
 * write that registration rather than consulted in place of it.
 *
 * {@snippet lang=java :
 * import de.splatgames.aether.connex.api.packet.Packet;
 *
 * @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
 * public record LoginRequest(
 *         @Wire.Text(maxBytes = 16) String username,
 *         @Wire(Wire.Encoding.VAR_INT) int protocolVersion)
 *         implements Packet<LoginListener> {
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(username());
 *         buffer.writeVarInt(protocolVersion());
 *     }
 *
 *     @Override
 *     public void handle(LoginListener listener) {
 *         listener.onLoginRequest(this);
 *     }
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Wire
 * @since 0.1.0
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface PacketType {

    /**
     * The name of the phase this packet belongs to, such as {@code handshake} or {@code login}.
     *
     * <p>A name rather than a
     * {@link de.splatgames.aether.connex.api.protocol.PhaseId}, because an annotation element
     * cannot be typed as one. The name is turned into an identity by
     * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)}, which is where
     * a name that would print as something else in a diagnostic is rejected.
     *
     * @return the name of the phase this packet is registered in
     */
    @NotNull String phase();

    /**
     * The direction this packet travels.
     *
     * <p>Absolute rather than relative to whoever is looking: one protocol definition describes both
     * halves of a conversation, so a direction says whether the packet moves towards the peer that
     * opened the connection or towards the peer that accepted it.
     *
     * @return the direction this packet is registered under
     */
    @NotNull PacketDirection direction();
}
