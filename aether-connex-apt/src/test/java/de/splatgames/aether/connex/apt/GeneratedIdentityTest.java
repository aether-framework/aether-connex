package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compileWithoutTheProcessor;
import static de.splatgames.aether.connex.apt.ProcessorHarness.generatedFileNames;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

// The reference text is committed as .txt rather than as .java because generated source cannot pass
// this repository's own Checkstyle configuration: every generated decode names its parameter
// $buffer, which ParameterName refuses for every packet there is. So what is compared here is a
// snapshot of the generator's rendering, not a codec anybody wrote by hand - no hand-written codec
// in this repository has the generated shape, and the two that exist do not even share one with each
// other.
class GeneratedIdentityTest {

    private static final Source SCALARS = packet("Scalars", """
            @Wire.Text(maxBytes = 16) String username,
                    @Wire(Wire.Encoding.VAR_INT) int protocolVersion,
                    @Wire.Bytes(maxLength = 8) byte[] token,
                    @Wire(Wire.Encoding.BOOLEAN) boolean compressed,
                    @Wire(Wire.Encoding.ENUM_ORDINAL) java.time.DayOfWeek day""", "");

    private static final Source REPEATED = packet("Repeated", """
            @Wire.Text(maxBytes = 16) String username,
                    @Element.Texts(maxElements = 4, maxBytes = 8) List<String> tags,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids""", "");

    // One component per Wire.Encoding constant, in the order the enumeration declares them. Eight of
    // the twelve reached no test source of this module at all before this packet existed - the
    // reader each of them renders is a switch arm, and an arm nothing renders can be transposed with
    // its neighbor, dropped or misspelled while every other golden here stays green.
    private static final Source ENCODINGS = packet("Encodings", """
            @Wire(Wire.Encoding.BOOLEAN) boolean flag,
                    @Wire(Wire.Encoding.BYTE) byte octet,
                    @Wire(Wire.Encoding.SHORT) short small,
                    @Wire(Wire.Encoding.INT) int fixedInt,
                    @Wire(Wire.Encoding.LONG) long fixedLong,
                    @Wire(Wire.Encoding.FLOAT) float single,
                    @Wire(Wire.Encoding.DOUBLE) double precise,
                    @Wire(Wire.Encoding.VAR_INT) int compactInt,
                    @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int signedInt,
                    @Wire(Wire.Encoding.VAR_LONG) long compactLong,
                    @Wire(Wire.Encoding.VAR_LONG_ZIG_ZAG) long signedLong,
                    @Wire(Wire.Encoding.ENUM_ORDINAL) java.time.DayOfWeek day""", "");

    // The same twelve encodings in the element position, which renders the same reader through a
    // second call site and pins one further thing the scalar packet cannot: the element type each
    // encoding's repetition is declared with, since a list element is the boxed form of what the
    // read produces and never the primitive.
    private static final Source REPEATED_ENCODINGS = packet("RepeatedEncodings", """
            @Element(maxElements = 4, of = Wire.Encoding.BOOLEAN) List<Boolean> flags,
                    @Element(maxElements = 4, of = Wire.Encoding.BYTE) List<Byte> octets,
                    @Element(maxElements = 4, of = Wire.Encoding.SHORT) List<Short> smalls,
                    @Element(maxElements = 4, of = Wire.Encoding.INT) List<Integer> fixedInts,
                    @Element(maxElements = 4, of = Wire.Encoding.LONG) List<Long> fixedLongs,
                    @Element(maxElements = 4, of = Wire.Encoding.FLOAT) List<Float> singles,
                    @Element(maxElements = 4, of = Wire.Encoding.DOUBLE) List<Double> precise,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> compactInts,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT_ZIG_ZAG) List<Integer> signedInts,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_LONG) List<Long> compactLongs,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_LONG_ZIG_ZAG) List<Long> signedLongs,
                    @Element(maxElements = 4, of = Wire.Encoding.ENUM_ORDINAL) List<java.time.DayOfWeek> days""",
            "");

    // Scalar components and repeated components in one packet. RepeatedCodec.java.txt already
    // renders a scalar read beside loop-based reads in one file (the scalar at :32, the loop bodies
    // at :39 and :48), so that coexistence is not what this packet's golden adds. What only ProbeCodec
    // renders is the six-argument constructor call at the end of decode: SCALARS reaches five
    // components and REPEATED reaches three, and neither reaches six. Declared with its own
    // components rather than PacketProcessorGenerationTest.COMPONENTS: that file pairs its
    // declaration with a WRITE_BODY this comparison has no use for, so reusing the declaration read
    // as sharing more between the two files than there actually was.
    private static final Source PROBE = packet("Probe", """
            @Wire.Text(maxBytes = 16) String username,
                    @Wire(Wire.Encoding.VAR_INT) int protocolVersion,
                    @Wire.Bytes(maxLength = 8) byte[] token,
                    @Wire(Wire.Encoding.BOOLEAN) boolean compressed,
                    @Element.Texts(maxElements = 4, maxBytes = 8) List<String> tags,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids""", "");

