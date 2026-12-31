package de.splatgames.aether.connex.api.diagnostic;

/**
 * The framework's catalog of diagnostic codes.
 *
 * <p>Every {@code AC####} the framework reports is declared here as a constant, and nowhere else.
 * One catalog is the whole point: a developer who searches for a code has to land on a single
 * explanation, an annotation processor and the runtime that catch the same mistake have to report
 * the same number, and a number that has been published is never given to a different mistake. That
 * holds for both error families: a code is collected onto a {@link Diagnostic} while a protocol is
 * being built, or it is carried by a single {@link ProtocolViolationException} raised on the decode
 * path. A third carrier is possible and is spelled out where it is used rather than left to be
 * discovered: a refusal at a phase boundary is neither of the two families - it is a live connection
 * being asked for a move it is not in a position to make - and is carried by a
 * {@link PhaseBoundaryRefusedException}, which names its code rather than leaving a caller to search
 * a message for it. {@link #PHASE_REQUIRES_A_PROTECTED_CHANNEL} and
 * {@link #PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER} are the two such codes today. A
 * fourth carrier exists for the same reason and is named here rather than discovered: a mistake
 * caught while the packet is still being compiled has an element and not a stack frame, so it is
 * carried by a {@code javax.annotation.processing.Messager} diagnostic that {@code javac} attaches a
 * file and a line to, and {@code AC5000} through {@code AC5006} and {@code AC5025} through
 * {@code AC5028} are what travels that way. A fifth
 * carrier shares that band and is named here for the same reason: a schema file is text nothing
 * compiles, so a mistake in one has neither a stack frame nor an element but a line and a column of
 * its own, and it is carried by a problem in the value the schema parser in
 * {@code aether-connex-apt} answers a parse with rather than by anything thrown. That module is
 * named here and its types are not: this one does not depend on it, so a type named from here is a
 * reference nothing resolves and a rename there would quietly make this sentence false. Either way,
 * "why was this rejected" is answerable from the one searchable token in a log line.
 *
 * <h2>Allocating a code</h2>
 *
 * <p>A unit that detects a new kind of mistake, or a new kind of violation, adds one constant to
 * this class, in the band its area owns, with the next unused number in that band. It then reports
 * that code from exactly one place; if two paths need the same code, they share the method that
 * raises it. A code that has shipped is never renumbered and never repurposed, even if the constant
 * that used it is deleted.
 *
 * <table class="striped">
 *   <caption>Bands, so that two areas do not reach for the same number</caption>
 *   <thead>
 *     <tr><th scope="col">Band</th><th scope="col">Area</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@code AC1000}-{@code AC1999}</td><td>Defining and building a protocol</td></tr>
 *     <tr><td>{@code AC2000}-{@code AC2999}</td><td>Framing, buffers and codecs</td></tr>
 *     <tr><td>{@code AC3000}-{@code AC3999}</td><td>Phase transitions, compression and encryption</td></tr>
 *     <tr><td>{@code AC4000}-{@code AC4999}</td><td>Dispatch and listeners</td></tr>
 *     <tr><td>{@code AC5000}-{@code AC5999}</td><td>Annotation processing and the schema
 *         language</td></tr>
 *     <tr><td>{@code AC6000}-{@code AC6999}</td><td>Migration between protocol versions</td></tr>
 *     <tr><td>{@code AC9000}-{@code AC9999}</td><td>Reserved for applications</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>A band that runs out, or an area that has none, is a line added to this table rather than a
 * number taken from a neighbor.
 *
 * <p>The band from {@code AC9000} to {@code AC9999} is reserved for applications: this class never
 * declares a code in it. An application that reports a violation of its own rules takes its numbers
 * from there, as in {@code new DiagnosticCode(9001)}, and no later release gives them another meaning.
 *
 * <h2>What is here and what is not</h2>
 *
 * <p>A code belongs to the unit that reports it. Numbers are not reserved on a future unit's
 * behalf: a code spent before it is reported is a code spent on a guess about wording that has not
 * been written. The entries below are the ones raised today - {@code AC1000} through {@code AC1011}
 * and {@code AC1013} through {@code AC1020} by {@link de.splatgames.aether.connex.api.registry.PacketRegistry},
 * {@code AC1012} by the pipeline
 * slots in {@code aether-connex-core}, {@code AC2000} through
 * {@code AC2006} and {@code AC2010} by {@link de.splatgames.aether.connex.api.buffer.PacketBuffer},
 * {@code AC2007} through {@code AC2009} and {@code AC2012} through {@code AC2013} by the codec
 * combinators one module out - {@code AC2007} also by the source the packet processor generates,
 * which is the one code in this catalog with a reporter in each half of a build -
 * {@code AC2011} by the frame decoder in {@code aether-connex-core},
 * {@code AC3000} through {@code AC3003} by the compression stage in
 * {@code aether-connex-compression}, {@code AC3004} by the encryption gate and {@code AC3006} by the
 * cumulation check, both in
 * {@code aether-connex-core}, {@code AC3005} by the transcript binding in
 * {@code aether-connex-crypto} and
 * {@code AC4010} through {@code AC4011} and {@code AC4013} by the packet dispatcher and
 * {@code AC4012} and {@code AC4014} by the connection a channel install hands out, all five in
 * {@code aether-connex-core},
 * {@code AC5000} through {@code AC5006} and {@code AC5025} through {@code AC5028} by the packet processor
 * and {@code AC5007} through {@code AC5024} by the schema parser, both in {@code aether-connex-apt},
 * and
 * {@code AC6000} by the packet tree in {@code aether-connex-migration} - and they are the whole
 * of the {@code AC1000}, {@code AC2000}, {@code AC3000}, {@code AC4000}, {@code AC5000} and
 * {@code AC6000} bands that have been spent.
 *
 * <p>A code that only a test needs is not declared here. {@link DiagnosticCode} is a value over the
 * number precisely so a test can invent one without spending a real one.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances and no mutable state.
 *
 * {@snippet lang=java :
 * // In this class, once, with the next unused number in the band the area owns:
 * public static final DiagnosticCode DUPLICATE_PACKET_ID = new DiagnosticCode(1001);
 *
 * // At the one place that detects the mistake:
 * problems.report(Diagnostics.DUPLICATE_PACKET_ID,
 *         "Packet id 7 is registered twice in phase login.",
 *         "Give the second packet a different id, or remove one of the two registrations.");
 * }
 *
 * @author Erik Pförtner
 * @see DiagnosticCode
 * @see CollectedProblems
 * @since 0.1.0
 */
public final class Diagnostics {

    /**
     * {@code AC1000} - a packet was filed under a phase the definition had not declared yet.
     *
     * <p>A phase is declared before packets are registered in it, and that ordering is what lets this
     * diagnostic name the {@code register} call that referenced the phase rather than the
     * {@code build} call that assembled the definition. A phase declared afterwards is reported the
     * same way, because the mistake is at the registration either way.
     *
     * <p>Either the phase name is a typo, or the declaration is missing. Declare it first with the
     * policy that phase should use for a packet it does not expect.
     */
    public static final DiagnosticCode PHASE_NOT_DECLARED = new DiagnosticCode(1000);

    /**
     * {@code AC1001} - two packets are registered under the same id in one phase and direction.
     *
     * <p>An id is unique within a phase and a direction, which is what lets a definition reuse
     * {@code 0x00} in every phase and in both directions. Two registrations sharing one key would
     * make the id ambiguous on the wire, and there is no rule for choosing between them that a peer
     * could also apply.
     *
     * <p>The first registration under the key is kept and the second is refused, so the report names
     * the line that collided rather than the line that got there first.
     */
    public static final DiagnosticCode DUPLICATE_PACKET_ID = new DiagnosticCode(1001);

    /**
     * {@code AC1002} - a packet was registered without a codec.
     *
     * <p>A registration says how the packet is read back and how it is written, and nothing else in
     * the framework does. The engine writes an outgoing packet through the registered codec for the
     * same reason it reads an arriving one through it: {@code encode} and {@code decode} are the one
     * pair required to round-trip with each other, which
     * {@link de.splatgames.aether.connex.api.packet.Packet#write} and a codec chosen at registration
     * are not. A registration with no codec therefore describes a packet this connection can neither
     * send nor receive.
     *
     * <p>This is a collected diagnostic rather than a {@link NullPointerException} because a codec is
     * a component of the definition rather than a coordinate of it: a definition assembled from a
     * table or generated by a tool can plausibly reach a registration with the codec column empty,
     * and that mistake belongs in the same report as the other five rather than stopping the build
     * before the others have been looked at.
     */
    public static final DiagnosticCode PACKET_CODEC_MISSING = new DiagnosticCode(1002);

    /**
     * {@code AC1003} - a packet was registered against a listener interface it does not dispatch to.
     *
     * <p>A packet binds its listener as the type argument of
     * {@link de.splatgames.aether.connex.api.packet.Packet}, and dispatch narrows a wildcard packet
     * back to that interface. Registering it where the listener is something else, or something above
     * what it declared, makes that narrowing a {@link ClassCastException} raised from a synthetic
     * bridge method inside the engine - neither of this framework's two error families, and thrown on
     * the dispatch path rather than at build time.
     *
     * <p>A statically typed call to
     * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#register} cannot make this
     * mistake: the compiler links the packet class and the listener class through one type variable
     * and refuses the pair. This code is for the registration that arrives through erasure - a class
     * token from a scanner, an annotation processor or a raw call - where the compiler saw nothing to
     * check.
     *
     * <p>Register the packet against the interface it names, or against a subtype of that interface;
     * a supertype is refused, because an instance of it need not implement what the packet dispatches
     * to.
     */
    public static final DiagnosticCode PACKET_LISTENER_MISMATCH = new DiagnosticCode(1003);

    /**
     * {@code AC1004} - a packet class binds no listener interface at all.
     *
     * <p>A class that is still generic over its listener at registration -
     * {@code class Envelope<L extends PacketListener> implements Packet<L>}, registered by its own
     * class token - has no concrete argument written to its class file. No amount of walking the
     * hierarchy recovers one, because the information was never there: erasure leaves only the type
     * variable's upper bound, which is {@code PacketListener} itself and therefore says nothing about
     * which interface a dispatch would narrow to.
     *
     * <p>It is a code of its own rather than a second place reporting
     * {@link #PACKET_LISTENER_MISMATCH} because it is a different mistake with a different fix. A
     * mismatch pairs two real interfaces wrongly and is fixed by naming the other one; this is a
     * packet that has not chosen a listener yet, and is fixed by registering a subclass that binds
     * the type argument.
     */
    public static final DiagnosticCode PACKET_LISTENER_NOT_BOUND = new DiagnosticCode(1004);

    /**
     * {@code AC1005} - one phase was declared twice.
     *
     * <p>A declaration carries the policy the phase uses for a packet it does not expect, so a second
     * declaration either repeats the first or contradicts it, and the framework cannot tell which was
     * meant. Letting the last one win would lose a policy to a copy-and-paste mistake without saying
     * so; letting the first one win would ignore the line the developer wrote most recently.
     *
     * <p>The report names the second declaration, which is the line that repeated the phase, and the
     * phase counts as declared once, so packets filed under it are not reported as
     * {@link #PHASE_NOT_DECLARED} as well. Which of the two policies survives is deliberately not
     * promised: a definition carrying this code never builds, so no protocol ever answers with
     * either of them. Remove one of the two declarations.
     */
    public static final DiagnosticCode PHASE_DECLARED_TWICE = new DiagnosticCode(1005);

