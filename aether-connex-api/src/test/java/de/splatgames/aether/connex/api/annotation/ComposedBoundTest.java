package de.splatgames.aether.connex.api.annotation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ComposedBoundTest {

    private static final String MISSING_ELEMENT = "compiler.err.annotation.missing.default.value";

    private static final String NO_SUCH_SYMBOL = "compiler.err.cant.resolve.location";

    private static final String CYCLIC_ELEMENT = "compiler.err.cyclic.annotation.element";

    @Test
    void aRepeatedStringFieldThatBoundsEachStringWithoutBoundingTheCountDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.Texts(maxBytes = 16) List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a field that bounds each string while letting a peer choose how many strings "
                        + "arrive has bounded nothing: the count multiplies the per-string cost")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error rather than any other "
                        + "compilation failure the probe happens to have")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'maxElements'"));
    }

    @Test
    void aRepeatedStringFieldThatBoundsTheCountWithoutBoundingEachStringDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.Texts(maxElements = 8) List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a field that bounds the count while letting a peer choose how long each "
                        + "string is has moved the unbounded read one level in rather than closed "
                        + "it")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'maxBytes'"));
    }

    @Test
    void aRepeatedByteArrayFieldThatBoundsEachArrayWithoutBoundingTheCountDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.ByteArrays(maxLength = 1024) List<byte[]> chunks) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a field that bounds each array while letting a peer choose how many arrays "
                        + "arrive has bounded nothing")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'maxElements'"));
    }

    @Test
    void aRepeatedByteArrayFieldThatBoundsTheCountWithoutBoundingEachArrayDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.ByteArrays(maxElements = 4) List<byte[]> chunks) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a field that bounds the count while letting a peer size each array has moved "
                        + "the unbounded allocation one level in rather than closed it")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'maxLength'"));
    }

    @Test
    void aRepeatedValueFieldThatNamesTheFormWithoutBoundingTheCountDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(@Element(of = Wire.Encoding.VAR_INT) List<Integer> entityIds) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("an element whose form costs a fixed number of bytes still costs that number "
                        + "once per element, so a count a peer chooses is an allocation a peer "
                        + "chooses")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'maxElements'"));
    }

    @Test
    void aRepeatedValueFieldThatBoundsTheCountWithoutNamingTheFormDoesNotCompile(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element(maxElements = 64) List<Integer> entityIds) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("the form is the element level's own mandatory statement, and inferring it "
                        + "from the element type would make the encoding a guess")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .hasSize(1)
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the level that was left out")
                .anyMatch(message -> message.contains("'of'"));
    }

    @Test
    void noEncodingConstantNamesALengthBearingReadSoARepeatedStringCannotSkipItsPerStringBound(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(@Element(maxElements = 8, of = Wire.Encoding.STRING) List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("Element#of is typed as Wire.Encoding, every constant of which names a read "
                        + "that takes no maximum, so the one arrangement that would repeat a "
                        + "length-bearing read with no per-element bound has no constant to name")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac refusing the constant rather than any other "
                        + "compilation failure the probe happens to have")
                .hasSize(1)
                .contains(NO_SUCH_SYMBOL);
        assertThat(compilation.errorMessages())
                .as("the error must name the constant that does not exist and the enum it was "
                        + "looked for in")
                .anyMatch(message -> message.contains("STRING") && message.contains("Encoding"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cyclicAnnotationForms")
    void anAnnotationTypeThatReachesItselfForADeeperCompositionDoesNotCompile(
            final String label, final String source, @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, source);

        assertThat(compilation.succeeded())
                .as("this is a language limit rather than this family stopping at one level by "
                        + "choice: an annotation type that reaches itself " + label + " does not "
                        + "compile, whichever of the three cyclic forms Java refuses is used")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own cyclic-element error, which is the language "
                        + "rule the documented boundary rests on")
                .hasSize(1)
                .contains(CYCLIC_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the element type that leads back to itself")
                .anyMatch(message -> message.contains("cyclic"));
    }

    private static Stream<Arguments> cyclicAnnotationForms() {
        return Stream.of(
                Arguments.of("directly", """
                        @interface Probe {

                            int maxElements();

                            Probe of();
                        }
                        """),
                Arguments.of("through an array of itself", """
                        @interface Probe {

                            int maxElements();

                            Probe[] of();
                        }
                        """),
                Arguments.of("through a second type that leads back", """
                        @interface Probe {

                            int maxElements();

                            Indirect of();
                        }

                        @interface Indirect {

                            Probe back();
                        }
                        """));
    }

    @Test
    void theSameDeclarationsCompileOnceEveryLevelStatesItsBound(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(
                        @Element.Texts(maxElements = 8, maxBytes = 16) List<String> names,
                        @Element(maxElements = 64, of = Wire.Encoding.VAR_INT) List<Integer> entityIds,
                        @Element.ByteArrays(maxElements = 4, maxLength = 1024) List<byte[]> signatures) {
                }
                """);

        assertThat(compilation.errorMessages())
                .as("the refusals above prove a mechanism only if the same probe, with every "
                        + "level's bound stated, is accepted")
                .isEmpty();
        assertThat(compilation.succeeded())
                .as("a declaration bounding both of its levels must compile")
                .isTrue();
    }

    // The declaration below is the counterexample the package documents rather than refuses: it is
    // a compiled probe of a claim about what this surface does not check, so it asserts a success
    // on purpose. It is reachable only because this family stops at one level of repetition by
    // choice - nothing in Java stopped a further type from being declared next to Element.Texts -
    // so the gap is this row's own rather than a language limit. It stays a success permanently:
    // this harness compiles with -proc:none and could not see a processor refuse it even once one
    // exists, and the assertion below names the test in aether-connex-apt that does.
    @Test
    void aRepeatedStringAnnotationOnANestedListLeavesTheInnerListsOwnCountUnstated(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.Texts(maxElements = 8, maxBytes = 16) List<List<String>> pages) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorElementTest#anElementTextsAnnotationOnAListOfListsIsRefused "
                        + "in aether-connex-apt, because a "
                        + "field one level deeper than this family reaches carries no annotation "
                        + "from this package at all: both maximums here are stated and neither of "
                        + "them is the inner list's own count")
                .isTrue();
    }

    // The three declarations below are the counterexamples Element's own javadoc names under
    // "range checking deferred to the processor": each states a maxElements the reachable VarInt
    // ceiling of 2097151 can never satisfy, or a non-positive maximum, and each compiles here
    // because an annotation element carries no numeric range and this harness runs -proc:none. Each
    // of the three names the test in aether-connex-apt that meets the same declaration with the
    // processor running - and the third of them is accepted there too, deliberately, because two
    // million elements is inside the ceiling and the range check is not a budget check.
    @Test
    void aMaxElementsPastTheReachableVarIntCeilingCompilesTodayAndIsRefusedByNothing(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(
                        @Element.Texts(maxElements = Integer.MAX_VALUE, maxBytes = Integer.MAX_VALUE)
                        List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("maxElements arrives as PacketBuffer#readVarInt(), which caps at 2097151, so a "
                        + "maximum above that ceiling is a check that can never fire; the refusal "
                        + "lives in "
                        + "PacketProcessorElementTest#aMaximumPastTheReachableVarIntCeilingIsRefused "
                        + "in aether-connex-apt")
                .isTrue();
    }

    @Test
    void aNegativeMaxElementsAndAZeroMaxBytesCompileTodayAndAreRefusedByNothing(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import java.util.List;

                record Probe(@Element.Texts(maxElements = -1, maxBytes = 0) List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("an annotation element carries no numeric range, so a negative count and a "
                        + "zero-byte string maximum both compile; the refusal of both lives in "
                        + "PacketProcessorElementTest#aNegativeCountMaximumAndAZeroByteMaximumAreBothRefused "
                        + "in aether-connex-apt")
                .isTrue();
    }

    @Test
    void aLargeMaxElementsOnAValueFieldCompilesTodayWithNoBoundOnWhatItAllocates(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(
                        @Element(maxElements = 2_000_000, of = Wire.Encoding.VAR_INT)
                        List<Integer> ids) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a maxElements of two million, paired with a one-byte-per-element read, lets a "
                        + "peer spend one frame under the largest allowed length to make a decode "
                        + "allocate a two-million-entry list; the processor accepts it too, and "
                        + "PacketProcessorElementTest#aMaxElementsInsideTheReachableCeilingIsAccepted "
                        + "in aether-connex-apt is where that is stated rather than assumed")
                .isTrue();
    }

    private record Compilation(boolean succeeded, List<Diagnostic<? extends JavaFileObject>> diagnostics) {

        private List<String> errorCodes() {
            return errors().map(Diagnostic::getCode).toList();
        }

        private List<String> errorMessages() {
            return errors().map(diagnostic -> diagnostic.getMessage(null)).toList();
        }

        private Stream<Diagnostic<? extends JavaFileObject>> errors() {
            return this.diagnostics.stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR);
        }
    }

    private static Compilation compile(final Path work, final String source)
            throws IOException, URISyntaxException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler)
                .as("this check needs a JDK, because the claim being checked is what javac does "
                        + "with the declaration rather than what a processor would do with it")
                .isNotNull();

        final Path probe = Files.writeString(work.resolve("Probe.java"), source, StandardCharsets.UTF_8);
        final Path output = Files.createDirectories(work.resolve("classes"));
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager files =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            // -proc:none is part of the claim rather than a convenience, and today it is a no-op:
            // implicit annotation processing has been off by default since JDK 23, and this test
            // classpath carries no processor service file for one to discover anyway. It becomes
            // load-bearing the moment aether-connex-apt reaches this classpath, and it stays here so
            // that arrival does not silently change what this test is proving.
            final List<String> options = List.of(
                    "-proc:none",
                    "-classpath", compiledAnnotations(),
                    "-d", output.toString());
            final boolean succeeded = compiler
                    .getTask(null, files, diagnostics, options, null, files.getJavaFileObjects(probe))
                    .call();
            return new Compilation(succeeded, diagnostics.getDiagnostics());
        }
    }

    private static String compiledAnnotations() throws URISyntaxException {
        return Path.of(Element.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }
}
