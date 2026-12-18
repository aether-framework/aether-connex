package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.codec.Bound;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.CollectedProblems;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.GenericSignatureFormatError;
import java.lang.reflect.MalformedParameterizedTypeException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Where a protocol is written down: the phases it has, which phase a connection starts in and which
 * phase may follow which, and which packet carries which id in each phase and direction.
 *
 * <p>A registry accumulates a definition and {@link #build()} turns it into a {@link Protocol}. It is
 * a builder in the ordinary sense - every method returns the registry so a definition reads as one
 * statement - with one property that is not ordinary: <b>nothing it is told is refused on the spot.</b>
 * A mistake is recorded against the line that made it and the definition is read to the end, so that
 * six mistakes cost one build rather than six.
 *
 * <h2>Declare a phase before filing packets in it</h2>
 *
 * <p>{@link #declarePhase(PhaseId)} comes before {@link #register} for the same phase. That ordering
 * is what lets every diagnostic this class reports name the developer's own line: a phase checked at
 * {@code build()} instead could only ever point at the line that assembled the definition, which is
 * rarely the line that has to be edited. A phase declared after packets were filed under it is
 * reported the same way, and the fix is the same - move the declaration up.
 *
 * <h2>Where a connection starts, and where it may go</h2>
 *
 * <p>{@link #declareInitialPhase(PhaseId)} names the phase a connection starts in and every
 * definition names one: it is not inferred from the first {@link #declarePhase(PhaseId)} call,
 * because inferring it would make the order of two declarations load-bearing in a way nothing else
 * about a definition is. {@link #declareTransition(PhaseId, PhaseId)} names one phase that may
 * follow another, one direction at a time, and a phase may follow itself only where that was
 * declared as well.
 *
 * <p>A definition that declares no transition at all is the ordinary single-phase case and is not a
 * mistake. What it means is that no switch is legal rather than that every switch is. A definition
 * with more than one phase is different: a phase that is neither the one a connection starts in nor
 * the target of a transition out of some other phase can never hold a connection at all, and that
 * reports {@code AC1019} at {@link #build()}.
 *
 * <h2>What a phase declares about itself</h2>
 *
 * <p>Everything a phase declares apart from its name arrives as one {@link PhaseAttributes}: its
 * {@link UnexpectedPacketPolicy}, its {@link SecurityLevel} and its
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode}. There are two ways to declare a
 * phase and no more - {@link #declarePhase(PhaseId)} for a phase that names none of them, and
 * {@link #declarePhase(PhaseId, PhaseAttributes)} for one that names any combination - because a
 * parameter per attribute would be a method per combination.
 *
 * <p>The level is what a phase requires of the channel its packets travel over rather than a
 * description of what that channel is. A phase that names none requires
 * {@link SecurityLevel#PLAINTEXT}, which requires nothing.
 *
 * <p>One thing about a level is decidable from the declarations alone, and this class checks it:
 * a transition into a phase requiring less than the phase it is left from is a step downwards, and
 * reports {@code AC1018} against the transition. Whether a connection can actually reach a level it
 * requires is a question about a connection rather than about a definition - it is answered when
 * one is made, with whatever was configured to protect it, and nothing here can answer it earlier.
 *
 * <h2>The listener binding, and what the compiler does and does not refuse</h2>
 *
 * <p>A packet names the interface it dispatches to as the type argument of {@link Packet}, and
 * {@link #register} links that argument to the listener class through one type variable. At a
 * statically typed call site the compiler therefore refuses a pair that does not fit: a listener the
 * packet does not dispatch to, and a listener above the one it declared, are both errors before this
 * class sees them. A listener below it is not an error and is not a mistake - dispatch narrows to
 * what the packet declared, and every instance of a subtype of that interface is one.
 *
 * <p>What the compiler does <b>not</b> refuse is a packet class that is still generic over its
 * listener. Its class token has a raw type, so the call is an unchecked invocation, and an unchecked
 * invocation is a warning rather than an error - this repository compiles with {@code -Xlint:all}
 * and without {@code -Werror}, so such a call site compiles and reaches this class. {@code AC1004}
 * is what refuses it, and the reflective check below is not a belt on top of the compiler's braces
 * for that case: it is the only thing standing there.
 *
 * <p>The check also exists for the registrations the compiler could not look at at all: a class
 * token that arrived through erasure - from a scanner, an annotation processor, a raw call or an
 * unchecked cast. Those reach {@code register} with nothing checked, and the binding is recovered by
 * reading the class file. Registration is startup work, not a per-packet path, so reading it there
 * costs nothing a connection ever pays. What it buys is that a mis-paired registration fails as a
 * {@link ProtocolDefinitionException} at build time, instead of as a {@link ClassCastException}
 * thrown from a synthetic bridge method on the dispatch path - which is neither of this framework's
 * two error families.
 *
 * <p>The binding is resolved through the whole hierarchy rather than off the class's own interfaces,
 * so a packet that reaches {@code Packet} through an abstract superclass -
 * {@code abstract class Envelope<L extends PacketListener> implements Packet<L>}, then
 * {@code final class LoginRequest extends Envelope<LoginListener>} - is resolved correctly. What is
 * compared is the <em>erasure</em> of what the hierarchy binds, because erasure is what dispatch
 * narrows to: a packet that binds a parameterized listener, {@code implements Packet<Handler<String>>},
 * dispatches through {@code handle(Handler)} and is registered against {@code Handler} or a subtype
 * of it. A class that binds nothing at all has nothing to resolve, and that is a different mistake
 * with a code of its own; so is a class that is not a packet, and so is one whose signature this JVM
 * cannot read.
 *
 * <p>The same resolution is applied to the codec, whose own type argument says which packet it
 * decodes. A codec that decodes something the registered packet class is not would hand the wrong
 * value to the dispatch site, which is the same {@link ClassCastException} from the other side.
 *
 * <h2>Diagnostics</h2>
 *
 * <table class="striped">
 *   <caption>What this class collects, and when</caption>
 *   <thead>
 *     <tr><th scope="col">Code</th><th scope="col">Reported when</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@code AC1000}</td><td>a packet is filed under a phase not declared yet</td></tr>
 *     <tr><td>{@code AC1001}</td><td>two packets share an id in one phase and direction</td></tr>
 *     <tr><td>{@code AC1002}</td><td>a registration names no codec</td></tr>
 *     <tr><td>{@code AC1003}</td><td>a packet is registered against a listener it does not
 *         dispatch to</td></tr>
 *     <tr><td>{@code AC1004}</td><td>a packet class binds no listener interface at all</td></tr>
 *     <tr><td>{@code AC1005}</td><td>one phase is declared twice</td></tr>
 *     <tr><td>{@code AC1006}</td><td>the registered class is not a packet at all</td></tr>
 *     <tr><td>{@code AC1007}</td><td>a packet class's generic signature cannot be read</td></tr>
 *     <tr><td>{@code AC1008}</td><td>a codec decodes a type the registered packet class is not</td></tr>
 *     <tr><td>{@code AC1009}</td><td>a packet is registered under a negative id</td></tr>
 *     <tr><td>{@code AC1010}</td><td>a packet is registered under an id no plain {@code VarInt}
 *         can carry</td></tr>
 *     <tr><td>{@code AC1011}</td><td>the table this definition would freeze into indexes more id
 *         slots than one protocol may reserve</td></tr>
 *     <tr><td>{@code AC1013}</td><td>one packet class carries two ids in one phase and
 *         direction</td></tr>
 *     <tr><td>{@code AC1014}</td><td>the registered class is an interface or is abstract</td></tr>
 *     <tr><td>{@code AC1015}</td><td>a transition names a phase that is not declared</td></tr>
 *     <tr><td>{@code AC1016}</td><td>no phase is named as the one a connection starts in, or the
 *         one named is not declared</td></tr>
 *     <tr><td>{@code AC1017}</td><td>the phase a connection starts in is declared twice</td></tr>
 *     <tr><td>{@code AC1018}</td><td>a transition enters a phase requiring a lower security level
 *         than the phase it is left from</td></tr>
 *     <tr><td>{@code AC1019}</td><td>a phase is neither the one a connection starts in nor the
 *         target of a transition out of another phase, so nothing can ever enter it</td></tr>
 *   </tbody>
 * </table>
 *
 * <h2>Thread safety</h2>
 *
 * <p>Not thread safe, and deliberately so. A definition is written on one thread before anything is
 * listening, so guarding this would pay for a race that does not happen. The {@link Protocol} it
 * produces is immutable and is what every connection reads.
 *
 * {@snippet lang=java :
 * PhaseId login = PhaseId.of("login");
 * PhaseId play = PhaseId.of("play");
 *
 * Protocol protocol = new PacketRegistry()
 *         .declarePhase(login)                                   // closes on an unexpected packet
 *         .declarePhase(play, PhaseAttributes.defaults()
 *                 .withPolicy(UnexpectedPacketPolicy.drop())
 *                 .withSecurityLevel(SecurityLevel.ENCRYPTED))
 *         .declareInitialPhase(login)                            // where a connection starts
 *         .declareTransition(login, play)                        // and the one way out of it
 *         .register(login, PacketDirection.TO_ACCEPTOR, 0x00,
 *                 LoginRequest.class, LoginListener.class, LoginRequest.CODEC)
 *         .register(login, PacketDirection.TO_INITIATOR, 0x00,
 *                 LoginSuccess.class, LoginResultListener.class, LoginSuccess.CODEC)
 *         .build();
 * }
 *
 * @author Erik Pförtner
 * @see Protocol
 * @see de.splatgames.aether.connex.api.diagnostic.Diagnostic
 * @since 0.1.0
 */
public final class PacketRegistry {

    /**
     * The order a protocol's registrations are published in: by phase name, then by direction, then
     * by id. Canonical rather than the order they were written in, so that two definitions differing
     * only in that order are one protocol and any report over them reads the same twice.
     */
    private static final Comparator<Protocol.Registration> CANONICAL_ORDER =
            Comparator.comparing(Protocol.Registration::phase)
                    .thenComparing(Protocol.Registration::direction)
                    .thenComparingInt(Protocol.Registration::packetId);

    /**
     * The largest id a registration may carry, which is the whole range of a plain {@code VarInt}:
     * an id is written to the wire by {@code writeVarInt} on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer}, that method refuses a fourth
     * byte, and three bytes span {@code 0} through this number.
     *
     * <p>Written out rather than imported. {@code api.registry} does not depend on {@code api.buffer}
     * - no signature here has a buffer in it - and taking the constant would draw that arrow for a
     * number. The number is pinned to the buffer's own range by a test rather than by a reference,
     * so the two cannot drift apart in silence.
     */
    private static final int MAX_PACKET_ID = 2_097_151;

    /**
     * The one packet id this framework keeps for itself, and which a registration may not take.
     *
     * <p>Reserved so that a packet of this framework's own - a handover confirmation is the case it
     * exists for - has somewhere to live on a connection an application has already filled, without
     * colliding with a registration nobody knew about.
     *
     * <p>The highest id rather than a low one, and that is the whole of the choice. Ids are assigned
     * by hand and by habit from zero upward, so the far end of the range is the one a protocol is
     * least likely to have reached; taking a low id would have broken the protocols most likely to
     * exist. Nothing reachable is lost - an id travels the wire as a plain three-byte variable
     * length integer, so the range was always finite - and what a protocol may use is every id below
     * this one.
     *
     * <p>Published because a developer who reads {@code AC1020} needs to know which id it was, and
     * because a protocol generating ids rather than writing them out has to be able to avoid it.
     */
    public static final int RESERVED_PACKET_ID = MAX_PACKET_ID;

    /**
     * The highest id a registration may take, which is one below {@link #RESERVED_PACKET_ID}.
     */
    private static final int MAX_REGISTRABLE_PACKET_ID = MAX_PACKET_ID - 1;

    /**
     * The largest number of id slots the frozen table built out of a definition may index, summed
     * over every phase and both directions.
     *
     * <p>{@link #MAX_REGISTRABLE_PACKET_ID} plus one: the whole range a registration can use, spent once by a
     * protocol rather than once by every row it has. A row is an array as long as its highest id, so
     * without this the range is paid per phase and per direction, and eight phases at the top of it
     * cost a quarter of a gigabyte at startup with sixteen registrations and nothing reported.
     *
     * <p>On a 64-bit JVM with compressed references the ceiling is exactly sixteen mebibytes: two
     * reference arrays per row, four bytes each. That figure is a consequence rather than the
     * reason - the reason is that a protocol may address as much of the wire's id range as it likes
     * and may not address it more than once.
     *
     * <p>Sized to what a registration may take rather than to what an id can spell: the reserved id
     * is never a row in a protocol's table, so a budget making room for it would be one slot larger
     * than any definition can legally fill.
     */
    private static final int MAX_TABLE_ID_SLOTS = MAX_REGISTRABLE_PACKET_ID + 1;

    /**
     * How many rows one phase occupies in that table, which is how many directions a packet can
     * travel. Held as a constant because {@link PacketDirection#values()} clones on every call.
     */
    private static final int DIRECTIONS = PacketDirection.values().length;

    /**
     * The declared phases and what each of them declares about itself, in declaration order.
     * Membership is what {@link #register} checks a phase against, so declaring a phase and
     * configuring it are one act rather than two that could disagree.
     *
     * <p>One map rather than one per attribute. This is what says a phase exists at all, a question
     * asked from five methods and six call sites here that have no interest in any single attribute,
     * and an attribute added later lands in the value this map already holds rather than in a second
     * map beside it that could disagree with this one about which phases there are.
     */
    private final Map<PhaseId, PhaseAttributes> attributes = new LinkedHashMap<>();

    /**
     * The complete registrations, keyed by the phase, direction and id they are filed under, which is
     * also what makes a second registration under one key a duplicate rather than a replacement.
     */
    private final Map<Key, Protocol.Registration> registrations = new LinkedHashMap<>();

    /**
     * The first registration filed for each packet class within one phase and direction, which is
     * what makes a second one under another id an ambiguity rather than a second coordinate.
     *
     * <p>Held beside {@link #registrations} rather than derived from it: the id direction is what
     * that map is keyed by, and answering "which id does this class already have here" out of it
     * would be a walk over every registration on every {@code register} call.
     */
    private final Map<TypeKey, Protocol.Registration> typesPerRow = new LinkedHashMap<>();

    /**
     * Every mistake found so far, each carrying the line that made it. Reported into as the
     * definition is written rather than swept up at {@link #build()}, because
     * {@link CollectedProblems} captures the caller's location at the moment of the report and the
     * caller at build time is the line that assembles the definition rather than the line that is
     * wrong.
     */
    private final CollectedProblems problems = new CollectedProblems();

    /**
     * For each phase, the phases a definition has said may follow it, in declaration order. Keyed by
     * the phase being left, which is the phase a connection is in when the question is asked.
     */
    private final Map<PhaseId, Set<PhaseId>> transitions = new LinkedHashMap<>();

    /**
     * The phase a connection starts in, or {@code null} while no declaration has named one. A
     * definition that reaches {@link #build()} with this still {@code null} is refused there, so no
     * protocol is ever built without one.
     */
    private @Nullable PhaseId initialPhase;

    /**
     * Creates an empty registry, declaring no phase and registering no packet.
     */
    public PacketRegistry() {
        // Nothing to set up: a definition starts with nothing written down.
    }

    /**
     * Declares a phase that closes the connection on a packet it does not expect, requires nothing
     * of the channel underneath it and handles its packets on the connection's own event loop.
     *
     * <p>{@link PhaseAttributes#defaults()} spelled out. A phase that wants any of those three to
     * be something else names them through {@link #declarePhase(PhaseId, PhaseAttributes)}, and
     * that method is also where a phase declared twice is described in full.
     *
     * <p>Declaring the same phase twice reports {@code AC1005} against the second declaration.
     *
     * @param phase the phase to declare
     * @return this registry, so declarations chain
     * @throws NullPointerException if the phase is {@code null}
     */
    public @NotNull PacketRegistry declarePhase(final @NotNull PhaseId phase) {
        return declarePhase(phase, PhaseAttributes.defaults());
    }

    /**
     * Declares a phase and everything it declares about itself apart from its name.
     *
     * <p>One attribute value rather than a parameter per attribute, because a phase names any
     * combination of them: what it does about a packet arriving where nothing is registered, what it
     * requires of the channel its packets travel over, and where its packets are handled. Three
     * attributes as parameters would be eight methods and a fourth would be sixteen, so they arrive
     * as one {@link PhaseAttributes} and a later attribute costs a method on that type rather than
     * doubling the ones here. {@link #declarePhase(PhaseId)} is the same call with
     * {@link PhaseAttributes#defaults()}, and it is the only other form: a phase names its
     * attributes through the value or it names none.
     *
     * <p>Declaring the same phase twice reports {@code AC1005} against the second declaration,
     * because a second one either repeats the first or contradicts it and nothing here can tell
     * which was meant. The phase still counts as declared once, so a packet filed under it is not
     * reported as belonging to an undeclared phase as well. Which of the two sets of attributes
     * survives is deliberately not promised: a definition carrying {@code AC1005} never builds, so
     * no protocol ever answers with either of them. Remove one of the two.
     *
     * <p>The level the attributes carry is what a transition out of this phase and into it is
     * checked against. A transition into a phase requiring less than the phase it is left from
     * reports {@code AC1018} against the transition rather than against either declaration.
     *
     * @param phase      the phase to declare
     * @param attributes what that phase declares about itself, built from
     *                   {@link PhaseAttributes#defaults()}
     * @return this registry, so declarations chain
     * @throws NullPointerException if the phase or the attributes are {@code null}
     */
    public @NotNull PacketRegistry declarePhase(final @NotNull PhaseId phase,
                                                final @NotNull PhaseAttributes attributes) {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(attributes, "attributes");
        if (this.attributes.putIfAbsent(phase, attributes) != null) {
            this.problems.report(Diagnostics.PHASE_DECLARED_TWICE,
                    "Phase \"" + phase.name() + "\" is declared twice.",
                    "Remove one of the two declarations; this definition does not build until one "
                            + "of them is gone.");
        }
        return this;
    }

    /**
     * Declares which phase a connection speaking this protocol starts in.
     *
     * <p>Every definition names one and no definition names two. Declaring it twice reports
     * {@code AC1017} against the second declaration, whether it repeats the first or contradicts it,
     * for the reason {@link #declarePhase(PhaseId, PhaseAttributes)} reports {@code AC1005}: one of
     * the two lines is redundant and nothing here can tell which one the developer meant to keep.
     * Which of the two phases survives is deliberately not promised, because a definition carrying
     * {@code AC1017} never builds.
     *
     * <p>The phase named here is checked against the declared phases at {@link #build()} rather than
     * at this call, so this declaration may be written before or after the phase it names and
     * neither reads as wrong. A phase that is never declared at all reports {@code AC1016}, which is
     * the same code a definition naming no initial phase gets: a name with a typo in it says no more
     * about where a connection starts than saying nothing does.
     *
     * @param phase the phase a connection starts in
     * @return this registry, so declarations chain
     * @throws NullPointerException if the phase is {@code null}
     */
    public @NotNull PacketRegistry declareInitialPhase(final @NotNull PhaseId phase) {
        Objects.requireNonNull(phase, "phase");
        if (this.initialPhase != null) {
            final String description = this.initialPhase.equals(phase)
                    ? "The phase a connection starts in is declared twice, both times as \""
                    + phase.name() + "\"."
                    : "The phase a connection starts in is declared twice, first as \""
                    + this.initialPhase.name() + "\" and again as \"" + phase.name() + "\".";
            this.problems.report(Diagnostics.INITIAL_PHASE_DECLARED_TWICE, description,
                    "Remove one of the two declarations; a connection starts in one phase, and this "
                            + "definition does not build until it names one of them.");
            return this;
        }
        this.initialPhase = phase;
        return this;
    }

    /**
     * Declares that one phase may be followed by another.
     *
     * <p>A transition runs one way. Declaring that {@code login} may be followed by {@code play}
     * says nothing about {@code play} being followed by {@code login}, and a protocol that allows
     * both writes both down. A phase may follow itself on the same terms: declaring a phase says
     * which packets it carries, not that a connection may re-enter it, so a self-transition is
     * declared where one is wanted.
     *
     * <p>Both phases are declared before this call, for the reason {@link #register} requires it of
     * the phase it files a packet under: a transition naming a phase this definition does not have
     * reports {@code AC1015} against this line, which is the line that has to be edited. Declaring
     * the phase afterwards is reported the same way.
     *
     * <p>A transition also has to run in the direction the two phases' security levels allow.
     * Entering a phase that requires less of the channel than the phase being left reports
     * {@code AC1018} against this line, for the same reason {@code AC1015} is reported here: both
     * phases may be perfectly good on their own and it is the arrow between them that is wrong. The
     * two are never reported together, because a phase this definition has not declared has no
     * level to compare.
     *
     * <p>Unlike {@link #reportInitialPhase()}, this check is not deferred to {@link #build()}, so it
     * is not order-independent the same way: it compares whatever level each phase's declaration has
     * carried so far, and a transition written before one or both of its phases were declared with
     * their real level sees {@code AC1015} instead - correctly, since an undeclared phase has no
     * level yet - but a downgrade that only becomes visible once both are declared is not
     * re-examined once they are. A definition that writes its transitions ahead of its phase
     * declarations can therefore fix an {@code AC1015} it was told about, rebuild, and only then be
     * told about a downgrade the first build could not see yet, which costs a second round the
     * initial-phase check was written specifically to avoid. That is a real difference in diagnostic
     * quality between the two checks and not a soundness gap in this one: every transition that
     * reaches a built {@link Protocol} has both of its phases declared with their final level by the
     * time {@link #build()} runs, because {@code AC1015} refuses to let an undeclared one through, so
     * no downgrade escapes a build that succeeds - it costs an extra round of fixes to find, never a
     * silently accepted protocol.
     *
     * <p>Declaring the same transition twice adds nothing on its own: a transition is the whole of
     * what it says - unlike a phase declaration, which carries a policy a second one could
     * contradict - so a repeat can only agree with the first, and a definition assembled from a
     * table with a redundant row builds. That is not a promise that a repeated line reports nothing
     * at all, though: {@code AC1015} above is checked on every call this method receives, whether or
     * not it repeats an earlier one, so repeating a transition that named a phase this definition
     * does not declare reports {@code AC1015} again, against the repeated line, exactly as it did
     * against the first.
     *
     * @param from the phase being left
     * @param to   the phase that may follow it
     * @return this registry, so declarations chain
     * @throws NullPointerException if either phase is {@code null}
     */
    public @NotNull PacketRegistry declareTransition(final @NotNull PhaseId from,
                                                     final @NotNull PhaseId to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        reportUndeclaredTransitionPhase(from, to);
        reportSecurityDowngrade(from, to);
        this.transitions.computeIfAbsent(from, phase -> new LinkedHashSet<>()).add(to);
        return this;
    }

    /**
     * Files a packet under a phase, a direction and an id, with the listener it dispatches to and the
     * codec that reads it back.
     *
     * <p>An id is unique within one phase and one direction, so the same id may be used again in
     * another phase or the other direction. A second registration under one key reports
     * {@code AC1001} and keeps the first.
     *
     * <p>A packet class is likewise registered at most once within one phase and one direction. A
     * second registration of the same class under another id reports {@code AC1013} and is filed
     * anyway, like every mistake but the two above. Reading is unaffected by it, which is why it
     * has an id direction of its own: the engine finds a packet's id from the class of the packet
     * it was handed, and a class with two ids in one row leaves it with two answers and no rule for
     * choosing. The same class in another phase, or in the other direction of the same phase, is a
     * different row and is not this.
     *
     * <p>The two class parameters are linked: {@code P} is required to be a {@code Packet} of
     * {@code L} or of a supertype of {@code L}, which is exactly what dispatch needs and what
     * {@link Packet} documents as the range a packet class may be registered over. A statically typed
     * call therefore cannot pair a packet with a listener it does not dispatch to - the compiler
     * refuses it - and the runtime check exists for the class token that arrived through erasure.
     *
     * <p>The codec is the one argument that may be {@code null}, and a {@code null} one reports
     * {@code AC1002} rather than raising a {@link NullPointerException}. It is a component of the
     * definition rather than a coordinate of it: a definition read out of a table or emitted by a
     * tool can reach this call with the codec column empty, and that mistake belongs in the same
     * report as the others. A registration with no codec is dropped, so it neither reaches the
     * protocol nor occupies its id - and it is the only one that is, because it is the only one this
     * class cannot construct. Every other mistake is recorded and the registration is filed anyway,
     * which costs nothing: a definition carrying any of them never builds.
     *
     * <p>An id is between zero and {@code 2097151}. A negative one reports {@code AC1009} and one
     * above the top of the range reports {@code AC1010}, because an id travels the wire as a plain
     * {@code VarInt} and three bytes carry no more than that. How <em>densely</em> the range is used
     * is not checked here and is not a mistake: numbering one packet {@code 2000} and the rest
     * {@code 0} through {@code 9} costs the frozen table two thousand rows, which the table
     * documents and no single registration can be blamed for. What the definition as a whole may
     * cost is bounded by {@code AC1011}, reported once at {@link #build()}.
     *
     * @param phase        the phase this packet belongs to, declared before this call
     * @param direction    the direction this packet travels
     * @param packetId     the id this packet carries on the wire within that phase and direction
     * @param packetType   the packet class to file
     * @param listenerType the listener interface a decoded packet is dispatched to
     * @param codec        the codec that reads the packet off a buffer and writes it onto one
     * @param <L>          the listener interface this registration dispatches to
     * @param <P>          the packet class being filed, which dispatches to {@code L} or to a
     *                     supertype of it
     * @return this registry, so registrations chain
     * @throws NullPointerException if the phase, the direction, the packet class or the listener
     *                              class is {@code null}
     */
    public <L extends PacketListener, P extends Packet<? super L>> @NotNull PacketRegistry register(
            final @NotNull PhaseId phase,
            final @NotNull PacketDirection direction,
            final int packetId,
            final @NotNull Class<P> packetType,
            final @NotNull Class<L> listenerType,
            final @Nullable Codec<P> codec) {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(packetType, "packetType");
        Objects.requireNonNull(listenerType, "listenerType");

        reportUndeclaredPhase(phase, packetType);
        reportNegativePacketId(phase, direction, packetId, packetType);
        reportPacketIdTooLarge(phase, direction, packetId, packetType);
        // Reported and then dropped, the way a registration with no codec is: an id this framework
        // keeps for itself is not a row a protocol has, so filing it would make the table one slot
        // wider than any definition can legally fill and report a second mistake the developer did
        // not make.
        if (reportPacketIdReserved(phase, direction, packetId, packetType)) {
            return this;
        }
        reportPacketTypeNotConcrete(phase, direction, packetId, packetType);
        reportListenerBinding(packetType, listenerType);
        if (codec != null) {
            reportCodecBinding(packetType, codec);
        }

        final Key key = new Key(phase, direction, packetId);
        final Protocol.Registration existing = this.registrations.get(key);
        if (existing != null) {
            this.problems.report(Diagnostics.DUPLICATE_PACKET_ID,
                    "Packet id " + packetId + " is already registered in phase \"" + phase.name()
                            + "\" " + direction + " by " + existing.packetType().getName() + ".",
                    "Give " + packetType.getName() + " a different id in that phase and direction, "
                            + "or remove one of the two registrations.");
            return this;
        }
        if (codec == null) {
            this.problems.report(Diagnostics.PACKET_CODEC_MISSING,
                    "Packet " + packetType.getName() + " is registered in phase \"" + phase.name()
                            + "\" " + direction + " under id " + packetId + " with no codec.",
                    "Pass the codec that reads this packet back off a buffer and writes it onto "
                            + "one; a registration without one describes a packet this connection "
                            + "can neither send nor receive.");
            return this;
        }
        reportDuplicatePacketType(phase, direction, packetId, packetType);
        final Protocol.Registration registration =
                new Protocol.Registration(phase, direction, packetId, packetType, listenerType, codec);
        this.registrations.put(key, registration);
        if (isWithinLegalIdRange(packetId)) {
            this.typesPerRow.putIfAbsent(new TypeKey(phase, direction, packetType), registration);
        }
        return this;
    }

    /**
     * Freezes the definition into a protocol, or reports everything wrong with it.
     *
     * <p>This is where a definition fails, and it fails once: every mistake found while the
     * definition was written is carried by a single exception, each with the line that caused it and
     * a line saying what to do about it.
     *
     * <p>The result is a new value each time and the registry is unchanged, so a registry may be
     * built more than once and a packet registered afterwards does not reach a protocol already
     * produced.
     *
     * <p>Three mistakes are only visible here rather than at the line that made them, because each
     * is a property of the whole definition rather than of any one call: {@code AC1011}, the total
     * size of the table the definition would freeze into, {@code AC1016}, the phase a connection can
     * start in being absent or being one this definition never declared, and {@code AC1019}, a phase
     * nothing can ever enter. No single registration is wrong for the first, so the report names the
     * phase and direction whose row is the largest instead of a line. {@code AC1016} carries this
     * call's location in <em>both</em> of its branches, and the second is worth spelling out because
     * a line does exist for it and this is not it: a definition that names a phase with a typo in it
     * has a real {@link #declareInitialPhase(PhaseId)} call to point to, and this still reports here
     * rather than there, exactly as it does when nothing was named at all. {@code AC1019} is here
     * for the plainer reason that a phase declared on one line may be given a way in on any later
     * one, so no earlier call can tell whether it has one. Every other code is reported where it was
     * written.
     *
     * @return the frozen protocol, which nothing can change afterwards
     * @throws ProtocolDefinitionException if the definition has at least one mistake, carrying all of
     *                                     them
     */
    public @NotNull Protocol build() {
        reportOversizedTable();
        reportInitialPhase();
        reportPhasesNothingCanEnter();
        this.problems.throwIfAny();
        // Not a check: reportInitialPhase has recorded a problem for a null or undeclared initial
        // phase, and throwIfAny above has already raised it, so this cannot be reached with one.
        return new Protocol(this.attributes, Objects.requireNonNull(this.initialPhase),
                this.transitions, this.registrations.values().stream().sorted(CANONICAL_ORDER).toList());
    }

    /**
     * Reports {@code AC1016} when the definition does not name a phase a connection can start in.
     *
     * <p>Naming none and naming one that was never declared are the same code because they leave a
     * connection in the same place: with no phase to read its first byte against. They are reported
     * here rather than at {@link #declareInitialPhase(PhaseId)} so that a definition may name the
     * initial phase before or after declaring it, which is what keeps the order of two declarations
     * from meaning anything.
     */
    private void reportInitialPhase() {
        final PhaseId declared = this.initialPhase;
        if (declared != null && this.attributes.containsKey(declared)) {
            return;
        }
        final String description;
        final String action;
        if (declared == null) {
            description = "This definition does not say which phase a connection starts in.";
            action = "Name one of the declared phases with declareInitialPhase(PhaseId); a "
                    + "connection sits in exactly one phase at a time, so it has to start in one, "
                    + "and this framework will not guess which.";
        } else {
            description = "A connection is to start in phase \"" + declared.name() + "\", which "
                    + "this definition has not declared.";
            action = "Declare it with declarePhase(PhaseId.of(\"" + declared.name() + "\")), or "
                    + "name a phase this definition does have as the one a connection starts in.";
        }
        this.problems.report(Diagnostics.INITIAL_PHASE_NOT_DECLARED, description, action);
    }

    /**
     * Reports {@code AC1019} for every declared phase a connection has no way of ever being in.
     *
     * <p>A connection reaches a phase by starting in it or by being moved into it along a declared
     * transition, so a phase that is neither the initial one nor the target of a transition out of
     * some other phase can never hold a connection. A transition out of the phase and back into
     * itself is not a way in - taking it presupposes already being there - so it is not counted, and
     * the report says which of the two cases it found <em>only when the self-loop is the phase's
     * only outgoing transition</em>: a phase with {@code declareTransition(chat, chat)} and nothing
     * else really does have no way in but one that presupposes already being there, but a phase that
     * also declares {@code declareTransition(chat, lobby)} takes part in a transition that is not a
     * self-loop, and telling a definition that the only transition it takes part in returns to it
     * would be false of that phase's own declarations.
     *
     * <p>Reported here rather than at {@link #declareTransition(PhaseId, PhaseId)} because it is a
     * property of the whole definition: a phase declared on one line becomes enterable on any later
     * line, and the alternative would report every phase the moment it was declared.
     *
     * <p>Silent when the definition names no phase a connection starts in, or names one it has not
     * declared. {@link #reportInitialPhase()} has already reported {@code AC1016} for both, and
     * neither leaves a starting point to measure against: every declared phase is then something a
     * connection does not start in, so the phase that is really the intended start would be reported
     * here as unenterable alongside every other one, turning a single typo into one report per
     * phase.
     */
    private void reportPhasesNothingCanEnter() {
        final PhaseId start = this.initialPhase;
        if (start == null || !this.attributes.containsKey(start)) {
            return;
        }
        for (final PhaseId phase : this.attributes.keySet()) {
            if (phase.equals(start) || isEnteredFromAnotherPhase(phase)) {
                continue;
            }
            final Set<PhaseId> outgoing = this.transitions.getOrDefault(phase, Set.of());
            final String onlyWayOut = outgoing.size() == 1 && outgoing.contains(phase)
                    ? " The only transition it takes part in leaves it and returns to it, which a "
                    + "connection can only take once it is already there."
                    : "";
            this.problems.report(Diagnostics.PHASE_NEVER_ENTERED,
                    "Phase \"" + phase.name() + "\" is not the phase a connection starts in and no "
                            + "transition from another phase enters it, so no connection can ever be "
                            + "in it." + onlyWayOut,
                    "Declare the transition that leads to it with declareTransition(the phase it "
                            + "follows, PhaseId.of(\"" + phase.name() + "\")), or name it as the phase "
                            + "a connection starts in with declareInitialPhase(PhaseId.of(\""
                            + phase.name() + "\")), or remove it together with the packets registered "
                            + "in it.");
        }
    }

    /**
     * Returns whether some other <em>declared</em> phase is declared to be followed by the given
     * one.
     *
     * <p>An edge whose {@code from} names a phase this definition never declared is excluded rather
     * than counted: {@link #declareTransition(PhaseId, PhaseId)} reports {@code AC1015} against such
     * a line and stores the edge anyway, so that a repeated typo keeps reporting it, but a phase is
     * not really entered by a transition whose starting point does not exist. Counting it here would
     * let a single typo in {@code from} hide a genuinely unenterable phase behind {@code AC1015}
     * alone, costing the second round this method exists to avoid in the first place.
     *
     * @param phase the phase to look for a way into
     * @return {@code true} if a transition out of a different, declared phase enters this one
     */
    private boolean isEnteredFromAnotherPhase(final @NotNull PhaseId phase) {
        for (final Map.Entry<PhaseId, Set<PhaseId>> edges : this.transitions.entrySet()) {
            if (!edges.getKey().equals(phase) && this.attributes.containsKey(edges.getKey())
                    && edges.getValue().contains(phase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reports {@code AC1015} when a transition names a phase that has not been declared.
     *
     * <p>One report even when both ends are undeclared: it is one line to edit either way, and two
     * complaints about one line read as two mistakes.
     *
     * @param from the phase being left
     * @param to   the phase declared to follow it
     */
    private void reportUndeclaredTransitionPhase(final @NotNull PhaseId from,
                                                 final @NotNull PhaseId to) {
        final boolean fromDeclared = this.attributes.containsKey(from);
        final boolean toDeclared = this.attributes.containsKey(to);
        if (fromDeclared && toDeclared) {
            return;
        }
        final String undeclared;
        if (fromDeclared) {
            undeclared = "\"" + to.name() + "\" is not";
        } else if (toDeclared) {
            undeclared = "\"" + from.name() + "\" is not";
        } else {
            undeclared = "neither \"" + from.name() + "\" nor \"" + to.name() + "\" is";
        }
        this.problems.report(Diagnostics.TRANSITION_PHASE_NOT_DECLARED,
                "Phase \"" + from.name() + "\" is declared to be followed by phase \"" + to.name()
                        + "\", but " + undeclared + " a phase this definition declares.",
                "Declare it with declarePhase(PhaseId) before naming it in a transition, or correct "
                        + "the phase name; a transition into a phase that does not exist would move "
                        + "a connection somewhere with no packets and no policy.");
    }

    /**
     * Reports {@code AC1018} when a transition enters a phase requiring less of the channel than the
     * phase it is left from.
     *
     * <p>Silent when either phase is undeclared: {@link #reportUndeclaredTransitionPhase(PhaseId,
     * PhaseId)} has already reported {@code AC1015} against this line, and a phase that does not
     * exist has no level to compare against anyway. This is checked here, at the transition, rather
     * than at {@link #build()}, so that the line named is the transition a developer has to edit
     * rather than the call to {@code build()} - see {@link #declareTransition(PhaseId, PhaseId)}'s
     * own documentation for what that choice costs when a transition is written before the phase
     * declarations that carry its levels.
     *
     * @param from the phase being left
     * @param to   the phase declared to follow it
     */
    private void reportSecurityDowngrade(final @NotNull PhaseId from, final @NotNull PhaseId to) {
        final PhaseAttributes leavingPhase = this.attributes.get(from);
        final PhaseAttributes enteringPhase = this.attributes.get(to);
        if (leavingPhase == null || enteringPhase == null) {
            return;
        }
        final SecurityLevel leaving = leavingPhase.securityLevel();
        final SecurityLevel entering = enteringPhase.securityLevel();
        if (entering.isAtLeast(leaving)) {
            return;
        }
        this.problems.report(Diagnostics.TRANSITION_LOWERS_SECURITY_LEVEL,
                "Phase \"" + from.name() + "\" requires " + leaving + " and is declared to be "
                        + "followed by phase \"" + to.name() + "\", which requires only " + entering
                        + ".",
                "Declare \"" + to.name() + "\" with at least " + leaving + ", or remove the "
                        + "transition; a connection that has reached a phase requiring " + leaving
                        + " does not go back to reading packets under a weaker requirement.");
    }

    /**
     * Reports {@code AC1011} when the rows this definition would reserve add up to more than
     * {@link #MAX_TABLE_ID_SLOTS}.
     *
     * <p>A row costs its highest id plus one, so the total is a property of the definition as a
     * whole and cannot be seen from any one {@code register} call. Ids outside the legal range are
     * left out of the sum: each has already been reported as {@code AC1009} or {@code AC1010}, and
     * counting one would raise a second complaint about a single mistake and could make the total
     * an arbitrary number rather than what the table would actually reserve.
     */
    private void reportOversizedTable() {
        final Map<PhaseId, int[]> highestIdPerRow = new LinkedHashMap<>();
        for (final Protocol.Registration registration : this.registrations.values()) {
            final int packetId = registration.packetId();
            if (packetId < 0 || packetId > MAX_PACKET_ID) {
                continue;
            }
            final int[] row = highestIdPerRow.computeIfAbsent(registration.phase(),
                    phase -> emptyRow());
            final int direction = registration.direction().ordinal();
            if (packetId > row[direction]) {
                row[direction] = packetId;
            }
        }

        long slots = 0;
        long largestRow = 0;
        PhaseId largestPhase = null;
        PacketDirection largestDirection = null;
        for (final Map.Entry<PhaseId, int[]> entry : highestIdPerRow.entrySet()) {
            for (final PacketDirection direction : PacketDirection.values()) {
                final long row = entry.getValue()[direction.ordinal()] + 1L;
                slots += row;
                if (row > largestRow) {
                    largestRow = row;
                    largestPhase = entry.getKey();
                    largestDirection = direction;
                }
            }
        }
        if (slots <= MAX_TABLE_ID_SLOTS) {
            return;
        }

        this.problems.report(Diagnostics.PROTOCOL_TABLE_TOO_LARGE,
                "This definition would freeze into a table indexing " + slots + " id slots, which "
                        + "is past " + MAX_TABLE_ID_SLOTS + ". The largest single row is phase \""
                        + largestPhase.name() + "\" " + largestDirection + ", which reserves "
                        + largestRow + " of them for its highest id.",
                "Number the packets in that phase and direction closer together, or move the far "
                        + "end of the range into a phase of its own; a row is an array as long as "
                        + "its highest id, so what this costs is set by how the ids are spread "
                        + "rather than by how many packets there are.");
    }

    /**
     * Returns a per-direction record of the highest id seen in one phase, with every direction still
     * empty.
     *
     * @return one entry per direction, each at {@code -1} so that an unused row costs no slot
     */
    private static int[] emptyRow() {
        final int[] row = new int[DIRECTIONS];
        Arrays.fill(row, -1);
        return row;
    }

    /**
     * Reports {@code AC1000} when a packet is filed under a phase that has not been declared.
     *
     * @param phase      the phase the packet was filed under
     * @param packetType the packet class being filed, named in the report
     */
    private void reportUndeclaredPhase(final @NotNull PhaseId phase,
                                       final @NotNull Class<?> packetType) {
        if (this.attributes.containsKey(phase)) {
            return;
        }
        this.problems.report(Diagnostics.PHASE_NOT_DECLARED,
                "Packet " + packetType.getName() + " is registered in phase \"" + phase.name()
                        + "\", which this definition has not declared.",
                "Declare it with declarePhase(PhaseId.of(\"" + phase.name() + "\")) before "
                        + "registering packets in it, or correct the phase name.");
    }

    /**
     * Reports {@code AC1009} when a packet is filed under an id that is not a position on the wire.
     *
     * @param phase      the phase the packet was filed under
     * @param direction  the direction the packet was filed under
     * @param packetId   the id it was filed under
     * @param packetType the packet class being filed, named in the report
     */
    private void reportNegativePacketId(final @NotNull PhaseId phase,
                                        final @NotNull PacketDirection direction,
                                        final int packetId,
                                        final @NotNull Class<?> packetType) {
        if (packetId >= 0) {
            return;
        }
        this.problems.report(Diagnostics.PACKET_ID_NEGATIVE,
                "Packet " + packetType.getName() + " is registered in phase \"" + phase.name()
                        + "\" " + direction + " under id " + packetId + ", which is not a position "
                        + "on the wire.",
                "Give it an id of zero or more; ids are counted from zero within one phase and one "
                        + "direction, and the table the engine indexes by id has no room below that.");
    }

    /**
     * Reports a registration that takes the id this framework keeps for itself.
     *
     * <p>Separate from {@link #reportPacketIdTooLarge(PhaseId, PacketDirection, int, Class)} and
     * from the collision check, because it is neither of those mistakes: the id is spellable on the
     * wire and nothing is registered under it, so both of those would let it through. Reported when
     * the protocol is built rather than when the two packets meet, which is the whole point of
     * reserving it - a collision found at run time is found by a peer.
     *
     * @param phase      the phase the packet was filed under
     * @param direction  the direction it was filed under
     * @param packetId   the id it was filed under
     * @param packetType the packet class being filed, named in the report
     * @return whether the id was the reserved one, so the caller can drop the registration rather
     *         than file a row a protocol cannot have
     */
    private boolean reportPacketIdReserved(final @NotNull PhaseId phase,
                                           final @NotNull PacketDirection direction,
                                           final int packetId,
                                           final @NotNull Class<?> packetType) {
        if (packetId != RESERVED_PACKET_ID) {
            return false;
        }
        this.problems.report(Diagnostics.PACKET_ID_RESERVED,
                "Packet " + packetType.getName() + " is registered in phase \"" + phase.name()
                        + "\" " + direction + " under id " + packetId + ", which this framework "
                        + "keeps for itself.",
                "Give it an id between 0 and " + MAX_REGISTRABLE_PACKET_ID + ". The highest id is "
                        + "reserved so that a packet of this framework's own has somewhere to live "
                        + "on a connection your protocol has already filled.");
        return true;
    }

    /**
     * Reports {@code AC1010} when a packet is filed under an id the wire cannot carry.
     *
     * @param phase      the phase the packet was filed under
     * @param direction  the direction the packet was filed under
     * @param packetId   the id it was filed under
     * @param packetType the packet class being filed, named in the report
     */
    private void reportPacketIdTooLarge(final @NotNull PhaseId phase,
                                        final @NotNull PacketDirection direction,
                                        final int packetId,
                                        final @NotNull Class<?> packetType) {
        if (packetId <= MAX_PACKET_ID) {
            return;
        }
        this.problems.report(Diagnostics.PACKET_ID_TOO_LARGE,
                "Packet " + packetType.getName() + " is registered in phase \"" + phase.name()
                        + "\" " + direction + " under id " + packetId + ", which is past "
                        + MAX_PACKET_ID + " and has no plain VarInt encoding.",
                "Give it an id between 0 and " + MAX_REGISTRABLE_PACKET_ID + "; an id travels the "
                        + "wire as a "
                        + "plain VarInt of at most three bytes, so an id above that range could "
                        + "never be written, read or recognized by a peer.");
    }

    /**
     * Returns whether an id is one a registration may legally carry: zero or more, and no larger
     * than a plain {@code VarInt} can encode.
     *
     * <p>The one place this range is written as a comparison. {@link #reportNegativePacketId} and
     * {@link #reportPacketIdTooLarge} each report their own half of it with the message that names
     * the mistake, and {@link #register} and {@link #reportDuplicatePacketType} each ask this
     * method whether an id is inside it before deciding whether to remember or to skip one -
     * asking two copies of the same comparison would let them drift apart in silence.
     *
     * @param packetId the id to test
     * @return {@code true} if the id is between zero and {@link #MAX_PACKET_ID} inclusive
     */
    private static boolean isWithinLegalIdRange(final int packetId) {
        return packetId >= 0 && packetId <= MAX_PACKET_ID;
    }

    /**
     * Reports {@code AC1014} when the registered class is an interface or is abstract.
     *
     * <p>The engine finds a packet's id from the exact class of the instance it is handed, matched
     * by identity and never by assignability, so a class that can never be instantiated - directly,
     * an interface has no instance and an abstract class has none of its own - has no instance that
     * could ever carry the id this registration reserves for it. The registration decodes, because a
     * codec's {@code decode} is free to construct any concrete subclass it likes, but it can never
     * encode: whatever concrete instance this connection tries to send is registered nowhere.
     *
     * @param phase      the phase the packet was filed under
     * @param direction  the direction the packet was filed under
     * @param packetId   the id it was filed under, named in the report
     * @param packetType the packet class being filed, named in the report
     */
    private void reportPacketTypeNotConcrete(final @NotNull PhaseId phase,
                                             final @NotNull PacketDirection direction,
                                             final int packetId,
                                             final @NotNull Class<?> packetType) {
        if (!packetType.isInterface() && !Modifier.isAbstract(packetType.getModifiers())) {
            return;
        }
        this.problems.report(Diagnostics.PACKET_TYPE_NOT_CONCRETE,
                (packetType.isInterface() ? "Interface " : "Abstract class ") + packetType.getName()
                        + " is registered in phase \"" + phase.name() + "\" " + direction
                        + " under id " + packetId + ", but no instance of it can ever exist to carry "
                        + "that id when this connection tries to send one.",
                "Register the concrete class this connection actually sends, not the abstract "
                        + "class or interface it happens to implement or extend.");
    }

    /**
     * Reports {@code AC1013} when a packet class already carries another id in this phase and
     * direction.
     *
     * <p>An id outside the legal range is neither checked nor remembered, for the reason
     * {@link #reportOversizedTable()} leaves one out of its sum: it has already been reported as
     * {@code AC1009} or {@code AC1010}, and a second complaint about one registration would name
     * the same line twice for the same mistake.
     *
     * @param phase      the phase the packet was filed under
     * @param direction  the direction the packet was filed under
     * @param packetId   the id it was filed under, which is not one this row already holds
     * @param packetType the packet class being filed, named in the report
     */
    private void reportDuplicatePacketType(final @NotNull PhaseId phase,
                                           final @NotNull PacketDirection direction,
                                           final int packetId,
                                           final @NotNull Class<?> packetType) {
        if (!isWithinLegalIdRange(packetId)) {
            return;
        }
        final Protocol.Registration existing =
                this.typesPerRow.get(new TypeKey(phase, direction, packetType));
        if (existing == null) {
            return;
        }
        this.problems.report(Diagnostics.DUPLICATE_PACKET_TYPE,
                "Packet " + packetType.getName() + " is already registered in phase \""
                        + phase.name() + "\" " + direction + " under id " + existing.packetId()
                        + ", and this registers it again under id " + packetId + ".",
                "Give this registration a packet class of its own, or remove it; the engine finds "
                        + "a packet's id from its class in the phase and direction it is being "
                        + "sent in, and two ids leave it with no answer.");
    }

    /**
     * Reports the three ways a packet class can fail to answer which listener it dispatches to, and
     * {@code AC1003} when it answers with one the registration contradicts.
     *
     * <p>The pairing is accepted when the packet's own binding is the registered listener interface
     * or a supertype of it, which is the range {@link Packet} documents: dispatch narrows to what the
     * packet declared, and every instance of a subtype of that interface is one. A supertype of the
     * packet's binding is refused, because an instance of it need not be.
     *
     * @param packetType   the packet class being filed
     * @param listenerType the listener interface it was registered against
     */
    private void reportListenerBinding(final @NotNull Class<?> packetType,
                                       final @NotNull Class<?> listenerType) {
        if (!Packet.class.isAssignableFrom(packetType)) {
            this.problems.report(Diagnostics.NOT_A_PACKET_CLASS,
                    packetType.getName() + " is registered as a packet, but it does not implement "
                            + Packet.class.getName() + ".",
                    "Register a class that implements Packet, or correct whatever produced this "
                            + "class token; only a raw or erased call can reach here at all.");
            return;
        }
        final ArgumentResolver resolver = new ArgumentResolver(Packet.class);
        final Class<?> bound = resolver.resolveFrom(packetType);
        if (bound == null) {
            final Throwable unreadable = resolver.unreadable();
            if (unreadable != null) {
                reportUnreadableSignature(packetType, unreadable);
                return;
            }
            this.problems.report(Diagnostics.PACKET_LISTENER_NOT_BOUND,
                    "Packet " + packetType.getName() + " binds no listener interface: it is still "
                            + "generic over the type argument of Packet, so the class file records "
                            + "no interface to dispatch to.",
                    "Register a class that binds the type argument, such as a subclass naming the "
                            + "concrete listener interface, rather than the generic class itself.");
            return;
        }
        if (!bound.isAssignableFrom(listenerType)) {
            this.problems.report(Diagnostics.PACKET_LISTENER_MISMATCH,
                    "Packet " + packetType.getName() + " dispatches to " + bound.getName()
                            + ", but it is registered against " + listenerType.getName() + ".",
                    "Register it against " + bound.getName() + " or a subtype of it; dispatch "
                            + "would otherwise fail with a ClassCastException from a bridge method.");
        }
    }

    /**
     * Reports {@code AC1007} when the class file could not be asked what a packet class binds.
     *
     * @param packetType the packet class whose signature could not be read
     * @param unreadable what reading it raised
     */
    private void reportUnreadableSignature(final @NotNull Class<?> packetType,
                                           final @NotNull Throwable unreadable) {
        final String missing = unreadable instanceof final TypeNotPresentException absent
                ? absent.typeName()
                : null;
        this.problems.report(Diagnostics.PACKET_SIGNATURE_UNREADABLE,
                "Packet " + packetType.getName() + " has a generic signature this JVM cannot read: "
                        + (missing != null
                        ? "it names " + missing + ", which is not present at runtime."
                        : "it does not parse (" + unreadable + ")."),
                missing != null
                        ? "Put " + missing + " where the code that builds this protocol can load "
                        + "it, or leave this packet unregistered; a scanner reaching a class "
                        + "whose optional dependency is absent is the usual cause."
                        : "Recompile " + packetType.getName() + " against the types it names; a "
                        + "signature attribute that does not parse is not something a "
                        + "registration can work around.");
    }

    /**
     * Reports {@code AC1008} when the codec decodes a type the registered packet class is not.
     *
     * <p>A codec that does not say what it decodes - one whose own class is generic, or whose
     * signature cannot be read - is not reported. This check refuses a contradiction it can see
     * rather than demanding a proof it cannot have.
     *
     * @param packetType the packet class being filed
     * @param codec      the codec the registration named
     */
    private void reportCodecBinding(final @NotNull Class<?> packetType,
                                    final @NotNull Codec<?> codec) {
        final Class<?> decoded = decodedTypeOf(codec);
        if (decoded == null || packetType.isAssignableFrom(decoded)) {
            return;
        }
        this.problems.report(Diagnostics.CODEC_DECODES_ANOTHER_TYPE,
                "The codec registered for packet " + packetType.getName() + " is a "
                        + codec.getClass().getName() + ", which decodes " + decoded.getName() + ".",
                "Register the codec that reads " + packetType.getName() + ", or register the packet "
                        + "class this codec decodes; dispatch would otherwise be handed a "
                        + decoded.getName() + " where a " + packetType.getName() + " is expected.");
    }

    /**
     * Returns what a codec decodes, asking the codec itself before falling back to its class file.
     *
     * <p>{@link Bound#decodedType()} is asked first, because a codec built by a factory such as
     * {@link Codec#decoding} shares one class file across every call, generic over whichever type
     * each call bound it to - the class file has nothing to read back for such a codec, but the
     * instance itself does. A hand-written {@code implements Codec<T>} does not need to implement
     * {@link Bound} at all: its own class file already records {@code T}, so the walk below still
     * finds it exactly as it always has.
     *
     * @param codec the codec the registration named
     * @return the class it decodes, or {@code null} when neither the codec itself nor its class file
     * says
     */
    private static @Nullable Class<?> decodedTypeOf(final @NotNull Codec<?> codec) {
        if (codec instanceof final Bound<?> bound) {
            return bound.decodedType();
        }
        return new ArgumentResolver(Codec.class).resolveFrom(codec.getClass());
    }

    /**
     * What a packet id is unique within: one phase and one direction.
     *
     * @param phase     the phase the registration is filed under
     * @param direction the direction the registration is filed under
     * @param packetId  the id within that phase and direction
     */
    private record Key(@NotNull PhaseId phase, @NotNull PacketDirection direction, int packetId) {
    }

    /**
     * What a packet class is unique within, which is the same row an id is unique within.
     *
     * @param phase      the phase the registration is filed under
     * @param direction  the direction the registration is filed under
     * @param packetType the class filed under that phase and direction
     */
    private record TypeKey(@NotNull PhaseId phase,
                           @NotNull PacketDirection direction,
                           @NotNull Class<?> packetType) {
    }

    /**
     * Reads what a class binds the single type parameter of one target interface to, through the
     * whole hierarchy, and remembers why it could not when a class file refuses to be read.
     *
     * <p>One resolver per resolution rather than a static method, because a walk has one thing to
     * carry out of it besides its answer: the failure that made a branch record nothing.
     * {@link Class#getGenericSuperclass()} and {@link Class#getGenericInterfaces()} reify every type
     * a signature names, so a signature naming a class that is not on the class path raises
     * {@link TypeNotPresentException}, and one that does not parse raises
     * {@link java.lang.reflect.GenericSignatureFormatError} or
     * {@link java.lang.reflect.MalformedParameterizedTypeException}. None of the three is one of this
     * framework's two error families, so none of them leaves this class: the branch that raised it
     * records nothing, its siblings are still walked, and what is left is reported as a collected
     * diagnostic like every other mistake in a definition.
     *
     * <p>Two interfaces are resolved this way and they are the two halves of a registration:
     * {@link Packet}, whose argument is the listener a packet dispatches to, and {@link Codec},
     * whose argument is the value it decodes.
     */
    private static final class ArgumentResolver {

        /**
         * The interface whose first type parameter is being read, which is also what prunes the
         * walk: a supertype that is not one of these is not on the way to the answer.
         */
        private final Class<?> target;

        /**
         * What reading a class file raised, or {@code null} while every branch has been readable.
         * The first failure is kept: a second one says nothing the first did not, and the developer
         * has one class path to fix either way.
         */
        private @Nullable Throwable unreadable;

        /**
         * Creates a resolver for one interface's single type parameter.
         *
         * @param target the interface whose first type parameter is to be read
         */
        ArgumentResolver(final @NotNull Class<?> target) {
            this.target = target;
        }

        /**
         * Returns the erasure of what the given class binds the target's type parameter to.
         *
         * <p>The erasure rather than the type itself, because erasure is what a call actually
         * narrows to: a class binding {@code Handler<String>} is dispatched to through
         * {@code handle(Handler)}, and requiring the binding to already be a {@link Class} would
         * refuse a correct registration for having written a type argument.
         *
         * @param type the class to read the binding off
         * @return the class it binds the target's type parameter to, or {@code null} when the class
         * file records none - which is what a class still generic over it, or a raw implementation,
         * leaves behind, and also what an unreadable signature leaves behind
         */
        @Nullable Class<?> resolveFrom(final @NotNull Class<?> type) {
            return resolve(type, Map.of());
        }

        /**
         * Returns what made a branch record nothing, if anything did.
         *
         * @return the first failure raised while reading a class file, or {@code null} if the walk
         * read every signature it looked at
         */
        @Nullable Throwable unreadable() {
            return this.unreadable;
        }

        /**
         * Walks one level of the hierarchy, carrying the type arguments bound so far.
         *
         * @param current  the class whose generic supertypes are being read
         * @param bindings what each of {@code current}'s own type variables resolves to
         * @return the bound class, or {@code null} if this branch records none
         */
        private @Nullable Class<?> resolve(final @NotNull Class<?> current,
                                           final @NotNull Map<TypeVariable<?>, Type> bindings) {
            for (final Type supertype : supertypesOf(current)) {
                final Class<?> raw = rawTypeOf(supertype);
                if (raw == null || !this.target.isAssignableFrom(raw)) {
                    continue;
                }
                final Map<TypeVariable<?>, Type> resolved = argumentsOf(raw, supertype, bindings);
                if (raw == this.target) {
                    final Type argument = resolved.get(this.target.getTypeParameters()[0]);
                    final Class<?> bound = argument == null ? null : rawTypeOf(argument);
                    if (bound != null) {
                        return bound;
                    }
                    continue;
                }
                final Class<?> found = resolve(raw, resolved);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        /**
         * Returns the generic superclass and generic interfaces of a class, in that order.
         *
         * @param type the class to read the supertypes of
         * @return the supertypes as they are written in the class file, superclass first, or nothing
         * at all when the class file will not say
         */
        private @NotNull List<Type> supertypesOf(final @NotNull Class<?> type) {
            final List<Type> supertypes = new ArrayList<>();
            try {
                final Type superclass = type.getGenericSuperclass();
                if (superclass != null) {
                    supertypes.add(superclass);
                }
                supertypes.addAll(Arrays.asList(type.getGenericInterfaces()));
            } catch (final TypeNotPresentException | MalformedParameterizedTypeException
                           | GenericSignatureFormatError e) {
                record(e);
                return List.of();
            }
            return supertypes;
        }

        /**
         * Returns what each of a supertype's own type variables resolves to, substituting the
         * bindings carried down from the level below.
         *
         * @param raw       the class the supertype erases to
         * @param supertype the supertype as the class file records it
         * @param outer     what the type variables of the class naming this supertype resolve to
         * @return the resolved binding of each of {@code raw}'s type variables, empty when the
         * supertype is written raw and records nothing
         */
        private @NotNull Map<TypeVariable<?>, Type> argumentsOf(
                final @NotNull Class<?> raw,
                final @NotNull Type supertype,
                final @NotNull Map<TypeVariable<?>, Type> outer) {
            if (!(supertype instanceof final ParameterizedType parameterized)) {
                return Map.of();
            }
            final Type[] arguments;
            try {
                arguments = parameterized.getActualTypeArguments();
            } catch (final TypeNotPresentException | MalformedParameterizedTypeException e) {
                // Reached only on a JDK that reifies a type argument later than the call that
                // returned this supertype; the one this builds on raises it there instead.
                record(e);
                return Map.of();
            }
            final TypeVariable<?>[] parameters = raw.getTypeParameters();
            final Map<TypeVariable<?>, Type> resolved = new HashMap<>();
            for (int index = 0; index < parameters.length && index < arguments.length; index++) {
                resolved.put(parameters[index], substitute(arguments[index], outer));
            }
            return resolved;
        }

        /**
         * Keeps the first failure and drops the rest.
         *
         * @param failure what reading a class file raised
         */
        private void record(final @NotNull Throwable failure) {
            if (this.unreadable == null) {
                this.unreadable = failure;
            }
        }

        /**
         * Returns the class a type erases to.
         *
         * @param type a type as the class file records it
         * @return the class it erases to, or {@code null} for a shape that names no class, which is
         * what a type variable that was never bound leaves behind
         */
        private static @Nullable Class<?> rawTypeOf(final @NotNull Type type) {
            if (type instanceof final Class<?> raw) {
                return raw;
            }
            if (type instanceof final ParameterizedType parameterized
                    && parameterized.getRawType() instanceof final Class<?> raw) {
                return raw;
            }
            return null;
        }

        /**
         * Returns the argument with a type variable replaced by whatever the level below bound it to.
         *
         * @param argument a type argument as the class file records it
         * @param outer    what the type variables of the class naming it resolve to
         * @return the argument itself, or what the outer level bound it to
         */
        private static @NotNull Type substitute(final @NotNull Type argument,
                                                final @NotNull Map<TypeVariable<?>, Type> outer) {
            if (argument instanceof final TypeVariable<?> variable) {
                final Type bound = outer.get(variable);
                return bound != null ? bound : variable;
            }
            return argument;
        }
    }
}