    /**
     * {@code AC1006} - the class registered as a packet does not implement
     * {@link de.splatgames.aether.connex.api.packet.Packet} at all.
     *
     * <p>A code of its own rather than a second place reporting {@link #PACKET_LISTENER_NOT_BOUND},
     * because "this class has not chosen a listener yet" and "this class is not a packet" are
     * different sentences with different fixes, and answering the second with the first sends the
     * developer to look for a type argument on a class that has no business having one.
     *
     * <p>Only a registration that arrives through erasure can make this mistake - a class token from
     * a scanner, an annotation processor or a raw call. A statically typed call to
     * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#register} cannot: the parameter
     * is a {@code Class} of a packet, and the compiler refuses anything else.
     *
     * <p>Register a class that implements {@code Packet}, or correct whatever produced this token.
     */
    public static final DiagnosticCode NOT_A_PACKET_CLASS = new DiagnosticCode(1006);

    /**
     * {@code AC1007} - a packet class's generic signature could not be read, so the listener it
     * dispatches to is unknown.
     *
     * <p>Recovering the binding means asking the class file what its supertypes are written as, and
     * that reifies every type the signature names. A signature naming a class this JVM cannot load
     * raises {@link TypeNotPresentException}, and a signature that does not parse raises
     * {@link java.lang.reflect.GenericSignatureFormatError} or
     * {@link java.lang.reflect.MalformedParameterizedTypeException}. None of the three is one of this
     * framework's two error families, and letting one out of {@code register} would end a build at
     * the first unresolvable class rather than reporting it with everything else that is wrong.
     *
     * <p>This is exactly the population the binding check exists for: a scanner walking a class path
     * where an optional dependency is absent reaches a class whose signature names a type that is not
     * there. Put the missing type where the code that builds the protocol can load it, or leave the
     * packet unregistered.
     */
    public static final DiagnosticCode PACKET_SIGNATURE_UNREADABLE = new DiagnosticCode(1007);

    /**
     * {@code AC1008} - the codec of a registration decodes a type the registered packet class is not.
     *
     * <p>{@link #PACKET_LISTENER_MISMATCH} for the other half of a registration. The engine decodes
     * with the codec and hands the result to the dispatch site the packet class named, so a codec
     * that yields something else turns that hand-off into a {@link ClassCastException} raised from a
     * synthetic bridge method inside user code - the failure a build-time check owes the developer
     * instead.
     *
     * <p>A codec whose own decoded type cannot be recovered - a codec class that is itself generic,
     * or one whose signature does not survive erasure - is not reported. The check refuses a
     * contradiction it can see rather than demanding a proof it cannot have, because a codec that
     * declines to say what it decodes is not thereby wrong.
     *
     * <p>Register the codec that reads this packet, or register the packet class the codec decodes.
     */
    public static final DiagnosticCode CODEC_DECODES_ANOTHER_TYPE = new DiagnosticCode(1008);

    /**
     * {@code AC1009} - a packet was registered under a negative id.
     *
     * <p>An id is a position within a phase and a direction, counted from zero, and no encoding this
     * framework has puts a packet below the first one. A negative id also cannot index the frozen
     * table the engine builds out of a protocol, so it would surface far from the line that wrote it.
     *
     * <p>The upper end of the range is {@link #PACKET_ID_TOO_LARGE}, and it took a unit longer to
     * arrive because it needed a number that is not a guess. This end never did: the floor is where
     * counting starts rather than something an encoding decides, so it was available from the first
     * day and does not move if the encoding ever changes.
     *
     * <p>Give the packet an id of zero or more within its phase and direction.
     */
    public static final DiagnosticCode PACKET_ID_NEGATIVE = new DiagnosticCode(1009);

    /**
     * {@code AC1010} - a packet was registered under an id no plain {@code VarInt} can carry.
     *
     * <p>{@link #PACKET_ID_NEGATIVE} at the other end of the range, and it is bounded for the same
     * kind of reason rather than by a number someone chose. An id is written to the wire as a plain
     * variable-length integer, {@code writeVarInt} on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} refuses a fourth byte, and three
     * bytes span {@code 0} through {@code 2097151}. An id above that cannot be encoded at all, so
     * the packet it names could never be sent or recognized - which makes it wrong independently of
     * anything the engine builds out of the definition. The top of that span, {@code 2097151}, is
     * kept by the framework for itself and refused as {@link #PACKET_ID_RESERVED}, so the highest id
     * a packet can be registered under is {@code 2097150}.
     *
     * <p>It also bounds one row of the frozen table the engine indexes by id. That table gives a
     * phase and a direction a row as long as the highest id registered in it, so an id near
     * {@link Integer#MAX_VALUE} would surface as a {@link NegativeArraySizeException} or an
     * {@link OutOfMemoryError} at startup, far from the line that wrote it and outside both of this
     * framework's error families. The refusal is here rather than there because this is the only
     * layer that can name that line.
     *
     * <p>One row is all it bounds. A table has one row per phase and per direction, and a definition
     * paying the top of this range in each of them is legal by this code and still runs a JVM out of
     * memory before a connection is accepted - which is {@link #PROTOCOL_TABLE_TOO_LARGE}, and is
     * the reason this code is not the whole of the answer.
     *
     * <p>The cost neither code refuses is the sparse one: a definition numbering one packet
     * {@code 2000} and the rest {@code 0} through {@code 9} is legal and pays for two thousand
     * rows. That is a developer's choice about how to number a protocol rather than a mistake, and
     * it is documented where the table is built rather than reported here.
     *
     * <p>Give the packet an id between {@code 0} and {@code 2097150} within its phase and direction.
     */
    public static final DiagnosticCode PACKET_ID_TOO_LARGE = new DiagnosticCode(1010);

    /**
     * {@code AC1011} - a definition would freeze into a table indexing more id slots than one
     * protocol is allowed to reserve.
     *
     * <p>{@link #PACKET_ID_TOO_LARGE} caps one row; this caps the table. The engine reads a packet
     * by indexing an array per phase and direction, and a row is as long as the highest id
     * registered in it whether or not the ids below are used. Sum those lengths over every phase and
     * both directions and the total is what a protocol costs at startup, before a peer has connected
     * - two reference arrays per row, so eight bytes per slot on a 64-bit JVM with compressed
     * references.
     *
     * <p>The ceiling is {@code 2097151} slots for the whole table, which is exactly what one row at
     * the highest id a packet can be registered under, {@code 2097150}, reserves, and just under
     * sixteen mebibytes of references. The number is that range spent once rather than a figure
     * chosen for how it reads: a protocol may reserve as many slots as the wire format can address,
     * and it may do so in one row or spread across a hundred, but not once per row. Sixteen
     * registrations - eight phases, both directions, every id at the top of the legal range - were
     * what turned that difference into a quarter of a gigabyte and an {@link OutOfMemoryError} while
     * the table was being allocated.
     *
     * <p>Reaching it takes a definition that is already extraordinary. A protocol numbering its
     * packets from zero spends one slot per packet, so the ceiling is two million packets; a
     * definition that hits it has a gap in its numbering rather than a size problem, and the report
     * names the phase and direction whose row is the largest so that the gap can be found.
     *
     * <p>Number the packets in that phase and direction closer together, or move the far end of the
     * range into a phase of its own.
     */
    public static final DiagnosticCode PROTOCOL_TABLE_TOO_LARGE = new DiagnosticCode(1011);

    /**
     * {@code AC1012} - a handler was to be installed under a name the framework reserves for a
     * pipeline slot of its own.
     *
     * <p>The names the framework's handlers occupy are published so that a handler of yours can be
     * positioned against them, which is a different thing from taking one. Both handlers cannot hold
     * one name: whichever install arrives second is refused by Netty with an
     * {@link IllegalArgumentException} about a duplicate handler name, raised while a connection is
     * being set up and naming neither the slot that was taken nor what to do instead.
     *
     * <p>This code is reported by {@code PipelineSlots} in {@code aether-connex-core}, which is the
     * layer that knows both the names and the line that asked for one.
     *
     * <p>Install the handler in the slot reserved for user handlers, which the framework never writes
     * into, or under a name of your own that is not one of the framework's.
     */
    public static final DiagnosticCode PIPELINE_SLOT_RESERVED = new DiagnosticCode(1012);

    /**
     * {@code AC1013} - one packet class is registered under two ids in a single phase and direction.
     *
     * <p>{@link #DUPLICATE_PACKET_ID} seen from the other side. That code refuses two classes
     * sharing one id; this one refuses one class holding two ids. Both leave a coordinate with two
     * answers and no rule for choosing between them that a peer could also apply.
     *
     * <p>Nothing refused this until the framework had a write side, because reading is unaffected:
     * both ids decode through their own codecs into the same class and dispatch to the same
     * listener. The ambiguity is only visible in the direction that starts from a packet rather
     * than from an id - the engine finds a packet's id from the class of the packet it was handed,
     * and there it has two.
     *
     * <p>Registering one class in two phases, or in both directions of one phase, is not this and
     * is not a mistake: those are different rows, and an id is looked up in exactly one of them.
     * An id outside the legal range is not counted either, because that registration has already
     * been refused as {@link #PACKET_ID_NEGATIVE} or {@link #PACKET_ID_TOO_LARGE} and counting it
     * would raise a second complaint about one mistake.
     *
     * <p>Give the second registration a packet class of its own, or remove it. A packet that
     * genuinely travels under two ids in one phase and direction is two packets as far as the wire
     * is concerned.
     */
    public static final DiagnosticCode DUPLICATE_PACKET_TYPE = new DiagnosticCode(1013);

    /**
     * {@code AC1014} - a packet was registered under a class that is an interface or is abstract.
     *
     * <p>{@code AC1013} for the same underlying reason, one unit earlier: the write side made the
     * registered class load-bearing. The engine finds a packet's id from the exact class of the
     * instance handed to it, matched by identity and never by assignability - a subclass of a
     * registered class is a class this protocol never registered. An interface or an abstract class
     * has no instance whose {@code getClass()} is ever that class itself, so a registration under one
     * can decode - the codec is free to return whatever concrete subclass it constructs - but can
     * never encode: every instance this connection could ever send is registered nowhere, and the
     * registration is dead on the one side that matters at send time.
     *
     * <p>Before the engine had a write side this was harmless, because nothing ever asked a table for
     * an id and an abstract or interface registration cost nothing beyond describing a shape nobody
     * would send. It is a developer's mistake now, surfacing per packet at send time instead of once
     * when the protocol is built, which is exactly the shape {@code AC1013} exists to refuse instead.
     *
     * <p>Register the concrete class that is actually sent, not the abstract class or interface it
     * happens to implement or extend.
     */
    public static final DiagnosticCode PACKET_TYPE_NOT_CONCRETE = new DiagnosticCode(1014);

