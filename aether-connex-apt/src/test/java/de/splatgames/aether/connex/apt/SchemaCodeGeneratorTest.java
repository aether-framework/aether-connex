package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.apt.idl.Grammar;
import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compileWithoutTheProcessor;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

// Declared in the annotation processor's own test package rather than beside the class it exercises,
// because it needs ProcessorHarness - which is package-private - to drive javac twice: once over an
// annotated record, and once over a schema-generated codec beside the packet a schema cannot
// declare. The golden text here is a snapshot of the one renderer's output, exactly as the golden
// text under rendering/ is; neither is a claim that a hand-written codec looks like this.
class SchemaCodeGeneratorTest {

    private static final int MAX_LINES = 1_000;

    private static final int MAX_LINE_CHARACTERS = 512;

    // Every component shape the language has, and every Wire.Encoding constant in both the scalar
    // and the element position, which is what makes these two goldens the schema path's own reading
    // of the twelve-armed switch the renderer answers a read with.
    private static final String SCHEMA = """
            connex schema 1
            package probe

            packet Handshake login TO_ACCEPTOR
              scalar flag BOOLEAN
              scalar octet BYTE
              scalar small SHORT
              scalar fixedInt INT
              scalar fixedLong LONG
              scalar single FLOAT
              scalar precise DOUBLE
              scalar compactInt VAR_INT
              scalar signedInt VAR_INT_ZIG_ZAG
              scalar compactLong VAR_LONG
              scalar signedLong VAR_LONG_ZIG_ZAG
              scalar day ENUM_ORDINAL java.time.DayOfWeek
              text label 16
              bytes token 8

            packet Inventory play TO_INITIATOR
              repeated scalar flags 4 BOOLEAN
              repeated scalar octets 4 BYTE
              repeated scalar smalls 4 SHORT
              repeated scalar fixedInts 4 INT
              repeated scalar fixedLongs 4 LONG
              repeated scalar singles 4 FLOAT
              repeated scalar doubles 4 DOUBLE
              repeated scalar compactInts 4 VAR_INT
              repeated scalar signedInts 4 VAR_INT_ZIG_ZAG
              repeated scalar compactLongs 4 VAR_LONG
              repeated scalar signedLongs 4 VAR_LONG_ZIG_ZAG
              repeated scalar days 4 ENUM_ORDINAL java.time.DayOfWeek
              repeated text tags 4 8
              repeated bytes signatures 4 32
            """;

    private static final List<String> GENERATED_TYPES = List.of("HandshakeCodec", "InventoryCodec");

    // The two packet types the schema names and cannot declare: a schema carries no listener type, so
    // the record that implements Packet is the developer's to write and these two stand in for it.
    private static final Source HANDSHAKE = new Source("Handshake.java", """
            package probe;

            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;

            public record Handshake(boolean flag, byte octet, short small, int fixedInt,
                    long fixedLong, float single, double precise, int compactInt, int signedInt,
                    long compactLong, long signedLong, java.time.DayOfWeek day, String label,
                    byte[] token) implements Packet<Handshake.Listener> {

                public interface Listener extends PacketListener {
                }

                @Override
                public void write(final PacketBuffer buffer) {
                }

                @Override
                public void handle(final Listener listener) {
                }
            }
            """);

    private static final Source INVENTORY = new Source("Inventory.java", """
            package probe;

            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;
            import java.util.List;

            public record Inventory(List<Boolean> flags, List<Byte> octets, List<Short> smalls,
                    List<Integer> fixedInts, List<Long> fixedLongs, List<Float> singles,
                    List<Double> doubles, List<Integer> compactInts, List<Integer> signedInts,
                    List<Long> compactLongs, List<Long> signedLongs,
                    List<java.time.DayOfWeek> days, List<String> tags, List<byte[]> signatures)
                    implements Packet<Inventory.Listener> {

                public interface Listener extends PacketListener {
                }

                @Override
                public void write(final PacketBuffer buffer) {
                }

                @Override
                public void handle(final Listener listener) {
                }
            }
            """);

