package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The packet a parse is currently reading component lines into.
 *
 * <p>This language has no brackets: a {@code packet} line opens a packet and the next {@code packet}
 * or {@code package} line closes it. Everything a parse learns between those two lines accumulates
 * here, and a packet is built out of it only once it turns out to be complete.
 *
 * <h2>Why it is not a {@link Grammar.Packet}</h2>
 *
 * <p>Because the model refuses to hold anything incomplete or contradictory, which is exactly what a
 * half-read declaration is. {@link Grammar.Packet} checks its own arguments and throws; a parse must
 * not throw for anything a schema author wrote. So the accumulation is a mutable thing of its own,
 * and the model is reached once, at the end, by
 * {@link #buildOrNull()}.
 *
 * <h2>What the name sets are for</h2>
 *
 * <p>Two of the three name sets exist because the generated decode reserves locals a component name
 * can collide with. A component's name may collide with a count or an index local derived from a
 * repeated component - in either order, which is why both what has been declared and what repeats
 * are remembered rather than only one of them.
 *
 * <h2>Thread safety</h2>
 *
 * <p>None. One of these belongs to one parse, and a parse runs on one thread.
 *
 * @author Erik Pförtner
 * @see Parser
 * @since 0.1.0
 */
final class PendingPacket {

    /**
     * The components read so far, in the order the file declares them, which is the order the wire
     * form has.
     */
    private final List<Grammar.Component> components = new ArrayList<>();

    /**
     * Every component name already declared, so a repeat is refused and so a later repeated
     * component can be checked against them.
     */
    private final Set<String> componentNames = new HashSet<>();

    /**
     * Every repeated component's name, so a later component can be checked against the locals those
     * derive.
     */
    private final Set<String> repeatedNames = new HashSet<>();

    /**
     * The package in force where the packet line was read, or {@code null} if none was.
     */
    private @Nullable String packageName;

    /**
     * The packet's name, set only once it has been accepted and found not to be a repeat.
     */
    private @Nullable String name;

    /**
     * The phase the packet belongs to, or {@code null} if the word naming it was refused.
     */
    private @Nullable PhaseId phase;

    /**
     * The direction the packet travels in, or {@code null} if the word naming it was refused.
     */
    private @Nullable PacketDirection direction;

    /**
     * Records which package this packet's codec would be generated into.
     *
     * @param packageName the package in force where the packet line was read
     */
    void packageName(final @NotNull String packageName) {
        this.packageName = packageName;
    }

    /**
     * Returns the package in force where this packet was declared.
     *
     * @return the package, or {@code null} if no package line was in force
     */
    @Nullable String packageName() {
        return this.packageName;
    }

    /**
     * Records the packet's own name.
     *
     * <p>Set only once the name has been accepted and found not to be a repeat, so a packet left
     * without one is a packet that will not be built.
     *
     * @param name the packet's name
     */
    void name(final @NotNull String name) {
        this.name = name;
    }

    /**
     * Records the phase the packet belongs to, or that it has none because the word was refused.
     *
     * @param phase the phase, or {@code null} if the word naming it was refused
     */
    void phase(final @Nullable PhaseId phase) {
        this.phase = phase;
    }

    /**
     * Records the direction the packet travels in, or that it has none because the word was refused.
     *
     * @param direction the direction, or {@code null} if the word naming it was refused
     */
    void direction(final @Nullable PacketDirection direction) {
        this.direction = direction;
    }

    /**
     * Adds one component to the packet, in the order the file declares them.
     *
     * @param component the component, already checked
     */
    void add(final @NotNull Grammar.Component component) {
        this.components.add(component);
    }

    /**
     * Records a component name, and answers whether it is the first of that name.
     *
     * @param name the component's name
     * @return whether the name was not already declared in this packet
     */
    boolean declare(final @NotNull String name) {
        return this.componentNames.add(name);
    }

    /**
     * Records that a component repeats, so that later components can be checked against the locals
     * derived from it.
     *
     * @param name the repeated component's name
     */
    void markRepeated(final @NotNull String name) {
        this.repeatedNames.add(name);
    }

    /**
     * Returns whether a name is a local derived from a repeated component declared further up.
     *
     * @param name the name a component line states
     * @return whether the generated decode would already have taken it
     */
    boolean isDerivedFromARepeatedComponentAbove(final @NotNull String name) {
        for (final String repeated : this.repeatedNames) {
            if (Grammar.derivesLocal(repeated, name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the first component already declared whose name is a local derived from this repeated
     * component, or {@code null} if none is.
     *
     * <p>The collision runs the other way from
     * {@link #isDerivedFromARepeatedComponentAbove(String)}: this is the repeated component arriving
     * last, and what it collides with is a name declared above it. The colliding name is returned
     * rather than a plain answer, because the refusal quotes it.
     *
     * @param repeatedName the repeated component's name
     * @return the declared name it collides with, or {@code null}
     */
    @Nullable String firstDeclaredNameDerivedFrom(final @NotNull String repeatedName) {
        for (final String declared : this.componentNames) {
            if (Grammar.derivesLocal(repeatedName, declared)) {
                return declared;
            }
        }
        return null;
    }

    /**
     * Builds the packet, or answers {@code null} where the declaration never became complete.
     *
     * <p>Anything missing means a mistake has already been reported against the line that should
     * have supplied it, so this is silent: reporting again here would report one mistake twice.
     *
     * @return the packet, or {@code null} if the declaration was incomplete
     */
    @Nullable Grammar.Packet buildOrNull() {
        if (this.packageName == null || this.name == null
                || this.phase == null || this.direction == null) {
            return null;
        }
        return new Grammar.Packet(this.packageName, this.name, this.phase, this.direction,
                this.components);
    }
}