    /**
     * {@code AC1015} - a transition names a phase the definition has not declared.
     *
     * <p>{@link #PHASE_NOT_DECLARED} for the other thing a definition can say about a phase. A
     * transition says which phase may follow which, so both ends of it have to be phases this
     * definition actually has: a transition into a phase that does not exist describes a connection
     * arriving somewhere with no packet table and no policy, and one out of a phase that does not
     * exist can never be taken at all.
     *
     * <p>Either end can be the wrong one and the report names whichever it is, so a transition whose
     * two ends are both undeclared is one report rather than two - it is one line to edit either
     * way. A phase declared after the transition that named it is reported the same way, for the
     * reason {@link #PHASE_NOT_DECLARED} is: the ordering is what lets the report name the
     * developer's own line rather than the line that assembled the definition.
     *
     * <p>Declare the phase before naming it in a transition, or correct the phase name.
     */
    public static final DiagnosticCode TRANSITION_PHASE_NOT_DECLARED = new DiagnosticCode(1015);

    /**
     * {@code AC1016} - the definition does not say which phase a connection starts in.
     *
     * <p>A connection sits in exactly one phase at a time, so it has to start in one, and this
     * framework will not guess which. Inferring it from the first {@code declarePhase} call would
     * make the order of two declarations load-bearing in a way nothing else about a definition is:
     * reordering two lines that read as unordered would silently change which packet table a
     * connection reads its first byte against.
     *
     * <p>Reported when the definition names no initial phase at all, and equally when it names one
     * that is not among the phases it declares - a name with a typo in it says no more about where a
     * connection starts than saying nothing does. Both are the whole definition's property rather
     * than any one line's, so this is one of the two codes reported at the build rather than at the
     * line that made the mistake, alongside {@link #PROTOCOL_TABLE_TOO_LARGE}.
     *
     * <p>Name one of the declared phases as the phase a connection starts in.
     */
    public static final DiagnosticCode INITIAL_PHASE_NOT_DECLARED = new DiagnosticCode(1016);

    /**
     * {@code AC1017} - the phase a connection starts in was declared twice.
     *
     * <p>{@link #PHASE_DECLARED_TWICE} for the one declaration a definition may make exactly once. A
     * connection starts in one phase, so a second declaration either repeats the first or
     * contradicts it, and nothing here can tell which was meant - the repeat is as likely to be the
     * line a copy-and-paste left behind as the contradiction is to be the line that was meant to
     * replace it.
     *
     * <p>The report names the second declaration, which is the line that repeated it. Which of the
     * two phases survives is deliberately not promised: a definition carrying this code never
     * builds, so no protocol ever starts in either of them. Remove one of the two declarations.
     */
    public static final DiagnosticCode INITIAL_PHASE_DECLARED_TWICE = new DiagnosticCode(1017);

    /**
     * {@code AC1018} - a transition enters a phase requiring a lower security level than the phase
     * it is left from.
     *
     * <p>A phase declares what it requires of the channel underneath it with
     * {@link de.splatgames.aether.connex.api.protocol.SecurityLevel}. A transition out of a phase
     * that requires an encrypted channel and into one that requires nothing describes a connection
     * that reads its next packets in the clear having already agreed not to, which is a protocol
     * its author wrote wrongly rather than anything a peer could cause.
     *
     * <p>This is the whole of what the declared phases and transitions settle on their own, and it
     * is deliberately narrower than "this phase cannot be reached with what it asks for": whether a
     * connection can actually reach a level is known when that connection is made and not when a
     * definition is frozen, so it is checked where it is knowable rather than guessed here. What is
     * knowable here is the direction of the step, and a step downwards is one no definition has a
     * reason to write.
     *
     * <p>Reported against the transition rather than against either phase, because the transition
     * is the line to edit: both phases are legitimate on their own and only the arrow between them
     * is wrong. A transition naming a phase this definition has not declared reports
     * {@link #TRANSITION_PHASE_NOT_DECLARED} instead and this code is not raised as well - an
     * undeclared phase has no level to compare, and two complaints about one line read as two
     * mistakes.
     *
     * <p>Give the phase being entered at least the level the phase being left declares, or remove
     * the transition.
     */
    public static final DiagnosticCode TRANSITION_LOWERS_SECURITY_LEVEL = new DiagnosticCode(1018);

    /**
     * {@code AC1019} - a phase is neither the phase a connection starts in nor the target of any
     * transition, so no connection can ever be in it.
     *
     * <p>A connection reaches a phase in exactly two ways: it starts there, or it is moved there
     * along a declared transition. A phase that is neither is a table of packets, a policy and a
     * security level that nothing will ever read - most often a phase whose transition was never
     * written, or one whose name is spelled differently in the {@code declareTransition} call than
     * in the {@code declarePhase} call.
     *
     * <p>A transition out of the phase and back into itself does not count as a way in, because
     * taking it presupposes already being there. Such a phase is reported exactly as one with no
     * incoming transition at all, and the report says so rather than claiming there is no
     * transition.
     *
     * <p>What this refuses is narrower than "no connection can reach this phase", and deliberately
     * so. Two phases declared with transitions between them and no edge from anywhere a connection
     * starts are unreachable as a pair, and each of them is entered by a transition, so neither is
     * reported here. That is a property of the whole graph rather than of one phase, and the
     * narrower question - is there any way in at all - is the one that is answerable by looking at a
     * single phase and is never wrong about the answer.
     *
     * <p>Silent when the definition names no phase a connection starts in, or names one it never
     * declared: {@link #INITIAL_PHASE_NOT_DECLARED} is already reported for both, and neither leaves
     * a starting point to measure against. A definition whose {@code declareInitialPhase} call has a
     * typo in it would otherwise be told that the phase it meant to start in can never be entered,
     * alongside one report for every other phase, for a mistake that is one line to fix.
     *
     * <p>Declare a transition into the phase from the phase it is meant to follow, name it as the
     * phase a connection starts in, or remove it along with the packets registered in it.
     */
    public static final DiagnosticCode PHASE_NEVER_ENTERED = new DiagnosticCode(1019);

    /**
     * {@code AC1020} - a packet is registered under the id this framework keeps for itself.
     *
     * <p>Raised by {@code PacketRegistry} when a protocol is built. One id is reserved so that this
     * framework has somewhere to put a packet of its own on a connection an application already
     * filled - a handover confirmation is the case it exists for - without that packet colliding
     * with a registration nobody knew about.
     *
     * <p>The highest id an id can be is the one reserved, rather than a low one. Ids are assigned by
     * hand and by habit from zero upward, so the far end of the range is the one a protocol is least
     * likely to have reached, and taking a low one would have broken the protocols most likely to
     * exist.
     *
     * <p>Nothing is lost that was reachable: an id travels the wire as a plain three-byte variable
     * length integer, so the range was always finite, and what a protocol may use is now every id
     * below the reserved one.
     *
     * <p>Give the packet any other id. If a protocol genuinely uses every id up to the ceiling, it
     * has more than two million packets in one phase and one direction, and the reservation is not
     * its most pressing problem.
     */
    public static final DiagnosticCode PACKET_ID_RESERVED = new DiagnosticCode(1020);

    /**
     * {@code AC2000} - a variable-length integer ran past the number of bytes its grammar allows.
     *
     * <p>A {@code VarInt} is at most three bytes and a {@code VarLong} at most ten. The cap is
     * counted in bytes rather than inferred from the value, because the accumulated value cannot
     * report it: a fourth byte shifted into an {@code int} wraps silently and decodes to something
     * that looks entirely ordinary.
     *
     * <p>A peer that sends one is either speaking a different protocol or padding a length field to
     * see what happens. Close the connection.
     */
    public static final DiagnosticCode VARIABLE_LENGTH_NUMBER_TOO_LONG = new DiagnosticCode(2000);

    /**
     * {@code AC2001} - a variable-length integer used more bytes than the value it decodes to needs.
     *
     * <p>Each value has exactly one encoding under this scheme, and padding one with continuation
     * bytes whose payload is zero decodes to the same number from different bytes. Accepting that
     * would mean two byte sequences carry one packet, which quietly invalidates every transcript
     * hash, deduplication key and signature computed over a frame.
     */
    public static final DiagnosticCode VARIABLE_LENGTH_NUMBER_NOT_CANONICAL = new DiagnosticCode(2001);

    /**
     * {@code AC2002} - the tenth byte of a {@code VarLong} carries bits that do not fit in 64.
     *
     * <p>The tenth byte contributes one meaningful bit. Anything else in its payload names a value
     * wider than a {@code long}, and shifting it in would drop the excess without any complaint from
     * the arithmetic, so it is rejected on the byte rather than on the result.
     */
    public static final DiagnosticCode VAR_LONG_OUT_OF_RANGE = new DiagnosticCode(2002);

    /**
     * {@code AC2003} - a declared length is larger than the maximum the caller passed to the read.
     *
     * <p>This is the code that stands between a length field and the heap. It is raised before the
     * allocation, not after it, so a peer that declares two million bytes for a sixteen-byte field
     * costs nothing but the exception.
     */
    public static final DiagnosticCode LENGTH_EXCEEDS_LIMIT = new DiagnosticCode(2003);

    /**
     * {@code AC2004} - the buffer holds fewer readable bytes than the read needs.
     *
     * <p>Raised instead of letting the underlying buffer throw an {@link IndexOutOfBoundsException},
     * which is not one of this framework's two error families and would force a caller to tell a
     * misbehaving peer from a defect by reading a stack trace.
     */
    public static final DiagnosticCode BUFFER_UNDERRUN = new DiagnosticCode(2004);

    /**
     * {@code AC2005} - a string's bytes are not well-formed UTF-8.
     *
     * <p>Decoding malformed bytes by substituting {@code U+FFFD} would map many different byte
     * sequences onto one string, so two peers with different names would compare equal. The bytes
     * are refused instead.
     */
    public static final DiagnosticCode STRING_NOT_VALID_UTF_8 = new DiagnosticCode(2005);

    /**
     * {@code AC2006} - an enum ordinal names no constant of the type being read.
     *
     * <p>The peer is on a different version of the protocol, or is guessing. Either way the value
     * cannot be turned into a constant, and there is no sensible default to substitute.
     */
    public static final DiagnosticCode UNKNOWN_ENUM_CONSTANT = new DiagnosticCode(2006);

    /**
     * {@code AC2007} - a declared element count is larger than the maximum the codec reading it was
     * built with.
     *
     * <p>{@link #LENGTH_EXCEEDS_LIMIT} one level up: that code stands between a length field and an
     * array of bytes, this one between a count field and a structure of decoded values. It is raised
     * by the codec that reads the count, before the structure that would hold them exists, so a peer
     * announcing a million entries for a sixteen-entry field costs nothing but the exception.
     *
     * <p>It is a code of its own rather than a second place reporting {@code AC2003} because the two
     * numbers are read differently. A length names bytes the frame has to be holding already; a count
     * names values that each cost an allocation of their own, and the largest of them a composition
     * can produce is arithmetic done when the protocol is defined rather than a property of the frame.
     *
     * <p><b>Two things report this code, and it is the only entry in this catalog of which that is
     * true.</b> The codec combinators are one. The other is the source the packet processor in
     * {@code aether-connex-apt} generates for a field annotated {@code @Element},
     * {@code @Element.Texts} or {@code @Element.ByteArrays}: the count it reads is compared against
     * the maximum the annotation stated, before the structure that would hold the elements exists,
     * which is the same comparison at the same point in the read. Ordinarily two paths needing one
     * code share the method that raises it, and these two cannot: one of them is Java source emitted
     * into somebody else's module, where nothing in this framework's own call graph is reachable to
     * be shared. What they share instead is this constant, which the generated source names by
     * symbol rather than by number, so a renumbering here reaches the generated read on its next
     * compilation and no copy of {@code 2007} exists anywhere to fall out of step.
     */
    public static final DiagnosticCode ELEMENT_COUNT_EXCEEDS_LIMIT = new DiagnosticCode(2007);

