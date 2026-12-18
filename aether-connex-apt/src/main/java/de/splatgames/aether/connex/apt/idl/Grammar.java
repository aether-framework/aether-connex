package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One node of the tree a schema file is read into: the model a schema parser produces and a
 * generator consumes.
 *
 * <p>A packet is declared three ways in this framework. A developer writes a codec by hand, or
 * writes the annotations of {@code de.splatgames.aether.connex.api.annotation} on a record and lets
 * {@link de.splatgames.aether.connex.apt.PacketProcessor} write the codec, or writes a schema file
 * and lets a generator write it. This type is what the third way is, once the text has been read:
 * every node here is the schema language's spelling of something the annotation family already
 * says, so the schema is a third way to declare a packet rather than a narrower one.
 *
 * <h2>What a parser returns</h2>
 *
 * <p>{@link Schema} is the root, and it is the type a parser of this language returns: one schema
 * file is one {@code Schema}, carrying the format version its marker named and the packets it
 * declared. Everything else in this file is reachable from there - a {@code Schema} holds
 * {@link Packet}s, and a {@code Packet} holds {@link Component}s.
 *
 * <h2>The vocabulary</h2>
 *
 * <p>Every component shape the annotation family reaches has exactly one node here, and no node
 * here reaches further than that family does.
 *
 * <table class="striped">
 *   <caption>What each node is the schema's spelling of</caption>
 *   <thead>
 *     <tr><th scope="col">Node</th><th scope="col">Annotation</th><th scope="col">Bounds</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@link Component.Scalar}</td><td>{@code @Wire}</td><td>none, except the one form
 *         whose read needs a type rather than a length: {@code ENUM_ORDINAL} carries the enum's
 *         own type name, because {@code readEnum} cannot be rendered without one</td></tr>
 *     <tr><td>{@link Component.Text}</td><td>{@code @Wire.Text}</td><td>{@code maxBytes}</td></tr>
 *     <tr><td>{@link Component.ByteArray}</td><td>{@code @Wire.Bytes}</td>
 *         <td>{@code maxLength}</td></tr>
 *     <tr><td>{@link Component.RepeatedScalar}</td><td>{@code @Element}</td>
 *         <td>{@code maxElements}, and the same {@code ENUM_ORDINAL} type name as
 *         {@link Component.Scalar}</td></tr>
 *     <tr><td>{@link Component.RepeatedText}</td><td>{@code @Element.Texts}</td>
 *         <td>{@code maxElements}, {@code maxBytes}</td></tr>
 *     <tr><td>{@link Component.RepeatedByteArray}</td><td>{@code @Element.ByteArrays}</td>
 *         <td>{@code maxElements}, {@code maxLength}</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>{@link Component.Scalar} and {@link Component.RepeatedScalar} name their form through
 * {@link de.splatgames.aether.connex.api.annotation.Wire.Encoding} itself rather than through a
 * second enumeration of the same twelve constants, so a form added there is a form this language
 * can spell without editing this file. The annotation path never reads the enum's name off
 * {@code @Wire} or {@code @Element} either - it reads it off the record component's own declared
 * Java type when it renders {@code readEnum(<type>.class)} - so a schema has nowhere else to state
 * it: a scalar naming {@code ENUM_ORDINAL} carries the type as a mandatory component of the node
 * itself, and a scalar naming anything else carries no such component at all, for the same reason a
 * bound is mandatory on {@link Component.Text} and absent everywhere else. Refusing
 * {@code ENUM_ORDINAL} instead would make this schema narrower than the annotations, which is the
 * one thing a third way to declare a packet must not be. A {@link Packet} names a phase, a
 * direction and the package a generator writes its codec into, which is everything
 * {@code @PacketType} names plus the one further fact {@code PacketProcessor.emit} reads off the
 * annotated element itself rather than off any annotation; the id a packet is registered under, the
 * listener it is handled by and the phase declaration itself are still not here, for the same
 * reason they are not on that annotation - registration stays a line the developer writes.
 *
 * <p>A shape past one level of repetition - a list of lists, a map, an optional, a nested record -
 * has no node here, because it has no annotation either. That is the annotation family's own
 * ceiling and this model inherits it deliberately: a field of that shape is written by hand against
 * {@code de.splatgames.aether.connex.codec.CodecCombinators}, and a schema that could express what
 * neither of the other two paths can would be a fourth runtime path wearing this one's name.
 *
 * <h2>A bound is part of a node, not a modifier on one</h2>
 *
 * <p>Every node above whose read takes a length off the wire carries its maximum as a mandatory
 * {@code int} component of the node itself. There is no constructor, factory, builder step or
 * setter anywhere in this model that produces one of them without its maximum, and there cannot be
 * one: {@link Component} is sealed, every node is a record whose canonical constructor is its only
 * constructor, and a bound is a primitive rather than a boxed number that could arrive as
 * {@code null}. A maximum outside the range the read can use - not greater than zero, or above
 * {@link #LARGEST_BOUND}, which is the largest value a three-byte variable-length integer carries -
 * is refused with an {@link IllegalArgumentException}, because a node built that way is a mistake
 * by whoever built it rather than anything a peer did.
 *
 * <p><strong>That is a property of this model and not of any text.</strong> The annotation family
 * gets the same guarantee from {@code javac}, which refuses a declaration missing a required
 * element before a processor ever runs. Nothing does that for text somebody parses by hand: a
 * parser has to refuse a sentence omitting a bound itself, and that refusal is the parser's to
 * build and the parser's to claim. What this file guarantees is the step after it - a parser that
 * accepted such a sentence has nothing here to put the result into.
 *
 * <h2>A name is one a generator could actually write</h2>
 *
 * <p>Every name in this model - a component's, a packet's, the package a packet's codec lands in -
 * is required to be usable at the position a generator writes it in, and refused with an
 * {@link IllegalArgumentException} otherwise. {@link #isIdentifier(String)} is the rule and it is
 * public so a parser can ask it before it ever calls a constructor: empty, a Java keyword or
 * literal, or a character that cannot appear in an identifier - including one that is merely
 * ignorable, which {@link Character#isJavaIdentifierPart(int)} alone would accept - are all
 * refused. A packet's name is refused further still when it names one of the handful of words Java
 * reserves only at a type declaration (a Java field or a package segment named {@code record} or
 * {@code var} compiles; a type declared {@code record} or {@code var} does not), and a component
 * name is refused when it is the local the generated {@code decode} method reserves for its own
 * buffer parameter. Each of those two further questions has a predicate of its own -
 * {@link #isUsableTypeName(String)} and {@link #isUsableComponentName(String)} - and neither has a
 * constant behind it that a caller could compare a name against instead. How a generated method
 * spells a local it reserves is a rendering decision the generator is still free to change, so a
 * caller that pinned the spelling would be pinning something this model never promised.
 *
 * <p>Two components of one packet sharing a name would generate a decode declaring one local twice,
 * and two packets sharing a package and a name would generate two files claiming one path, so
 * {@link Packet} refuses two components named alike - including a component whose name collides
 * with the count or the index local the generator derives from a repeated sibling's own name, which
 * {@link #derivesLocal(String, String)} answers - and {@link Schema} refuses two packets named alike
 * in the same package. Neither mistake reaches a constructor by way of the annotation family,
 * because {@code javac} refuses two record components or two types of one name before any processor
 * runs; nothing does that for text parsed by hand, which is why the check belongs here rather than
 * only in a parser's own logic.
 *
 * <h2>The file format</h2>
 *
 * <p>A schema file is plain text, read as {@link #ENCODING} and nothing else: there is no charset
 * declaration inside a schema and no detection of one. Its first line is a version marker, exactly
 * one of the literals {@link Version#marker()} returns, and the syntax of everything after that
 * line belongs to the parser rather than to this file.
 *
 * <p><strong>A file whose first line is not a marker this release knows is refused.</strong> That
 * covers both an absent marker and a marker naming a version nobody has written a reader for, and
 * it is one answer on purpose: there is no default version, no best-effort read of an unmarked
 * file and no forward guess at a newer one. {@link Version#forMarker(String)} answers {@code null}
 * for every line that is not a known marker, and {@code Schema} has no form without a
 * {@code Version}, so a file that gets that answer cannot be turned into a schema at all. Reporting
 * that refusal, with a location and a code, belongs to the parser - and the parser needs to tell two
 * different mistakes apart to word the two refusals differently: a file that never intended to be
 * this format at all, and a file that is this format but names a version this release has no reader
 * for. {@link Version#forMarker(String)} answers {@code null} for both, on purpose, because turning
 * either into a {@code Schema} is equally impossible; {@link Version#isMarkerLine(String)} is the
 * method that tells them apart, answering whether the line even attempts this format's marker.
 *
 * <p>The format does not care about line endings. A marker line is recognized whether the file ends
 * its lines with {@code LF} or with {@code CR LF}, so a checkout that rewrote them still reads. A
 * byte order mark is not part of the format: a file starting with one does not start with a marker
 * and is refused by the paragraph above.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every node is immutable, holding an unmodifiable copy of any list handed to it, and is
 * therefore safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * // The reference protocol's own two packets, as this model spells them.
 * Grammar.Schema schema = new Grammar.Schema(Grammar.Version.V1, List.of(
 *         new Grammar.Packet("de.splatgames.aether.connex.examples.hello.packet",
 *                 "AcceptorBoundHelloPacket", PhaseId.of("login"), PacketDirection.TO_ACCEPTOR,
 *                 List.of(new Grammar.Component.Text("name", 64))),
 *         new Grammar.Packet("de.splatgames.aether.connex.examples.hello.packet",
 *                 "InitiatorBoundGreetingPacket", PhaseId.of("login"),
 *                 PacketDirection.TO_INITIATOR,
 *                 List.of(new Grammar.Component.Text("greeting", 128)))));
 *
 * schema.version().marker();                     // "connex schema 1"
 * schema.packets().size();                       // 2
 * Grammar.Version.forMarker("connex schema");     // null: not a marker this release knows
 * Grammar.Version.isMarkerLine("connex schema");  // true: it is this format, just not a version
 *                                                 // this release can read
 *
 * // This one does not compile: a text component has no form without its maximum, the same way
 * // the Wire.Text annotation has no form without maxBytes.
 * // new Grammar.Component.Text("name");
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.annotation.Wire
 * @see de.splatgames.aether.connex.api.annotation.Element
 * @since 0.1.0
 */
public sealed interface Grammar permits Grammar.Schema, Grammar.Packet, Grammar.Component {

    /**
     * The one encoding a schema file is read as.
     */
    Charset ENCODING = StandardCharsets.UTF_8;

    /**
     * The largest maximum any node of this model accepts, because a count and a length both arrive
     * as a three-byte variable-length integer and a maximum above that ceiling is a check that can
     * never fire.
     *
     * <p>The number is repeated here rather than shared, exactly as every other place in the
     * framework that needs it repeats it: the constant the buffer checks against is private to it.
     */
    int LARGEST_BOUND = 2_097_151;

    /**
     * The versions of the schema file format this release can read.
     *
     * <p>One constant per version, and a version exists here only once something reads it. That is
     * what makes {@link #forMarker(String)} total: every line that is not one of these markers is
     * a line no version of this format claims, and the file carrying it is refused rather than
     * read under a guess.
     *
     * {@snippet lang=java :
     * Grammar.Version.V1.marker();                   // "connex schema 1"
     * Grammar.Version.forMarker("connex schema 1");  // V1
     * Grammar.Version.forMarker("connex schema 2");  // null, no reader for it exists
     * Grammar.Version.forMarker("");                 // null, no marker at all
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    enum Version {

        /**
         * The first version of the format, whose marker line reads {@code connex schema 1}.
         */
        V1("connex schema 1");

        /**
         * The literal text every marker line of this format begins with, whichever version follows
         * it. {@link #isMarkerLine(String)} is the only place this is read: it is not a fragment
         * shared with {@link #forMarker(String)}'s own matching, which is exact against one
         * version's whole literal rather than a prefix against all of them.
         */
        private static final String MARKER_PREFIX = "connex schema";

        /**
         * The exact text of this version's marker line, without any line terminator.
         */
        private final String marker;

        /**
         * Binds a version to the marker line that names it.
         *
         * @param marker the exact text of the marker line, without any line terminator
         */
        Version(final @NotNull String marker) {
            this.marker = marker;
        }

        /**
         * Returns the version a marker line names, or {@code null} if no version of this format
         * claims that line.
         *
         * <p>A trailing carriage return is ignored, so a file written with {@code CR LF} line
         * endings is recognized as readily as one written with {@code LF}. Nothing else about the
         * line is normalized: a marker is matched exactly, so leading space, a byte order mark or a
         * different spelling all answer {@code null}.
         *
         * <p>{@code null} means the file is not a schema this release can read, whether its first
         * line is missing, empty, or names a version nobody has written a reader for. All three are
         * one answer deliberately: there is no default version to fall back on. What a caller does
         * with that answer is to refuse the file, and to say where and why.
         *
         * @param line the file's first line, with its line terminator already removed or ending in
         *             a single carriage return
         * @return the version that line names, or {@code null} if it names none
         * @throws NullPointerException if the line is {@code null}
         */
        public static @Nullable Version forMarker(final @NotNull String line) {
            final String stated = withoutTrailingCarriageReturn(line);
            for (final Version version : values()) {
                if (version.marker.equals(stated)) {
                    return version;
                }
            }
            return null;
        }

        /**
         * Returns whether a line attempts this format's marker at all, whichever version it names.
         *
         * <p>{@link #forMarker(String)} answers {@code null} for two mistakes a parser has to word
         * differently: a line that was never meant to be a marker, and a line that is a marker
         * naming a version this release has no reader for. This method is how a parser tells them
         * apart - {@code true} here and {@code null} from {@link #forMarker(String)} together mean
         * the second mistake, and {@code false} means the first.
         *
         * {@snippet lang=java :
         * Grammar.Version.isMarkerLine("connex schema 1"); // true, and forMarker names V1
         * Grammar.Version.isMarkerLine("connex schema 9"); // true, but forMarker answers null:
         *                                                  // this format, unreadable version
         * Grammar.Version.isMarkerLine("packet Hello");    // false: not this format at all
         * }
         *
         * @param line the file's first line, with its line terminator already removed or ending in
         *             a single carriage return
         * @return {@code true} if the line begins with this format's marker prefix, {@code false}
         *         otherwise
         * @throws NullPointerException if the line is {@code null}
         */
        public static boolean isMarkerLine(final @NotNull String line) {
            return withoutTrailingCarriageReturn(line).startsWith(MARKER_PREFIX);
        }

        /**
         * Returns the exact text of this version's marker line.
         *
         * @return the marker line naming this version, without any line terminator
         */
        public @NotNull String marker() {
            return this.marker;
        }

        /**
         * Drops a trailing carriage return, so a marker line reads the same under either line
         * ending.
         *
         * <p>A schema is text a developer commits, and a checkout that rewrote line endings must
         * still read: without this, the same file measures as a different first line depending on
         * which machine wrote it out.
         */
        private static @NotNull String withoutTrailingCarriageReturn(final @NotNull String line) {
            Objects.requireNonNull(line, "line");
            return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
        }
    }

    /**
     * One schema file: the format version its marker named and the packets it declared.
     *
     * <p>This is the type a parser of this language returns. A schema with no packets is a schema
     * that declares nothing, which is a file worth parsing and a file worth reporting on, so it is
     * accepted here and left to whoever asked for the parse.
     *
     * <p>Two packets sharing a package and a name would generate two files claiming one path, which
     * is refused with an {@link IllegalArgumentException} rather than left for a generator to
     * discover as an overwrite: {@code javac} itself refuses two types of one name in one package
     * before a processor ever runs, so a schema reaching that mistake would be wider than the
     * annotation family in the one direction that breaks generation rather than merely narrower.
     *
     * {@snippet lang=java :
     * Grammar.Schema schema = new Grammar.Schema(Grammar.Version.V1, List.of(
     *         new Grammar.Packet("de.splatgames.aether.connex.examples.play", "Ping",
     *                 PhaseId.of("play"), PacketDirection.TO_ACCEPTOR,
     *                 List.of(new Grammar.Component.Scalar("id", Wire.Encoding.VAR_INT, null)))));
     *
     * schema.packets().getFirst().name(); // "Ping"
     * }
     *
     * @param version the format version the file's marker line named
     * @param packets the packets the file declared, in the order it declared them
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Schema(@NotNull Version version, @NotNull List<Packet> packets) implements Grammar {

        /**
         * Creates a schema over a version and a list of packets.
         *
         * <p>The list is copied, so a schema never shares mutable state with whoever built it.
         *
         * @param version the format version the file's marker line named
         * @param packets the packets the file declared, in the order it declared them
         * @throws NullPointerException     if the version, the list or any packet in it is
         *                                  {@code null}
         * @throws IllegalArgumentException if two packets share both a package and a name
         */
        public Schema {
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(packets, "packets");
            packets = List.copyOf(packets);
            GrammarChecks.requireUniquePacketNames(packets);
        }
    }

    /**
     * One packet a schema declares: its type name, the package a generator writes its codec into,
     * the phase and direction it travels in, and the components it is read from, in wire order.
     *
     * <p>The name is the simple name of the Java type a generator writes the codec for, so it is
     * required to be a Java identifier that is also usable at a type declaration - which rules out a
     * handful of names, such as {@code record} or {@code var}, that are legal identifiers everywhere
     * else in Java but not there - and refused with an {@link IllegalArgumentException} otherwise.
     * The package is where {@code PacketProcessor.emit} would write that generator's output for an
     * annotated packet, read off the annotated element itself rather than off any annotation, so a
     * schema states the same fact explicitly since it has no element to read it from. The phase is a
     * {@link de.splatgames.aether.connex.api.protocol.PhaseId}, which is the one place a phase name
     * is validated in this framework, so a schema cannot hold a phase name the runtime would refuse.
     *
     * {@snippet lang=java :
     * Grammar.Packet packet = new Grammar.Packet("de.splatgames.aether.connex.examples.play",
     *         "Chat", PhaseId.of("play"), PacketDirection.TO_ACCEPTOR,
     *         List.of(new Grammar.Component.Text("message", 256)));
     *
     * packet.components().size(); // 1
     * }
     *
     * @param packageName the package a generator writes this packet's codec into, a dotted sequence
     *                     of Java identifiers
     * @param name        the simple name of the packet type, a Java identifier usable as a type
     *                    declaration
     * @param phase       the phase this packet is registered in
     * @param direction   the direction this packet travels in
     * @param components  the packet's components, in the order they are read off a buffer
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Packet(@NotNull String packageName,
                  @NotNull String name,
                  @NotNull PhaseId phase,
                  @NotNull PacketDirection direction,
                  @NotNull List<Component> components) implements Grammar {

        /**
         * Creates a packet over its package, its name, its registration and its components.
         *
         * <p>The component list is copied, so a packet never shares mutable state with whoever
         * built it.
         *
         * @param packageName the package a generator writes this packet's codec into, a dotted
         *                    sequence of Java identifiers
         * @param name        the simple name of the packet type, a Java identifier usable as a type
         *                    declaration
         * @param phase       the phase this packet is registered in
         * @param direction   the direction this packet travels in
         * @param components  the packet's components, in the order they are read off a buffer
         * @throws NullPointerException     if any argument, or any component in the list, is
         *                                  {@code null}
         * @throws IllegalArgumentException if the package name is not a dotted sequence of Java
         *                                  identifiers, if the name is not usable as a type
         *                                  declaration, or if two components share a name or one
         *                                  collides with the generator's own reserved locals
         */
        public Packet {
            Objects.requireNonNull(packageName, "packageName");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(direction, "direction");
            Objects.requireNonNull(components, "components");
            GrammarChecks.requireQualifiedName("packet package", packageName);
            GrammarChecks.requireTypeName(name, "packet name");
            components = List.copyOf(components);
            GrammarChecks.requireNoComponentCollisions(components);
        }
    }

    /**
     * One component of a packet: a name and the read that produces its value.
     *
     * <p>Sealed over exactly the six shapes the annotation family reaches, so the set of reads a
     * schema can name is closed and the compiler says so. Three of them are one value
     * ({@link Scalar}, {@link Text}, {@link ByteArray}) and three are a count followed by that many
     * values ({@link RepeatedScalar}, {@link RepeatedText}, {@link RepeatedByteArray}). Every one
     * whose read takes a length off the wire carries the maximum that length is checked against as
     * a mandatory component of its own, and there is no seventh shape a caller can add.
     *
     * <p>A component name is the record component a generator writes, so it is required to be a
     * Java identifier and refused with an {@link IllegalArgumentException} otherwise. A maximum is
     * required to be greater than zero and no larger than {@link Grammar#LARGEST_BOUND}, and is
     * refused the same way: outside that range it is a number no read can ever use.
     *
     * {@snippet lang=java :
     * List<Grammar.Component> components = List.of(
     *         new Grammar.Component.Scalar("entityId", Wire.Encoding.VAR_INT),
     *         new Grammar.Component.Text("displayName", 64),
     *         new Grammar.Component.RepeatedText("tags", 8, 16));
     *
     * components.getFirst().name(); // "entityId"
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    sealed interface Component extends Grammar
            permits Component.Scalar, Component.Text, Component.ByteArray,
            Component.RepeatedScalar, Component.RepeatedText, Component.RepeatedByteArray {

        /**
         * Returns the name this component is read into.
         *
         * @return the component's name, a Java identifier
         */
        @NotNull String name();

        /**
         * One value whose cost is settled by its form alone, the schema's spelling of
         * {@code @Wire}.
         *
         * <p>No maximum belongs here, and none can be stated: every constant of
         * {@link de.splatgames.aether.connex.api.annotation.Wire.Encoding} names a read that takes
         * no maximum, because a fixed-width number, a variable-length integer and an enum ordinal
         * are each bounded by their own form. A value that does take a length off the wire is
         * {@link Text} or {@link ByteArray} instead.
         *
         * <p>{@code enumType} is the one exception to "no maximum belongs here", carrying a
         * different kind of mandatory fact rather than a bound: {@link Wire.Encoding#ENUM_ORDINAL}
         * renders {@code readEnum(<type>.class)}, and the annotation path takes that type from the
         * record component's own declared Java type rather than from the annotation, so a schema has
         * nowhere else to state it. A scalar naming {@code ENUM_ORDINAL} cannot be built without its
         * enum's fully qualified name, and a scalar naming anything else cannot carry one - both
         * refused with an {@link IllegalArgumentException} - for the same reason
         * {@link Text#maxBytes()} cannot be omitted and cannot appear on a shape that has no length
         * to bound.
         *
         * {@snippet lang=java :
         * new Grammar.Component.Scalar("protocolVersion", Wire.Encoding.VAR_INT, null);
         * new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL, "java.time.DayOfWeek");
         * }
         *
         * @param name     the name this component is read into, a Java identifier
         * @param encoding the form this component takes on the wire
         * @param enumType the enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, as a fully
         *                 qualified name, or {@code null} for every other encoding
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record Scalar(@NotNull String name, @NotNull Wire.Encoding encoding,
                      @Nullable String enumType) implements Component {

            /**
             * Creates a scalar component over its name, its form and, for {@code ENUM_ORDINAL} only,
             * the enum type it reads.
             *
             * @param name     the name this component is read into, a Java identifier
             * @param encoding the form this component takes on the wire
             * @param enumType the enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, as a fully
             *                 qualified name, or {@code null} for every other encoding
             * @throws NullPointerException     if the name or the form is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, if the encoding
             *                                  is {@code ENUM_ORDINAL} and the enum type is absent
             *                                  or not a qualified name, or if the encoding is not
             *                                  {@code ENUM_ORDINAL} and an enum type is stated
             *                                  anyway
             */
            public Scalar {
                Objects.requireNonNull(name, "name");
                Objects.requireNonNull(encoding, "encoding");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireEnumType(name, encoding, enumType);
            }
        }

        /**
         * One length-prefixed UTF-8 string of at most {@code maxBytes} encoded bytes, the schema's
         * spelling of {@code @Wire.Text}.
         *
         * <p>The maximum bounds the encoded bytes rather than the characters, and it is a component
         * of this node rather than a setting on it: there is no form of this record without it.
         *
         * {@snippet lang=java :
         * new Grammar.Component.Text("message", 256);
         * }
         *
         * @param name     the name this component is read into, a Java identifier
         * @param maxBytes the largest number of encoded UTF-8 bytes a read of this component
         *                 accepts
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record Text(@NotNull String name, int maxBytes) implements Component {

            /**
             * Creates a text component over its name and its maximum.
             *
             * @param name     the name this component is read into, a Java identifier
             * @param maxBytes the largest number of encoded UTF-8 bytes a read of this component
             *                 accepts
             * @throws NullPointerException     if the name is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, or the maximum
             *                                  is outside the range a read can use
             */
            public Text {
                Objects.requireNonNull(name, "name");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireBound(name, "maxBytes", maxBytes);
            }
        }

        /**
         * One length-prefixed byte array of at most {@code maxLength} bytes, the schema's spelling
         * of {@code @Wire.Bytes}.
         *
         * {@snippet lang=java :
         * new Grammar.Component.ByteArray("challenge", 1024);
         * }
         *
         * @param name      the name this component is read into, a Java identifier
         * @param maxLength the largest number of bytes a read of this component accepts
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record ByteArray(@NotNull String name, int maxLength) implements Component {

            /**
             * Creates a byte array component over its name and its maximum.
             *
             * @param name      the name this component is read into, a Java identifier
             * @param maxLength the largest number of bytes a read of this component accepts
             * @throws NullPointerException     if the name is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, or the maximum
             *                                  is outside the range a read can use
             */
            public ByteArray {
                Objects.requireNonNull(name, "name");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireBound(name, "maxLength", maxLength);
            }
        }

        /**
         * A count followed by that many values of one unbounded form, the schema's spelling of
         * {@code @Element}.
         *
         * <p>One maximum is enough here and only here: the count is the one number a peer chooses,
         * because every form
         * {@link de.splatgames.aether.connex.api.annotation.Wire.Encoding} names costs what its own
         * form costs. A repetition of a value that takes a length off the wire needs a second
         * maximum and is {@link RepeatedText} or {@link RepeatedByteArray} instead.
         *
         * <p>{@code enumType} carries the same mandatory fact {@link Scalar#enumType()} does, for the
         * same reason: only when {@code encoding} is {@link Wire.Encoding#ENUM_ORDINAL} does the
         * generated read need a type, and that is the only time this node can carry one.
         *
         * {@snippet lang=java :
         * new Grammar.Component.RepeatedScalar("entityIds", 64, Wire.Encoding.VAR_INT, null);
         * }
         *
         * @param name        the name this component is read into, a Java identifier
         * @param maxElements the largest number of elements a read of this component accepts
         * @param encoding    the form every element takes on the wire
         * @param enumType    the enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, as a fully
         *                    qualified name, or {@code null} for every other encoding
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record RepeatedScalar(@NotNull String name, int maxElements, @NotNull Wire.Encoding encoding,
                              @Nullable String enumType)
                implements Component {

            /**
             * Creates a repeated scalar component over its name, its count maximum, its element form
             * and, for {@code ENUM_ORDINAL} only, the enum type it reads.
             *
             * @param name        the name this component is read into, a Java identifier
             * @param maxElements the largest number of elements a read of this component accepts
             * @param encoding    the form every element takes on the wire
             * @param enumType    the enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, as a fully
             *                    qualified name, or {@code null} for every other encoding
             * @throws NullPointerException     if the name or the form is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, if the maximum
             *                                  is outside the range a read can use, if the encoding
             *                                  is {@code ENUM_ORDINAL} and the enum type is absent
             *                                  or not a qualified name, or if the encoding is not
             *                                  {@code ENUM_ORDINAL} and an enum type is stated
             *                                  anyway
             */
            public RepeatedScalar {
                Objects.requireNonNull(name, "name");
                Objects.requireNonNull(encoding, "encoding");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireBound(name, "maxElements", maxElements);
                GrammarChecks.requireEnumType(name, encoding, enumType);
            }
        }

        /**
         * A count followed by that many length-prefixed UTF-8 strings, the schema's spelling of
         * {@code @Element.Texts}.
         *
         * <p>Two maximums, bounding two different things, and neither derives the other: the count
         * decides how many reads run and {@code maxBytes} decides how much one of them allocates.
         * Both are components of this node, so neither can be left out.
         *
         * {@snippet lang=java :
         * new Grammar.Component.RepeatedText("tags", 8, 16);
         * }
         *
         * @param name        the name this component is read into, a Java identifier
         * @param maxElements the largest number of strings a read of this component accepts
         * @param maxBytes    the largest number of encoded UTF-8 bytes one of those strings carries
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record RepeatedText(@NotNull String name, int maxElements, int maxBytes)
                implements Component {

            /**
             * Creates a repeated text component over its name and its two maximums.
             *
             * @param name        the name this component is read into, a Java identifier
             * @param maxElements the largest number of strings a read of this component accepts
             * @param maxBytes    the largest number of encoded UTF-8 bytes one of those strings
             *                    carries
             * @throws NullPointerException     if the name is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, or either
             *                                  maximum is outside the range a read can use
             */
            public RepeatedText {
                Objects.requireNonNull(name, "name");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireBound(name, "maxElements", maxElements);
                GrammarChecks.requireBound(name, "maxBytes", maxBytes);
            }
        }

        /**
         * A count followed by that many length-prefixed byte arrays, the schema's spelling of
         * {@code @Element.ByteArrays}.
         *
         * {@snippet lang=java :
         * new Grammar.Component.RepeatedByteArray("signatures", 4, 1024);
         * }
         *
         * @param name        the name this component is read into, a Java identifier
         * @param maxElements the largest number of arrays a read of this component accepts
         * @param maxLength   the largest number of bytes one of those arrays carries
         * @author Erik Pförtner
         * @since 0.1.0
         */
        record RepeatedByteArray(@NotNull String name, int maxElements, int maxLength)
                implements Component {

            /**
             * Creates a repeated byte array component over its name and its two maximums.
             *
             * @param name        the name this component is read into, a Java identifier
             * @param maxElements the largest number of arrays a read of this component accepts
             * @param maxLength   the largest number of bytes one of those arrays carries
             * @throws NullPointerException     if the name is {@code null}
             * @throws IllegalArgumentException if the name is not a Java identifier, or either
             *                                  maximum is outside the range a read can use
             */
            public RepeatedByteArray {
                Objects.requireNonNull(name, "name");
                GrammarChecks.requireComponentName(name);
                GrammarChecks.requireBound(name, "maxElements", maxElements);
                GrammarChecks.requireBound(name, "maxLength", maxLength);
            }
        }
    }

    /**
     * Returns whether a maximum is one a length- or count-prefixed read can ever use.
     *
     * <p>Public so a parser can ask this question before it ever calls a constructor, and word its
     * own diagnostic instead of catching an {@link IllegalArgumentException} the constructor throws
     * for the same reason.
     *
     * @param stated the maximum to check
     * @return {@code true} if the maximum is greater than zero and no higher than
     *         {@link #LARGEST_BOUND}, {@code false} otherwise
     */
    static boolean isBoundInRange(final int stated) {
        return stated > 0 && stated <= LARGEST_BOUND;
    }

    /**
     * Returns whether a name is usable as a Java identifier: non-empty, no keyword or literal, and
     * every character allowed to start or continue one and none of them merely ignorable.
     *
     * <p>Public for the same reason {@link #isBoundInRange(int)} is: a parser asks this before it
     * builds a node, rather than after.
     *
     * @param name the name to check
     * @return {@code true} if the name is a usable Java identifier, {@code false} otherwise
     * @throws NullPointerException if the name is {@code null}
     */
    static boolean isIdentifier(final @NotNull String name) {
        Objects.requireNonNull(name, "name");
        if (name.isEmpty() || SourceVersion.isKeyword(name)) {
            return false;
        }
        for (int index = 0; index < name.length(); ) {
            final int codePoint = name.codePointAt(index);
            final boolean acceptable = index == 0
                    ? Character.isJavaIdentifierStart(codePoint)
                    : Character.isJavaIdentifierPart(codePoint);
            if (!acceptable || Character.isIdentifierIgnorable(codePoint)) {
                return false;
            }
            index += Character.charCount(codePoint);
        }
        return true;
    }

    /**
     * Returns whether a name is one a component of a packet can carry: a usable Java identifier that
     * the generated {@code decode} method has not already reserved for a local of its own.
     *
     * <p>Public for the same reason {@link #isBoundInRange(int)} and {@link #isIdentifier(String)}
     * are: a parser asks this before it builds a node, rather than catching the
     * {@link IllegalArgumentException} a constructor throws for the same reason. It is the question
     * and not the ingredients of the answer, because the name the generated method reserves is the
     * generator's own to respell and nothing outside this package should be comparing a name against
     * that spelling itself.
     *
     * <p>The answer comes from
     * {@link de.splatgames.aether.connex.apt.render.CodecRenderer#reservesLocal(String)}, which is
     * the class that spells the local, rather than from a copy of the spelling kept here. A copy
     * would let this path accept a component the annotation path refuses the moment the renderer
     * respelled its parameter, and the file it then rendered would read that parameter back from
     * itself.
     *
     * {@snippet lang=java :
     * Grammar.isUsableComponentName("displayName"); // true
     * Grammar.isUsableComponentName("class");       // false: a Java keyword
     * Grammar.isUsableComponentName("record");      // true: a component is never a type declaration
     * }
     *
     * @param name the name to check
     * @return {@code true} if a component of a packet can carry this name, {@code false} otherwise
     * @throws NullPointerException if the name is {@code null}
     */
    static boolean isUsableComponentName(final @NotNull String name) {
        return isIdentifier(name) && !CodecRenderer.reservesLocal(name);
    }

    /**
     * Returns whether a name is one a packet can carry: a usable Java identifier that is also usable
     * at a Java type declaration.
     *
     * <p>A handful of words, {@code record} and {@code var} among them, are legal identifiers
     * everywhere in Java except at a type declaration, so {@link #isIdentifier(String)} accepts them
     * and this does not. It is a predicate rather than the set of those words, because a caller that
     * read the set would be re-implementing the rule beside the one place that already states it.
     *
     * {@snippet lang=java :
     * Grammar.isUsableTypeName("Hello");  // true
     * Grammar.isUsableTypeName("record"); // false: Java reserves it at a type declaration
     * }
     *
     * @param name the name to check
     * @return {@code true} if a packet can carry this name, {@code false} otherwise
     * @throws NullPointerException if the name is {@code null}
     */
    static boolean isUsableTypeName(final @NotNull String name) {
        return isIdentifier(name) && !ReservedNames.RESTRICTED_TYPE_NAMES.contains(name);
    }

    /**
     * Returns the identifiers Java reserves at a type declaration and nowhere else.
     *
     * <p>This is published where the three names the generator keeps for its own locals are not, and
     * the difference is the point. Those three are a rendering decision - what the generated
     * {@code decode} calls its buffer and the two locals it derives from a repeated component's name
     * - and publishing them would promise a shape nobody has decided to keep. These five are a fact
     * about the Java language: {@code var}, {@code yield}, {@code record}, {@code sealed} and
     * {@code permits} each compile as a field, a local or a package segment and none compiles as the
     * name of a class, an interface or a record. This project cannot change that and {@code javac}
     * enforces it whether or not anything here repeats it, so nothing is promised by saying so.
     *
     * <p>It is a fact rather than a rule, which is why the set comes back with no order and no
     * separator. How a message lists these words is that message's business; a model that ordered
     * them would be deciding how a sentence reads.
     *
     * @return the reserved identifiers, unmodifiable and in no particular order
     */
    static @NotNull Set<String> restrictedTypeNames() {
        return ReservedNames.RESTRICTED_TYPE_NAMES;
    }

    /**
     * Returns whether a name is one of the locals the generated {@code decode} method derives from a
     * repeated component's own name.
     *
     * <p>A repeated component costs that method two locals beside the component itself - one holding
     * the count read off the buffer, one holding the loop index - and both are spelled out of the
     * component's name. A sibling component carrying either name would be declared twice in one
     * method, which is why {@link Packet} refuses it.
     *
     * <p>This answers the question rather than handing back the two spellings, for the same reason
     * {@link #isUsableComponentName(String)} does: how a generator spells a local it derives is its
     * own decision. It is also asked of
     * {@link de.splatgames.aether.connex.apt.render.CodecRenderer#derivesLocal(String, String)} for
     * the same reason, so that the two declaration paths cannot answer it differently. A parser that
     * has just read a repeated component asks this of every component name it already holds, and
     * asks it again of every name that follows.
     *
     * {@snippet lang=java :
     * // Every component name already read for this packet, asked of the repeated one just read.
     * for (String declared : componentNames) {
     *     if (Grammar.derivesLocal(justRead, declared)) {
     *         // The generated decode would declare that name twice: refuse the schema here.
     *     }
     * }
     * }
     *
     * @param repeated  the name of the repeated component the locals are derived from
     * @param candidate the name to check against them
     * @return {@code true} if the candidate names one of the locals derived from the repeated
     *         component's name, {@code false} otherwise
     * @throws NullPointerException if either name is {@code null}
     */
    static boolean derivesLocal(final @NotNull String repeated, final @NotNull String candidate) {
        Objects.requireNonNull(repeated, "repeated");
        Objects.requireNonNull(candidate, "candidate");
        return CodecRenderer.derivesLocal(repeated, candidate);
    }

}
