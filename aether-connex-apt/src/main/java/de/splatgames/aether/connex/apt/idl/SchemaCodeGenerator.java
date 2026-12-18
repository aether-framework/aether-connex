package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Turns a parsed schema into the Java source of the codecs it declares.
 *
 * <p>This is the far end of the third way to declare a packet: {@link Parser} reads the text,
 * {@link Grammar} says what it means, and this class hands the model to the one renderer the
 * annotation processor also writes through. There is no rendering here at all - not a type name, not
 * a reader call, not a line of the file - so a schema-declared packet and an annotated record with
 * the same components produce the same codec because there is nothing that could produce two.
 *
 * <h2>What runs this</h2>
 *
 * <p>Nothing in this framework does. A schema file is not a compilation input, so no annotation
 * processing round can find one, and this module ships no build plugin that would go looking. What
 * this class is, is the entry point a caller uses: read a file with
 * {@link Parser#parse(java.io.InputStream, int, int)}, and, if the parse answered with a schema,
 * hand it here and write the text where the caller's own build expects generated sources. A build
 * step that does that on a project's behalf is a tool somebody still has to write, and until one
 * exists a schema costs a line of code to turn into a codec rather than nothing.
 *
 * <p>A caller has to put {@code aether-connex-api} on the classpath it runs this from, and declare
 * that dependency itself. This module depends on the api at {@code provided} scope, which is right
 * for the use it was built for - an annotation processor sits on {@code javac}'s processor path,
 * where the api is already present because the packets being compiled are annotated with it - and
 * it keeps this artifact from putting anything on a consumer's runtime classpath. Calling this class
 * is the second use, and it reaches {@link Grammar.Packet}, which names
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} and
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId}: with the api left undeclared, the first
 * call here fails with a {@link NoClassDefFoundError} rather than with anything this module can
 * report.
 *
 * <h2>What a schema does not say, and this class will not invent</h2>
 *
 * <p>A codec decodes a packet type by calling its constructor, so the rendered file names a Java
 * type this class never sees the declaration of. A schema states that type's package, its name and
 * the components it is read from, in order - and nothing else about it, because a
 * {@link Grammar.Packet} carries nothing else. In particular it carries no listener type and no
 * packet id, which is why what is generated is a codec and never the packet itself: a record
 * implementing {@code de.splatgames.aether.connex.api.packet.Packet} has to name the listener it
 * dispatches to, and no schema states one.
 *
 * <p>So the generated file compiles beside a packet the developer wrote, and only then. Its
 * canonical constructor has to take exactly the schema's components, in the schema's order and of
 * the types the schema's encodings produce, and the type has to be a
 * {@code de.splatgames.aether.connex.api.buffer.Writable}, which is what
 * {@code Codec.decoding} requires of anything it decodes. None of those three is checked here and
 * none can be: nothing has compiled the packet at the point this class runs. The annotation path
 * gets all three from {@code javac} for free, because there the packet is the declaration being
 * processed. Here they are the developer's to keep true, and {@code javac} says so on the generated
 * file when they are not.
 *
 * <h2>Diagnostics</h2>
 *
 * <p>This class reports none and spends no code from the {@code AC5000} band. Everything a schema
 * can get wrong has already been refused before a {@link Grammar.Schema} exists at all: the parser
 * reports {@code AC5007} through {@code AC5024} against the line that carried the mistake, and the
 * model refuses, with an {@link IllegalArgumentException}, anything a parser might have let through.
 * A generator that refused something here would be refusing it a second time, in a place with no
 * line number to report it against.
 *
 * <h2>Thread safety</h2>
 *
 * <p>This class holds no state, every value it returns is immutable, and two threads may generate
 * two schemas at once.
 *
 * {@snippet lang=java :
 * Parser.Result result = Parser.parse(schemaFile, 1_000, 512);
 * Grammar.Schema schema = result.schema();
 * if (schema == null) {
 *     result.problems().forEach(System.err::println);
 *     return;
 * }
 *
 * for (SchemaCodeGenerator.GeneratedCodec codec : SchemaCodeGenerator.generate(schema)) {
 *     Path directory = Files.createDirectories(
 *             generatedSources.resolve(codec.packageName().replace('.', '/')));
 *     Files.writeString(directory.resolve(codec.fileName()), codec.source(), Grammar.ENCODING);
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Parser
 * @see de.splatgames.aether.connex.apt.render.CodecRenderer
 * @since 0.1.0
 */
public final class SchemaCodeGenerator {

    /**
     * What the name of a generated codec ends in, so that the file sits beside the packet it decodes
     * and reads as belonging to it.
     */
    private static final String CODEC_SUFFIX = "Codec";

    /**
     * Never instantiated: generating is a function of its arguments and this class holds nothing.
     */
    private SchemaCodeGenerator() {
    }

    /**
     * Generates one codec for every packet a schema declares, in the order the schema declared them.
     *
     * @param schema the schema a parse answered with
     * @return one generated codec per packet, in declaration order, or an empty list for a schema
     *         that declares no packet
     * @throws NullPointerException if the schema is {@code null}
     */
    public static @NotNull List<GeneratedCodec> generate(final @NotNull Grammar.Schema schema) {
        Objects.requireNonNull(schema, "schema");
        final List<GeneratedCodec> generated = new ArrayList<>(schema.packets().size());
        for (final Grammar.Packet packet : schema.packets()) {
            generated.add(generate(packet));
        }
        return List.copyOf(generated);
    }

    /**
     * Generates the codec of one packet.
     *
     * <p>The rendered source names this class as what produced it, which is how a reader of a
     * generated file tells a schema-declared packet from an annotated one, and its second line says
     * that only running this generator again replaces the file - editing the packet type the schema
     * names does not, because nothing here is a compilation input. Everything below those two lines
     * is what the annotation processor would render for the same components.
     *
     * @param packet the packet to generate a codec for
     * @return the rendered codec, its package and the name of the type it declares
     * @throws NullPointerException if the packet is {@code null}
     */
    public static @NotNull GeneratedCodec generate(final @NotNull Grammar.Packet packet) {
        Objects.requireNonNull(packet, "packet");
        final String qualified = packet.packageName() + "." + packet.name();
        final String generated = packet.name() + CODEC_SUFFIX;
        final List<CodecRenderer.Read> reads = new ArrayList<>(packet.components().size());
        for (final Grammar.Component component : packet.components()) {
            reads.add(read(qualified, component));
        }
        return new GeneratedCodec(packet.packageName(), generated,
                CodecRenderer.render(qualified, packet.packageName(), generated,
                        SchemaCodeGenerator.class.getName(),
                        CodecRenderer.Regeneration.WHEN_THE_GENERATOR_IS_RUN_AGAIN,
                        packet.phase().name(), packet.direction(), reads));
    }

    /**
     * One generated codec: the package it belongs in, the type it declares and its source text.
     *
     * <p>Nothing is written to disk by the class that produced this. Where a generated source
     * belongs is the caller's build's decision, and a caller that only wants to look at the text
     * never has to choose a directory at all.
     *
     * {@snippet lang=java :
     * SchemaCodeGenerator.GeneratedCodec codec = SchemaCodeGenerator.generate(packet);
     *
     * codec.packageName(); // "com.example.protocol"
     * codec.typeName();    // "HelloCodec"
     * codec.fileName();    // "HelloCodec.java"
     * }
     *
     * @param packageName the package the source declares, a dotted sequence of Java identifiers
     * @param typeName    the simple name of the type the source declares
     * @param source      the rendered Java source, ending in a line terminator
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record GeneratedCodec(@NotNull String packageName,
                                 @NotNull String typeName,
                                 @NotNull String source) {

        /**
         * Creates a generated codec over its package, its type name and its source.
         *
         * @param packageName the package the source declares, a dotted sequence of Java identifiers
         * @param typeName    the simple name of the type the source declares
         * @param source      the rendered Java source, ending in a line terminator
         * @throws NullPointerException if any argument is {@code null}
         */
        public GeneratedCodec {
            Objects.requireNonNull(packageName, "packageName");
            Objects.requireNonNull(typeName, "typeName");
            Objects.requireNonNull(source, "source");
        }

        /**
         * Returns the file name this source has to be written under for {@code javac} to find it.
         *
         * @return the type's name followed by {@code .java}
         */
        public @NotNull String fileName() {
            return this.typeName + ".java";
        }
    }

    /**
     * Turns one component of the model into the read the renderer wants for it.
     *
     * <p>A switch over the sealed hierarchy rather than a method on each component, because what a
     * component renders as is the renderer's vocabulary and not the model's: the model describes a
     * schema and would otherwise depend on the package that spells Java source.
     *
     * <p>Exhaustive without a default arm, which is the whole reason the hierarchy is sealed - a
     * seventh kind of component stops this compiling instead of falling through at run time.
     *
     * @param owner     the packet's qualified name, which a repetition names in its refusal
     * @param component the component to render
     * @return the read for it
     */
    private static @NotNull CodecRenderer.Read read(final @NotNull String owner,
                                                    final @NotNull Grammar.Component component) {
        return switch (component) {
            case Grammar.Component.Scalar scalar -> CodecRenderer.scalar(scalar.name(),
                    CodecRenderer.scalarType(scalar.encoding(), scalar.enumType()),
                    scalar.encoding(), scalar.enumType());
            case Grammar.Component.Text text -> CodecRenderer.text(text.name(), text.maxBytes());
            case Grammar.Component.ByteArray bytes ->
                    CodecRenderer.byteArray(bytes.name(), bytes.maxLength());
            case Grammar.Component.RepeatedScalar repeated -> CodecRenderer.repeatedScalar(
                    repeated.name(), owner, repeated.maxElements(),
                    CodecRenderer.elementType(repeated.encoding(), repeated.enumType()),
                    repeated.encoding(), repeated.enumType());
            case Grammar.Component.RepeatedText repeated -> CodecRenderer.repeatedText(
                    repeated.name(), owner, repeated.maxElements(), repeated.maxBytes());
            case Grammar.Component.RepeatedByteArray repeated -> CodecRenderer.repeatedByteArray(
                    repeated.name(), owner, repeated.maxElements(), repeated.maxLength());
        };
    }
}