    /**
     * {@code AC2008} - a map on the wire carries the same key twice.
     *
     * <p>Two entries with one key collapse into one on the way into a map, so the run of bytes that
     * carried them and the run that map encodes back to are different bytes with the same meaning.
     * That is the second encoding of one value {@link #VARIABLE_LENGTH_NUMBER_NOT_CANONICAL} refuses
     * for a number, and it is refused here for the same reason and at the same cost: whichever entry
     * was going to win, the peer no longer agrees with us about what it sent.
     */
    public static final DiagnosticCode DUPLICATE_MAP_KEY = new DiagnosticCode(2008);

    /**
     * {@code AC2009} - a composed codec can yield more elements than one packet may be allowed to
     * allocate, or does not say how many it can yield at all.
     *
     * <p>One of the two codes in this band that name a developer's mistake rather than a peer's -
     * {@link #COMPOSED_NESTING_REFUSED} is the other, and says the same about a composition's depth
     * that this one says about its width. Neither is ever carried by a
     * {@link ProtocolViolationException}. It is raised alone, at the composition
     * site that produced it, the moment that composition is built - a single {@link Diagnostic}
     * carrying this code, thrown as soon as it is found, rather than accumulated with other mistakes
     * from the same build. Six bad compositions in one protocol definition are six such exceptions,
     * one per composition; collecting every mistake a protocol definition makes into one report is the
     * job of the build step that assembles the whole protocol, not of a single composition that has no
     * way to see the others. Two maximums that are each perfectly reasonable multiply into one that is
     * not - a thousand lists of a thousand elements is a million - and the multiplication happens
     * where it is free, when the composition is built, rather than when a peer sends the frame that
     * would prove it.
     *
     * <p>The same code covers a composition whose budget cannot be worked out at all, because a codec
     * written by hand cannot declare one. That is the same question with no answer rather than a
     * different question: either way the largest number of elements a packet can produce is not known,
     * and assuming one would be the unbounded read this framework does not have.
     */
    public static final DiagnosticCode COMPOSED_ELEMENT_BUDGET_REFUSED = new DiagnosticCode(2009);

    /**
     * {@code AC2010} - a boolean is encoded as a byte other than {@code 0} or {@code 1}.
     *
     * <p>{@link #VARIABLE_LENGTH_NUMBER_NOT_CANONICAL} for the smallest value on the wire. A writer
     * emits {@code 1} for {@code true}, so a reader that folded every non-zero byte to {@code true} -
     * which is what the underlying buffer does by default - would give {@code true} 255 encodings, and
     * a frame carrying one boolean would have 255 byte sequences with a single meaning. Every
     * transcript hash, deduplication key and signature taken over that frame would then answer a
     * question nobody asked.
     *
     * <p>A peer that sends one is speaking a different protocol or probing what this one tolerates.
     * There is nothing to substitute: the byte says neither {@code true} nor {@code false}.
     */
    public static final DiagnosticCode BOOLEAN_NOT_CANONICAL = new DiagnosticCode(2010);

    /**
     * {@code AC2011} - a frame declares more bytes than the connection reading it accepts.
     *
     * <p>{@link #LENGTH_EXCEEDS_LIMIT} one level down: that code stands between a length field and an
     * array inside a frame, this one between a frame's own length prefix and the bytes a connection
     * would hold before it has anything to show for them. It is raised by the framing layer in
     * {@code aether-connex-core}, the moment the length has been read and before a byte of payload has
     * been waited for, so a peer announcing two million bytes on a connection that accepts sixty-four
     * kilobytes costs nothing but the exception.
     *
     * <p>It is a code of its own rather than a second place reporting {@code AC2003} because the two
     * are refused by different layers with different limits, and because they answer different
     * questions: {@code AC2003} says one field inside a frame was too large for the read that wanted
     * it, and this says the frame never had any business arriving. A reader who searches for a code
     * has to land on one explanation, and "which limit was it" is the first thing they need.
     *
     * <p>This one is terminal. A peer that has just been told its frame is too long has no standing to
     * say where the next one begins, so nothing after it is read and the connection closes.
     */
    public static final DiagnosticCode FRAME_LENGTH_EXCEEDS_LIMIT = new DiagnosticCode(2011);

    /**
     * {@code AC2012} - a frame nests composed codecs more deeply than a decode is allowed to recurse.
     *
     * <p>A composition that refers to itself decodes by calling itself, so the nesting a peer writes
     * into a frame becomes stack frames on the thread reading it. Nothing about the frame's length
     * bounds that: one byte of payload buys one more level, so a few kilobytes reach a depth the stack
     * does not have. What arrives then is a {@link StackOverflowError} - an {@link Error} raised by
     * peer input, in neither of the two families this framework has, on whichever thread happened to
     * be reading. This code is that failure turned back into a violation, raised by the combinators in
     * {@code aether-connex-codec} at a depth chosen far below where the stack actually gives out.
     *
     * <p>It counts nested decodes through composed codecs, and it is the peer's half of the same
     * limit {@link #COMPOSED_NESTING_REFUSED} applies to a composition when that composition is
     * built. A nesting spelled out level by level is a shape the combinators can measure without
     * decoding anything, so it is refused with that code and never reaches this one. What is left
     * for this code is depth the bytes brought: a composition that reaches itself again, whose
     * nesting is whatever the frame says it is.
     *
     * <p>A peer that sends one is either speaking a protocol whose shapes are not these, or looking
     * for the depth at which this one stops counting. There is nothing to salvage from the frame: the
     * bytes below the level that was refused have not been read and the ones above it have.
     *
     * <p>The count is of decodes through codecs the combinators built. A
     * {@link de.splatgames.aether.connex.api.codec.Codec} written by hand that calls itself without
     * passing through one of them is not counted, and no code here can be raised for it; that gap is
     * documented where the limit is, because a bound whose edge nobody can see is worse than one
     * whose edge is written down.
     */
    public static final DiagnosticCode DECODE_NESTING_EXCEEDS_LIMIT = new DiagnosticCode(2012);

    /**
     * {@code AC2013} - a composition nests composed codecs more deeply than a decode is allowed to
     * recurse.
     *
     * <p>{@link #DECODE_NESTING_EXCEEDS_LIMIT} moved to the moment it can be seen. How deeply a
     * composition nests is a property of the composition, so the combinators work it out while it is
     * being built and refuse the one that could never decode its own output: a shape spelled out past
     * the limit encodes without complaint and is then refused by its own decoder, at the far end of a
     * connection, with the code that says a peer misbehaved. It did not. The developer built
     * something that cannot round-trip, and that is what this code says, where
     * {@link #COMPOSED_ELEMENT_BUDGET_REFUSED} says the same about width.
     *
     * <p>It is a definition error, never carried by a {@link ProtocolViolationException}. Like
     * {@code AC2009} it is raised alone, at the composition site that produced it, because a single
     * composition has no way to see the others being built around it.
     *
     * <p>The nesting it measures is the nesting the combinators can see: each shape counts one level
     * above the deepest of its parts, and a codec written by hand counts one whatever it does inside.
     * A cycle is invisible to it - the codec that closes one is assigned after the composition
     * exists, so there is nothing to measure when the factory runs - which is exactly the case
     * {@code AC2012} is left to catch on the decode path.
     */
    public static final DiagnosticCode COMPOSED_NESTING_REFUSED = new DiagnosticCode(2013);

    /**
     * {@code AC3000} - a compressed frame declares more uncompressed bytes than the connection
     * reading it accepts.
     *
     * <p>{@link #FRAME_LENGTH_EXCEEDS_LIMIT} for the length a frame promises rather than the length
     * it has. A compressed frame names the size it decompresses to, and that number is what a
     * destination buffer is sized from - so a peer sending two kilobytes can name two megabytes and
     * be paid in memory for it, which is the whole shape of a decompression bomb. It is raised by the
     * compression stage in {@code aether-connex-compression}, after the declared length has been read
     * and before anything has been allocated on the strength of it, so a frame that names more than
     * this connection accepts costs the bytes it arrived in and nothing more.
     *
     * <p>The same code covers a frame that travels uncompressed and simply carries more bytes than
     * the ceiling allows, because it is the same limit on the same quantity: what reaches the layer
     * above is a packet of that many bytes either way, and a reader searching for this code needs one
     * explanation rather than two.
     *
     * <p>A peer that sends one is either configured with a larger ceiling than this end, or is
     * looking for what this end will hold. Raise the ceiling at both ends if the packets are
     * genuinely that large, or send smaller ones.
     */
    public static final DiagnosticCode UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT = new DiagnosticCode(3000);

    /**
     * {@code AC3001} - a compressed payload decompresses to a different number of bytes than the
     * frame declared.
     *
     * <p>The declared length is not a hint: it is what the destination was sized from, and the layer
     * above is told the packet is exactly that long. A payload that produces fewer bytes leaves the
     * rest of that buffer as whatever it was, and one that produces more has a tail nothing was
     * willing to hold - so neither is a packet this connection can deliver, and both are refused by
     * the compression stage in {@code aether-connex-compression} with this code.
     *
     * <p>Both directions are compared here rather than left to the compression library, which reports
     * only one of them: a payload that decompresses to more than the destination holds is an error the
     * library raises, and one that decompresses to less returns quietly with a shorter result. The
     * actual byte count is therefore checked against the declared length either way.
     *
     * <p>A peer that sends one is either compressing with a length it computed from different bytes
     * than the ones it sent, or is probing what this end accepts. Declare the length of exactly what
     * was compressed.
     */
    public static final DiagnosticCode DECOMPRESSED_LENGTH_MISMATCH = new DiagnosticCode(3001);

    /**
     * {@code AC3002} - a frame's spelling does not match whether its packet is at or above the
     * threshold compression begins at.
     *
     * <p>{@link #VARIABLE_LENGTH_NUMBER_NOT_CANONICAL} for a whole frame. Below the negotiated
     * threshold a packet travels uncompressed and says so, and at or above it a packet is compressed
     * and names its uncompressed length - so a packet has exactly one correct spelling either way, and
     * this code refuses either half of the mismatch: a frame marked compressed whose declared length is
     * below the threshold, and a frame marked uncompressed whose carried length is at or above it. Both
     * would give one packet a second spelling on the wire that no correct writer emits. Every
     * transcript hash, deduplication key and signature taken over such a frame would then answer a
     * question nobody asked, which is the same reason a boolean is refused 255 spellings of
     * {@code true}.
     *
     * <p>It is raised by the compression stage in {@code aether-connex-compression} before the
     * payload is decompressed or handed onward, because the declared or carried length alone settles
     * it either way.
     *
     * <p>A peer that sends one is compressing, or not, at a threshold this end did not agree to, or is
     * probing. Send the packet in the one spelling this connection's threshold assigns it, or agree on
     * the threshold that was negotiated.
     */
    public static final DiagnosticCode COMPRESSED_BELOW_THRESHOLD = new DiagnosticCode(3002);

