package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import de.splatgames.aether.connex.PipelineSlots;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.util.concurrent.EventExecutorGroup;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

class PipelineInstallTest {

    private static final String FIXTURES = "de.splatgames.aether.connex.architecture.fixtures.pipeline";

    // Read off the class rather than written down here, so that renaming a slot constant moves this
    // check with it and adding one puts the new name under the same rule as the others.
    private static final List<Pattern> SLOT_CONSTANT_REFERENCES = slotConstantReferences();

    // Every ChannelPipeline method that puts a handler somewhere and takes a name for it. remove and
    // get are absent on purpose: neither installs anything, so neither can leave a handler sitting
    // under a name no constant addresses.
    private static final Pattern PIPELINE_INSTALL = Pattern.compile(
            "\\.\\s*(addFirst|addLast|addBefore|addAfter|replace)\\s*\\(");

    private static final Set<String> INSTALL_VERBS =
            Set.of("addFirst", "addLast", "addBefore", "addAfter", "replace");

    // What a pipeline is reached through when it is not held in a variable at all:
    // channel.pipeline().addLast(...), connection.pipeline().addLast(...).
    private static final String PIPELINE_ACCESSOR = "pipeline";

    // The name a call is accepted under, whether that call sits at the end of a chain
    // (c.getPipeline().addLast(...)) or is assigned into a variable first (see PIPELINE_INFERRED
    // below). Any identifier ending in "pipeline", case-insensitively, is accepted here exactly as the
    // plain-name branch of aPipelineSitsBefore already accepts one - pipeline(), getPipeline(),
    // connexPipeline(), channelPipeline() alike - because a framework accessor is free to spell its
    // own name however it likes and a receiver check that only recognized the bare word "pipeline"
    // was an arbitrary narrower rule than the one already applied three lines away. The suffix match
    // is deliberately over-inclusive rather than exact, for the same reason the plain-name branch
    // already was: see the tests around theScanTakesADequeFieldNamedPipelineForAnInstallDeliberately
    // for the trade this makes and why it is accepted rather than narrowed.
    private static final String PIPELINE_ACCESSOR_NAME =
            "(?:[A-Za-z_$][A-Za-z0-9_$]*)?(?i:" + PIPELINE_ACCESSOR + ")";

    // Names a file declares as a pipeline. The first is a declaration or a parameter written with the
    // type, allowing an array or varargs spelling of it ("ChannelPipeline[] all",
    // "ChannelPipeline... all"); the second is the shape a file that imports nothing from Netty
    // writes, which is what a framework accessor returning a pipeline will produce -
    // var pipeline = connection.pipeline(). The second no longer requires the "var" keyword or the
    // bare word "pipeline": a locally, framework-typed variable assigned from any *Pipeline()-shaped
    // call is the same shape with the type spelled out instead of inferred, and the accessor's own
    // name may end in "pipeline" without being spelled that way exactly. "(?!=)" keeps a "==" or "!="
    // comparison from being misread as an assignment; nothing else here is a substitute for parsing,
    // so a chain of assignments this file cannot otherwise tie to a pipeline is still missed.
    private static final Pattern PIPELINE_DECLARATION = Pattern.compile(
            "\\bChannelPipeline(?:\\[\\s*]|\\.\\.\\.)?\\s+([A-Za-z_$][A-Za-z0-9_$]*)");
    private static final Pattern PIPELINE_INFERRED = Pattern.compile(
            "\\b([A-Za-z_$][A-Za-z0-9_$]*)\\s*=(?!=)\\s*[^;]*?\\.\\s*" + PIPELINE_ACCESSOR_NAME + "\\s*\\(\\s*\\)");

    // The package the file gate used to key on. It is read by one test now, which is the test that
    // proves the gate no longer needs it: a file can write five installs and never spell this
    // string, and PipelineSlots.java is that file today.
    private static final String NETTY_CHANNEL_PACKAGE = "io.netty.channel";

    // USER_HANDLER is a valid slot constant as far as namesASlotConstant is concerned - a caller is
    // meant to address it - but this framework's own main sources are never that caller, so an
    // install naming it is checked separately from "is this a constant at all".
    private static final Pattern USER_HANDLER_REFERENCE = Pattern.compile("\\bUSER_HANDLER\\b");

    // Install text already written in the framework's own main sources: one line in FrameDecoder's
    // javadoc, two in FrameEncoder's, five in PipelineSlots'. Every one of them sits inside a
    // documentation example, so the number of installs the census actually judges - counted after
    // comments are masked - is zero today, and an exact assertion on that number would be a line the
    // first real install has to edit. This floor is counted before masking instead, because what it
    // has to prove is that the file gate and the install pattern reach install text at all, and
    // nothing more than that: it says nothing about whether an install is correctly masked out of a
    // comment or a literal once found, because the count and the violations it is a floor for are read
    // from two different sources - "written" below is counted on the raw file text, "violations" is
    // counted after withLiteralsAndCommentsMasked runs. A regression that masks too much - erasing a
    // real install along with the comment around it - would leave this floor exactly where it is today
    // while violations stayed empty, which is the state this floor's own message could be misread as
    // ruling out. It does not: masking correctness is proven separately, per shape, by
    // theScanIgnoresAnInstallWrittenInsideADocumentationExample,
    // theScanIgnoresAnInstallWrittenInsideALineComment and
    // theScanSeesAnInstallAfterALiteralHoldingWhatLooksLikeACommentOpener. A floor asserted on the
    // masked-source count instead would prove nothing more: it is legitimately zero today because
    // every one of these eight installs sits inside a comment, so an over-broad mask and a correct one
    // report the same zero, and a number that cannot tell the two apart is not the number to gate on.
    private static final int INSTALLS_ALREADY_WRITTEN_IN_MAIN_SOURCES = 8;

    private static final int NO_NAME = -1;

    // The rule stops at ChannelPipeline. AbstractBootstrap#handler and ServerBootstrap#childHandler
    // also install under a name Netty generates and Netty publishes no named form of either, so a
    // bootstrap-level initializer is left to review rather than pretended to be covered here.
    static final ArchRule INSTALL_ALWAYS_NAMES_ITS_SLOT = noClasses()
            .should().callMethod(ChannelPipeline.class, "addLast", ChannelHandler[].class)
            .orShould().callMethod(ChannelPipeline.class, "addFirst", ChannelHandler[].class)
            .orShould().callMethod(ChannelPipeline.class, "addLast", EventExecutorGroup.class, ChannelHandler[].class)
            .orShould().callMethod(ChannelPipeline.class, "addFirst", EventExecutorGroup.class, ChannelHandler[].class)
            .because("a handler under a name Netty generated cannot be addressed by anything that "
                    + "comes later, so every handler this framework installs sits at a constant on "
                    + "de.splatgames.aether.connex.PipelineSlots");

    @Test
    void noProductionClassInstallsAHandlerUnderANameNettyGenerates() {
        final JavaClasses production = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex");

        assertThat(production)
                .as("must have imported the framework's own production classes")
                .isNotEmpty();

        final EvaluationResult result = INSTALL_ALWAYS_NAMES_ITS_SLOT.evaluate(production);

        assertThat(result.getFailureReport().getDetails())
                .as("every install goes through an overload that takes a slot name")
                .isEmpty();
    }