    private static final Source MISMATCH = new Source("Mismatch.java", """
            package probe;

            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;

            public record Mismatch(int label) implements Packet<Mismatch.Listener> {

                public interface Listener extends PacketListener {
                }

                @Override
                public void write(final PacketBuffer buffer) {
                }

                @Override
                public void handle(final Listener listener) {
                }
            }
            """);

    // The zig-zag component is what makes an encoding-level rendering rule reachable from this path
    // as well as from the schema; the other two carry the widest set of imports the renderer emits.
    private static final Source ANNOTATED = packet("""
            @Wire.Text(maxBytes = 16) String username,
                    @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int signedInt,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids""");

    @Test
    void everyPacketOfASchemaRendersTheGoldenTextItsOwnComponentsSpell() throws Exception {
        final List<SchemaCodeGenerator.GeneratedCodec> generated = generate();

        assertThat(generated.stream().map(SchemaCodeGenerator.GeneratedCodec::typeName))
                .as("a packet the generator silently skipped would leave a golden nobody compares "
                        + "and this comparison would pass on the rest")
                .containsExactlyElementsOf(GENERATED_TYPES);

        assertThat(goldenFileNames())
                .as("a golden committed under schema/ that no packet of SCHEMA names would sit "
                        + "there unread; this reads the directory off the test classpath, so a name "
                        + "reported here can also be a golden already deleted from source and left "
                        + "behind in target by an earlier build")
                .containsExactlyInAnyOrderElementsOf(
                        GENERATED_TYPES.stream().map(name -> name + ".java.txt").toList());

        for (final SchemaCodeGenerator.GeneratedCodec codec : generated) {
            assertThat(codec.source())
                    .as("the rendering of " + codec.typeName() + " down to its line breaks and its "
                            + "trailing newline, because a reader keeps a generated file and a diff "
                            + "against it is what tells them what a generator upgrade changed")
                    .isEqualTo(golden(codec.typeName()));
        }
    }

    @Test
    void theCodecGeneratedFromASchemaCompilesBesideThePacketTypeTheSchemaCannotDeclare(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileGeneratedCodecs(work, HANDSHAKE, INVENTORY);

        assertThat(compilation.errorMessages())
                .as("what a schema states about a packet is its wire form, and the packet type "
                        + "itself is Java somebody wrote; a generated codec that does not compile "
                        + "beside that type is a file this generator should not have produced. What "
                        + "javac decides here is assignability and nothing else, so three "
                        + "disagreements between a schema and the packet it names pass it: a scalar "
                        + "whose encoding is narrower than the component it is assigned to, since "
                        + "INT against a long component widens and silently reads four bytes where "
                        + "eight were written; every bound, since maxBytes and maxElements are "
                        + "integer literals in the generated file and no type mentions them; and the "
                        + "order of two components of the same type, since swapping them still "
                        + "compiles and decodes each into the other one. The wire behavior is "
                        + "checked by executing a decode, not here")
                .isEmpty();
        assertThat(compilation.succeeded()).isTrue();
    }

    // The anchor for the assertion above: a compile check whose subject always compiles reports the
    // same green whether or not the generator still renders anything, so this is the shape of
    // disagreement it does see.
    @Test
    void aSchemaWhoseComponentTypeThePacketCannotTakeProducesAFileJavacRefuses(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileGeneratedCodecs(work, """
                connex schema 1
                package probe

                packet Mismatch login TO_ACCEPTOR
                  text label 16
                """, MISMATCH);

        assertThat(compilation.errorMessages())
                .as("the schema reads a String into a component the packet declares as an int, "
                        + "which is what this compilation is here to refuse")
                .isNotEmpty();
        assertThat(compilation.succeeded()).isFalse();
    }