    /**
     * {@code AC3003} - a frame marked compressed does not carry a payload the compressor recognizes.
     *
     * <p>Corrupt bytes, a truncated payload, a frame written by a different algorithm or a payload
     * that was never compressed at all: the compression library refuses each of them the same way,
     * and what it raises is an exception of its own that is in neither of this framework's two error
     * families. A caller catching a misbehaving peer by type would not catch it, so the compression
     * stage in {@code aether-connex-compression} turns it into a violation carrying this code and
     * keeps the library's own failure as the cause.
     *
     * <p>It is a code of its own rather than a second place reporting
     * {@link #DECOMPRESSED_LENGTH_MISMATCH} because the two answer different questions: that one says
     * the payload decompressed and came out the wrong size, this one says it did not decompress at
     * all. A reader who searches for a code has to land on one explanation, and which of the two
     * happened decides where to look next - at the peer's length arithmetic, or at whatever wrote the
     * bytes.
     *
     * <p>A peer that sends one is speaking a different protocol, compressing with something other
     * than Zstandard, or damaging its own frames. There is nothing to salvage from this frame: check
     * that both ends are running the same compression stage and agree on what a compressed payload
     * looks like, and that nothing sitting between them - a proxy, a middlebox, a bug in a framing
     * layer above this one - rewrites a frame's bytes after it was compressed.
     */
    public static final DiagnosticCode COMPRESSED_PAYLOAD_MALFORMED = new DiagnosticCode(3003);

    /**
     * {@code AC3004} - a connection was asked to enter a phase requiring an encrypted channel while
     * nothing was protecting the channel it speaks over.
     *
     * <p>{@link #TRANSITION_LOWERS_SECURITY_LEVEL} is the same requirement checked against a
     * definition; this is it checked against a connection, and the two are independent. A definition
     * whose every transition steps upward or sideways can still be driven into an encrypted phase
     * before anything has encrypted the channel, because when the handover happens is a property of
     * the connection and of nothing the definition wrote down - which is what
     * {@link de.splatgames.aether.connex.api.registry.Protocol#securityLevel} means when it says
     * whether a connection can reach the level it requires is answered when the connection is made.
     *
     * <p>It is reported by the encryption gate in {@code aether-connex-core}, at the phase boundary
     * itself, before any of the copies of the connection's phase is moved - so a connection refused
     * here is left in the phase it was in rather than half-way into the one it was asked for, and
     * no packet of the phase being entered is ever read or written in the clear.
     *
     * <p>The gate reads the answer off the pipeline, asking whether a handler that protects the
     * channel is installed ahead of the frame decoder, and there is no configuration key, system
     * property or constructor argument that turns it off. A handler protecting the channel from
     * behind the frame decoder decrypts nothing the decoder reads, so its presence there does not
     * open the gate; and a gate with an off switch is a gate that is off in whichever deployment set
     * the switch.
     *
     * <p>It is carried by a {@link PhaseBoundaryRefusedException} rather than by either of the two
     * error families: this is a live connection being asked for a move it is not in a position to
     * make, which is the same kind of refusal the phase switch beside it already raises, uncoded, for
     * a transition the definition never declared. The code is here rather than absent because "why
     * did this connection close" has to be answerable from one searchable token, and the type is a
     * subtype of {@link IllegalArgumentException} rather than a sibling of it so that a caller wanting
     * to tell this refusal apart from the undeclared one has a type to catch rather than only a
     * message to search.
     *
     * <p>Complete the encryption handover before moving the connection on - the packet that ends a
     * plaintext phase is sent, the handover follows it, and only then does the connection enter the
     * phase that requires it - or declare the phase with the level the channel actually has.
     */
    public static final DiagnosticCode PHASE_REQUIRES_A_PROTECTED_CHANNEL = new DiagnosticCode(3004);

    /**
     * {@code AC3005} - the peer's confirmation of the plaintext prologue is not the one this
     * connection derives.
     *
     * <p>A protocol that runs part of itself in the clear and switches to an encrypted channel later
     * has a window TLS does not authenticate: TLS authenticates its own handshake and not a byte
     * that traveled before it. So each end derives a value from the digest of the prologue it saw
     * together with the TLS session it now holds, and the two exchange it over the encrypted
     * channel. This code is what refuses a value that does not match, and it is raised by the
     * transcript binding in {@code aether-connex-crypto}.
     *
     * <p>Two different misbehaviors arrive as the same mismatch, and the message names neither,
     * because the check that establishes it is one comparison that cannot tell them apart: a relay
     * that rewrote the prologue makes the two ends digest different bytes, and a peer replaying a
     * confirmation captured from an earlier connection offers a value keyed to a session this one
     * does not share. A value of the wrong length is refused here too rather than separately - it is
     * not this connection's confirmation either, and giving it a code of its own would tell a peer
     * which of its guesses was the right shape.
     *
     * <p>Neither the expected value nor the received one appears in the message. The expected one is
     * keying material exported from the session, and a log line carrying it would hand the next peer
     * the answer this one failed to produce.
     *
     * <p>There is nothing to salvage from a connection that reports this: the prologue it agreed on
     * is not the prologue the other end sent, so every decision either end took from it is suspect.
     * Close it. If both ends are honest and this still happens, the more likely cause is not a
     * disagreement about which bytes the prologue is but the two ends running different versions of
     * this framework, with a different exporter label or a different {@code CONFIRMATION_LENGTH} -
     * this code's label begins {@code EXPERIMENTAL} for exactly that reason, and it will change.
     * Check the framework version on both ends before auditing frame order.
     */
    public static final DiagnosticCode PROLOGUE_BINDING_MISMATCH = new DiagnosticCode(3005);

    /**
     * {@code AC3006} - the peer sent more in the clear than the packet the encryption handover was
     * bound to, and the extra bytes were already waiting in the frame decoder when the handover ran.
     *
     * <p>A late handover has a switch point bound to a packet, so both ends know exactly which byte
     * is the last plaintext one. A peer that writes the packet the switch is bound to and then keeps
     * writing has put those extra bytes on the wire before this end had anything protecting it, and
     * they arrive in the same read: the framing layer cumulates them, the switch packet is delivered
     * out of that cumulation, and whatever followed is still sitting there when the handler that
     * takes the channel over is installed. Delivering it afterwards would let a peer choose which
     * packets of the encrypted side of the connection travel in the clear, which is the whole thing a
     * handover point exists to fix.
     *
     * <p>It is reported by {@code aether-connex-core}, out of the check the encryption handover in
     * {@code aether-connex-crypto} makes on the switch itself rather than on the next read - so
     * nothing that was cumulated in the clear is ever decoded, dispatched or delivered to a listener.
     * On this code the waiting bytes are discarded and the frame decoder itself refused before
     * anything else, so there is nothing left for it to decode whether the connection closes cleanly
     * or is torn down mid-frame; reading then stops and the connection closes, because there is
     * nothing to salvage: this end cannot tell which of the waiting bytes the peer meant for the
     * plaintext side and which for the encrypted one, and the peer has already shown it does not
     * wait.
     *
     * <p>It is reported only where the handler this handover installed is not protecting the channel.
     * Where that handler is a TLS handler instead, the same waiting bytes are handed to it rather than
     * being discarded, and no code is reported for this handover: a TLS initiator writes its first
     * record the moment its own handler is added, that record is the beginning of the protected
     * channel rather than traffic sent on the plaintext one, and on the acceptor it merges with the
     * switch frame into one read whenever the link merges the two writes. That does not mean the
     * connection is guaranteed to carry on - what happens to the bytes next is between the peer and
     * the handler that now owns them, and bytes that are not a record it accepts still end the
     * connection, through whatever failure that handler raises on its own account rather than through
     * this code. What tells the two outcomes apart is the handler installed under this handover's own
     * slot specifically, read out of the pipeline at the instant of the check - never the content of
     * the waiting bytes, which the peer chooses, and never any other handler that happens to sit
     * elsewhere in the same pipeline.
     *
     * <p>The message names how many bytes were waiting and nothing about what they say, because
     * nothing has interpreted them and nothing is going to.
     *
     * <p>Send the packet the handover is bound to, then wait for this end to answer over the
     * protected channel before sending anything else. A peer that batches its writes has to flush at
     * that packet rather than after it. A peer that is starting TLS at this handover has nothing to
     * change: its own first record is not what this code refuses.
     */
    public static final DiagnosticCode PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER = new DiagnosticCode(3006);

    /**
     * {@code AC4010} - a packet arrived under an id the connection's current phase and direction
     * registers nothing under.
     *
     * <p>The first code in the dispatch band, and the one a peer provokes most easily: a connection
     * sits in exactly one phase at a time and an id is registered per phase and per direction, so an
     * id that resolves to nothing there is not a packet this connection is willing to read. It is
     * raised by the packet dispatcher in {@code aether-connex-core}, after the id has been read off
     * the frame and before anything is decoded, because the id is what establishes there is nothing
     * to decode it with.
     *
     * <p>It is reported only where the phase's
     * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} is
     * {@linkplain de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#close() the
     * closing one}, which is also the default a phase gets when it names no policy of its own. A
     * phase declared with
     * {@linkplain de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#drop() the
     * dropping policy} discards the frame and raises nothing, and one declared with
     * {@linkplain de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#custom
     * a callback} hands the callback the phase, the direction and the id instead. None of the three
     * delivers the packet: there is no codec registered to decode it and no listener that declared
     * itself willing to receive it.
     *
     * <p>An id registered only in another phase is reported exactly as an id registered nowhere at
     * all is, and the message names neither, because the lookup that established the miss reads one
     * row and consults no other - telling the two apart would take longer for one than for the
     * other, and a peer timing the difference could map a protocol it was never shown.
     *
     * <p>A peer that sends one is either speaking a different protocol, running a version this one
     * no longer serves, or probing. Send the packet in the phase that registers it, or declare the
     * phase with the policy that says what this application would rather have happen.
     */
    public static final DiagnosticCode PACKET_NOT_REGISTERED_IN_PHASE = new DiagnosticCode(4010);

    /**
     * {@code AC4011} - a codec decoded a packet without reading every byte the frame carried it in.
     *
     * <p>A frame is one packet's whole encoding, never a packet followed by bytes nobody asked
     * about. Accepting a decode that stopped short would give the id it decoded as many valid wire
     * encodings as there are ways to pad the bytes behind it, up to whatever the framing layer's own
     * limit allows - the same canonicity a codec's own round trip is required to have, except this
     * one crosses the frame boundary, which no single codec's own property can see. It is raised by
     * the packet dispatcher in {@code aether-connex-core}, immediately after a codec returns and
     * before the packet reaches a listener, so a peer that pads every frame to the connection's
     * maximum costs nothing but the exception and never a delivery.
     *
     * <p>The message names the codec that stopped short and how many bytes were left, because the
     * mistake is either the codec's - a composed shape that under-reads its own encoding - or the
     * peer's, sending bytes after a packet body that were never part of it.
     *
     * <p>Register the codec that reads the whole of what it writes, or stop sending bytes after a
     * packet's body.
     */
    public static final DiagnosticCode PACKET_TRAILING_BYTES_AFTER_BODY = new DiagnosticCode(4011);