    @Test
    void theRuleReportsAnInstallThroughAddLastWithNoExecutorAndNoName() {
        assertThat(evaluateRuleAgainstFixtures().getFailureReport().toString())
                .as("addLast(ChannelHandler...) is the first clause the rule names")
                .contains("pipeline.AnonymousInstallFixture.install(");
    }

    @Test
    void theRuleReportsAnInstallThroughAddFirstWithNoExecutorAndNoName() {
        assertThat(evaluateRuleAgainstFixtures().getFailureReport().toString())
                .as("addFirst(ChannelHandler...) is the second clause the rule names; renaming its "
                        + "method string in the rule would otherwise leave this fixture unreported "
                        + "and every test in this suite green")
                .contains("pipeline.AddFirstAnonymousInstallFixture.install(");
    }

    @Test
    void theRuleReportsAnInstallThroughAddLastWithAnExecutorAndNoName() {
        assertThat(evaluateRuleAgainstFixtures().getFailureReport().toString())
                .as("addLast(EventExecutorGroup, ChannelHandler...) is the third clause the rule "
                        + "names; nothing else in this suite calls that overload at all")
                .contains("pipeline.ExecutorAddLastAnonymousInstallFixture.install(");
    }

    @Test
    void theRuleReportsAnInstallThroughAddFirstWithAnExecutorAndNoName() {
        assertThat(evaluateRuleAgainstFixtures().getFailureReport().toString())
                .as("addFirst(EventExecutorGroup, ChannelHandler...) is the fourth and last clause "
                        + "the rule names")
                .contains("pipeline.ExecutorAddFirstAnonymousInstallFixture.install(");
    }

    private static EvaluationResult evaluateRuleAgainstFixtures() {
        final JavaClasses fixture = new ClassFileImporter().importPackages(FIXTURES);

        final EvaluationResult result = INSTALL_ALWAYS_NAMES_ITS_SLOT.allowEmptyShould(true).evaluate(fixture);

        assertThat(result.hasViolation())
                .as("the fixtures package exists precisely to violate INSTALL_ALWAYS_NAMES_ITS_SLOT")
                .isTrue();
        return result;
    }

    @Test
    void everyPipelineInstallInMainSourcesNamesItsSlotWithAPipelineSlotsConstant() throws IOException {
        final List<Path> scanned = new ArrayList<>();
        final List<String> written = new ArrayList<>();
        final List<String> violations = new ArrayList<>();

        forEachMainSource(RepositoryRoot.path(), file -> {
            scanned.add(file);
            final String source = readFile(file);
            final List<InstallSite> installs = installSitesIn(source);
            if (installs.isEmpty()) {
                return;
            }
            for (final InstallSite site : installs) {
                written.add(file.getFileName() + ":" + lineOf(source, site.start()) + " " + site.verb());
            }
            violations.addAll(unnamedInstallsIn(file.getFileName().toString(), source));
            violations.addAll(installsIntoTheReservedUserSlot(file.getFileName().toString(), source));
        });

        assertThat(scanned).as("must have scanned at least one main source file").isNotEmpty();
        assertThat(written)
                .as("proves the file gate and the install pattern reach real install text on the raw "
                        + "file - a gate that opens nothing, or a pattern that recognizes nothing once "
                        + "a file is open, leaves this census reporting on an empty set while it stays "
                        + "green. It proves nothing about whether that text is then correctly masked "
                        + "out where it sits inside a comment or a literal; see the comment on "
                        + "INSTALLS_ALREADY_WRITTEN_IN_MAIN_SOURCES for what proves that instead")
                .hasSizeGreaterThanOrEqualTo(INSTALLS_ALREADY_WRITTEN_IN_MAIN_SOURCES);
        assertThat(violations)
                .as("a handler is installed at a constant on de.splatgames.aether.connex.PipelineSlots, "
                        + "never at a name Netty generates, never at a literal - a literal name is a "
                        + "user's to choose and no main source of this framework is a user - and never "
                        + "at PipelineSlots.USER_HANDLER, which is the one constant this framework must "
                        + "never write into")
                .isEmpty();
    }

    @Test
    void theScanOpensTheFramingSourcesItUsedToOpenForTheirNettyImportAlone() throws IOException {
        assertThat(mainSourcesWritingAnInstall())
                .contains("FrameDecoder.java", "FrameEncoder.java");
    }

    @Test
    void theScanOpensAMainSourceThatWritesAnInstallAndNamesNoNettyChannelTypeAtAll() throws IOException {
        final List<String> opened = new ArrayList<>();

        forEachMainSource(RepositoryRoot.path(), file -> {
            final String source = readFile(file);
            if (!installSitesIn(source).isEmpty() && !source.contains(NETTY_CHANNEL_PACKAGE)) {
                opened.add(file.getFileName().toString());
            }
        });

        assertThat(opened)
                .as("the gate this replaced opened a file only when its raw text spelled "
                        + NETTY_CHANNEL_PACKAGE + " contiguously, and PipelineSlots.java writes five "
                        + "installs while naming no Netty type at all - the same shape as a pipeline "
                        + "reached through a framework accessor in a file importing nothing from Netty")
                .contains("PipelineSlots.java");
    }

    private static List<String> mainSourcesWritingAnInstall() throws IOException {
        final List<String> opened = new ArrayList<>();
        forEachMainSource(RepositoryRoot.path(), file -> {
            if (!installSitesIn(readFile(file)).isEmpty()) {
                opened.add(file.getFileName().toString());
            }
        });
        return opened;
    }