    // javac cannot tell readInt, readVarInt and readVarIntZigZag apart - all three produce an int -
    // and a golden is text written by the same hand as the switch that produced it. Two arms of that
    // switch transposed therefore pass the golden comparison, the compile check and the architecture
    // tests together, while every generated codec in the framework misreads every field of those two
    // encodings on the wire. This is the only test in the module that puts bytes in front of a
    // schema-generated decode, and the values are chosen so that no pair of arms can be swapped
    // without one of them coming back wrong: the two variable-length integer pairs differ in sign,
    // and the fixed-width encodings differ in width from the variable-length ones that share their
    // Java type.
    @Test
    void everyScalarEncodingOfASchemaGeneratedDecodeReadsBackTheValueItsOwnWriterPutOnTheWire(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileGeneratedCodecs(work, HANDSHAKE, INVENTORY);
        assertThat(compilation.errorMessages()).isEmpty();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> packetType = loader.loadClass("probe.Handshake");
            final Codec<?> codec = codecOf(loader, "probe.HandshakeCodec");
            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                buffer.writeBoolean(true);
                buffer.writeByte((byte) -3);
                buffer.writeShort((short) -300);
                buffer.writeInt(70_000);
                buffer.writeLong(8_589_934_592L);
                buffer.writeFloat(1.5f);
                buffer.writeDouble(-2.25d);
                buffer.writeVarInt(300);
                buffer.writeVarIntZigZag(-7);
                buffer.writeVarLong(300L);
                buffer.writeVarLongZigZag(-9L);
                buffer.writeEnum(DayOfWeek.FRIDAY);
                buffer.writeString("erik");
                buffer.writeByteArray(new byte[]{1, 2, 3});

                final Object read = codec.decode(buffer);

                assertThat(bytes.readableBytes())
                        .as("a decode that leaves bytes behind has read a different number of them "
                                + "than the writers above wrote, which is what a transposed pair of "
                                + "switch arms of unequal width looks like")
                        .isZero();
                assertThat(component(packetType, read, "flag")).isEqualTo(true);
                assertThat(component(packetType, read, "octet")).isEqualTo((byte) -3);
                assertThat(component(packetType, read, "small")).isEqualTo((short) -300);
                assertThat(component(packetType, read, "fixedInt")).isEqualTo(70_000);
                assertThat(component(packetType, read, "fixedLong")).isEqualTo(8_589_934_592L);
                assertThat(component(packetType, read, "single")).isEqualTo(1.5f);
                assertThat(component(packetType, read, "precise")).isEqualTo(-2.25d);
                assertThat(component(packetType, read, "compactInt")).isEqualTo(300);
                assertThat(component(packetType, read, "signedInt")).isEqualTo(-7);
                assertThat(component(packetType, read, "compactLong")).isEqualTo(300L);
                assertThat(component(packetType, read, "signedLong")).isEqualTo(-9L);
                assertThat(component(packetType, read, "day")).isEqualTo(DayOfWeek.FRIDAY);
                assertThat(component(packetType, read, "label")).isEqualTo("erik");
                assertThat((byte[]) component(packetType, read, "token")).containsExactly(1, 2, 3);
            } finally {
                bytes.release();
            }
        }
    }

    // The same twelve encodings in the element position, which is a second call site of the same
    // switch and the one a scalar decode cannot speak for.
    @Test
    void everyRepeatedEncodingOfASchemaGeneratedDecodeReadsBackTheValuesItsOwnWriterPutOnTheWire(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileGeneratedCodecs(work, HANDSHAKE, INVENTORY);
        assertThat(compilation.errorMessages()).isEmpty();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> packetType = loader.loadClass("probe.Inventory");
            final Codec<?> codec = codecOf(loader, "probe.InventoryCodec");
            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                buffer.writeVarInt(2);
                buffer.writeBoolean(true);
                buffer.writeBoolean(false);
                buffer.writeVarInt(2);
                buffer.writeByte((byte) 1);
                buffer.writeByte((byte) -2);
                buffer.writeVarInt(2);
                buffer.writeShort((short) 3);
                buffer.writeShort((short) -4);
                buffer.writeVarInt(2);
                buffer.writeInt(70_000);
                buffer.writeInt(-6);
                buffer.writeVarInt(2);
                buffer.writeLong(8_589_934_592L);
                buffer.writeLong(-8L);
                buffer.writeVarInt(2);
                buffer.writeFloat(1.5f);
                buffer.writeFloat(-2.5f);
                buffer.writeVarInt(2);
                buffer.writeDouble(3.5d);
                buffer.writeDouble(-4.5d);
                buffer.writeVarInt(2);
                buffer.writeVarInt(300);
                buffer.writeVarInt(9);
                buffer.writeVarInt(2);
                buffer.writeVarIntZigZag(-7);
                buffer.writeVarIntZigZag(8);
                buffer.writeVarInt(2);
                buffer.writeVarLong(300L);
                buffer.writeVarLong(9L);
                buffer.writeVarInt(2);
                buffer.writeVarLongZigZag(-7L);
                buffer.writeVarLongZigZag(8L);
                buffer.writeVarInt(2);
                buffer.writeEnum(DayOfWeek.MONDAY);
                buffer.writeEnum(DayOfWeek.SUNDAY);
                buffer.writeVarInt(2);
                buffer.writeString("alpha");
                buffer.writeString("beta");
                buffer.writeVarInt(2);
                buffer.writeByteArray(new byte[]{1, 2});
                buffer.writeByteArray(new byte[]{3});

                final Object read = codec.decode(buffer);

                assertThat(bytes.readableBytes()).isZero();
                assertThat(component(packetType, read, "flags")).isEqualTo(List.of(true, false));
                assertThat(component(packetType, read, "octets"))
                        .isEqualTo(List.of((byte) 1, (byte) -2));
                assertThat(component(packetType, read, "smalls"))
                        .isEqualTo(List.of((short) 3, (short) -4));
                assertThat(component(packetType, read, "fixedInts"))
                        .isEqualTo(List.of(70_000, -6));
                assertThat(component(packetType, read, "fixedLongs"))
                        .isEqualTo(List.of(8_589_934_592L, -8L));
                assertThat(component(packetType, read, "singles"))
                        .isEqualTo(List.of(1.5f, -2.5f));
                assertThat(component(packetType, read, "doubles"))
                        .isEqualTo(List.of(3.5d, -4.5d));
                assertThat(component(packetType, read, "compactInts")).isEqualTo(List.of(300, 9));
                assertThat(component(packetType, read, "signedInts")).isEqualTo(List.of(-7, 8));
                assertThat(component(packetType, read, "compactLongs"))
                        .isEqualTo(List.of(300L, 9L));
                assertThat(component(packetType, read, "signedLongs")).isEqualTo(List.of(-7L, 8L));
                assertThat(component(packetType, read, "days"))
                        .isEqualTo(List.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY));
                assertThat(component(packetType, read, "tags"))
                        .isEqualTo(List.of("alpha", "beta"));
                assertThat((List<?>) component(packetType, read, "signatures"))
                        .satisfies(signatures -> {
                            assertThat((byte[]) signatures.get(0)).containsExactly(1, 2);
                            assertThat((byte[]) signatures.get(1)).containsExactly(3);
                        });
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void bothDeclarationPathsReachTheOneRendererNamedCodecRendererAndNeitherRendersAnythingItself()
            throws IOException {
        final String renderer = CodecRenderer.class.getName().replace('.', '/');

        assertThat(classFileOf(PacketProcessor.class))
                .as("the annotation path reaches " + CodecRenderer.class.getName()
                        + ", named here so that a second renderer added beside it is a failure "
                        + "rather than a discovery")
                .contains(renderer);
        assertThat(classFileOf(SchemaCodeGenerator.class))
                .as("the schema path reaches the same one, which is why their output cannot differ: "
                        + "there is no second rendering to differ from")
                .contains(renderer);

        // Reaching the renderer is not the same as rendering nothing: CodecRenderer.Read has a
        // public constructor over a name and a list of lines, so a front end can spell Java of its
        // own and still show up as a caller. What that would look like in a class file is a literal
        // of the generated vocabulary, and these are the ones the renderer alone is allowed to
        // hold. A literal a class actually renders with is in its constant pool whether it was
        // written inline or held in a private field, because javac loads a compile-time String
        // constant at the use site; what this cannot see is a constant declared and never used,
        // which renders nothing either.
        for (final Class<?> frontEnd : List.of(PacketProcessor.class, SchemaCodeGenerator.class)) {
            for (final String fragment : List.of("$buffer", "$count", "$index",
                    "new ArrayList<>(Math.min(", "final java.util.List<")) {
                assertThat(classFileOf(frontEnd))
                        .as(frontEnd.getSimpleName() + " holds the literal " + fragment
                                + ", which is a line of the generated decode and belongs to the "
                                + "renderer; a front end that spells one is a second renderer "
                                + "whatever else it also calls")
                        .doesNotContain(fragment);
            }
        }
    }

    // Two rules, because they are not the same claim and only one of them was ever demonstrated. A
    // file-level rule is carried by every rendering there is, so changing it moves every golden in
    // the module at once and the demonstration is cheap. An encoding-level rule is carried only by
    // the components that use that encoding - changing readVarIntZigZag moves two goldens out of
    // nine - and it is the level at which the twelve-armed switch actually lives, so a renderer that
    // owned the header and left a front end to choose the reader would pass the first of these and
    // fail the second.
    @Test
    void aRenderingRuleTheRendererOwnsReachesBothPathsAtTheFileLevelAndAtTheEncodingLevel(
            @TempDir final Path work) throws Exception {
        final String annotationPath = annotationPathSource(work);
        final String schemaPath = generate().getFirst().source();

        for (final String rule : List.of("// Generated from ", "readVarIntZigZag")) {
            assertThat(classFileOf(CodecRenderer.class))
                    .as("the rule " + rule + " is the renderer's own text and this is where "
                            + "changing it would be one edit")
                    .contains(rule);
            assertThat(classFileOf(PacketProcessor.class))
                    .as("a front end that carried " + rule + " would be a second place the rule is "
                            + "decided")
                    .doesNotContain(rule);
            assertThat(classFileOf(SchemaCodeGenerator.class))
                    .as("and so would the other one")
                    .doesNotContain(rule);
            assertThat(annotationPath)
                    .as("what the annotation path emits carries " + rule + " without the processor "
                            + "having spelled it")
                    .contains(rule);
            assertThat(schemaPath)
                    .as("and so does what the schema path emits, which is what a rule added to the "
                            + "renderer reaching both paths means")
                    .contains(rule);
        }
    }

    // The header's second line is the one thing the two paths must not share. An annotated record is
    // a compilation input, so the next build does replace the file; a schema is not one, nothing in
    // this framework regenerates from it, and a developer told their edit would be overwritten would
    // keep the edit and lose it to whoever next runs the generator by hand.
    @Test
    void theHeaderLineSayingWhenAFileIsReplacedIsTrueOfThePathThatWroteIt(@TempDir final Path work)
            throws Exception {
        final String compilation = "// Edit that packet and recompile; what is written here is "
                + "replaced.";
        final String byHand = "// Edit the schema and run the generator again; what is written here "
                + "is replaced.";

        assertThat(annotationPathSource(work)).contains(compilation).doesNotContain(byHand);
        for (final SchemaCodeGenerator.GeneratedCodec codec : generate()) {
            assertThat(codec.source())
                    .as(codec.typeName() + " tells a developer that editing the packet and "
                            + "recompiling replaces this file, and for a schema-generated file that "
                            + "is false in both halves: editing the packet changes nothing here, and "
                            + "no compilation regenerates it")
                    .contains(byHand)
                    .doesNotContain(compilation);
        }
        assertThat(classFileOf(SchemaCodeGenerator.class))
                .as("which line a path gets is chosen by naming a constant, so neither front end "
                        + "holds a line of the header")
                .doesNotContain(byHand);
    }

    @Test
    void noRuntimeTypeIsImportedByASchemaGeneratedCodecThatAnAnnotationGeneratedOneDoesNot(
            @TempDir final Path work) throws Exception {
        final List<String> annotationPath = importsOf(annotationPathSource(work));

        assertThat(annotationPath)
                .as("the annotated reference packet has to reach the widest set of imports the "
                        + "renderer emits, or this comparison holds the schema path to a shorter "
                        + "list than the rule means")
                .hasSize(7);
        for (final SchemaCodeGenerator.GeneratedCodec codec : generate()) {
            assertThat(importsOf(codec.source()))
                    .as("a type imported by " + codec.typeName() + " and by nothing the annotation "
                            + "path emits would be a runtime type only the schema path uses, and "
                            + "the schema is a third way to declare a packet rather than a third "
                            + "set of things a decode depends on. What is compared is the import "
                            + "block and only that, so the claim discharged here is the narrow one: "
                            + "no framework type is imported by a schema-generated codec that an "
                            + "annotation-generated one does not import. Every other type either "
                            + "file names - the packet, and the enum an ENUM_ORDINAL component "
                            + "reads - is written fully qualified and never imported, and those are "
                            + "the developer's own types rather than a runtime this framework would "
                            + "be adding")
                    .isSubsetOf(annotationPath);
        }
    }

    @Test
    void aSchemaThatDeclaresNoPacketGeneratesNothing() {
        assertThat(SchemaCodeGenerator.generate(new Grammar.Schema(Grammar.Version.V1, List.of())))
                .isEmpty();
    }

    private static Codec<?> codecOf(final URLClassLoader loader, final String codec)
            throws Exception {
        return (Codec<?>) loader.loadClass(codec).getMethod("codec").invoke(null);
    }

    private static Object component(final Class<?> packetType, final Object read, final String name)
            throws Exception {
        final Method accessor = packetType.getMethod(name);
        return accessor.invoke(read);
    }

    private static Compilation compileGeneratedCodecs(final Path work, final Source... declarations)
            throws IOException {
        return compileGeneratedCodecs(work, SCHEMA, declarations);
    }

    private static Compilation compileGeneratedCodecs(final Path work, final String schema,
                                                      final Source... declarations)
            throws IOException {
        final Path sources = Files.createDirectories(work.resolve("sources/probe"));
        final List<Path> files = new ArrayList<>();
        for (final Source declaration : declarations) {
            files.add(Files.writeString(sources.resolve(declaration.fileName()),
                    declaration.text(), StandardCharsets.UTF_8));
        }
        for (final SchemaCodeGenerator.GeneratedCodec codec : generate(schema)) {
            files.add(Files.writeString(sources.resolve(codec.fileName()), codec.source(),
                    StandardCharsets.UTF_8));
        }
        return compileWithoutTheProcessor(work, files.toArray(Path[]::new));
    }

    private static List<SchemaCodeGenerator.GeneratedCodec> generate() throws IOException {
        return generate(SCHEMA);
    }

    private static List<SchemaCodeGenerator.GeneratedCodec> generate(final String schema)
            throws IOException {
        final Parser.Result result = Parser.parse(
                new ByteArrayInputStream(schema.getBytes(Grammar.ENCODING)), MAX_LINES,
                MAX_LINE_CHARACTERS);
        assertThat(result.problems())
                .as("the schema this file generates from has to parse, or every assertion below "
                        + "reports on a generator that was never given anything")
                .isEmpty();
        return SchemaCodeGenerator.generate(result.schema());
    }

    private static String annotationPathSource(final Path work) throws IOException {
        final Compilation compilation = compile(work, ANNOTATED);
        assertThat(compilation.errorMessages()).isEmpty();
        return Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8);
    }

    private static List<String> importsOf(final String source) {
        return source.lines().filter(line -> line.startsWith("import ")).toList();
    }

    private static String classFileOf(final Class<?> type) throws IOException {
        try (InputStream bytes = type.getResourceAsStream(type.getSimpleName() + ".class")) {
            assertThat(bytes)
                    .as("the compiled form of " + type.getName() + " is expected on the test "
                            + "classpath, because what one class reaches is written in it")
                    .isNotNull();
            return new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static String golden(final String codec) throws IOException {
        final String resource = "schema/" + codec + ".java.txt";
        try (InputStream text = SchemaCodeGeneratorTest.class.getResourceAsStream(resource)) {
            assertThat(text)
                    .as("the golden text for " + codec + " is committed at " + resource
                            + " beside this test and reaches it from the test classpath")
                    .isNotNull();
            final String golden = new String(text.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(golden)
                    .as("the golden text for " + codec + " carries a carriage return; the renderer "
                            + "never writes one, so this checkout translated the committed LF line "
                            + "endings to CRLF before this test could see them and every comparison "
                            + "would fail for that reason alone")
                    .doesNotContain("\r");
            return golden;
        }
    }

    private static List<String> goldenFileNames() throws IOException, URISyntaxException {
        final URL directory = SchemaCodeGeneratorTest.class.getResource("schema");
        assertThat(directory)
                .as("the schema/ directory beside this test is expected on the test classpath")
                .isNotNull();
        try (Stream<Path> files = Files.list(Path.of(directory.toURI()))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