    // The name, the package and the packet it is generated from are the one place a reference
    // packet is declared. The compilation, the comparison loop, the generated-file-name guard and
    // the orphaned-golden guard below all read this list rather than repeating it, so a codec
    // present in one and absent from another is a compile error here, not a silently uncompared
    // golden, and a packet in the list that nothing compiles cannot happen at all.
    private record ReferenceCodec(String name, String packageName, Source packet) {

        String generatedFileName() {
            return this.name() + ".java";
        }

        String goldenFileName() {
            return this.name() + ".java.txt";
        }
    }

    // Every entry carries its own Source, declared where it is used, other than SCALARS, REPEATED
    // and PROBE above, which this file also reads elsewhere (REPEATED in
    // aRenderingChangeTheGoldenTextDoesNotCarryFailsTheComparison). A reference packet nothing else
    // needs is written here rather than as a field of its own, so adding one is one entry in this
    // list plus the golden text it is compared against - not a field above it as well.
    private static final List<ReferenceCodec> REFERENCE_CODECS = List.of(
            new ReferenceCodec("ScalarsCodec", ProcessorHarness.PROBE_PACKAGE, SCALARS),
            new ReferenceCodec("RepeatedCodec", ProcessorHarness.PROBE_PACKAGE, REPEATED),
            new ReferenceCodec("ProbeCodec", ProcessorHarness.PROBE_PACKAGE, PROBE),
            new ReferenceCodec("EncodingsCodec", ProcessorHarness.PROBE_PACKAGE, ENCODINGS),
            new ReferenceCodec("RepeatedEncodingsCodec", ProcessorHarness.PROBE_PACKAGE,
                    REPEATED_ENCODINGS),
            new ReferenceCodec("Outer_InnerCodec", ProcessorHarness.PROBE_PACKAGE, new Source("Outer.java", """
                    package probe;

                    import de.splatgames.aether.connex.api.annotation.PacketType;
                    import de.splatgames.aether.connex.api.annotation.Wire;
                    import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                    import de.splatgames.aether.connex.api.packet.Packet;
                    import de.splatgames.aether.connex.api.packet.PacketListener;
                    import de.splatgames.aether.connex.api.protocol.PacketDirection;

                    public final class Outer {

                        private Outer() {
                        }

                        @PacketType(phase = "play", direction = PacketDirection.TO_INITIATOR)
                        public record Inner(@Wire.Text(maxBytes = 24) String label)
                                implements Packet<Outer.Inner.Listener> {

                            public interface Listener extends PacketListener {
                            }

                            @Override
                            public void write(final PacketBuffer buffer) {
                            }

                            @Override
                            public void handle(final Listener listener) {
                            }
                        }
                    }
                    """)),
            // A TYPE_USE annotation written on a repeated component's declared List. The local the
            // decode declares for it is built from java.util.List and the element type the encoding
            // produces, so the annotation drops, and this golden is where that is a decision rather
            // than an accident: an annotation on a local a generator declared says nothing to
            // anybody, and a schema-declared packet cannot carry one at all, so keeping it would be
            // a rendering only one of the two declaration paths could ever reach.
            new ReferenceCodec("AnnotatedCodec", ProcessorHarness.PROBE_PACKAGE,
                    new Source("Annotated.java", """
                    package probe;

                    import de.splatgames.aether.connex.api.annotation.Element;
                    import de.splatgames.aether.connex.api.annotation.PacketType;
                    import de.splatgames.aether.connex.api.annotation.Wire;
                    import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                    import de.splatgames.aether.connex.api.packet.Packet;
                    import de.splatgames.aether.connex.api.packet.PacketListener;
                    import de.splatgames.aether.connex.api.protocol.PacketDirection;
                    import java.util.List;
                    import org.jetbrains.annotations.NotNull;

                    @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                    public record Annotated(@Wire.Text(maxBytes = 16) String username,
                            @Element(maxElements = 4, of = Wire.Encoding.VAR_INT)
                            @NotNull List<Integer> ids) implements Packet<Annotated.Listener> {

                        public interface Listener extends PacketListener {
                        }

                        @Override
                        public void write(final PacketBuffer buffer) {
                        }

                        @Override
                        public void handle(final Listener listener) {
                        }
                    }
                    """)),
            // A phase name carrying the two characters PhaseId.of accepts and a Java string literal
            // does not: without the renderer escaping them, PhaseId.of("log"in\\out") is what the
            // generated file would say, and it would not compile. Nothing else in this module uses
            // either character, so this packet is the only thing between that escaping and a rewrite
            // that drops it.
            new ReferenceCodec("QuotedCodec", ProcessorHarness.PROBE_PACKAGE,
                    new Source("Quoted.java", """
                    package probe;

                    import de.splatgames.aether.connex.api.annotation.PacketType;
                    import de.splatgames.aether.connex.api.annotation.Wire;
                    import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                    import de.splatgames.aether.connex.api.packet.Packet;
                    import de.splatgames.aether.connex.api.packet.PacketListener;
                    import de.splatgames.aether.connex.api.protocol.PacketDirection;

                    @PacketType(phase = "log\\"in\\\\out", direction = PacketDirection.TO_ACCEPTOR)
                    public record Quoted(@Wire.Text(maxBytes = 8) String label)
                            implements Packet<Quoted.Listener> {

                        public interface Listener extends PacketListener {
                        }

                        @Override
                        public void write(final PacketBuffer buffer) {
                        }

                        @Override
                        public void handle(final Listener listener) {
                        }
                    }
                    """)),
            new ReferenceCodec("BareCodec", "", new Source("Bare.java", """
                    import de.splatgames.aether.connex.api.annotation.PacketType;
                    import de.splatgames.aether.connex.api.annotation.Wire;
                    import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                    import de.splatgames.aether.connex.api.packet.Packet;
                    import de.splatgames.aether.connex.api.packet.PacketListener;
                    import de.splatgames.aether.connex.api.protocol.PacketDirection;

                    @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                    public record Bare(@Wire.Text(maxBytes = 8) String label)
                            implements Packet<Bare.Listener> {

                        public interface Listener extends PacketListener {
                        }

                        @Override
                        public void write(final PacketBuffer buffer) {
                        }

                        @Override
                        public void handle(final Listener listener) {
                        }
                    }
                    """)));