    @Test
    void theScanReportsAnInstallThatPassesNoNameAtAll() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addLast(new FrameDecoder(16));")))
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanReportsAnInstallThatPassesNoArgumentAtAll() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addLast();")))
                .as("the varargs overload accepts an empty argument list, and an empty list carries "
                        + "no name at any index")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanReportsASlotNamedByAStringLiteral() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addLast(\"framing\", new FrameDecoder(16));")))
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanReportsALiteralNameSittingBesideAConstantOne() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addBefore(PipelineSlots.FRAME_DECODER, \"mine\", handler);")))
                .hasSize(1);
    }

    @Test
    void theScanAcceptsASlotNamedByAPipelineSlotsConstant() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(16));")))
                .isEmpty();
    }

    @Test
    void theScanAcceptsASlotNamedByAStaticallyImportedConstant() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;

                import static de.splatgames.aether.connex.PipelineSlots.FRAME_DECODER;

                class Example {
                    void install() {
                        pipeline.addLast(FRAME_DECODER, new FrameDecoder(16));
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source)).isEmpty();
    }

    // A bare reference is only PipelineSlots.FRAME_DECODER's own value when the file actually
    // statically imports it. Nothing about the text "FRAME_DECODER" ties it to that constant on its
    // own - a class is free to declare a field of its own under the same name - and accepting the bare
    // spelling regardless of the file's imports is the substring defect this unit closed one level up,
    // reappearing one level down: a name matching the pattern is treated as the constant no matter
    // what it actually resolves to.
    @Test
    void theScanRejectsABareNameThatIsNotStaticallyImportedEvenWhenAConstantOfTheSameNameExistsElsewhere() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;

                class Example {

                    private static final String FRAME_DECODER = "my-own-decoder";

                    void install() {
                        pipeline.addLast(FRAME_DECODER, new FrameDecoder(16));
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("this file never imports de.splatgames.aether.connex.PipelineSlots.FRAME_DECODER "
                        + "at all - FRAME_DECODER here is this class's own field, not the framework's "
                        + "slot constant, and the census must not take the two for the same name")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanAcceptsABareNameBroughtInByAWildcardStaticImport() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;

                import static de.splatgames.aether.connex.PipelineSlots.*;

                class Example {
                    void install() {
                        pipeline.addLast(FRAME_DECODER, new FrameDecoder(16));
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source)).isEmpty();
    }

    @Test
    void theScanAcceptsASlotNamedByAFullyQualifiedConstant() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addLast(de.splatgames.aether.connex.PipelineSlots.FRAME_DECODER, handler);")))
                .as("a link across a module boundary is written out in full elsewhere in this "
                        + "repository, and a reference in code is allowed to be too")
                .isEmpty();
    }

    @Test
    void theScanReportsAnInstallUsingAddFirstWithoutAName() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addFirst(new FrameDecoder(16));")))
                .singleElement()
                .asString()
                .contains("addFirst");
    }

    @Test
    void theScanAcceptsAnInstallUsingAddFirstNamedByAConstant() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addFirst(PipelineSlots.FRAME_DECODER, new FrameDecoder(16));")))
                .isEmpty();
    }

    @Test
    void theScanReportsAnInstallUsingAddAfterWhoseNameArgumentIsNotAConstant() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addAfter(PipelineSlots.FRAME_DECODER, someVariableName, handler);")))
                .singleElement()
                .asString()
                .contains("addAfter");
    }

    @Test
    void theScanAcceptsAnInstallUsingAddAfterNamedByAConstant() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addAfter(PipelineSlots.FRAME_DECODER, PipelineSlots.USER_HANDLER, handler);")))
                .isEmpty();
    }

    // The three shapes the finding demonstrated: a constant in one argument of a call must never
    // exempt a non-constant in another argument of that same call. Each checks a different verb and
    // a different argument position, so a fix that only moves the check to one position could still
    // pass two of the three.

    @Test
    void aConstantBaseNameDoesNotExemptAGeneratedNameOnAddAfter() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addAfter(PipelineSlots.FRAME_DECODER, generatedName, handler);")))
                .as("the name argument is a variable, not one of the framework's constants, no matter "
                        + "what the base-name argument beside it is")
                .singleElement()
                .asString()
                .contains("addAfter");
    }

    @Test
    void aConstantBaseNameDoesNotExemptANullNameOnAddBefore() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addBefore(PipelineSlots.FRAME_DECODER, null, handler);")))
                .as("null resolves to a name Netty generates through filterName, exactly like an "
                        + "absent name would")
                .singleElement()
                .asString()
                .contains("addBefore");
    }

    @Test
    void aConstantOldNameDoesNotExemptANonConstantNewNameOnReplace() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.replace(PipelineSlots.FRAME_DECODER, whateverName, handler);")))
                .as("the new name is what the handler is addressed by afterward, and it is a variable "
                        + "here, not a constant")
                .singleElement()
                .asString()
                .contains("replace");
    }

    // The two shapes the deprecated EventExecutorGroup overloads add: the name sits one argument
    // further right than the overload without a group, and reading the fixed index instead of the
    // one arity picks out reports a generated name as named and a named slot as generated.

    @Test
    void theExecutorGroupOverloadOfAddAfterDoesNotHideAGeneratedNameBehindItsBaseName() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addAfter(group, PipelineSlots.FRAME_DECODER, generatedName, handler);")))
                .as("addAfter(EventExecutorGroup, String, String, ChannelHandler) carries four "
                        + "arguments and its name sits at index two; reading index one finds the "
                        + "base name and calls a generated name a constant")
                .singleElement()
                .asString()
                .contains("addAfter");
    }

    @Test
    void theExecutorGroupOverloadOfAddBeforeDoesNotHideANullNameBehindItsBaseName() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addBefore(group, PipelineSlots.FRAME_DECODER, null, handler);")))
                .as("addBefore(EventExecutorGroup, String, String, ChannelHandler) shifts its name "
                        + "to index two exactly as addAfter does, and null is what Netty replaces "
                        + "with a generated name")
                .singleElement()
                .asString()
                .contains("addBefore");
    }

    @Test
    void theExecutorGroupOverloadOfAddLastThatNamesASlotIsNotReportedAsUnnamed() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addLast(group, PipelineSlots.FRAME_DECODER, handler);")))
                .as("three arguments puts the name at index one; reading index zero finds the "
                        + "executor group and reports a named install as an anonymous one, which "
                        + "buries the real finding under a false one")
                .isEmpty();
    }

    @Test
    void theExecutorGroupOverloadOfAddLastIsReportedWhenItWritesIntoTheReservedUserSlot() {
        assertThat(installsIntoTheReservedUserSlot("Example.java", sourceAround(
                "pipeline.addLast(group, PipelineSlots.USER_HANDLER, handler);")))
                .as("the same shift that hides a generated name hides a write into the one slot this "
                        + "framework promises never to touch")
                .singleElement()
                .asString()
                .contains("USER_HANDLER");
    }

    @Test
    void theTwoArgumentFormOfAddLastIsReadAtArgumentZeroAndSoReportsTheDeprecatedExecutorGroupForm() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addLast(group, handler);")))
                .as("two arguments is either a name and a handler or the deprecated group and one "
                        + "handler, and no amount of text tells them apart; argument zero is read as "
                        + "the name, so the deprecated form is reported - which is the right answer, "
                        + "because that form installs under a name Netty generates")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanReportsAnAnonymousInstallCarryingSeveralHandlersAtOnce() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addLast(first, second, third);")))
                .as("addLast(ChannelHandler...) with three handlers is three names Netty generates")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    // Acceptance is decided over the whole name argument. A constant identifier appearing somewhere
    // inside a larger expression is not a handler addressed by that constant.

    @Test
    void aConstantIdentifierInsideAConcatenatedNameDoesNotExemptTheNameItIsPartOf() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addAfter(PipelineSlots.FRAME_DECODER, FRAME_DECODER + \"-2\", handler);")))
                .as("the handler is addressed by frame-decoder-2 afterward, and no constant on "
                        + "PipelineSlots carries that name")
                .singleElement()
                .asString()
                .contains("addAfter");
    }

    @Test
    void aTernaryWithOneGeneratedBranchIsNotExemptedByTheConstantInItsOtherBranch() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addAfter(PipelineSlots.FRAME_DECODER, "
                        + "condition ? PipelineSlots.FRAME_DECODER : generatedName, handler);")))
                .as("one branch of the ternary names a constant and the other names whatever a "
                        + "variable holds, so the slot the handler ends up at is not decided by "
                        + "PipelineSlots")
                .singleElement()
                .asString()
                .contains("addAfter");
    }

    // What the file gate opens is decided by the install text, so the receiver is what keeps calls
    // that spell the same verb on something that is not a pipeline out of the census.

    @Test
    void theScanSeesAnInstallOnAPipelineHeldInAVariableNamedAfterNoNettyType() {
        final String source = """
                package example;

                class Example {
                    void install(final Connection connection) {
                        var slots = connection.pipeline();
                        slots.addLast(handler);
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("a pipeline taken from a framework accessor into a var is the shape a file that "
                        + "imports nothing from Netty writes")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanSeesAnInstallOnAPipelineDeclaredWithItsTypeUnderAnyName() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("final ChannelPipeline slots = null;\n        slots.addLast(handler);")))
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanSeesTheSecondInstallOfAChainedPair() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.addLast(PipelineSlots.FRAME_DECODER, first).addLast(second);")))
                .as("every install verb returns the pipeline it was called on, so a chained call is "
                        + "an install on a pipeline too")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    // A generic type argument list carries a comma of its own, and that comma sits at the top level
    // of splitTopLevelArguments unless angle brackets are tracked as a nesting level exactly like
    // parentheses, brackets and braces already are. Left untracked, the comma inside <Session, Packet>
    // raises the apparent arity of the call by one, nameIndexFor then reads one argument to the right
    // of the real name, and a correctly-named install is reported as unnamed - or, worse, a write into
    // PipelineSlots.USER_HANDLER escapes the one check that exists to catch it.

    @Test
    void aTwoTypeArgumentGenericInTheHandlerArgumentDoesNotRaiseTheApparentArity() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addLast(PipelineSlots.FRAME_DECODER, new Dispatcher<Session, Packet>(registry));")))
                .as("the comma inside <Session, Packet> is not a second argument, and the name at "
                        + "index zero is a real slot constant")
                .isEmpty();
    }

    @Test
    void anExplicitTypeWitnessWithTwoTypeArgumentsDoesNotRaiseTheApparentArity() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addLast(PipelineSlots.FRAME_DECODER, Handlers.<String, Integer>make());")))
                .as("Handlers.<String, Integer>make() is one argument carrying an explicit type "
                        + "witness, not two")
                .isEmpty();
    }

    @Test
    void aTwoTypeArgumentGenericDoesNotShiftTheNameArgumentOnAddAfter() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround(
                "pipeline.addAfter(PipelineSlots.FRAME_DECODER, PipelineSlots.FRAME_ENCODER, "
                        + "new Dispatcher<A, B>());")))
                .as("addAfter takes three arguments here - base name, name, handler - and the comma "
                        + "inside <A, B> must not be read as a fourth")
                .isEmpty();
    }

    @Test
    void aTwoTypeArgumentGenericDoesNotHideAWriteIntoTheReservedUserSlot() {
        assertThat(installsIntoTheReservedUserSlot("Example.java", sourceAround(
                "pipeline.addLast(PipelineSlots.USER_HANDLER, new Dispatcher<Session, Packet>());")))
                .as("the reserved-slot check must not be disarmed by the same arity inflation that "
                        + "hides a correctly-named install")
                .singleElement()
                .asString()
                .contains("USER_HANDLER");
    }

    // The receiver recognizer used to accept a bare name ending in "pipeline" (getPipeline,
    // connexPipeline, channelPipeline...) but demand an exact match, "pipeline", when the same name
    // was the target of a call - c.getPipeline().addLast(...) went unseen while
    // c.pipeline().addLast(...) did not, for no reason a caller would expect.

    @Test
    void theScanSeesAnInstallChainedOffAGetPipelineCall() {
        assertThat(installsIntoTheReservedUserSlot("Example.java",
                sourceAround("c.getPipeline().addLast(PipelineSlots.USER_HANDLER, h);")))
                .as("getPipeline() is a call whose name ends in pipeline exactly like the identifier "
                        + "branch already accepts; today the reserved-slot check does not even see "
                        + "this call as an install site at all, so it reports nothing")
                .singleElement()
                .asString()
                .contains("USER_HANDLER");
    }

    @Test
    void theScanSeesAnInstallChainedOffAFrameworkNamedPipelineCall() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("c.connexPipeline().addLast(generatedName, handler);")))
                .as("connexPipeline() is a call whose name ends in pipeline; today this install site "
                        + "is not seen at all, so an unnamed install through it is reported by nobody")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanSeesAnInstallOnAVariableAssignedFromACallEndingInPipelineOtherThanPipelineItself() {
        final String source = """
                package example;

                class Example {
                    void install(final Connection c) {
                        var slots = c.channelPipeline();
                        slots.addLast(handler);
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("channelPipeline() is the accessor name a var is assigned from here, not the bare "
                        + "word pipeline the earlier inferred-declaration pattern demanded")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanSeesAnInstallOnAVariableDeclaredWithItsFrameworkTypeRatherThanVar() {
        final String source = """
                package example;

                class Example {
                    void install(final Connection c) {
                        final ConnexPipeline slots = c.pipeline();
                        slots.addLast(handler);
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("the non-var spelling of the shape the var recognizer was added for: a pipeline "
                        + "assigned into a locally, framework-typed variable rather than inferred")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanDoesNotTakeAStringReplaceForAPipelineInstall() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("final String id = name.replace(\"-\", \"_\");")))
                .as("String#replace spells the same verb and the census now opens every main source, "
                        + "so the receiver is the only thing keeping it out")
                .isEmpty();
    }

    @Test
    void theScanDoesNotTakeADequeAddLastForAPipelineInstall() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pending.addLast(handler);")))
                .as("Deque#addLast spells the same verb on a receiver nothing ties to a pipeline")
                .isEmpty();
    }

    // The two tests above use receivers, "name" and "pending", that do not end in "pipeline" - so
    // both would still pass with the endsWith(PIPELINE_ACCESSOR) clause deleted from
    // aPipelineSitsBefore entirely, and neither one actually probes the heuristic the two comments
    // beside them credit. These two do: a Deque field named "pipeline" and a String field named
    // "renderPipeline" are exactly what endsWith("pipeline") was written to catch when a framework
    // accessor is reached, and neither Deque nor String is one. The trade is decided here rather than
    // only in a commit message: a false positive on a name like this costs one line of review inside
    // this framework's own main sources, which is what the census is scoped to; a false negative on a
    // real pipeline reached through an accessor this scan cannot otherwise tie to one is a silent gap
    // in the one property this whole file exists to hold, and that is the worse of the two costs. So
    // this stays deliberately over-inclusive, and adding a second signal to narrow it - a declared
    // type, an import, a naming convention beyond the suffix itself - is future work if these two
    // tests ever start failing a real main source rather than proving a decision.

    @Test
    void theScanTakesADequeFieldNamedPipelineForAnInstallDeliberately() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;
                import java.util.Deque;

                class Example {
                    private Deque<Runnable> pipeline;

                    void install() {
                        pipeline.addLast(task);
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("a Deque field spelled exactly \"pipeline\" is indistinguishable from a real one "
                        + "without type resolution, and this scan accepts the false positive rather "
                        + "than risk missing a real accessor spelled the same way")
                .singleElement()
                .asString()
                .contains("addLast");
    }

    @Test
    void theScanTakesAStringFieldNamedRenderPipelineForAnInstallDeliberately() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;

                class Example {
                    private String renderPipeline;

                    void install() {
                        renderPipeline.replace("-", "_");
                    }
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source))
                .as("a String field ending in \"Pipeline\" spells the same verb the census watches "
                        + "for, and the same trade applies: over-inclusive here rather than blind to a "
                        + "differently-cased accessor name")
                .singleElement()
                .asString()
                .contains("replace");
    }

    @Test
    void theScanRejectsAnInstallIntoTheReservedUserSlotInAMainSource() {
        assertThat(installsIntoTheReservedUserSlot("Example.java",
                sourceAround("pipeline.addLast(PipelineSlots.USER_HANDLER, new FrameDecoder(1024));")))
                .as("USER_HANDLER is the one slot this framework must never write into itself")
                .singleElement()
                .asString()
                .contains("USER_HANDLER");
    }

    @Test
    void theScanAcceptsAnInstallThatDoesNotNameTheReservedUserSlot() {
        assertThat(installsIntoTheReservedUserSlot("Example.java",
                sourceAround("pipeline.addLast(PipelineSlots.FRAME_DECODER, new FrameDecoder(1024));")))
                .isEmpty();
    }

    @Test
    void theScanKnowsEverySlotConstantThePipelineSlotsClassDeclares() {
        assertThat(SLOT_CONSTANT_REFERENCES)
                .as("the accepted names are read off PipelineSlots; an empty list would accept "
                        + "nothing and report every install in the repository")
                .isNotEmpty();
    }

    @Test
    void theScanAcceptsASameNameReplaceUnderTwoConstants() {
        assertThat(unnamedInstallsIn("Example.java",
                sourceAround("pipeline.replace(PipelineSlots.FRAME_DECODER, PipelineSlots.FRAME_DECODER, next);")))
                .isEmpty();
    }

    @Test
    void theScanIgnoresAnInstallWrittenInsideADocumentationExample() {
        final String source = """
                package example;

                import io.netty.channel.ChannelPipeline;

                /**
                 * {@snippet lang=java :
                 * channel.pipeline().addLast("framing", new FrameDecoder(64 * 1024));
                 * }
                 */
                class Example {
                }
                """;

        assertThat(unnamedInstallsIn("Example.java", source)).isEmpty();
    }

    @Test
    void theScanIgnoresAnInstallWrittenInsideALineComment() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("// pipeline.addLast(handler);")))
                .isEmpty();
    }

    @Test
    void theScanSeesAnInstallAfterALiteralHoldingWhatLooksLikeACommentOpener() {
        final String source = sourceAround("String separator = \"/*\";\n        pipeline.addLast(handler);");

        assertThat(unnamedInstallsIn("Example.java", source)).hasSize(1);
    }

    @Test
    void theScanNamesTheFileAndTheLineTheInstallSitsOn() {
        assertThat(unnamedInstallsIn("Example.java", sourceAround("pipeline.addLast(handler);")))
                .singleElement()
                .asString()
                .startsWith("Example.java:7 ");
    }

    // The table below is asserted against ChannelPipeline itself rather than against its own count:
    // hasSize(15) is a fact about this table, proven only by re-deriving it from a source that is not
    // this table. Deleting a row here and changing hasSize(15) to hasSize(14) beside it would keep
    // this suite green with no test noticing, so what actually has to hold is that the (verb,
    // parameter types) pairs this table hand-writes are exactly the ones ChannelPipeline.class
    // publishes for the five install verbs - which also means a future Netty version adding a
    // sixteenth overload fails this test instead of leaving it silently uncovered.
    @Test
    void theOverloadTableMatchesEveryOverloadChannelPipelineActuallyPublishes() {
        final Set<List<Object>> publishedByReflection = new LinkedHashSet<>();
        for (final Method method : ChannelPipeline.class.getMethods()) {
            if (INSTALL_VERBS.contains(method.getName())) {
                publishedByReflection.add(signatureOf(method.getName(), method.getParameterTypes()));
            }
        }

        final Set<List<Object>> writtenInTheTable = new LinkedHashSet<>();
        for (final Overload overload : publishedOverloads()) {
            writtenInTheTable.add(signatureOf(overload.verb(), overload.parameterTypes()));
        }

        assertThat(writtenInTheTable)
                .as("every (verb, parameter types) pair ChannelPipeline.class actually declares for "
                        + "addFirst, addLast, addBefore, addAfter and replace, and no pair beyond those")
                .isEqualTo(publishedByReflection);
    }

    private static List<Object> signatureOf(final String verb, final Class<?>[] parameterTypes) {
        final List<Object> signature = new ArrayList<>();
        signature.add(verb);
        signature.addAll(List.of(parameterTypes));
        return signature;
    }

    @Test
    void everyOverloadOfTheFiveVerbsNettyPublishesIsReadAtTheIndexThatOverloadsNameSitsAt() {
        final List<Overload> published = publishedOverloads();

        assertThat(published)
                .as("ChannelPipeline publishes fifteen overloads across the five verbs; an overload "
                        + "missing from this list is an overload whose name index nothing checks - "
                        + "theOverloadTableMatchesEveryOverloadChannelPipelineActuallyPublishes is what "
                        + "proves fifteen is the right number rather than merely this table's own count")
                .hasSize(15);

        final List<String> misread = new ArrayList<>();
        for (final Overload overload : published) {
            final String read = nameArgumentOf(overload.verb(), overload.arguments());
            final String stripped = read == null ? null : read.strip();
            if (!Objects.equals(overload.expectedNameArgument(), stripped)) {
                misread.add(overload.signature() + ": read " + stripped
                        + ", expected " + overload.expectedNameArgument());
            }
        }

        assertThat(misread)
                .as("the name a handler is addressed by afterward does not sit at one index across "
                        + "the overloads of a verb - the deprecated EventExecutorGroup forms push it "
                        + "one to the right - so the index is picked out by verb and arity together")
                .isEmpty();
    }

    // Every overload of the five verbs ChannelPipeline publishes, with the argument this census reads
    // as the name. The two entries expecting "group" are the deprecated
    // addFirst/addLast(EventExecutorGroup, ChannelHandler...) called with one handler: they are two
    // arguments, exactly as addFirst/addLast(String, ChannelHandler) is, and no text tells the two
    // apart. Argument zero is read as the name in both, which reports the deprecated form - the right
    // answer, because it installs under a name Netty generates.
    private static List<Overload> publishedOverloads() {
        return List.of(
                new Overload("addFirst(String, ChannelHandler)", "addFirst",
                        "PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        String.class, ChannelHandler.class),
                new Overload("addFirst(EventExecutorGroup, String, ChannelHandler)", "addFirst",
                        "group, PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        EventExecutorGroup.class, String.class, ChannelHandler.class),
new Overload("addFirst(ChannelHandler...)", "addFirst", "handler", null,
                        ChannelHandler[].class),
                                new Overload("addFirst(EventExecutorGroup, ChannelHandler...)", "addFirst",
                        "group, handler", "group", EventExecutorGroup.class, ChannelHandler[].class),
                new Overload("addLast(String, ChannelHandler)", "addLast",
                        "PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        String.class, ChannelHandler.class),
                new Overload("addLast(EventExecutorGroup, String, ChannelHandler)", "addLast",
                        "group, PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        EventExecutorGroup.class, String.class, ChannelHandler.class),
                new Overload("addLast(ChannelHandler...)", "addLast", "handler", null,
                        ChannelHandler[].class),
                new Overload("addLast(EventExecutorGroup, ChannelHandler...)", "addLast",
                        "group, handler", "group", EventExecutorGroup.class, ChannelHandler[].class),
                new Overload("addBefore(String, String, ChannelHandler)", "addBefore",
                        "PipelineSlots.FRAME_ENCODER, PipelineSlots.FRAME_DECODER, handler",
                        "PipelineSlots.FRAME_DECODER", String.class, String.class, ChannelHandler.class),
                new Overload("addBefore(EventExecutorGroup, String, String, ChannelHandler)", "addBefore",
                        "group, PipelineSlots.FRAME_ENCODER, PipelineSlots.FRAME_DECODER, handler",
                        "PipelineSlots.FRAME_DECODER", EventExecutorGroup.class, String.class,
                        String.class, ChannelHandler.class),
                new Overload("addAfter(String, String, ChannelHandler)", "addAfter",
                        "PipelineSlots.FRAME_ENCODER, PipelineSlots.FRAME_DECODER, handler",
                        "PipelineSlots.FRAME_DECODER", String.class, String.class, ChannelHandler.class),
                new Overload("addAfter(EventExecutorGroup, String, String, ChannelHandler)", "addAfter",
                        "group, PipelineSlots.FRAME_ENCODER, PipelineSlots.FRAME_DECODER, handler",
                        "PipelineSlots.FRAME_DECODER", EventExecutorGroup.class, String.class,
                        String.class, ChannelHandler.class),
                new Overload("replace(ChannelHandler, String, ChannelHandler)", "replace",
                        "oldHandler, PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        ChannelHandler.class, String.class, ChannelHandler.class),
                new Overload("replace(String, String, ChannelHandler)", "replace",
                        "PipelineSlots.FRAME_ENCODER, PipelineSlots.FRAME_DECODER, handler",
                        "PipelineSlots.FRAME_DECODER", String.class, String.class, ChannelHandler.class),
                new Overload("replace(Class, String, ChannelHandler)", "replace",
                        "FrameEncoder.class, PipelineSlots.FRAME_DECODER, handler", "PipelineSlots.FRAME_DECODER",
                        Class.class, String.class, ChannelHandler.class));
    }

    private record Overload(String signature, String verb, String arguments,
                            @Nullable String expectedNameArgument, Class<?>... parameterTypes) {

        // A record component of an array type gives up value semantics for equals/hashCode, which is
        // fine here: every use of parameterTypes() in this file reads it into a List first, and never
        // compares an Overload to another Overload directly.
    }

    private static String sourceAround(final String statement) {
        return """
                package example;

                import io.netty.channel.ChannelPipeline;

                class Example {
                    void install() {
                        %s
                    }
                }
                """.formatted(statement);
    }

    // Reports every install whose name argument - picked out by position, not found anywhere in the
    // whole argument list - is not a reference to a constant declared on PipelineSlots. Checking the
    // whole list let a constant in one argument exempt a non-constant in another: addAfter's base
    // name is not what the handler is later addressed by, and neither is replace's old name, but
    // both are arguments a constant could sit in while the name that actually matters is a variable,
    // null, or absent altogether.
    private static List<String> unnamedInstallsIn(final String fileName, final String source) {
        final String code = withLiteralsAndCommentsMasked(source);
        final List<String> violations = new ArrayList<>();
        for (final InstallSite site : installSitesIn(code)) {
            final String nameArgument = nameArgumentOf(site.verb(), site.arguments());
            if (nameArgument != null && namesASlotConstant(nameArgument, code)) {
                continue;
            }
            violations.add(reportOf(fileName, source, code, site));
        }
        return violations;
    }

    // A main-source install naming PipelineSlots.USER_HANDLER as the name a handler is addressed
    // under is a framework handler writing into the one slot this framework promises never to
    // touch. This is checked separately from unnamedInstallsIn because USER_HANDLER is, correctly,
    // one of the constants that check accepts - it is a caller's slot to address, just never this
    // framework's own main source's slot to install into.
    private static List<String> installsIntoTheReservedUserSlot(final String fileName, final String source) {
        final String code = withLiteralsAndCommentsMasked(source);
        final List<String> violations = new ArrayList<>();
        for (final InstallSite site : installSitesIn(code)) {
            final String nameArgument = nameArgumentOf(site.verb(), site.arguments());
            // Named anywhere inside the argument rather than as the whole of it, unlike acceptance:
            // an expression mentioning USER_HANDLER at all is a main source reaching for that slot,
            // and this check errs toward reporting where the other errs toward demanding.
            if (nameArgument == null || !USER_HANDLER_REFERENCE.matcher(nameArgument).find()) {
                continue;
            }
            violations.add(reportOf(fileName, source, code, site));
        }
        return violations;
    }

    private static String reportOf(final String fileName, final String source, final String code,
                                   final InstallSite site) {
        // The masked text is what the check reads; the original is what the reader is shown, and
        // masking preserves length exactly so the two are the same span of characters.
        final String asWritten = source.substring(site.openingParenthesis() + 1,
                site.openingParenthesis() + 1 + site.arguments().length());
        return fileName + ":" + lineOf(code, site.start()) + " " + site.verb()
                + "(" + asWritten.strip() + ")";
    }

    // Every call of one of the five verbs made on something this file says is a pipeline. The
    // receiver is what decides, rather than the file's imports: the shape a framework accessor
    // produces - var pipeline = connection.pipeline() - names no Netty type anywhere in the file,
    // and the import gate this replaced skipped such a file entirely. The cost of deciding from the
    // receiver is that a pipeline passed under a name this file cannot tie to one is not seen; that
    // is a limit of a text scan without type resolution and the ArchUnit rule above is what covers
    // the anonymous overloads regardless of how the receiver was spelled.
    //
    // Three shapes remain honestly out of reach of a scan with no type information, named here rather
    // than pretended to be covered: a cast receiver, ((ChannelPipeline) o).addLast(h), where the
    // pipeline is neither a bare name nor a call this file can trace; an array element,
    // all[0].addLast(h), where declaring "all" as a ChannelPipeline[] says nothing about whether index
    // 0 holds one; and a pipeline reached through a chain of plain method calls that never bottoms out
    // at a name or a call ending in "pipeline" at all. Each of these is a false negative - an install
    // this census does not see - rather than a false positive, and INSTALL_ALWAYS_NAMES_ITS_SLOT still
    // catches the anonymous overloads regardless of how the receiver was spelled.
    private static List<InstallSite> installSitesIn(final String code) {
        final Set<String> pipelineNames = pipelineNamesIn(code);
        final List<InstallSite> sites = new ArrayList<>();
        final Matcher call = PIPELINE_INSTALL.matcher(code);
        while (call.find()) {
            if (!aPipelineSitsBefore(code, call.start(), pipelineNames)) {
                continue;
            }
            final int openingParenthesis = call.end() - 1;
            sites.add(new InstallSite(call.group(1), call.start(), openingParenthesis,
                    argumentsFrom(code, openingParenthesis)));
        }
        return sites;
    }

    private record InstallSite(String verb, int start, int openingParenthesis, String arguments) {
    }

    private static Set<String> pipelineNamesIn(final String code) {
        final Set<String> names = new LinkedHashSet<>();
        final Matcher declared = PIPELINE_DECLARATION.matcher(code);
        while (declared.find()) {
            names.add(declared.group(1));
        }
        final Matcher inferred = PIPELINE_INFERRED.matcher(code);
        while (inferred.find()) {
            names.add(inferred.group(1));
        }
        return names;
    }

    // Whether the expression ending at the given dot is a pipeline. A call to pipeline() is one; a
    // call to one of the five verbs is one when whatever it was called on is, because every one of
    // them returns the pipeline it was called on and Netty's own style chains them; and a plain name
    // is one when this file declared it as a pipeline or named it after one.
    private static boolean aPipelineSitsBefore(final String code, final int dot, final Set<String> pipelineNames) {
        int index = skipWhitespaceBackwards(code, dot - 1);
        if (index < 0) {
            return false;
        }
        boolean call = false;
        if (code.charAt(index) == ')') {
            index = skipWhitespaceBackwards(code, matchingOpeningParenthesis(code, index) - 1);
            call = true;
            if (index < 0) {
                return false;
            }
        }
        final int end = index;
        while (index >= 0 && Character.isJavaIdentifierPart(code.charAt(index))) {
            index--;
        }
        final String identifier = code.substring(index + 1, end + 1);
        if (identifier.isEmpty()) {
            return false;
        }
        if (!call) {
            return pipelineNames.contains(identifier)
                    || identifier.toLowerCase(Locale.ROOT).endsWith(PIPELINE_ACCESSOR);
        }
        if (identifier.toLowerCase(Locale.ROOT).endsWith(PIPELINE_ACCESSOR)) {
            return true;
        }
        if (!INSTALL_VERBS.contains(identifier)) {
            return false;
        }
        final int precedingDot = skipWhitespaceBackwards(code, index);
        return precedingDot >= 0 && code.charAt(precedingDot) == '.'
                && aPipelineSitsBefore(code, precedingDot, pipelineNames);
    }

    private static int skipWhitespaceBackwards(final String code, final int from) {
        int index = from;
        while (index >= 0 && Character.isWhitespace(code.charAt(index))) {
            index--;
        }
        return index;
    }

    private static int matchingOpeningParenthesis(final String code, final int closingParenthesis) {
        int depth = 0;
        for (int index = closingParenthesis; index >= 0; index--) {
            final char character = code.charAt(index);
            if (character == ')') {
                depth++;
            } else if (character == '(') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return 0;
    }

    // The argument that names the slot a handler is addressed under afterward, picked out by the
    // verb and the number of arguments together rather than by the verb alone. Netty publishes a
    // deprecated EventExecutorGroup overload of each of addFirst, addLast, addBefore and addAfter,
    // and every one of them pushes the name one argument to the right, so a fixed index per verb
    // reads the base name of an addAfter and the executor group of an addLast. Returns null when the
    // arity matches no overload that carries a name at all, which unnamedInstallsIn then reports.
    private static @Nullable String nameArgumentOf(final String verb, final String arguments) {
        final List<String> parts = splitTopLevelArguments(arguments);
        final int nameIndex = nameIndexFor(verb, parts.size());
        return nameIndex != NO_NAME && nameIndex < parts.size() ? parts.get(nameIndex) : null;
    }

    private static int nameIndexFor(final String verb, final int arity) {
        return switch (verb) {
            // Two arguments is (String, ChannelHandler) or the deprecated
            // (EventExecutorGroup, ChannelHandler...) carrying one handler, and three is
            // (EventExecutorGroup, String, ChannelHandler) or that same varargs form carrying two.
            // Neither pair is distinguishable without type resolution, so the named overload's index
            // is read in both: the varargs form then presents a handler where a name should be and is
            // reported, which is what an install under a generated name deserves. Anything longer is
            // the varargs form alone and carries no name at any index.
            case "addFirst", "addLast" -> switch (arity) {
                case 2 -> 0;
                case 3 -> 1;
                default -> NO_NAME;
            };
            // Unambiguous by arity: three arguments is the plain overload, four is the deprecated
            // one that puts an EventExecutorGroup in front of it.
            case "addBefore", "addAfter" -> switch (arity) {
                case 3 -> 1;
                case 4 -> 2;
                default -> NO_NAME;
            };
            // All three overloads take three arguments and name the new slot at index one. What sits
            // at index zero - a handler, a name or a class - is never inspected, so the three need no
            // telling apart.
            case "replace" -> arity == 3 ? 1 : NO_NAME;
            default -> NO_NAME;
        };
    }

    // Splits an argument list on commas that sit outside any nested parenthesis, bracket, brace or
    // generic type argument list, so that "pipeline.addLast(PipelineSlots.FRAME_DECODER, new Foo(1,
    // 2))" is two arguments and not three. Angle brackets are tracked as a nesting level exactly like
    // the other three: without it, the comma inside "new Dispatcher<Session, Packet>(registry)" or
    // "Handlers.<String, Integer>make()" is read as a second argument, the apparent arity rises by
    // one, and nameIndexFor then reads one argument to the right of the real name - which reports a
    // correctly-named install as unnamed, or worse, lets a write into PipelineSlots.USER_HANDLER slip
    // past the reserved-slot check because that check now reads a handler expression instead of the
    // name. This is still a text scan and not a parser: "a < b, c > d" as a top-level argument would be
    // misread as one nested span rather than two arguments, but no shape in this file's own install
    // sites, nor any shape Netty's ChannelPipeline API takes an argument of, is a boolean comparison.
    private static List<String> splitTopLevelArguments(final String arguments) {
        if (arguments.isBlank()) {
            return List.of();
        }
        final List<String> parts = new ArrayList<>();
        int depth = 0;
        int angleDepth = 0;
        int start = 0;
        for (int index = 0; index < arguments.length(); index++) {
            final char character = arguments.charAt(index);
            if (character == '(' || character == '[' || character == '{') {
                depth++;
            } else if (character == ')' || character == ']' || character == '}') {
                depth--;
            } else if (character == '<') {
                angleDepth++;
            } else if (character == '>') {
                if (angleDepth > 0) {
                    angleDepth--;
                }
            } else if (character == ',' && depth == 0 && angleDepth == 0) {
                parts.add(arguments.substring(start, index));
                start = index + 1;
            }
        }
        parts.add(arguments.substring(start));
        return parts;
    }

    // Whether the whole argument is a reference to a slot constant, rather than whether a constant's
    // identifier appears somewhere inside it. FRAME_DECODER + "-2" addresses a handler by neither
    // constant nor any name PipelineSlots declares, and a ternary with one generated branch decides
    // the slot at runtime; both contain a constant's identifier and neither is one.
    //
    // A bare reference - "FRAME_DECODER" with no qualifier at all - is accepted only when the file
    // actually statically imports it, because the text "FRAME_DECODER" ties to PipelineSlots.
    // FRAME_DECODER by nothing but the reader's assumption otherwise: a class is free to declare its
    // own field or local variable under the same name, and a text scan that accepted the bare spelling
    // regardless of the file's imports would be the substring defect this unit closed, one level down.
    // A qualified reference - reached through PipelineSlots itself or through the fully qualified
    // package name - needs no import to resolve, so this check does not apply to it.
    private static boolean namesASlotConstant(final String argument, final String code) {
        final String trimmed = argument.strip();
        final boolean matchesAConstant = SLOT_CONSTANT_REFERENCES.stream()
                .anyMatch(reference -> reference.matcher(trimmed).matches());
        if (!matchesAConstant) {
            return false;
        }
        return trimmed.contains(".") || isStaticallyImported(trimmed, code);
    }

    private static boolean isStaticallyImported(final String name, final String code) {
        final Pattern importOfNameOrWildcard = Pattern.compile(
                "\\bimport\\s+static\\s+[A-Za-z_$][A-Za-z0-9_$.]*\\bPipelineSlots\\s*\\.\\s*(?:"
                        + Pattern.quote(name) + "|\\*)\\s*;");
        return importOfNameOrWildcard.matcher(code).find();
    }

    private static List<Pattern> slotConstantReferences() {
        // Bare after a static import, or reached through the class - which may itself be written out
        // to its package, the way a link across a module boundary is.
        final String qualifier = "(?:[A-Za-z_$][A-Za-z0-9_$]*\\s*\\.\\s*)*"
                + Pattern.quote(PipelineSlots.class.getSimpleName()) + "\\s*\\.\\s*";
        final List<Pattern> references = new ArrayList<>();
        for (final Field field : PipelineSlots.class.getDeclaredFields()) {
            final int modifiers = field.getModifiers();
            if (field.getType() == String.class
                    && Modifier.isPublic(modifiers)
                    && Modifier.isStatic(modifiers)
                    && Modifier.isFinal(modifiers)) {
                references.add(Pattern.compile("(?:" + qualifier + ")?" + Pattern.quote(field.getName())));
            }
        }
        return List.copyOf(references);
    }

    private static String argumentsFrom(final String code, final int openingParenthesis) {
        int depth = 0;
        for (int index = openingParenthesis; index < code.length(); index++) {
            final char character = code.charAt(index);
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                depth--;
                if (depth == 0) {
                    return code.substring(openingParenthesis + 1, index);
                }
            }
        }
        return code.substring(openingParenthesis + 1);
    }

    private static int lineOf(final String code, final int index) {
        int line = 1;
        for (int position = 0; position < index; position++) {
            if (code.charAt(position) == '\n') {
                line++;
            }
        }
        return line;
    }

    // Blanks what a comment and a literal hold while keeping every newline, every quote and every
    // other character where it was, so an index into the result is an index into the original and a
    // parenthesis inside a literal cannot be mistaken for one in an argument list.
    private static String withLiteralsAndCommentsMasked(final String source) {
        final StringBuilder masked = new StringBuilder(source.length());
        int index = 0;
        while (index < source.length()) {
            if (source.startsWith("//", index)) {
                index = maskUntilNewline(source, index, masked);
            } else if (source.startsWith("/*", index)) {
                index = maskUntil(source, index, "*/", "  ", masked);
            } else if (source.startsWith("\"\"\"", index)) {
                masked.append("\"\"\"");
                index = maskUntil(source, index + 3, "\"\"\"", "\"\"\"", masked);
            } else if (source.charAt(index) == '"' || source.charAt(index) == '\'') {
                index = maskLiteral(source, index, masked);
            } else {
                masked.append(source.charAt(index));
                index++;
            }
        }
        return masked.toString();
    }

    private static int maskUntilNewline(final String source, final int from, final StringBuilder masked) {
        int index = from;
        while (index < source.length() && source.charAt(index) != '\n') {
            masked.append(' ');
            index++;
        }
        return index;
    }

    private static int maskUntil(final String source, final int from, final String terminator,
                                 final String replacement, final StringBuilder masked) {
        int index = from;
        while (index < source.length() && !source.startsWith(terminator, index)) {
            masked.append(source.charAt(index) == '\n' ? '\n' : ' ');
            index++;
        }
        if (index >= source.length()) {
            return index;
        }
        masked.append(replacement);
        return index + terminator.length();
    }

    private static int maskLiteral(final String source, final int from, final StringBuilder masked) {
        final char quote = source.charAt(from);
        masked.append(quote);
        int index = from + 1;
        while (index < source.length() && source.charAt(index) != quote) {
            if (source.charAt(index) == '\\' && index + 1 < source.length()) {
                masked.append("  ");
                index += 2;
                continue;
            }
            masked.append(source.charAt(index) == '\n' ? '\n' : ' ');
            index++;
        }
        if (index >= source.length()) {
            return index;
        }
        masked.append(quote);
        return index + 1;
    }

    // Every module named in the root pom.xml's own <module> list, which today includes
    // aether-connex-benchmarks and aether-connex-examples alongside the framework's own modules - this
    // census does not stop at the framework's boundary and does not know one. A handler installed
    // anonymously, or a write into PipelineSlots.USER_HANDLER, in either module's main sources is
    // reported exactly as it would be from aether-connex-core. Concretely: PipelineSlots.userSlot's own
    // javadoc names PipelineSlots.userSlot("audit") as the correct way for a caller to address a slot
    // of their own choosing (PipelineSlots.java:66), and that call is exactly what
    // installsIntoTheReservedUserSlot's USER_HANDLER_REFERENCE would flag if aether-connex-examples
    // ever gained a src/main/java using it - unreachable today only because that directory does not
    // exist yet, not because this census governs a narrower set of modules than the reactor names.
    private static void forEachMainSource(final Path root, final Consumer<Path> action) throws IOException {
        for (final String module : readRootModuleNames(root)) {
            final Path sources = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(sources)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(sources)) {
                files.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(".java"))
                        .map(file -> file.toAbsolutePath().normalize())
                        .forEach(action);
            }
        }
    }

    private static List<String> readRootModuleNames(final Path root) {
        final Matcher modules = Pattern.compile("<module>([^<]+)</module>")
                .matcher(readFile(root.resolve("pom.xml")));
        final List<String> names = new ArrayList<>();
        while (modules.find()) {
            names.add(modules.group(1).trim());
        }
        return names;
    }

    private static String readFile(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException cause) {
            throw new UncheckedIOException("Failed to read " + file, cause);
        }
    }
}