    /**
     * {@code AC4012} - a listener handling a packet of a phase declared {@code ORDERED_OFFLOAD} asked
     * its connection to move into another phase.
     *
     * <p>A phase declared
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} has its packets
     * handled off the connection's own event loop, on a thread of the connection's own, while the
     * loop carries on decoding the frames behind them - or, for a connection that was installed once
     * the pool such a thread would have come from had already stopped, handled inline, on the loop
     * itself, because there is no other thread left to hand such a packet to. Either way, which table
     * decodes the next frame is settled before the listener holding this one returns, and a listener
     * that moved the connection on would be asking for frames already decoded against the phase it is
     * leaving to have been decoded against the phase it is entering - a connection lacking a thread of
     * its own for the phase is not spared this, because the frames behind its packet were read no
     * differently. Offloading is confined to phases whose listener does not change phase, whichever
     * thread ends up running that listener, and this is that confinement enforced rather than
     * documented.
     *
     * <p>It is raised where the change was asked for, by the connection itself, on the thread that
     * asked - so a listener of such a phase sees it thrown out of its own call rather than as a
     * connection that dies a moment later. Nothing moves: the connection is in the phase it was in,
     * and it keeps reading. That holds whether or not the listener catches it: a refusal the
     * listener let out is announced through the connection's pipeline by the packet dispatcher and
     * does not end the connection, because a connection closed over a call this framework had
     * already declined to make would make the sentence above false for every listener that does not
     * wrap its own call.
     *
     * <p>Ask for the move with
     * {@link de.splatgames.aether.connex.api.connection.Connection#requestPhase}, which hands it to
     * the connection's event loop and is the supported way out of an offloaded phase. What it gives
     * up is the one thing this refusal is about: the move is made where the loop reaches it rather
     * than immediately after the packet being handled, so packets that arrive in between are read
     * against the phase being left. A conversation that cannot take that makes the move from a
     * listener the event loop handles instead - a phase whose listener has work to wait for and a
     * move that has to fall exactly after the packet it answered is two phases: the offloaded one
     * that does the waiting and answers the peer, and an inline one whose listener makes the move.
     */
    public static final DiagnosticCode PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER = new DiagnosticCode(4012);

    /**
     * {@code AC4013} - a peer sent packets of an offloaded phase faster than that phase's listener
     * handled them, until the connection was further behind than it is allowed to get.
     *
     * <p>A phase declared
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is handled on a
     * thread of the connection's own while the event loop reads on, so a listener that takes its
     * time leaves packets waiting. What waits is counted per connection, in packets against a fixed
     * maximum of 8,192 and in bytes of their frames against the offload queue limit the phase
     * declares ({@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#offloadQueueLimit()},
     * one mebibyte unless named), and past either the packet is refused and the connection is ended
     * rather than another one being queued behind work that is not being drained - an unbounded
     * queue there is a peer-driven {@link OutOfMemoryError} with no limit and no diagnostic. It is raised by the packet
     * dispatcher in {@code aether-connex-core}, on the event loop, before the packet is handed over.
     *
     * <p>A plaintext phase with a declared transition into a phase declared {@code ENCRYPTED} counts
     * the frames it holds back during a pause against the same byte limit, in either dispatch mode,
     * so in such a phase this code is also raised on the event loop when more than the limit is held
     * back, for example when one read from the socket carries more than the limit behind a packet
     * whose listener queued a task. A frame held back counts as its length, and an empty frame as one
     * byte; packets taken back from the offload thread by a move into such a phase are counted in the
     * same sum.
     *
     * <p>The count is the connection's own and never a thread's, so this ends the connection whose
     * peer outran its listener and no other. A connection sharing that thread is unaffected, which
     * is the property that makes this code a report about one conversation rather than about a
     * shared resource somebody else exhausted.
     *
     * <p>It is a violation rather than a definition error because it is a peer's doing and a normal
     * operating condition on a public endpoint: a client that batches a thousand requests, a client
     * that has been disconnected and reconnects sending its whole backlog, and a client that is
     * simply faster than the service behind the listener all reach it without anything being wrong
     * with the protocol.
     *
     * <p>Packets of the connection that still wait when it is ended this way are skipped, unless the
     * phase declared delivery after close.
     *
     * <p>Do less in the listener, or hand the slow part to a pool the application owns and answer
     * the peer when it finishes. A phase whose listener is slower than its peers write is a phase
     * with a queue somewhere, and it is better placed in application code that knows which of its
     * own operations may be dropped than in a framework that can only end the connection.
     */
    public static final DiagnosticCode OFFLOAD_BACKLOG_TOO_LONG = new DiagnosticCode(4013);

    /**
     * {@code AC4014} - more bytes waited to be written to a peer than its connection allows, because
     * the peer reads more slowly than it is written to, or not at all.
     *
     * <p>{@link #OFFLOAD_BACKLOG_TOO_LONG} on the way out. A packet handed to
     * {@link de.splatgames.aether.connex.api.connection.Connection#send} is written as soon as the
     * peer's socket takes it, and until then its bytes wait in this end's memory. Every connection
     * has a limit for them - four mebibytes unless the application named its own when it built the
     * installer or the server - and a write that leaves more than that waiting closes the connection
     * at once, discarding what waited, instead of keeping every further packet for a peer that does
     * not take it. It is raised by the connection a channel install hands out, in
     * {@code aether-connex-core}, on the event loop, right after the write that passed the limit.
     *
     * <p>The limit is the connection's own, so this ends the connection whose peer fell behind and
     * no other. It is a violation rather than a definition error because it is a peer's doing and a
     * normal operating condition: a client on a slow link, a client whose program has stopped
     * reading, and a member of a busy room that cannot keep up all reach it.
     *
     * <p>Ask {@link de.splatgames.aether.connex.api.connection.Connection#isWritable()} before
     * sending to a connection whose answer can wait or be dropped, and send less to one that answers
     * {@code false}. An application that writes larger bursts to peers that do keep up names a
     * larger limit.
     */
    public static final DiagnosticCode PENDING_WRITES_ABOVE_LIMIT = new DiagnosticCode(4014);

    /**
     * {@code AC5000} - the read an annotation names cannot produce the type of the field it is
     * written on.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt}, against the field or record
     * component that carries the annotation, while the packet is compiled.
     * {@code @Wire(Wire.Encoding.INT) String username} is the shape: that constant names
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readInt()}, which produces an
     * {@code int} and can never produce a {@code String}. {@code @Wire.Text} on anything but a
     * {@code String} and {@code @Wire.Bytes} on anything but a {@code byte[]} are the same mistake
     * written with the two annotations that carry a maximum.
     *
     * <p>This is not a missing maximum and the mechanism that requires one has nothing to say about
     * it: {@code Wire.Encoding.INT} names a read that takes no maximum in the first place. An
     * annotation type cannot constrain what it is written on beyond {@code @Target}, so {@code javac}
     * accepts every one of these declarations on its own, and a compilation with no processor on it
     * refuses none of them.
     *
     * <p>Name the encoding this field's type is actually read with, or declare the field as the type
     * that encoding produces.
     */
    public static final DiagnosticCode WIRE_READ_TYPE_MISMATCH = new DiagnosticCode(5000);

    /**
     * {@code AC5001} - one field carries more than one annotation naming how it is read.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the field or record
     * component that carries them. Every annotation of the
     * {@code de.splatgames.aether.connex.api.annotation} family names one read, nothing published
     * says which of two wins, and no peer could apply a rule that was not published anyway.
     * {@code @Wire(Wire.Encoding.INT) @Wire.Text(maxBytes = 16) String username} is the shape, and
     * it compiles: the annotation types of that family are not mutually exclusive to {@code javac}.
     *
     * <p>An annotation written on a record component is visible twice - once on the component and
     * once on the field the compiler synthesizes from it - and that is one annotation, not two. This
     * code is about two annotations the developer wrote, never about one the compiler mirrored.
     *
     * <p>Neither annotation is examined any further once a second is found, so a field that also
     * states an unusable maximum reports this and not {@link #DECLARED_MAXIMUM_OUT_OF_RANGE}: a
     * complaint about one of two mutually exclusive reads would send the developer to argue with a
     * number when the mistake is that the line exists twice.
     *
     * <p>Keep the one annotation that describes how this field travels and remove the others.
     */
    public static final DiagnosticCode MORE_THAN_ONE_ENCODING_ANNOTATION = new DiagnosticCode(5001);

    /**
     * {@code AC5002} - a maximum stated in an annotation is outside the range the read it bounds can
     * use.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the field or record
     * component that states it. The range has two ends and they fail differently. At the bottom,
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} and
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readByteArray(int)} both refuse a
     * maximum that is not greater than zero, so a stated {@code 0} or a negative number is a read
     * that throws on the first packet rather than a bound on anything. At the top the failure is
     * quieter and worse: a count and a length both arrive as a three-byte
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarInt()}, so a maximum above
     * {@code 2097151} is a comparison that can never fail, and the mandatory maximum this annotation
     * family exists to require is satisfied unconditionally instead of being checked.
     *
     * <p>An annotation element carries no numeric range, so {@code javac} accepts
     * {@code @Wire.Text(maxBytes = -1)} and
     * {@code @Element.Texts(maxElements = Integer.MAX_VALUE, maxBytes = 1)} alike. Every maximum the
     * family declares is checked under this one code, at both levels: {@code @Wire.Text},
     * {@code @Wire.Bytes}, {@code @Element} and both numbers each of {@code @Element.Texts} and
     * {@code @Element.ByteArrays}. They are one mistake rather than six, and a field stating two
     * unusable numbers reports both rather than the first, because six mistakes found together must
     * not cost six compilations.
     *
     * <p>State a maximum between {@code 1} and {@code 2097151}, chosen for what this field is worth
     * allocating for. Note what this does not do: it is a reachability check and not a budget. A
     * maximum inside the range whose product with a per-element cost is more than one packet should
     * be able to hold is refused by {@link #COMPOSED_ELEMENT_BUDGET_REFUSED} where a composition is
     * built, and nothing refuses it on an annotation.
     */
    public static final DiagnosticCode DECLARED_MAXIMUM_OUT_OF_RANGE = new DiagnosticCode(5002);

    /**
     * {@code AC5003} - a repeated read does not match the repetition the field declares.
     *
     * <p>{@link #WIRE_READ_TYPE_MISMATCH} one level out, raised by the packet processor in
     * {@code aether-connex-apt} against the field or record component that carries the annotation.
     * Three declarations reach it and they are the same mistake seen from three sides: a repeated
     * annotation on a field that repeats nothing ({@code @Element.Texts} on a plain {@code String}),
     * a repetition of the wrong element type ({@code @Element.Texts} on a
     * {@code List<List<String>>}, where both stated maximums are real and neither of them is the
     * inner list's own count), and an {@code @Element} whose {@code of()} names a form that cannot
     * produce the element type ({@code Wire.Encoding.VAR_INT} over a {@code List<String>}).
     *
     * <p>A repetition is written as a {@code java.util.List} of its element type. That is the shape
     * the generated read constructs, so a repetition spelled any other way is reported here too, and
     * the message names the declaration that would be accepted rather than only the one that was not.
     *
     * <p>Declare the field as a {@code java.util.List} of what the annotation reads, or annotate it
     * with the shape it actually has.
     */
    public static final DiagnosticCode REPEATED_READ_TYPE_MISMATCH = new DiagnosticCode(5003);

