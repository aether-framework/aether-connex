package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Describable;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A finished protocol definition: every phase it declares, the phase a connection starts in, which
 * phase may follow which, the policy each phase answers an unexpected packet with, what each phase
 * requires of the channel underneath it, and every packet registered under a phase and a direction.
 *
 * <p>This is what {@link PacketRegistry#build()} produces once every mistake in a definition has
 * been looked for and none was found. It is a value: it has no method that changes it, no accessor
 * that hands out a collection anything can be added to, and no constructor a caller can reach. A
 * protocol comes out of a build or it does not exist, which is what makes "this definition was
 * checked" a property of the type rather than a habit of its callers.
 *
 * <h2>Why this is a separate type rather than a frozen registry</h2>
 *
 * <p>A registry that froze itself and handed back a narrowed view of itself would still carry
 * {@code register} on the object a caller holds, and the promise that nothing can change it would
 * become a runtime refusal - a third answer to a mistake, in a framework that has exactly two. Here
 * there is no method to refuse: the surface below is the whole of it, and a reader checks the
 * promise by reading a class rather than by reasoning about a flag.
 *
 * <p>A registry may therefore be built more than once, and each build is an independent snapshot.
 * Registering another packet afterwards changes nothing about a protocol already produced.
 *
 * <h2>Which phase may follow which</h2>
 *
 * <p>A connection starts in {@link #initialPhase()} and leaves it only along a transition the
 * definition declared, which {@link #allowsTransition(PhaseId, PhaseId)} answers. A transition is
 * directional: that {@code login} may be followed by {@code play} says nothing about {@code play}
 * being followed by {@code login}, because that is how protocols actually run. A phase does not
 * follow itself either unless the definition said so - declaring a phase says which packets it
 * carries, not that a connection may re-enter it.
 *
 * <p>A protocol that declares no transition at all is ordinary rather than incomplete: a
 * single-phase protocol never switches and must not be made to write down a self-loop to say so.
 * What the absence means is that no switch is legal, never that every switch is - an empty answer
 * from a phase graph is the one that refuses, because the alternative is a definition that
 * accidentally permits everything by saying nothing.
 *
 * <h2>What each phase declared about itself</h2>
 *
 * <p>{@link #attributes(PhaseId)} answers everything a phase was declared with: its policy, what
 * it requires of the channel its packets travel over, and where its packets are handled.
 * {@link #policy(PhaseId)} and {@link #securityLevel(PhaseId)} are that same lookup narrowed to the
 * two attributes asked for on their own most often, and an attribute the declaration never named
 * answers its own default rather than nothing at all.
 *
 * <p>Every transition this protocol allows runs in a direction those levels permit, which is
 * checked once when the definition is built and needs no re-checking here: a definition declaring a
 * transition into a phase that requires less than the phase being left never becomes a protocol at
 * all.
 *
 * <h2>What equality means, exactly</h2>
 *
 * <p>Two protocols are equal when they start in the same phase, declare the same phases with equal
 * attributes, allow the same transitions between them and hold the same registrations, and a
 * registration compares by its phase, its direction, its id, its packet class, its listener class
 * <em>and its codec</em>. The codec participates on purpose: two protocols that
 * agree about every id and disagree about how one of them is read are not the same protocol, and a
 * cache or a comparison that treated them as one would serve a definition that decodes differently.
 *
 * <p>The consequence is worth stating rather than leaving to be discovered, because it decides
 * whether "the same definition built twice is equal" holds for a given definition:
 *
 * <ul>
 *   <li>{@link PhaseId} is equal by name, and {@link PacketDirection}, {@link SecurityLevel} and
 *       {@link de.splatgames.aether.connex.api.protocol.DispatchMode} are enums, so the coordinates
 *       and those attributes always compare equal.</li>
 *   <li>A {@link Class} is equal by identity, which for two builds in one JVM is the same class
 *       object.</li>
 *   <li>{@link UnexpectedPacketPolicy#close()} and {@link UnexpectedPacketPolicy#drop()} are
 *       singletons. {@link UnexpectedPacketPolicy#custom(UnexpectedPacketPolicy.Callback)} compares
 *       by the callback it holds, so two builds are equal only when they pass the same callback
 *       object - a lambda written out at each of two call sites is two objects.</li>
 *   <li><b>A codec compares however its own class compares.</b> {@link Codec} states no
 *       {@code equals} contract, and every codec published by {@code aether-connex-codec} is a
 *       {@code record}, so two independently built codecs from those factories are equal. A codec
 *       written by hand as a plain class has identity equality, and two builds that each construct
 *       their own instance of it produce protocols that are <em>not</em> equal. The fix is to hold
 *       that codec in a constant both builds name, or to declare it as a {@code record}.</li>
 * </ul>
 *
 * <p>So "equal" here means "the same definition", including the behavior a registration names, and
 * never "the same shape with the behavior ignored". A definition whose codecs and callbacks are
 * values compares equal across builds; one that constructs fresh identity-equal objects each time
 * does not, and that is a property of what it named rather than of this type.
 *
 * <h2>Reading a definition back</h2>
 *
 * <p>{@link #toString()} is the summary a log line has room for: where the protocol starts and how
 * many phases, transitions and registrations it holds. {@link #describe()} is the same summary as
 * its first line followed by the lists themselves - every phase with what it was declared with and
 * what may follow it, then every registration with its phase, its direction and its id. Both exist
 * because they answer at two widths, and neither restates the other: the description's first line
 * <em>is</em> what {@code toString} returns, so a change to the summary changes both.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to publish to every connection and read from every event loop
 * without coordination. Nothing here is looked up on the per-packet path: the frozen table that is
 * read per packet is built from {@link #registrations()} by the engine, one module out, and
 * {@link #allowsTransition(PhaseId, PhaseId)} is asked once when a connection changes phase.
 *
 * {@snippet lang=java :
 * PhaseId login = PhaseId.of("login");
 * PhaseId play = PhaseId.of("play");
 *
 * Protocol protocol = new PacketRegistry()
 *         .declarePhase(login, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.close()))
 *         .declarePhase(play, PhaseAttributes.defaults()
 *                 .withPolicy(UnexpectedPacketPolicy.drop())
 *                 .withSecurityLevel(SecurityLevel.ENCRYPTED))
 *         .declareInitialPhase(login)
 *         .declareTransition(login, play)
 *         .register(login, PacketDirection.TO_ACCEPTOR, 0x00,
 *                 LoginRequest.class, LoginListener.class, LoginRequest.CODEC)
 *         .build();
 *
 * protocol.phases();                        // [login, play]
 * protocol.initialPhase();                  // login
 * protocol.policy(login);                   // close
 * protocol.securityLevel(play);             // ENCRYPTED
 * protocol.attributes(play).dispatchMode(); // EVENT_LOOP, because the declaration named no mode
 * protocol.allowsTransition(login, play);   // true
 * protocol.allowsTransition(play, login);   // false, a transition runs one way
 * protocol.registrations().getFirst().packetId();   // 0
 *
 * // Nothing hands out something that can be added to.
 * protocol.registrations().clear();         // UnsupportedOperationException
 * }
 *
 * @author Erik Pförtner
 * @see PacketRegistry
 * @see UnexpectedPacketPolicy
 * @since 0.1.0
 */
public final class Protocol implements Describable {

    /**
     * The answer {@link #allowsTransition(PhaseId, PhaseId)} gives for a phase nothing may follow.
     * A constant rather than a {@code Set.of()} written into that method, so that the one lookup a
     * phase change makes reaches an object that already exists whichever branch it takes.
     */
    private static final Set<PhaseId> NOTHING_MAY_FOLLOW = Set.of();

    /**
     * What each declared phase declares about itself. Immutable, and the record of which phases
     * exist at all: a phase is in this map exactly when the definition declared it.
     *
     * <p>One map rather than one per attribute, so that every attribute a phase can carry is
     * answered by one lookup and an attribute added later needs no map of its own. An attribute a
     * declaration never named is in here at its own default rather than absent, so
     * {@link #policy(PhaseId)}, {@link #securityLevel(PhaseId)} and everything else
     * {@link PhaseAttributes} carries answer for every declared phase without a default written
     * into the lookup.
     */
    private final Map<PhaseId, PhaseAttributes> attributes;

    /**
     * The phase a connection starts in, which the definition named rather than this type inferred.
     * Always one of {@link #phases()}: a definition naming any other never builds.
     */
    private final PhaseId initialPhase;

    /**
     * For each phase, the phases a connection may move to from it. Immutable at both levels, and
     * keyed by the phase being left, because the question asked at a phase change starts from where
     * the connection currently is. A phase nothing may follow is absent rather than present with an
     * empty set, which is what the definition produces: a transition is written down or it is not.
     */
    private final Map<PhaseId, Set<PhaseId>> transitions;

    /**
     * The declared phases in name order, held rather than derived on each call so that
     * {@link #phases()} allocates nothing and two reads answer in the same order.
     */
    private final List<PhaseId> phases;

    /**
     * Every registration, in phase, direction and id order - phase by name, direction by
     * {@link PacketDirection}'s own declared order ({@link PacketDirection#TO_ACCEPTOR} before
     * {@link PacketDirection#TO_INITIATOR}), then id. The order is canonical rather than the order
     * the definition was written in, so that two definitions differing only in the order their
     * registrations were made are the same protocol and any report over them reads the same twice.
     */
    private final List<Registration> registrations;

    /**
     * Binds a finished definition to its phases, its transitions and its registrations.
     *
     * <p>Package-private because {@link PacketRegistry#build()} is the only caller and the only place
     * the definition has been checked. A public constructor would be a second way to obtain a
     * protocol, and the one that had checked nothing.
     *
     * <p>Every argument is copied rather than held, at both levels for the transitions, so that a
     * registry told about another phase or another transition afterwards changes nothing about a
     * protocol it has already produced.
     *
     * @param attributes    what each declared phase declares about itself, already validated
     * @param initialPhase  the phase a connection starts in, already checked to be a declared one
     * @param transitions   for each phase, the phases that may follow it, already validated
     * @param registrations the registrations in canonical order, already validated
     */
    Protocol(final @NotNull Map<PhaseId, PhaseAttributes> attributes,
             final @NotNull PhaseId initialPhase,
             final @NotNull Map<PhaseId, Set<PhaseId>> transitions,
             final @NotNull List<Registration> registrations) {
        this.attributes = Map.copyOf(attributes);
        this.phases = this.attributes.keySet().stream().sorted().toList();
        this.initialPhase = initialPhase;
        final Map<PhaseId, Set<PhaseId>> frozen = new HashMap<>();
        transitions.forEach((from, targets) -> frozen.put(from, Set.copyOf(targets)));
        this.transitions = Map.copyOf(frozen);
        this.registrations = List.copyOf(registrations);
    }

    /**
     * Returns the phases this protocol declares, in name order.
     *
     * @return an immutable list of the declared phases, never empty, because one of them is the
     * phase {@link #initialPhase()} names and a definition that declares none never builds
     */
    public @NotNull List<PhaseId> phases() {
        return this.phases;
    }

    /**
     * Returns the phase a connection speaking this protocol starts in.
     *
     * <p>Named by the definition rather than inferred from the first phase it declared, and always
     * one of {@link #phases()}: a definition that names no initial phase, or one it never declared,
     * reports {@code AC1016} and never becomes a protocol.
     *
     * @return the phase a connection starts in
     */
    public @NotNull PhaseId initialPhase() {
        return this.initialPhase;
    }

    /**
     * Returns whether a connection in one phase may move to another.
     *
     * <p>Directional: a definition declaring that {@code login} may be followed by {@code play} has
     * said nothing about the reverse, and a phase may follow itself only where that was declared.
     * A phase this protocol does not declare is answered with {@code false} rather than refused,
     * because a switch to a phase that does not exist is exactly the switch this method is asked
     * about in order to refuse it - unlike {@link #policy(PhaseId)}, which has no answer to give for
     * a phase that was never declared and says so.
     *
     * <p>One lookup and no allocation, so it costs what it costs whether it is asked once or asked
     * on every phase change. It is not on the path a packet takes: a phase change is rare and a
     * wrong answer to it decodes every following packet against the wrong table, which is why the
     * answer is frozen here rather than recomputed from {@link #registrations()}.
     *
     * @param from the phase the connection is in
     * @param to   the phase it would move to
     * @return {@code true} if this protocol declared that transition
     * @throws NullPointerException if either phase is {@code null}
     */
    public boolean allowsTransition(final @NotNull PhaseId from, final @NotNull PhaseId to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return this.transitions.getOrDefault(from, NOTHING_MAY_FOLLOW).contains(to);
    }

    /**
     * Returns everything the given phase declares about itself.
     *
     * <p>The one lookup every other attribute accessor here is answered out of, and the one that
     * keeps answering when an attribute is added: a caller that reads the value rather than a named
     * attribute off it needs no new method when {@link PhaseAttributes} grows one. An attribute the
     * declaration never named answers its own default rather than nothing at all.
     *
     * @param phase the phase to look the attributes up for
     * @return what that phase was declared with, defaults included
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this protocol declares no such phase, which is a question
     *                                  about a phase that does not exist rather than a protocol
     *                                  definition error
     */
    public @NotNull PhaseAttributes attributes(final @NotNull PhaseId phase) {
        Objects.requireNonNull(phase, "phase");
        final PhaseAttributes declared = this.attributes.get(phase);
        if (declared == null) {
            throw new IllegalArgumentException(
                    "This protocol declares no phase named \"" + phase.name() + "\". It declares "
                            + this.phases + ".");
        }
        return declared;
    }

    /**
     * Returns what the given phase does about a packet that arrives where nothing is registered.
     *
     * <p>{@link #attributes(PhaseId)} narrowed to the one attribute most callers want, and the same
     * lookup: a caller that needs more than one attribute of a phase reads the value once instead of
     * asking here and again elsewhere.
     *
     * @param phase the phase to look the policy up for
     * @return the policy that phase was declared with
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this protocol declares no such phase, which is a question
     *                                  about a phase that does not exist rather than a protocol
     *                                  definition error
     */
    public @NotNull UnexpectedPacketPolicy policy(final @NotNull PhaseId phase) {
        return attributes(phase).policy();
    }

    /**
     * Returns what the given phase requires of the channel its packets travel over.
     *
     * <p>A phase whose declaration named no level answers {@link SecurityLevel#PLAINTEXT}, which
     * requires nothing. What this answers is a requirement the definition wrote down, never an
     * observation about any connection: nothing here knows whether a live channel meets it.
     *
     * <p>One property of these levels is already settled by the time a protocol exists, because a
     * definition declaring otherwise never builds: along every transition this protocol allows, the
     * phase being entered requires at least as much as the phase being left. A definition that
     * wrote a step downwards was refused with {@code AC1018}.
     *
     * @param phase the phase to look the level up for
     * @return the level that phase was declared with
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this protocol declares no such phase, which is a question
     *                                  about a phase that does not exist rather than a protocol
     *                                  definition error
     */
    public @NotNull SecurityLevel securityLevel(final @NotNull PhaseId phase) {
        return attributes(phase).securityLevel();
    }

    /**
     * Returns every registration this protocol holds, in phase, direction and id order - phase by
     * name, direction by {@link PacketDirection}'s own declared order
     * ({@link PacketDirection#TO_ACCEPTOR} before {@link PacketDirection#TO_INITIATOR}), then id.
     *
     * @return an immutable list of the registrations, empty if the definition registered none
     */
    public @NotNull List<Registration> registrations() {
        return this.registrations;
    }

    /**
     * Returns whether the other object is a protocol starting in the same phase, declaring the same
     * phases with equal attributes, allowing the same transitions and holding equal registrations.
     *
     * <p>What "equal registrations" means, and in particular how far it depends on the codecs a
     * definition named, is this type's own documentation above.
     *
     * @param other the object to compare against
     * @return {@code true} if the other object is a protocol with the same definition
     */
    @Override
    public boolean equals(final @Nullable Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof final Protocol that
                && this.initialPhase.equals(that.initialPhase)
                && this.attributes.equals(that.attributes)
                && this.transitions.equals(that.transitions)
                && this.registrations.equals(that.registrations);
    }

    /**
     * Returns a hash code consistent with {@link #equals(Object)}.
     *
     * @return a hash over the initial phase, the declared phases with their attributes, the
     * declared transitions and the registrations
     */
    @Override
    public int hashCode() {
        return Objects.hash(this.initialPhase, this.attributes, this.transitions,
                this.registrations);
    }

    /**
     * Returns the protocol as where it starts and a count of what it holds, for a log line that has
     * no room for the lists.
     *
     * <p>{@link #describe()} is this line followed by the lists it counts, for a reader who has
     * room for them.
     *
     * @return the phase a connection starts in, the number of declared phases, the number of
     * declared transitions and the number of registrations
     */
    @Override
    public @NotNull String toString() {
        int declaredTransitions = 0;
        for (final Set<PhaseId> targets : this.transitions.values()) {
            declaredTransitions += targets.size();
        }
        return "Protocol[starts in " + this.initialPhase.name() + ", " + this.phases.size()
                + " phases, " + declaredTransitions + " transitions, " + this.registrations.size()
                + " registrations]";
    }

    /**
     * Returns everything this definition declares, over as many lines as it takes.
     *
     * <p>Three parts, in this order and no other:
     *
     * <ol>
     *   <li>the headline, which is exactly what {@link #toString()} returns;</li>
     *   <li>the phases, in the name order {@link #phases()} answers in, each with what it was
     *       declared with and, in that same name order, the phases that may follow it;</li>
     *   <li>the registrations, in the phase, direction and id order {@link #registrations()} answers
     *       in, each naming its phase, its direction, its id, the packet class it files and the
     *       listener that class is handed to.</li>
     * </ol>
     *
     * <p>Both orders are the ones those two methods already guarantee, which is what makes the whole
     * string worth asserting against: two builds of one definition describe identically however
     * their declarations were written, and no part of the layout depends on a map's iteration order.
     * A packet and a listener are named by their simple names, because a description is read rather
     * than resolved - except where a simple name would not be the same string on the next run of the
     * program, or would not be a name at all, which {@link #describeType(Class)} exists to catch: a
     * lambda's own runtime class is named by the interface it implements instead, and a class with no
     * simple name of its own, such as an anonymous class, is named by its full one rather than by
     * nothing. <b>Two classes that share a simple name are not told apart by it</b>: a packet or a
     * listener declared as {@code one.Ping} and one declared as {@code two.Ping} describe identically
     * at the same coordinates, even though the two protocols that name them are not equal. A reader
     * who needs to tell them apart reads the definition itself rather than its description.
     *
     * <p>A protocol that registers nothing says so on one line rather than heading an empty list.
     *
     * {@snippet lang=java :
     * protocol.describe();
     * // Protocol[starts in login, 2 phases, 1 transitions, 1 registrations]
     * //   phases, in name order:
     * //     phase "login" declares PhaseAttributes[policy=close, securityLevel=PLAINTEXT,
     * //         dispatchMode=EVENT_LOOP], and may be followed by "play"
     * //     phase "play" declares PhaseAttributes[policy=drop, securityLevel=ENCRYPTED,
     * //         dispatchMode=EVENT_LOOP], and nothing may follow it
     * //   registrations, in phase, direction and id order:
     * //     phase login, TO_ACCEPTOR, packet id 0, LoginRequest handled by LoginListener
     * // A phase is one line. The two above are wrapped to fit this page, not by describe().
     * }
     *
     * @return the definition in full, with no trailing line separator
     */
    @Override
    public @NotNull String describe() {
        final Describable.Description description = Describable.Description.of(toString());
        description.entry("phases, in name order:");
        for (final PhaseId phase : this.phases) {
            description.detail(describePhase(phase));
        }
        if (this.registrations.isEmpty()) {
            description.entry("no registrations");
            return description.render();
        }
        description.entry("registrations, in phase, direction and id order:");
        for (final Registration registration : this.registrations) {
            description.detail(describeRegistration(registration));
        }
        return description.render();
    }

    /**
     * Builds the line describing one phase: what it was declared with, and what may follow it.
     *
     * <p>The phases that may follow are named in the same name order {@link #phases()} answers in,
     * rather than in the iteration order of the set that holds them, which is what keeps two
     * descriptions of one definition identical.
     *
     * @param phase the phase to describe, which this protocol declares
     * @return the line, without indentation, which the description adds
     */
    private @NotNull String describePhase(final @NotNull PhaseId phase) {
        final StringBuilder line = new StringBuilder("phase \"").append(phase.name())
                .append("\" declares ").append(this.attributes.get(phase));
        final Set<PhaseId> followers = this.transitions.getOrDefault(phase, NOTHING_MAY_FOLLOW);
        int named = 0;
        for (final PhaseId candidate : this.phases) {
            if (!followers.contains(candidate)) {
                continue;
            }
            line.append(named == 0 ? ", and may be followed by \"" : ", \"")
                    .append(candidate.name()).append('"');
            named++;
        }
        if (named == 0) {
            line.append(", and nothing may follow it");
        }
        return line.toString();
    }

    /**
     * Builds the line describing one registration.
     *
     * <p>The phase, the direction and the id are spelled by {@link PacketContext}, which is the one
     * spelling of those three values in the framework: a second one written here would read
     * differently from the violation messages describing the same packet.
     *
     * @param registration the registration to describe
     * @return the line, without indentation, which the description adds
     */
    private @NotNull String describeRegistration(final @NotNull Registration registration) {
        final PacketContext context = new PacketContext(registration.phase(),
                registration.direction(), registration.packetId());
        return context + ", " + describeType(registration.packetType()) + " handled by "
                + describeType(registration.listenerType());
    }

    /**
     * Returns the name a description names the given packet or listener class by.
     *
     * <p>{@link Class#getSimpleName()} is right for an ordinary, named class, but wrong for two
     * shapes this method exists to catch. A {@linkplain Class#isHidden() hidden class} - the shape
     * every lambda's own runtime class takes - is manufactured by the JVM the moment the lambda is
     * first needed, and its name is not the same string from one run of the program to the next;
     * what stays the same across every run is the interface the definition actually named, which is
     * the first (and, for anything reachable through {@link PacketRegistry#register}, the only)
     * interface such a class implements. An anonymous class is not hidden and its name is stable,
     * but {@code getSimpleName()} answers the empty string for it, which would leave a blank where
     * this method's caller means to write a class name; {@link Class#getName()} is not blank and is
     * exactly as stable, so that is what is used instead.
     *
     * @param type the packet or listener class a registration names
     * @return the interface it implements, if it is a hidden class; the empty string's stand-in, if
     * it is an anonymous class with none; its own simple name otherwise
     */
    private static @NotNull String describeType(final @NotNull Class<?> type) {
        if (type.isHidden()) {
            final Class<?>[] interfaces = type.getInterfaces();
            if (interfaces.length > 0) {
                return interfaces[0].getSimpleName();
            }
            return type.getName();
        }
        final String simpleName = type.getSimpleName();
        return simpleName.isEmpty() ? type.getName() : simpleName;
    }

    /**
     * One packet filed under a phase, a direction and an id, with the listener it dispatches to and
     * the codec that reads it back.
     *
     * <p>The six parts are what a registration is, and they travel together: none of the first three
     * identifies a packet on its own, the packet class is what is decoded, the listener class is what
     * the decoded packet is handed to, and the codec is how the bytes become the packet. This is the
     * value the engine reads to build the frozen table it consults per packet.
     *
     * <p>The codec is a {@link Codec} of the packet, and both of its halves are used: the engine
     * decodes an arriving packet with it and writes an outgoing one with it. That is not a
     * preference over {@link Packet#write}, which carries a write side of its own - it is the only
     * pair the framework ties together. {@link Codec#encode} and {@link Codec#decode} are
     * contractually required to round-trip with each other; a packet's own {@code write} has no such
     * tie to whichever codec a registration happens to name, so bytes written by it are not
     * proof-obligated to be bytes the registered codec's {@code decode} reads back.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Immutable, apart from whatever the codec chose to be. A {@link Codec} is required by its own
     * documentation to be immutable and safe to share, so a registration is too.
     *
     * {@snippet lang=java :
     * for (Protocol.Registration registration : protocol.registrations()) {
     *     log.info("{} {} id {} -> {}",
     *             registration.phase(), registration.direction(), registration.packetId(),
     *             registration.packetType().getSimpleName());
     * }
     * }
     *
     * @param phase        the phase this packet is registered in
     * @param direction    the direction this packet travels
     * @param packetId     the id this packet carries on the wire within that phase and direction
     * @param packetType   the packet class this registration files
     * @param listenerType the listener interface a decoded packet is dispatched to
     * @param codec        the codec that reads the packet off a buffer and writes it onto one
     * @author Erik Pförtner
     * @see Protocol#registrations()
     * @since 0.1.0
     */
    public record Registration(@NotNull PhaseId phase,
                               @NotNull PacketDirection direction,
                               int packetId,
                               @NotNull Class<? extends Packet<?>> packetType,
                               @NotNull Class<? extends PacketListener> listenerType,
                               @NotNull Codec<? extends Packet<?>> codec) {

        /**
         * Creates a registration from its six parts.
         *
         * @param phase        the phase this packet is registered in
         * @param direction    the direction this packet travels
         * @param packetId     the id this packet carries on the wire within that phase and direction
         * @param packetType   the packet class this registration files
         * @param listenerType the listener interface a decoded packet is dispatched to
         * @param codec        the codec that reads the packet off a buffer and writes it onto one
         * @throws NullPointerException if any reference argument is {@code null}
         */
        public Registration {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(direction, "direction");
            Objects.requireNonNull(packetType, "packetType");
            Objects.requireNonNull(listenerType, "listenerType");
            Objects.requireNonNull(codec, "codec");
        }
    }
}
