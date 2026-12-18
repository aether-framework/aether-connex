package de.splatgames.aether.connex.examples.roster;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.apt.idl.Grammar;
import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TheRosterCodecIsGeneratedFromItsSchemaTest {

    // The example's own ceilings on the file it reads: nine short lines, and the widest of them is
    // a comment well under two hundred characters. Both are required parameters of the parse.
    private static final int MAX_LINES = 64;

    private static final int MAX_LINE_CHARACTERS = 200;

    private static final String SCHEMA = "roster.connex";

    private static final String GOLDEN = "RosterEntryPacketCodec.java.txt";

    private static final String GENERATED_TYPE =
            "de.splatgames.aether.connex.examples.roster.RosterEntryPacketCodec";

    private static Parser.Result parsed;

    @BeforeAll
    static void parseTheSchemaThisExampleShips() throws IOException {
        try (InputStream source = resource(SCHEMA)) {
            parsed = Parser.parse(source, MAX_LINES, MAX_LINE_CHARACTERS);
        }
    }

    @Test
    void theSchemaThisExampleShipsIsAcceptedByTheParserWithoutAProblem() {
        assertThat(parsed.problems())
                .as("a schema a reader is invited to copy has to be one this repository's own "
                        + "parser accepts, and every assertion below reads what this parse produced")
                .isEmpty();
        assertThat(parsed.schema()).isNotNull();
    }

    @Test
    void theCodecGeneratedFromTheSchemaIsTheTextCommittedBesideIt() throws IOException {
        final List<SchemaCodeGenerator.GeneratedCodec> generated =
                SchemaCodeGenerator.generate(parsed.schema());

        assertThat(generated).hasSize(1);
        assertThat(generated.getFirst().packageName())
                .isEqualTo("de.splatgames.aether.connex.examples.roster");
        assertThat(generated.getFirst().typeName()).isEqualTo("RosterEntryPacketCodec");
        assertThat(generated.getFirst().source())
                .as("the committed golden is what this generator wrote for this schema, down to "
                        + "its line breaks and its trailing newline; a reader keeps a generated "
                        + "file and a diff against it is what tells them what a generator upgrade "
                        + "changed")
                .isEqualTo(golden());
    }

    @Test
    void theSchemaDeclaresComponentShapesTheHandWrittenPacketsBesideItDoNot() {
        assertThat(componentTypesOf(AcceptorBoundHelloPacket.class))
                .as("the hand-written example either side of this one carries a string and nothing "
                        + "else, which is what makes a second string packet here a duplicate")
                .containsExactly(String.class);
        assertThat(componentTypesOf(InitiatorBoundGreetingPacket.class))
                .containsExactly(String.class);

        assertThat(componentTypesOf(RosterEntryPacket.class))
                .containsExactly(int.class, List.class);
        assertThat(packet().components())
                .as("a variable-length integer and a bounded list of bounded strings are two "
                        + "component shapes the hand-written examples never declare, so the two "
                        + "declaration paths can be compared rather than only counted")
                .hasExactlyElementsOfTypes(Grammar.Component.Scalar.class,
                        Grammar.Component.RepeatedText.class);
    }

    @Test
    void theGeneratedCodecCompilesBesideTheHandWrittenPacketTheSchemaCannotDeclare(
            @TempDir final Path work) throws IOException {
        final Compilation compilation = compileTheGeneratedCodec(work);

        assertThat(compilation.errors())
                .as("a schema states a packet's wire form and never the record that carries it, so "
                        + "the two halves of this example agree component for component or javac "
                        + "refuses the generated file")
                .isEmpty();
        assertThat(compilation.succeeded())
                .as("javac's own verdict, not only the absence of a diagnostic at ERROR kind")
                .isTrue();
    }

    @Test
    void theGeneratedCodecReportsThePhaseAndTheDirectionTheSchemaStates(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compileTheGeneratedCodec(work);
        assertThat(compilation.errors()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = compilation.load()) {
            final Class<?> codec = loader.loadClass(GENERATED_TYPE);

            assertThat(codec.getMethod("phase").invoke(null)).isEqualTo(PhaseId.of("roster"));
            assertThat(codec.getMethod("direction").invoke(null))
                    .isEqualTo(PacketDirection.TO_ACCEPTOR);
        }
    }

    @Test
    void aRosterAnnouncingMoreRolesThanTheSchemaAllowsIsRefusedWithoutTheRolesBeingRead(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileTheGeneratedCodec(work);
        assertThat(compilation.errors()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = compilation.load()) {
            final Codec<?> codec = codecOf(loader);
            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                // Driven through the packet's own write, not hand-written bytes: this pins both
                // halves of the class javadoc's claim at once - the write does not enforce the
                // schema's count bound, and the generated read does.
                final RosterEntryPacket entry = new RosterEntryPacket(3,
                        List.of("scribe", "timekeeper", "chronicler", "herald", "envoy"));
                entry.write(buffer);

                assertThatThrownBy(() -> codec.decode(buffer))
                        .isInstanceOf(ProtocolViolationException.class)
                        .hasMessageContaining("accepts at most 4 elements")
                        .extracting(thrown -> ((ProtocolViolationException) thrown).code())
                        .isEqualTo(new DiagnosticCode(2007));

                final ByteBuf roleBytesOnly = Unpooled.buffer();
                try {
                    final PacketBuffer roleBuffer = PacketBuffer.wrapping(roleBytesOnly);
                    for (final String role : entry.roles()) {
                        roleBuffer.writeString(role);
                    }
                    assertThat(bytes.readableBytes())
                            .as("the announced count is refused after the seat and the count are "
                                    + "read, but before a single role is read, so every role written "
                                    + "after them is still on the wire")
                            .isEqualTo(roleBytesOnly.readableBytes());
                } finally {
                    roleBytesOnly.release();
                }
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void aRoleLongerThanTheSchemaAllowsIsRefusedWithoutAnythingBeingAllocated(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileTheGeneratedCodec(work);
        assertThat(compilation.errors()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = compilation.load()) {
            final Codec<?> codec = codecOf(loader);
            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                new RosterEntryPacket(3, List.of("a".repeat(40))).write(buffer);

                assertThatThrownBy(() -> codec.decode(buffer))
                        .isInstanceOf(ProtocolViolationException.class)
                        .hasMessage("AC2003 The peer declared a string of 40 bytes, and this read "
                                + "accepts 32 at most.")
                        .extracting(thrown -> ((ProtocolViolationException) thrown).code())
                        .isEqualTo(new DiagnosticCode(2003));
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void aRosterEntryBuiltFromAMutableListIsUnaffectedByLaterMutationOfThatList() {
        final List<String> roles = new ArrayList<>(List.of("scribe"));
        final RosterEntryPacket entry = new RosterEntryPacket(3, roles);
        roles.add("timekeeper");

        final ByteBuf bytes = Unpooled.buffer();
        try {
            entry.write(PacketBuffer.wrapping(bytes));

            final ByteBuf expectedBytes = Unpooled.buffer();
            try {
                new RosterEntryPacket(3, List.of("scribe")).write(PacketBuffer.wrapping(expectedBytes));

                assertThat(entry.roles())
                        .as("the record's own accessor already reflects the copy taken at "
                                + "construction time")
                        .containsExactly("scribe");
                assertThat(bytes.toString(StandardCharsets.UTF_8))
                        .as("what write puts on the wire matches the roles at construction time, "
                                + "not the list mutated afterward")
                        .isEqualTo(expectedBytes.toString(StandardCharsets.UTF_8));
            } finally {
                expectedBytes.release();
            }
        } finally {
            bytes.release();
        }
    }

    @Test
    void aNegativeSeatIsRefusedByTheCanonicalConstructor() {
        assertThatThrownBy(() -> new RosterEntryPacket(-1, List.of("scribe")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A seat spans 0 to 2097151 because it is written as a plain VarInt, "
                        + "but was -1.");
    }

    @Test
    void aSeatWiderThanAPlainVarIntCanEncodeIsRefusedByTheCanonicalConstructor() {
        assertThatThrownBy(() -> new RosterEntryPacket(2_097_152, List.of("scribe")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A seat spans 0 to 2097151 because it is written as a plain VarInt, "
                        + "but was 2097152.");
    }

    @Test
    void aRosterEntryDecodedByTheGeneratedCodecIsTheOneTheHandWrittenWritePutOnTheWire(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compileTheGeneratedCodec(work);
        assertThat(compilation.errors()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = compilation.load()) {
            final Codec<?> codec = codecOf(loader);
            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                final RosterEntryPacket entry =
                        new RosterEntryPacket(3, List.of("scribe", "timekeeper"));
                entry.write(buffer);

                final Object decoded = codec.decode(buffer);

                assertThat(decoded)
                        .as("a golden pins the text of a decode and says nothing about what it "
                                + "reads; this is the example's own write half read back by the "
                                + "generated codec, which is the claim the golden cannot make")
                        .isEqualTo(entry);
                assertThat(bytes.readableBytes())
                        .as("a decode that leaves bytes behind read a different number of them "
                                + "than the write above wrote")
                        .isZero();
            } finally {
                bytes.release();
            }
        }
    }

    private record Compilation(boolean succeeded, @NotNull List<String> errors, @NotNull Path classes) {

        URLClassLoader load() throws IOException {
            return new URLClassLoader(new URL[]{this.classes.toUri().toURL()},
                    Compilation.class.getClassLoader());
        }
    }

    private static Compilation compileTheGeneratedCodec(final Path work) throws IOException {
        final List<SchemaCodeGenerator.GeneratedCodec> generated =
                SchemaCodeGenerator.generate(parsed.schema());
        assertThat(generated)
                .as("one codec is expected for this schema's one packet; asserting the size before "
                        + "getFirst() turns an empty-generate mutation into a readable failure "
                        + "rather than a NoSuchElementException")
                .hasSize(1);
        final SchemaCodeGenerator.GeneratedCodec codec = generated.getFirst();
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler)
                .as("this check needs a JDK: a generated codec is proven by compiling it")
                .isNotNull();

        final Path sources = Files.createDirectories(
                work.resolve("sources").resolve(codec.packageName().replace('.', '/')));
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final Path file = Files.writeString(sources.resolve(codec.fileName()),
                codec.source(), StandardCharsets.UTF_8);
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final List<String> options = List.of(
                    "-proc:none",
                    "-encoding", "UTF-8",
                    "-classpath", System.getProperty("java.class.path"),
                    "-d", classes.toString());
            final boolean succeeded = compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(List.of(file))).call();
            return new Compilation(succeeded, diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                    .map(diagnostic -> diagnostic.getMessage(null))
                    .toList(), classes);
        }
    }

    private static Codec<?> codecOf(final URLClassLoader loader) throws Exception {
        return (Codec<?>) loader.loadClass(GENERATED_TYPE).getMethod("codec").invoke(null);
    }

    private static Grammar.Packet packet() {
        assertThat(parsed.schema()).isNotNull();
        assertThat(parsed.schema().packets()).hasSize(1);
        return parsed.schema().packets().getFirst();
    }

    private static List<Class<?>> componentTypesOf(final Class<?> record) {
        return Arrays.stream(record.getRecordComponents())
                .map(RecordComponent::getType)
                .toList();
    }

    private static String golden() throws IOException {
        try (InputStream text = resource(GOLDEN)) {
            final String golden = new String(text.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(golden)
                    .as("the golden carries a carriage return, so this checkout translated the "
                            + "committed line endings and the comparison would fail for that "
                            + "reason alone rather than for a generator that changed")
                    .doesNotContain("\r");
            return golden;
        }
    }

    private static InputStream resource(final String name) {
        final InputStream stream =
                TheRosterCodecIsGeneratedFromItsSchemaTest.class.getResourceAsStream(name);
        assertThat(stream)
                .as(name + " is expected beside this test on the classpath")
                .isNotNull();
        return stream;
    }
}