    /**
     * {@code AC5004} - a packet is declared on a concrete class rather than a record.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the annotated type. A
     * generator that reads members in field declaration order and writes {@code new Type(a, b, ...)}
     * has no way to learn a hand-written constructor's own parameter order: two components of the
     * same type and a constructor that binds them in the opposite order compiles cleanly and decodes
     * every packet with those two fields swapped, silently and with no diagnostic at all. Matching
     * by type cannot tell two {@code String} components apart, and a parameter name is not reliably
     * available to an annotation processor, so nothing this class could check would catch the
     * reversal.
     *
     * <p>A record has no such freedom to check: its canonical constructor's parameter order is its
     * component order by construction, so a record read in component order is read in the order the
     * canonical constructor accepts, always. That is the whole reason every worked example in this
     * project is a record rather than a class, and it is why this code refuses the shape rather than
     * trying to verify a binding a class does not have to declare in any particular order.
     *
     * <p>Declare the packet as a record, in the field order its wire form should read, or keep this
     * class un-annotated and give it the hand-written codec this framework has always supported.
     */
    public static final DiagnosticCode PACKET_TYPE_MUST_BE_A_RECORD = new DiagnosticCode(5004);

    /**
     * {@code AC5005} - a component is named the same as a local the generated decode reserves for
     * itself.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the field or record
     * component whose name collides. The generated {@code decode} method owns a handful of names of
     * its own - the buffer parameter, and, for every repeated component, a count and an index local
     * derived from that component's own name - and a component named the same as one of them either
     * shadows it or is read back from itself, producing a file that does not compile or one that
     * assigns the wrong value to the wrong local. Either way the mistake surfaces inside a file the
     * developer never typed, on a line naming an identifier they did choose but for a different
     * purpose, which is not a failure this framework may let through: the annotation family that
     * describes a component has no way to ask what the generator around it already uses, so nothing
     * but this check can tell a developer before the file is written.
     *
     * <p>Rename the component. Any name that is not the generator's own reserved local, and not
     * another component's derived count or index name, is accepted.
     */
    public static final DiagnosticCode COMPONENT_NAME_RESERVED_BY_GENERATOR = new DiagnosticCode(5005);

    /**
     * {@code AC5006} - a {@code @PacketType} names a phase
     * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)} refuses.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the annotated type.
     * {@link de.splatgames.aether.connex.api.annotation.PacketType#phase()} is a {@code String}
     * rather than a {@code PhaseId}, because an annotation element cannot be typed as one, and an
     * annotation element carries no way to state the checks {@code PhaseId.of} applies at the point
     * the generated registration actually calls it. Without this code, {@code phase = ""} or a name
     * carrying whitespace, a control character, a format character or an unpaired surrogate compiles
     * cleanly here and throws {@link IllegalArgumentException} out of generated code the first time
     * the packet is registered, which is neither of this framework's two exception families and
     * lands on a line the developer did not write.
     *
     * <p>Choose a phase name {@code PhaseId.of} accepts: non-empty, and free of whitespace, control
     * characters, format characters and unpaired surrogates.
     */
    public static final DiagnosticCode PACKET_TYPE_PHASE_INVALID = new DiagnosticCode(5006);

    /**
     * {@code AC5007} - a schema file's first line is not this format's version marker.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against line 1, column 1, and
     * the parse stops there: a file that never announced itself as a schema is not one this release
     * can read a single further line of. An empty file, a file whose first line is a declaration, and
     * a file that begins with a byte order mark all reach this code, because the marker is matched
     * exactly and nothing about the line is normalized beyond a trailing carriage return.
     *
     * <p>Make the first line read {@code connex schema 1}, with no leading space and no byte order
     * mark.
     */
    public static final DiagnosticCode SCHEMA_FILE_HAS_NO_VERSION_MARKER = new DiagnosticCode(5007);

    /**
     * {@code AC5008} - a schema file names a format version this release has no reader for.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against line 1, column 1, and
     * the parse stops there. This is the other half of {@link #SCHEMA_FILE_HAS_NO_VERSION_MARKER}
     * and it is a separate number because the two are separate mistakes to whoever wrote the file:
     * this one says the file is a schema and the release is too old, that one says the file is not a
     * schema at all. There is no default version and no forward guess at a newer one, so a version
     * with no reader is refused rather than read under an assumption about what changed.
     *
     * <p>Write the file against a version this release reads, or build against a release that reads
     * the version it was written for.
     */
    public static final DiagnosticCode SCHEMA_VERSION_HAS_NO_READER = new DiagnosticCode(5008);

    /**
     * {@code AC5009} - a schema line begins with a word that starts no declaration.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word itself. The
     * schema language is line oriented and every line is a declaration, a comment or blank, so the
     * first word of a line decides what the line is; a word outside that set leaves the line with no
     * meaning at all. The word after {@code repeated} reaches this code the same way, because
     * {@code repeated} on its own names no shape.
     *
     * <p>Begin the line with {@code package}, {@code packet}, {@code scalar}, {@code text},
     * {@code bytes} or {@code repeated}, or with {@code #} to make it a comment.
     */
    public static final DiagnosticCode SCHEMA_DECLARATION_KEYWORD_UNKNOWN = new DiagnosticCode(5009);

    /**
     * {@code AC5010} - a schema declaration states a number of words no form of it takes.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word that begins
     * the declaration. Every declaration in this language has a fixed shape, and two of them have
     * two shapes because an enum type is stated for one encoding and refused for every other, so
     * this code covers both a missing word and a spare one: nothing else could be reported about a
     * line whose words cannot be assigned to positions in the first place.
     *
     * <p>The message names the form that would have been accepted. Write the declaration that way.
     */
    public static final DiagnosticCode SCHEMA_DECLARATION_WORD_COUNT_WRONG = new DiagnosticCode(5010);

    /**
     * {@code AC5011} - a name in a schema is not one a generator could write as a Java identifier.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word, or against
     * the dot-separated segment of it that fails. Every name a schema states becomes a Java
     * declaration - a record component, a type, a package segment, the fully qualified name of an
     * enum - so a name that is empty, a Java keyword or literal, or carries a character an identifier
     * cannot hold produces a file that does not compile. Nothing refuses it earlier: a schema is text
     * nobody compiled, which is exactly what the annotation path gets from {@code javac} for free.
     *
     * <p>Spell the name as a Java identifier, and a dotted name as a sequence of them.
     */
    public static final DiagnosticCode SCHEMA_NAME_IS_NOT_AN_IDENTIFIER = new DiagnosticCode(5011);

    /**
     * {@code AC5012} - a schema names a packet one of the words Java reserves at a type declaration.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the packet's name. A
     * handful of words - {@code var}, {@code yield}, {@code record}, {@code sealed}, {@code permits}
     * - compile as a field, a local or a package segment and do not compile as the name of a class,
     * an interface or a record. A packet becomes a type, so it is the one position where those words
     * are refused, which is why this is a different mistake from
     * {@link #SCHEMA_NAME_IS_NOT_AN_IDENTIFIER} rather than a case of it.
     *
     * <p>Name the packet something outside that set.
     */
    public static final DiagnosticCode SCHEMA_PACKET_NAME_RESERVED_AT_A_TYPE = new DiagnosticCode(5012);

    /**
     * {@code AC5013} - a schema names a component a local the generated decode reserves for itself.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the component's name.
     * This is {@link #COMPONENT_NAME_RESERVED_BY_GENERATOR} seen from the schema side rather than
     * the annotation side, and it is a second number rather than the same one because that code
     * names the processor's {@code Messager} reporting as its sole raiser, against an element
     * {@code javac} resolves a file and a line for; a schema mistake has a line and a column in a
     * file nothing compiled and cannot travel that way.
     *
     * <p>The generated {@code decode} owns its buffer parameter's name and, for every repeated
     * component, a count and an index local derived from that component's own name. A component
     * named the same either shadows one or is read back from itself.
     *
     * <p>Rename the component, or rename the repeated component whose derived local it collides
     * with.
     */
    public static final DiagnosticCode SCHEMA_COMPONENT_NAME_RESERVED_BY_GENERATOR = new DiagnosticCode(5013);

    /**
     * {@code AC5014} - a maximum in a schema is not written as a decimal integer.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word that should
     * have been the number. An annotation element is typed {@code int} and {@code javac} refuses
     * anything else before a processor runs; a schema is text, so a maximum written as a word, as a
     * hexadecimal literal or with a thousands separator arrives here instead and has to be refused
     * with a position of its own. That is a different mistake from a number that was read and found
     * unusable, which is {@link #SCHEMA_MAXIMUM_OUT_OF_RANGE}.
     *
     * <p>The spelling is decided here and nowhere else, so that one value has one spelling in a
     * schema: a leading plus, a leading zero on a longer number and a digit from a numeral system
     * other than ASCII all reach this code, even where a lenient reader would have turned them into
     * a number. A maximum a reader accepts three ways is three spellings of one node.
     *
     * <p>State the maximum as a plain decimal number.
     */
    public static final DiagnosticCode SCHEMA_MAXIMUM_IS_NOT_A_NUMBER = new DiagnosticCode(5014);

    /**
     * {@code AC5015} - a maximum stated in a schema is outside the range the read it bounds can use.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the number itself.
     * This is {@link #DECLARED_MAXIMUM_OUT_OF_RANGE} seen from the schema side, and it is a second
     * number for the same reason {@link #SCHEMA_COMPONENT_NAME_RESERVED_BY_GENERATOR} is: that code
     * is reported through the processor's {@code Messager} against an element, and a schema mistake
     * has no element.
     *
     * <p>The range has the same two ends and they fail the same two ways. Not greater than zero is a
     * read that throws on the first packet; above {@code 2097151} is a comparison that can never
     * fail, because a count and a length both arrive as a three-byte variable-length integer. A
     * decimal number too large to be an {@code int} at all is reported here too, since what is wrong
     * with it is its size and not its spelling. Size is the only thing this code names: a maximum
     * reaches it having already been spelled the one way {@link #SCHEMA_MAXIMUM_IS_NOT_A_NUMBER}
     * accepts.
     *
     * <p>State a maximum between {@code 1} and {@code 2097151}, chosen for what the component is
     * worth allocating for.
     */
    public static final DiagnosticCode SCHEMA_MAXIMUM_OUT_OF_RANGE = new DiagnosticCode(5015);