    private static final String PHASE_MEMBER = String.join("\n",
            "    public static PhaseId phase() {",
            "        return PhaseId.of(\"login\");",
            "    }");

    private static final String DIRECTION_MEMBER = String.join("\n",
            "    public static PacketDirection direction() {",
            "        return PacketDirection.TO_ACCEPTOR;",
            "    }");

    private static final List<Mutation> RENDERING_CHANGES = List.of(
            new Mutation("names the decode parameter something else", "$buffer", "buffer"),
            new Mutation("stops saying the file is replaced on the next build",
                    "// Edit that packet and recompile; what is written here is replaced.\n", ""),
            new Mutation("spells a repeated component's byte limit from the wrong annotation",
                    "$buffer.readString(8)", "$buffer.readString(16)"),
            new Mutation("emits the phase and the direction in the other order",
                    PHASE_MEMBER + "\n\n" + DIRECTION_MEMBER,
                    DIRECTION_MEMBER + "\n\n" + PHASE_MEMBER));

    private record Mutation(String description, String from, String to) {

        String applyTo(final String golden) {
            return golden.replace(this.from, this.to);
        }
    }

    @Test
    void everyReferencePacketRendersTheGoldenTextThatHoldsRenderingStableNotIdentityWithHandWrittenCode(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                REFERENCE_CODECS.stream().map(ReferenceCodec::packet).toArray(Source[]::new));
        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();

        assertThat(generatedFileNames(compilation.generatedSources()))
                .as("a reference packet the processor silently declined to describe would leave a "
                        + "golden nobody compares, and this comparison would pass on the rest; the "
                        + "expected names are read from REFERENCE_CODECS rather than repeated here, "
                        + "so this guard and the comparison loop below cannot drift apart")
                .containsExactlyInAnyOrderElementsOf(
                        REFERENCE_CODECS.stream().map(ReferenceCodec::generatedFileName).toList());

        assertThat(goldenFileNamesUnderRendering())
                .as("a golden file committed under rendering/ that REFERENCE_CODECS does not name "
                        + "would sit there unread by any comparison, and this guard reads that "
                        + "directory from the test classpath, i.e. target/test-classes, not from "
                        + "src/test/resources directly - Maven's resource copy adds a new golden but "
                        + "never removes one that disappeared from source, so a name listed as "
                        + "unexpected below can also mean a golden you already deleted or renamed is "
                        + "still sitting in target from an earlier build; run mvn clean, or delete "
                        + "the stale file under target/test-classes yourself, before trusting this "
                        + "failure to mean the repository still has an orphan")
                .containsExactlyInAnyOrderElementsOf(
                        REFERENCE_CODECS.stream().map(ReferenceCodec::goldenFileName).toList());

