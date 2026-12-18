package de.splatgames.aether.connex.apt.render;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Writes the Java source of one packet's codec, given the reads it is decoded from.
 *
 * <p>This is the one place a generated codec's text is decided. Two front ends reach it and neither
 * spells a line of Java itself: {@code de.splatgames.aether.connex.apt.PacketProcessor} reads an
 * annotated record out of a compilation round, and
 * {@link de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator} reads a schema file's model. What
 * each of them establishes is which reads a packet is made of; what neither of them decides is how a
 * read is spelled, which local it lands in, or what the file around them looks like. That is why the
 * two paths cannot drift: there is nothing to compare, because there is only one renderer.
 *
 * <h2>What is rendered</h2>
 *
 * <p>One class per packet, in the packet's own package, holding the phase and the direction the
 * declaration named and a {@code codec()} factory over
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder)}. Only the read half: a packet writes itself
 * through {@link de.splatgames.aether.connex.api.buffer.Writable}, so a generated write would be a
 * second spelling of a method the packet already has.
 *
 * <p>The rendered file names the type it was generated from and the front end that generated it, so
 * a reader who finds one in a source-output directory can tell which of the two declaration paths
 * produced it. Everything below that line is the same text for the same reads.
 *
 * <h2>What this class does not check</h2>
 *
 * <p>A rendered codec constructs the packet type positionally, in the order the reads arrive, and
 * nothing here can see whether that type exists, whether its canonical constructor takes those
 * components in that order, or whether it is a {@code Writable} at all. The annotation path gets all
 * three from {@code javac}, which has already compiled the record the annotation sits on. The schema
 * path gets none of them, and says so in its own documentation. This class renders what it is told
 * and leaves the compiler to have the last word.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method is static and holds no state, every value returned is immutable, and two threads
 * may render two codecs at once.
 *
 * {@snippet lang=java :
 * List<CodecRenderer.Read> reads = List.of(
 *         CodecRenderer.text("name", 64),
 *         CodecRenderer.scalar("protocolVersion", "int", Wire.Encoding.VAR_INT, null));
 *
 * String source = CodecRenderer.render("com.example.Hello", "com.example", "HelloCodec",
 *         "com.example.MyGenerator", CodecRenderer.Regeneration.ON_THE_NEXT_COMPILATION, "login",
 *         PacketDirection.TO_ACCEPTOR, reads);
 *
 * source.contains("public static Codec<com.example.Hello> codec()"); // true
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator
 * @since 0.1.0
 */
public final class CodecRenderer {

    /**
     * The name the generated {@code decode} method gives its own buffer parameter. Prefixed with a
     * character a Java record component almost never starts with, and refused as a component name by
     * both front ends rather than shadowed, which {@link #reservesLocal(String)} is how they ask.
     */
    private static final String BUFFER = "$buffer";

    /**
     * The suffix a repeated component's declared count is read into, so {@code ids} becomes
     * {@code ids$count}.
     */
    private static final String COUNT_SUFFIX = "$count";

    /**
     * The suffix a repeated component's loop index is read into, the counterpart of
     * {@link #COUNT_SUFFIX}.
     */
    private static final String INDEX_SUFFIX = "$index";

    /**
     * The line terminator every generated file is written with.
     *
     * <p>{@code \n} rather than the platform's own, because a generated file is compared byte for
     * byte against what is already in the source output, and against golden text committed to this
     * repository. A terminator that changed with the machine would make both comparisons report a
     * difference that is not one.
     */
    private static final String NEW_LINE = "\n";

    /**
     * The qualified name a text component's local is declared as.
     */
    private static final String STRING = "java.lang.String";

    /**
     * How a byte-array component's local is declared, which is the only type here that is not a
     * qualified name because an array has none.
     */
    private static final String BYTE_ARRAY = "byte[]";

    /**
     * The qualified name a repetition's local is declared as, matching the one shape a repeated
     * component may be declared with.
     */
    private static final String LIST = "java.util.List";

    /**
     * One component's contribution to the generated {@code decode}: the local it leaves behind and
     * the lines that produce it.
     *
     * <p>The name is what the packet's constructor is handed, in the order the reads were rendered.
     * The lines are Java statements without their leading indentation, which
     * {@link CodecRenderer#render(String, String, String, String, Regeneration, String,
     * PacketDirection, List)}
     * adds when it lays them out; a read of one value is one line and a repeated read is several.
     *
     * {@snippet lang=java :
     * CodecRenderer.Read read = CodecRenderer.text("name", 64);
     *
     * read.name();          // "name"
     * read.lines().size();  // 1
     * }
     *
     * @param name  the local this read leaves behind, which is also the component's own name
     * @param lines the statements that produce it, without leading indentation
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Read(@NotNull String name, @NotNull List<String> lines) {

        /**
         * Creates a read over the local it produces and the lines that produce it.
         *
         * <p>The list is copied, so a read never shares mutable state with whoever built it.
         *
         * @param name  the local this read leaves behind, which is also the component's own name
         * @param lines the statements that produce it, without leading indentation
         * @throws NullPointerException     if the name, the list or any line in it is {@code null}
         * @throws IllegalArgumentException if no line is stated
         */
        public Read {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(lines, "lines");
            lines = List.copyOf(lines);
            if (lines.isEmpty()) {
                throw new IllegalArgumentException("Read " + name + " states no line, so the local "
                        + "it is named for would be handed to the packet's constructor without ever "
                        + "having been declared.");
            }
        }
    }

    /**
     * What has to happen for a generated file to be written again, which the rendered header says in
     * its second line.
     *
     * <p>The two declaration paths differ here and only here, so the sentence is chosen by naming a
     * constant rather than by handing the renderer a line of text: a front end that passed the
     * sentence itself would be a second place the header is decided. What a developer must not be
     * told is that their edit will be overwritten when nothing will overwrite it - they would keep
     * the edit, and the next run of the generator would silently take it away.
     *
     * {@snippet lang=java :
     * CodecRenderer.render("com.example.Hello", "com.example", "HelloCodec",
     *         "com.example.MyGenerator", CodecRenderer.Regeneration.WHEN_THE_GENERATOR_IS_RUN_AGAIN,
     *         "login", PacketDirection.TO_ACCEPTOR, reads);
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public enum Regeneration {

        /**
         * The file is written again by the next compilation of the declaration it was generated
         * from, which is what an annotation processor running inside {@code javac} guarantees.
         */
        ON_THE_NEXT_COMPILATION,

        /**
         * The file is written again only when whoever generated it generates it again. A schema is
         * not a compilation input, so no build step this framework ships regenerates one, and an
         * edit to the packet type the schema names changes nothing here at all.
         */
        WHEN_THE_GENERATOR_IS_RUN_AGAIN
    }

    /**
     * Never instantiated: rendering is a function of its arguments and this class holds nothing.
     */
    private CodecRenderer() {
    }

    /**
     * Renders one packet's codec as Java source.
     *
     * <p>The reads are laid out in the order they are given, and the packet is constructed from the
     * locals they leave behind in that same order, so the order of this list is the order the packet
     * is read off the wire in.
     *
     * @param qualified   the fully qualified name of the packet type the codec decodes
     * @param packageName the package the rendered file declares, or the empty string for the
     *                    unnamed package
     * @param generated   the simple name of the rendered class
     * @param generatedBy the fully qualified name of the front end that asked for this rendering,
     *                    which the rendered file names in its first line
     * @param regeneration what has to happen for this file to be written again, which the rendered
     *                    file says in its second line
     * @param phase       the name of the phase the packet is registered in
     * @param direction   the direction the packet travels in
     * @param reads       the reads the packet is decoded from, in wire order
     * @return the rendered Java source, ending in a line terminator
     * @throws NullPointerException if any argument, or any read in the list, is {@code null}
     */
    public static @NotNull String render(final @NotNull String qualified,
                                         final @NotNull String packageName,
                                         final @NotNull String generated,
                                         final @NotNull String generatedBy,
                                         final @NotNull Regeneration regeneration,
                                         final @NotNull String phase,
                                         final @NotNull PacketDirection direction,
                                         final @NotNull List<Read> reads) {
        Objects.requireNonNull(qualified, "qualified");
        Objects.requireNonNull(packageName, "packageName");
        Objects.requireNonNull(generated, "generated");
        Objects.requireNonNull(generatedBy, "generatedBy");
        Objects.requireNonNull(regeneration, "regeneration");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(direction, "direction");
        final List<Read> rendered = List.copyOf(reads);
        final boolean repeats = rendered.stream().anyMatch(read -> read.lines().size() > 1);
        final StringBuilder out = new StringBuilder(512);
        out.append("// Generated from ").append(qualified).append(" by ")
                .append(generatedBy).append('.').append(NEW_LINE);
        out.append(replacementLine(regeneration)).append(NEW_LINE).append(NEW_LINE);
        if (!packageName.isEmpty()) {
            out.append("package ").append(packageName).append(';').append(NEW_LINE).append(NEW_LINE);
        }
        out.append("import de.splatgames.aether.connex.api.buffer.PacketBuffer;").append(NEW_LINE);
        out.append("import de.splatgames.aether.connex.api.codec.Codec;").append(NEW_LINE);
        if (repeats) {
            out.append("import de.splatgames.aether.connex.api.diagnostic.Diagnostics;").append(NEW_LINE);
            out.append("import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;")
                    .append(NEW_LINE);
        }
        out.append("import de.splatgames.aether.connex.api.protocol.PacketDirection;").append(NEW_LINE);
        out.append("import de.splatgames.aether.connex.api.protocol.PhaseId;").append(NEW_LINE);
        if (repeats) {
            out.append("import java.util.ArrayList;").append(NEW_LINE);
        }
        out.append(NEW_LINE);
        out.append("public final class ").append(generated).append(" {").append(NEW_LINE).append(NEW_LINE);
        out.append("    private ").append(generated).append("() {").append(NEW_LINE);
        out.append("    }").append(NEW_LINE).append(NEW_LINE);
        out.append("    public static PhaseId phase() {").append(NEW_LINE);
        out.append("        return PhaseId.of(\"").append(escape(phase)).append("\");")
                .append(NEW_LINE);
        out.append("    }").append(NEW_LINE).append(NEW_LINE);
        out.append("    public static PacketDirection direction() {").append(NEW_LINE);
        out.append("        return PacketDirection.").append(direction).append(';')
                .append(NEW_LINE);
        out.append("    }").append(NEW_LINE).append(NEW_LINE);
        out.append("    public static Codec<").append(qualified).append("> codec() {").append(NEW_LINE);
        out.append("        return Codec.decoding(").append(qualified).append(".class, ")
                .append(generated).append("::decode);").append(NEW_LINE);
        out.append("    }").append(NEW_LINE).append(NEW_LINE);
        out.append("    private static ").append(qualified)
                .append(" decode(final PacketBuffer ").append(BUFFER).append(") {").append(NEW_LINE);
        for (final Read read : rendered) {
            for (final String line : read.lines()) {
                out.append("        ").append(line).append(NEW_LINE);
            }
        }
        out.append("        return new ").append(qualified).append('(');
        for (int index = 0; index < rendered.size(); index++) {
            if (index > 0) {
                out.append(", ");
            }
            out.append(rendered.get(index).name());
        }
        out.append(");").append(NEW_LINE);
        out.append("    }").append(NEW_LINE);
        out.append("}").append(NEW_LINE);
        return out.toString();
    }

    /**
     * Renders the read of one value whose cost its own form settles.
     *
     * <p>The declared type is stated rather than derived, because the two front ends know it
     * differently: an annotated record component carries the type its author wrote, which may be the
     * boxed wrapper of what the read produces, while a schema names only the encoding and takes the
     * canonical spelling from {@link #scalarType(Wire.Encoding, String)}.
     *
     * @param name         the component's name, which is also the local this read declares
     * @param declaredType the Java type the local is declared as, as source text
     * @param encoding     the form this component takes on the wire
     * @param enumType     the fully qualified enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, or
     *                     {@code null} for every other encoding
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException     if the name, the declared type or the encoding is
     *                                  {@code null}
     * @throws IllegalArgumentException if the encoding is {@code ENUM_ORDINAL} and no enum type is
     *                                  stated
     */
    public static @NotNull Read scalar(final @NotNull String name,
                                       final @NotNull String declaredType,
                                       final @NotNull Wire.Encoding encoding,
                                       final @Nullable String enumType) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(declaredType, "declaredType");
        return new Read(name, List.of(local(declaredType, name, scalarRead(encoding, enumType))));
    }

    /**
     * Renders the read of one length-prefixed string of at most {@code maxBytes} encoded bytes.
     *
     * @param name     the component's name, which is also the local this read declares
     * @param maxBytes the largest number of encoded UTF-8 bytes the generated read accepts
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException if the name is {@code null}
     */
    public static @NotNull Read text(final @NotNull String name, final int maxBytes) {
        Objects.requireNonNull(name, "name");
        return new Read(name, List.of(local(STRING, name, textRead(maxBytes))));
    }

    /**
     * Renders the read of one length-prefixed byte array of at most {@code maxLength} bytes.
     *
     * @param name      the component's name, which is also the local this read declares
     * @param maxLength the largest number of bytes the generated read accepts
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException if the name is {@code null}
     */
    public static @NotNull Read byteArray(final @NotNull String name, final int maxLength) {
        Objects.requireNonNull(name, "name");
        return new Read(name, List.of(local(BYTE_ARRAY, name, byteArrayRead(maxLength))));
    }

    /**
     * Renders the read of a count followed by that many values of one unbounded form.
     *
     * @param name        the component's name, which is also the local this read declares
     * @param owner       the fully qualified name of the packet, which the refusal names when a peer
     *                    announces too many elements
     * @param maxElements the largest number of elements the generated read accepts
     * @param elementType the Java type one element is declared as, as source text
     * @param encoding    the form every element takes on the wire
     * @param enumType    the fully qualified enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, or
     *                    {@code null} for every other encoding
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException     if the name, the owner, the element type or the encoding is
     *                                  {@code null}
     * @throws IllegalArgumentException if the encoding is {@code ENUM_ORDINAL} and no enum type is
     *                                  stated
     */
    public static @NotNull Read repeatedScalar(final @NotNull String name,
                                               final @NotNull String owner,
                                               final int maxElements,
                                               final @NotNull String elementType,
                                               final @NotNull Wire.Encoding encoding,
                                               final @Nullable String enumType) {
        Objects.requireNonNull(elementType, "elementType");
        return repetition(name, owner, maxElements, elementType, scalarRead(encoding, enumType));
    }

    /**
     * Renders the read of a count followed by that many length-prefixed strings.
     *
     * @param name        the component's name, which is also the local this read declares
     * @param owner       the fully qualified name of the packet, which the refusal names when a peer
     *                    announces too many elements
     * @param maxElements the largest number of elements the generated read accepts
     * @param maxBytes    the largest number of encoded UTF-8 bytes one of those strings carries
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException if the name or the owner is {@code null}
     */
    public static @NotNull Read repeatedText(final @NotNull String name,
                                             final @NotNull String owner,
                                             final int maxElements,
                                             final int maxBytes) {
        return repetition(name, owner, maxElements, STRING, textRead(maxBytes));
    }

    /**
     * Renders the read of a count followed by that many length-prefixed byte arrays.
     *
     * @param name        the component's name, which is also the local this read declares
     * @param owner       the fully qualified name of the packet, which the refusal names when a peer
     *                    announces too many elements
     * @param maxElements the largest number of elements the generated read accepts
     * @param maxLength   the largest number of bytes one of those arrays carries
     * @return the read this component contributes to the generated decode
     * @throws NullPointerException if the name or the owner is {@code null}
     */
    public static @NotNull Read repeatedByteArray(final @NotNull String name,
                                                  final @NotNull String owner,
                                                  final int maxElements,
                                                  final int maxLength) {
        return repetition(name, owner, maxElements, BYTE_ARRAY, byteArrayRead(maxLength));
    }

    /**
     * Returns the Java type one value of an encoding is read into, as source text.
     *
     * <p>Every encoding but one produces a primitive, and that one produces the enum whose name the
     * caller states. A front end that has a declared type of its own - an annotated record component
     * carries the type its author wrote - passes that type instead; this is what a caller with only
     * an encoding in hand uses.
     *
     * @param encoding the form the value takes on the wire
     * @param enumType the fully qualified enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, or
     *                 {@code null} for every other encoding
     * @return the Java type a read of that encoding produces, as source text
     * @throws NullPointerException     if the encoding is {@code null}
     * @throws IllegalArgumentException if the encoding is {@code ENUM_ORDINAL} and no enum type is
     *                                  stated
     */
    public static @NotNull String scalarType(final @NotNull Wire.Encoding encoding,
                                             final @Nullable String enumType) {
        Objects.requireNonNull(encoding, "encoding");
        return switch (encoding) {
            case BOOLEAN -> "boolean";
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT, VAR_INT, VAR_INT_ZIG_ZAG -> "int";
            case LONG, VAR_LONG, VAR_LONG_ZIG_ZAG -> "long";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case ENUM_ORDINAL -> requiredEnumType(enumType);
        };
    }

    /**
     * Returns the Java type one element of a repetition of an encoding is read into, as source text.
     *
     * <p>A list element is never a primitive, so this is the boxed form of
     * {@link #scalarType(Wire.Encoding, String)} for every encoding but {@code ENUM_ORDINAL}, whose
     * value is already a reference.
     *
     * @param encoding the form every element takes on the wire
     * @param enumType the fully qualified enum type {@link Wire.Encoding#ENUM_ORDINAL} reads, or
     *                 {@code null} for every other encoding
     * @return the Java type one element of that repetition is declared as, as source text
     * @throws NullPointerException     if the encoding is {@code null}
     * @throws IllegalArgumentException if the encoding is {@code ENUM_ORDINAL} and no enum type is
     *                                  stated
     */
    public static @NotNull String elementType(final @NotNull Wire.Encoding encoding,
                                              final @Nullable String enumType) {
        Objects.requireNonNull(encoding, "encoding");
        return switch (encoding) {
            case BOOLEAN -> "java.lang.Boolean";
            case BYTE -> "java.lang.Byte";
            case SHORT -> "java.lang.Short";
            case INT, VAR_INT, VAR_INT_ZIG_ZAG -> "java.lang.Integer";
            case LONG, VAR_LONG, VAR_LONG_ZIG_ZAG -> "java.lang.Long";
            case FLOAT -> "java.lang.Float";
            case DOUBLE -> "java.lang.Double";
            case ENUM_ORDINAL -> requiredEnumType(enumType);
        };
    }

    /**
     * Returns the {@code PacketBuffer} method a read of this encoding calls, without its arguments.
     *
     * <p>A front end names this in a refusal, so that the mistake a developer is shown says which
     * read their declaration asked for rather than only which type it could not decode.
     *
     * @param encoding the form the value takes on the wire
     * @return the name of the buffer method that read calls
     * @throws NullPointerException if the encoding is {@code null}
     */
    public static @NotNull String reader(final @NotNull Wire.Encoding encoding) {
        Objects.requireNonNull(encoding, "encoding");
        return switch (encoding) {
            case BOOLEAN -> "readBoolean";
            case BYTE -> "readByte";
            case SHORT -> "readShort";
            case INT -> "readInt";
            case LONG -> "readLong";
            case FLOAT -> "readFloat";
            case DOUBLE -> "readDouble";
            case VAR_INT -> "readVarInt";
            case VAR_INT_ZIG_ZAG -> "readVarIntZigZag";
            case VAR_LONG -> "readVarLong";
            case VAR_LONG_ZIG_ZAG -> "readVarLongZigZag";
            case ENUM_ORDINAL -> "readEnum";
        };
    }

    /**
     * Returns whether a component of this name would collide with the local the generated
     * {@code decode} method keeps for its own buffer parameter.
     *
     * <p>This is the question rather than the name, because how a generated method spells a local it
     * reserves is this class's to change. A front end asks it of every component name it reads and
     * refuses the declaration rather than emitting a file that shadows the parameter or reads it back
     * from itself.
     *
     * @param name the component name to check
     * @return {@code true} if the generated decode already keeps this name for itself, {@code false}
     *         otherwise
     * @throws NullPointerException if the name is {@code null}
     */
    public static boolean reservesLocal(final @NotNull String name) {
        Objects.requireNonNull(name, "name");
        return name.equals(BUFFER);
    }

    /**
     * Returns whether a name is one of the locals the generated {@code decode} method derives from a
     * repeated component's own name.
     *
     * <p>A repeated component costs that method two locals beside the component itself - one holding
     * the count read off the buffer, one holding the loop index - and both are spelled out of the
     * component's name, so a sibling carrying either name would be declared twice in one method.
     *
     * @param repeated  the name of the repeated component the locals are derived from
     * @param candidate the name to check against them
     * @return {@code true} if the candidate names one of those two locals, {@code false} otherwise
     * @throws NullPointerException if either name is {@code null}
     */
    public static boolean derivesLocal(final @NotNull String repeated,
                                       final @NotNull String candidate) {
        Objects.requireNonNull(repeated, "repeated");
        Objects.requireNonNull(candidate, "candidate");
        return candidate.equals(repeated + COUNT_SUFFIX)
                || candidate.equals(repeated + INDEX_SUFFIX);
    }

    /**
     * Renders the read every repetition shares, which is all of it but the element's own read.
     *
     * <h4>Why the count is checked before the list exists</h4>
     *
     * <p>A list sized from a number a peer chose has already spent the memory the comparison was
     * meant to refuse, so the comparison comes first and the allocation second.
     *
     * <h4>Why the list is sized by the buffer and not by the count</h4>
     *
     * <p>The same reasoning, one step further. A maximum bounds what a well-formed peer may send,
     * not what this particular frame actually holds, and every element this read produces costs at
     * least one byte on the wire. Taking the smaller of the announced count and what the buffer has
     * left means a three-byte frame claiming the ceiling allocates a structure for the bytes it
     * actually carries rather than for the count it merely wrote down.
     *
     * <p>That is the same arithmetic {@code CodecCombinators.cappedInitialCapacity} carries for a
     * hand-written codec, inlined here because that class is not on this module's class path and a
     * composed field carries no annotation from the annotation package anyway.
     *
     * @param name        the component's name, which is also the local the loop fills
     * @param owner       the packet's qualified name, named in the refusal the generated code throws
     * @param maxElements the most elements a well-formed peer may announce
     * @param elementType the type the list holds, as the generated file declares it
     * @param elementRead the expression producing one element
     * @return the read, as the lines that produce the list
     */
    private static @NotNull Read repetition(final @NotNull String name,
                                            final @NotNull String owner,
                                            final int maxElements,
                                            final @NotNull String elementType,
                                            final @NotNull String elementRead) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(owner, "owner");
        final String count = name + COUNT_SUFFIX;
        final String index = name + INDEX_SUFFIX;
        final List<String> lines = new ArrayList<>();
        lines.add("final int " + count + " = " + BUFFER + ".readVarInt();");
        lines.add("if (" + count + " > " + maxElements + ") {");
        lines.add("    throw new ProtocolViolationException(Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT,");
        lines.add("            \"Component " + name + " of " + owner
                + " accepts at most " + maxElements + " elements, but \" + " + count
                + " + \" were announced.\");");
        lines.add("}");
        lines.add("final " + LIST + "<" + elementType + "> " + name + " = new ArrayList<>(Math.min("
                + count + ", " + BUFFER + ".readableBytes()));");
        lines.add("for (int " + index + " = 0; " + index + " < " + count + "; " + index + "++) {");
        lines.add("    " + name + ".add(" + elementRead + ");");
        lines.add("}");
        return new Read(name, lines);
    }

    /**
     * Renders the expression that reads one scalar off the buffer.
     *
     * <p>One encoding needs the enum's own type name and every other needs nothing but its reader,
     * which is why this is the one read that can fail to render.
     */
    private static @NotNull String scalarRead(final @NotNull Wire.Encoding encoding,
                                              final @Nullable String enumType) {
        Objects.requireNonNull(encoding, "encoding");
        if (encoding == Wire.Encoding.ENUM_ORDINAL) {
            return BUFFER + ".readEnum(" + requiredEnumType(enumType) + ".class)";
        }
        return BUFFER + "." + reader(encoding) + "()";
    }

    /**
     * Renders the expression that reads one bounded string off the buffer.
     */
    private static @NotNull String textRead(final int maxBytes) {
        return BUFFER + ".readString(" + maxBytes + ")";
    }

    /**
     * Renders the expression that reads one bounded byte array off the buffer.
     */
    private static @NotNull String byteArrayRead(final int maxLength) {
        return BUFFER + ".readByteArray(" + maxLength + ")";
    }

    /**
     * Answers with the enum type, refusing a scalar that names {@code ENUM_ORDINAL} without one.
     *
     * <p>This is the caller's mistake rather than a schema author's: both front ends refuse a
     * declaration missing the type long before anything is rendered, so reaching here means the
     * renderer was called directly with arguments that contradict each other.
     */
    private static @NotNull String requiredEnumType(final @Nullable String enumType) {
        if (enumType == null) {
            throw new IllegalArgumentException("An enum ordinal is read as readEnum(<type>.class), "
                    + "which cannot be rendered without the enum type's own name.");
        }
        return enumType;
    }

    /**
     * Renders one statement declaring a local and assigning what a read produced to it.
     *
     * <p>Every component's read ends in one of these, which is what makes the packet's constructor
     * call a list of names in the order the reads were rendered.
     */
    private static @NotNull String local(final @NotNull String type,
                                         final @NotNull String name,
                                         final @NotNull String read) {
        return "final " + type + " " + name + " = " + read + ";";
    }

    /**
     * Renders the second line of a generated file's header, which says what replaces the file.
     *
     * <p>The two answers differ because the two paths differ: a compilation regenerates a codec on
     * its own, and a schema is not a compilation input, so nothing regenerates that one until
     * somebody runs the generator.
     */
    private static @NotNull String replacementLine(final @NotNull Regeneration regeneration) {
        return switch (regeneration) {
            case ON_THE_NEXT_COMPILATION ->
                    "// Edit that packet and recompile; what is written here is replaced.";
            case WHEN_THE_GENERATOR_IS_RUN_AGAIN ->
                    "// Edit the schema and run the generator again; what is written here is "
                            + "replaced.";
        };
    }

    /**
     * Escapes text being rendered into a Java string literal in the generated file.
     *
     * <p>The backslash is replaced first, because replacing it after the others would escape the
     * backslashes those others had just introduced.
     */
    private static @NotNull String escape(final @NotNull String literal) {
        return literal.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