    /**
     * {@code AC5016} - a word in a schema names no constant of the enumeration its position requires.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word. Two
     * positions in the language are spelled as the name of a constant this framework already
     * publishes - a packet's direction, as a
     * {@link de.splatgames.aether.connex.api.protocol.PacketDirection}, and a scalar's form, as a
     * {@link de.splatgames.aether.connex.api.annotation.Wire.Encoding} - so that a constant added to
     * either is a word the schema language spells without any file being edited. They are one
     * mistake rather than two because what is wrong is the same in both: the word had to name a
     * constant of a fixed set and named none. The message says which set was expected.
     *
     * <p>Write the name of a constant of the enumeration that position takes.
     */
    public static final DiagnosticCode SCHEMA_WORD_NAMES_NO_CONSTANT = new DiagnosticCode(5016);

    /**
     * {@code AC5017} - a schema names a phase
     * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)} refuses.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the phase word, by
     * calling {@code PhaseId.of} and catching the {@link IllegalArgumentException} it raises: there
     * is no predicate to ask first, and re-implementing the rule here would be a second copy of it
     * that could drift. This is {@link #PACKET_TYPE_PHASE_INVALID} seen from the schema side, and it
     * is a second number for the same reason the other schema codes are - that one names the
     * processor's {@code Messager} reporting against an element as its sole raiser.
     *
     * <p>Choose a phase name {@code PhaseId.of} accepts: non-empty, and free of whitespace, control
     * characters, format characters and unpaired surrogates.
     */
    public static final DiagnosticCode SCHEMA_PHASE_INVALID = new DiagnosticCode(5017);

    /**
     * {@code AC5018} - a schema states an enum type where none belongs, or omits one where it is
     * required.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the encoding when the
     * type is missing, and against the type when it is spare. {@code Wire.Encoding.ENUM_ORDINAL}
     * renders {@code readEnum(<type>.class)} and the annotation path takes that type from the record
     * component's own declared Java type rather than from the annotation, so a schema has nowhere
     * else to state it and states it as the last word of the declaration. Every other encoding names
     * a read that needs no type, so a type stated beside one is a word with nothing to do.
     *
     * <p>The two directions are one mistake rather than two, because both are the same rule read
     * from its two sides: exactly one encoding carries a type and it carries one always.
     *
     * <p>Add the enum's fully qualified name for {@code ENUM_ORDINAL}, or remove it for anything
     * else.
     */
    public static final DiagnosticCode SCHEMA_ENUM_TYPE_STATED_WRONGLY = new DiagnosticCode(5018);

    /**
     * {@code AC5019} - a schema declaration appears where there is nothing for it to attach to.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the word that begins
     * the declaration. A component belongs to the packet declared above it and a packet belongs to
     * the package declared above it, so a component before any {@code packet} line and a packet
     * before any {@code package} line are the same mistake at two levels: the declaration is
     * well-formed and there is nowhere to put it.
     *
     * <p>The parse still opens the packet a misplaced {@code packet} line names, so the components
     * under it are checked and reported rather than each producing a second copy of this code.
     *
     * <p>Write the missing line above it.
     */
    public static final DiagnosticCode SCHEMA_DECLARATION_HAS_NOTHING_TO_ATTACH_TO = new DiagnosticCode(5019);

    /**
     * {@code AC5020} - a schema declares one name twice where the generated code needs it once.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the second of the two
     * declarations. Two components of one packet sharing a name would generate a decode declaring
     * one local twice, and two packets sharing a package and a name would generate two files
     * claiming one path. They are one mistake at two levels rather than two mistakes, and the action
     * is the same for both. {@code javac} refuses either before the annotation processor sees a
     * declaration; nothing refuses them in text nobody compiled.
     *
     * <p>Rename one of the two.
     */
    public static final DiagnosticCode SCHEMA_NAME_DECLARED_TWICE = new DiagnosticCode(5020);

    /**
     * {@code AC5021} - a schema file has more lines than the parse was told to accept.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the first line past the
     * maximum, and the parse stops there carrying whatever it had already found. A schema read from a
     * dependency is input somebody else wrote, so the parse takes a maximum number of lines as a
     * required parameter and there is no form of it that takes none.
     *
     * <p>What this is not is a truncation: nothing is returned as a schema that was read only in
     * part, because a schema missing its last packets would register a protocol missing them too.
     *
     * <p>Split the schema across several files, or parse it with a larger maximum if the file is
     * genuinely that long.
     */
    public static final DiagnosticCode SCHEMA_FILE_HAS_TOO_MANY_LINES = new DiagnosticCode(5021);

    /**
     * {@code AC5022} - a schema line has more characters than the parse was told to accept.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the position one past
     * the maximum, and the parse stops there. This is the bound that matters most on a crafted file:
     * a file of one enormous line has one line, so the line count bounds nothing about it, and a
     * recognizer that accumulated the line before measuring it would have spent the memory already.
     * The character that would take a line past the maximum is therefore never appended, and the
     * rest of the line is never read.
     *
     * <p>Shorten the line. This language declares one packet or one component per line and needs no
     * long ones.
     */
    public static final DiagnosticCode SCHEMA_LINE_IS_TOO_LONG = new DiagnosticCode(5022);

    /**
     * {@code AC5023} - a schema file carries more mistakes than one parse reports.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the position of the
     * mistake that would have been reported next, as the last problem the parse answers with, and
     * the parse stops there. It is the third bound a parse carries and it is the one the other two
     * do not imply: a mistake is retained per mistake rather than per line, each quoting text out of
     * the file, so a file that is inside both the line maximum and the line-length maximum can still
     * be a file whose every line is wrong. What that costs is the product of the two maxima, which
     * neither of them bounds.
     *
     * <p>Nothing is truncated silently. The problems already found are answered with, this code says
     * the rest of the file was not read, and a developer who fixes what was reported gets the next
     * set on the next parse.
     *
     * <p>Fix the mistakes reported alongside this one and parse the file again.
     */
    public static final DiagnosticCode SCHEMA_HAS_TOO_MANY_PROBLEMS = new DiagnosticCode(5023);

    /**
     * {@code AC5024} - a schema file carries a second version marker below its first line.
     *
     * <p>Raised by the schema parser in {@code aether-connex-apt} against the first word of that
     * line. A version marker is a file's first line and only its first line, so a marker further
     * down means the file is two schemas rather than one - two files concatenated by a merge or by a
     * build step that appended one to the other. Without this code the line is refused as a word
     * beginning no declaration ({@link #SCHEMA_DECLARATION_KEYWORD_UNKNOWN}), whose action asks the
     * developer to begin the line with {@code package}, which is the wrong repair for a file that
     * should have stayed two.
     *
     * <p>Parse each schema on its own, or delete the marker line that begins the second one if the
     * two were meant to be one file.
     */
    public static final DiagnosticCode SCHEMA_SECOND_VERSION_MARKER = new DiagnosticCode(5024);

    /**
     * {@code AC5025} - a packet component names a type the generated codec cannot see.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the component. The codec
     * is generated into the packet's own package as a separate class, so it sees what any sibling
     * class sees: a type the packet declares {@code private}, or one nested inside a {@code private}
     * type, is out of reach even though the packet itself names it without difficulty.
     *
     * <p>Without this code the component is accepted, the type is written into the generated file,
     * and {@code javac} refuses that file with {@code has private access} - against source the
     * developer never wrote, pointing at a line they cannot edit, with no code and no instruction.
     * The error is real and the repair is small, but nothing on the message says what it is.
     *
     * <p>Widen the type to at least package-private, or move it out of the packet. What the codec
     * needs is not a public type; a package-private one beside the packet is enough, because the
     * codec is generated beside it.
     */
    public static final DiagnosticCode COMPONENT_TYPE_NOT_VISIBLE = new DiagnosticCode(5025);

    /**
     * {@code AC5026} - {@code @ListenerAdapter} is written on something that is not an interface.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the annotated type. An
     * adapter exists to give an interface's methods empty bodies so a caller can override the few it
     * cares about; a class has already decided which methods it has, and generating a second class
     * implementing it would answer a question nobody asked.
     *
     * <p>Refused rather than ignored: an annotation that does nothing where it was written is worse
     * than one that says it does not belong there, because the developer who wrote it is waiting for
     * a file that will never appear.
     *
     * <p>Write it on the listener interface whose methods the adapter should implement, or delete it.
     */

    public static final DiagnosticCode LISTENER_ADAPTER_NOT_AN_INTERFACE = new DiagnosticCode(5026);

    /**
     * {@code AC5027} - a type annotated for generation is one the class generated beside it cannot
     * see.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the annotated type: a
     * packet record carrying {@code @PacketType}, or a listener interface carrying
     * {@code @ListenerAdapter}. The codec or the adapter is generated into the type's own package as
     * a separate top-level class, so it sees what any sibling class sees. A type declared
     * {@code private}, or nested inside a {@code private} type, is out of reach from there.
     *
     * <p>Without this code the generated file names the type anyway and {@code javac} refuses that
     * file with {@code has private access} - against source the developer never wrote, with no code
     * and no instruction. {@link #COMPONENT_TYPE_NOT_VISIBLE} is the same mistake made by a
     * component's type rather than by the annotated type itself.
     *
     * <p>Widen the type to at least package-private, or move it out of the private type that encloses
     * it.
     *
     * @since 0.1.1
     */
    public static final DiagnosticCode ANNOTATED_TYPE_NOT_VISIBLE = new DiagnosticCode(5027);

    /**
     * {@code AC5028} - {@code @ListenerAdapter} is written on an interface with a method an empty
     * adapter cannot implement.
     *
     * <p>Raised by the packet processor in {@code aether-connex-apt} against the method when the
     * annotated interface declares it, and against the interface when the method is inherited. The
     * adapter gives every abstract method a body that does nothing, and doing nothing is only an
     * answer for a method that returns nothing: for a method that returns a value there is no value
     * the adapter could choose that is right for every caller.
     *
     * <p>Without this code the adapter is generated with a {@code void} method in that place and
     * {@code javac} refuses it with an incompatible return type, inside generated source.
     *
     * <p>Declare the method {@code void}, give it a {@code default} body in the interface, or remove
     * {@code @ListenerAdapter} and implement the interface by hand.
     *
     * @since 0.1.1
     */
    public static final DiagnosticCode LISTENER_ADAPTER_METHOD_RETURNS_A_VALUE = new DiagnosticCode(5028);

    /**
     * {@code AC6000} - a tree nests one composite node inside another more deeply than this framework
     * will hold in memory at once.
     *
     * <p>Raised by the packet tree in {@code aether-connex-migration}, when a group node is
     * constructed one level deeper than the maximum nesting depth that tree publishes. A tree's own
     * reads are never recursive - each one reads exactly one leaf, and a group is assembled from
     * children the caller already holds - so nothing about the tree's own shape can make this happen
     * by itself. What can is a migrator that maps a peer-supplied structure onto nested groups one
     * level at a time, which makes the depth a property of the bytes a peer sent rather than of
     * anything this framework's own code declared; a peer that nests its data deeply enough is the
     * same kind of condition a decode ordinarily meets on the wire, so this is reported as a
     * violation and not as a definition mistake.
     *
     * <p>Send the structure flattened, or reject it before it reaches this framework's tree.
     */
    public static final DiagnosticCode TREE_DEPTH_EXCEEDS_LIMIT = new DiagnosticCode(6000);

    /**
     * Prevents instantiation.
     *
     * <p>A catalog is read, never constructed: every entry is a constant on the class itself, so an
     * instance would hold nothing and mean nothing.
     */
    private Diagnostics() {
    }
}