        for (final ReferenceCodec codec : REFERENCE_CODECS) {
            assertThat(rendered(compilation, codec))
                    .as("the rendering of " + codec.name() + " down to its line breaks and its "
                            + "trailing newline, because a reader keeps a generated file and a diff "
                            + "against it is what tells them what a processor upgrade changed")
                    .isEqualTo(golden(codec.name()));
        }
    }

    @Test
    void aRenderingChangeTheGoldenTextDoesNotCarryFailsTheComparison(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, REPEATED);
        assertThat(compilation.errorMessages()).isEmpty();

        final String rendered = rendered(compilation, ProcessorHarness.PROBE_PACKAGE, "RepeatedCodec");
        final String golden = golden("RepeatedCodec");

        assertThat(rendered)
                .as("this anchors the test: the unmutated rendering must equal the unmutated golden "
                        + "first, or every isNotEqualTo below passes because the two already differ, "
                        + "not because a mutation was refused")
                .isEqualTo(golden);

        for (final Mutation change : RENDERING_CHANGES) {
            assertThat(rendered)
                    .as("a generator that " + change.description() + " renders text this comparison "
                            + "must refuse; a change the golden does not carry leaves the two equal "
                            + "and this assertion is what says so")
                    .isNotEqualTo(change.applyTo(golden));
        }
    }

    // The golden above pins the escaped text; this pins that the escaping is load-bearing. A phase
    // name is a Java string literal in the file the renderer writes, so the one path from a phase a
    // PhaseId accepts to a file javac refuses runs through the quotation mark and the backslash, and
    // nothing else in this module uses either character.
    @Test
    void aPhaseCarryingAQuotationMarkAndABackslashSurvivesIntoAFileThatCompilesAndReadsItBack(
            @TempDir final Path work) throws Exception {
        final Compilation first = compile(work, referenceCodec("QuotedCodec").packet());
        assertThat(first.errorMessages()).isEmpty();

        final Compilation second = compileWithoutTheProcessor(work,
                work.resolve("sources").resolve("Quoted.java"), first.generatedFile("QuotedCodec"));

        assertThat(second.errorMessages())
                .as("a renderer that wrote the phase into the file unescaped would end the string "
                        + "literal at the quotation mark, and javac would refuse the file the "
                        + "processor had just emitted")
                .isEmpty();
        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{second.classes().toUri().toURL()}, getClass().getClassLoader())) {
            assertThat(loader.loadClass("probe.QuotedCodec").getMethod("phase").invoke(null))
                    .as("escaping that compiles but changes the name would register the packet in a "
                            + "phase the declaration never named")
                    .isEqualTo(PhaseId.of("log\"in\\out"));
        }
    }

    private static ReferenceCodec referenceCodec(final String name) {
        return REFERENCE_CODECS.stream().filter(codec -> codec.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(name + " is not a reference codec."));
    }

    private static String rendered(final Compilation compilation, final ReferenceCodec codec)
            throws IOException {
        return rendered(compilation, codec.packageName(), codec.name());
    }

    private static String rendered(final Compilation compilation, final String packageName,
                                   final String codec) throws IOException {
        return Files.readString(compilation.generatedFile(packageName, codec), StandardCharsets.UTF_8);
    }

    private static String golden(final String codec) throws IOException {
        final String resource = "rendering/" + codec + ".java.txt";
        try (InputStream text = GeneratedIdentityTest.class.getResourceAsStream(resource)) {
            assertThat(text)
                    .as("the golden text for " + codec + " is committed at " + resource
                            + " beside this test and reaches it from the test classpath")
                    .isNotNull();
            final String golden = new String(text.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(golden)
                    .as("the golden text for " + codec + " carries a carriage return; render() never "
                            + "writes one, so this checkout translated the committed LF line endings "
                            + "to CRLF before this test could see them - most likely core.autocrlf on "
                            + "a Windows checkout - and every comparison below would fail for that "
                            + "reason alone, not because the rendering changed")
                    .doesNotContain("\r");
            return golden;
        }
    }

    private static List<String> goldenFileNamesUnderRendering() throws IOException, URISyntaxException {
        final URL directory = GeneratedIdentityTest.class.getResource("rendering");
        assertThat(directory)
                .as("the rendering/ directory beside this test is expected on the test classpath")
                .isNotNull();
        try (Stream<Path> files = Files.list(Path.of(directory.toURI()))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
