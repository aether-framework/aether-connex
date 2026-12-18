package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaFieldAccess.AccessType;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.architecture.fixtures.diagnostic.SelfReadCatalogFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// A DiagnosticCode declared on Diagnostics and read by nobody is a code that could be both declared
// and reported by no production class in the reactor while every module stays green.
//
// This is exactly the gap PacketRegistryTest's own band check cannot close on its own: that test
// lives in aether-connex-api, whose classpath cannot see de.splatgames.aether.connex.PipelineSlots in
// aether-connex-core, so it names the codes reported outside the module by hand in an exemption set.
// A code added to the band and reported by neither that class nor a name on its exemption list still
// fails that module's own tests, but a code added to the band, exempted there, and read by nobody at
// all would pass every test in the repository. This module is the one place that sees every module at
// once - it depends on all of them - so this is the one place the property can be checked without an
// exemption list: every DiagnosticCode field is read somewhere in the reactor by a class other than
// the catalog that declares it, or this rule fails.
//
// The exclusion of the catalog's own reads is what keeps the rule from being satisfied by a single
// list on Diagnostics naming every code it declares, which would make the rule vacuous for all of
// them at once.
//
// DiagnosticCode is a plain object, not a compile-time constant the way a String literal is, so a
// reference to one of these fields compiles to a getstatic instruction ArchUnit's class-file model
// can see - unlike the slot name constants on PipelineSlots, which is exactly why those needed a
// source-text scan instead of a bytecode one. What that instruction proves is a read and not a
// report: no rule here can follow a field's value into the argument of a call, and none should be
// read as though it could.
//
// ClassFileImporter#importPackages("de.splatgames.aether.connex") is deliberately not narrowed to a
// fixed set of module packages: aether-connex-benchmarks and aether-connex-examples main sources are
// on this module's test classpath for exactly the reason aether-connex-architecture-tests/pom.xml
// states next to their dependency declarations, and a DiagnosticCode read from either one counts here
// the same as a read from any other module's main sources. Both modules currently ship no code that
// reads one, so this is a decision recorded ahead of the case rather than one made in response to it.
// DoNotIncludeTests keeps a test's own read from counting the same way; the test below proves that.
//
// The other direction - a code that is reported but that the catalog never declared - is guarded
// here too, and it needs different instruments. Three scans run, and the reason there are three is
// that a code reaches a reader by three different routes.
//
// 1. A constructor call in a class file. DiagnosticCode is a public record over an int, so any class
//    can write new DiagnosticCode(9999) and hand it to a reporting site; nothing about that fails to
//    compile. The ArchUnit scan sees that call in the processor's own bytecode and in the runtime's.
// 2. A constructor call in text a production source emits for a compiler this build never runs. The
//    AC2007 the generated decode throws is a string literal here and a class file nowhere, so the
//    source scan reads it as text.
// 3. A bare number in a message. This is the route that makes the first two insufficient rather than
//    merely incomplete: PacketProcessor.error renders code.id() into a Messager message, so what
//    reaches a developer is the six characters AC5006 in a String and no DiagnosticCode object
//    survives to be constructed anywhere. A reporting site written that way is invisible to both
//    constructor scans, and it is already the shape one call in PacketProcessor takes, so the source
//    scan also requires every AC#### it finds outside a comment to be a number a field on Diagnostics
//    declares. The declared set is read off the catalog reflectively rather than listed here.
//
// What the source scan is and is not. It is a lexer for comments, string literals, character literals
// and text blocks, and it is not a parser. It keeps the contents of string literals precisely because
// route 2 lives inside them, and that has three consequences worth stating rather than discovering:
//
// - A construction split across two string literals at a point that is not whitespace inside one of
//   them can still escape it. The concatenated-literals view joins every literal of a file end to end
//   and catches the wrapping style PacketProcessor.repeated actually uses, where one lines.add ends a
//   token and the next begins with indentation; a split placed inside an identifier by somebody who
//   knows this rule is here is not caught, and no regex over source text will catch it.
// - A prose sentence in a message that contains the words new DiagnosticCode(1234) is reported the
//   same as an emitted construction, because nothing in the text says which it is. That is a false
//   positive with no fix but rewording, and the rule's own failure message says so.
// - Reflection escapes all three scans. A code is normally born in a constructor call, but
//   DiagnosticCode's canonical constructor can be reached through java.lang.reflect like any other,
//   and nothing here would see it.
class DiagnosticsCatalogUsageTest {

    private static final String DIAGNOSTICS_CLASS = "de.splatgames.aether.connex.api.diagnostic.Diagnostics";

    private static final String DIAGNOSTIC_CODE_CLASS = "de.splatgames.aether.connex.api.diagnostic.DiagnosticCode";

    private static final String FIXTURES = "de.splatgames.aether.connex.architecture.fixtures.diagnostic";

    private static final String FIXTURE_CATALOGUE = FIXTURES + ".SelfReadCatalogFixture";

    private static final String PACKET_PROCESSOR_CLASS = "de.splatgames.aether.connex.apt.PacketProcessor";

    private static final String SCHEMA_PARSER_CLASS = "de.splatgames.aether.connex.apt.idl.Parser";

    private static final String PACKET_REGISTRY_CLASS =
            "de.splatgames.aether.connex.api.registry.PacketRegistry";

    private static final String PROCESSOR_PACKAGE = "de.splatgames.aether.connex.apt";

    private static final String CATALOGUE_SOURCE =
            "aether-connex-api/src/main/java/de/splatgames/aether/connex/api/diagnostic/Diagnostics.java";

    private static final String PACKET_PROCESSOR_SOURCE =
            "aether-connex-apt/src/main/java/de/splatgames/aether/connex/apt/PacketProcessor.java";

    private static final String PACKET_REGISTRY_SOURCE =
            "aether-connex-api/src/main/java/de/splatgames/aether/connex/api/registry/PacketRegistry.java";

    private static final int PROCESSOR_BAND_FIRST = 5000;

    private static final int PROCESSOR_BAND_LAST = 5999;

    // The processor's Messager reporting spends AC5000 to AC5006, and the schema parser spends
    // every number from AC5007 up to the one below FIRST_PROCESSOR_CODE_ABOVE_THE_PARSERS_RUN.
    // Three published sentences say that, and this file is what holds them to it.
    private static final int LAST_PROCESSOR_CODE = 5006;

    // The processor's first seven numbers were all spent before it needed an eighth, and the
    // parser's run had already been allocated above them - so the eighth could not be AC5007
    // without renumbering codes that are published. It sits above the parser's run instead, and the
    // band is two ranges rather than one boundary. This is an artifact of the order the two were
    // built, not a statement about either, and it is written here rather than left as a gap for a
    // reader to infer.
    private static final int FIRST_PROCESSOR_CODE_ABOVE_THE_PARSERS_RUN = 5025;

    // A qualified name may precede the type, so a construction written through the whole package
    // path reads the same to this pattern as one written against an import.
    private static final Pattern CODE_CONSTRUCTION =
            Pattern.compile("new\\s+(?:[A-Za-z_$][A-Za-z0-9_$]*\\s*\\.\\s*)*DiagnosticCode\\s*\\(");

    private static final Pattern CODE_NUMBER = Pattern.compile("AC(\\d{4})(?!\\d)");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("de.splatgames.aether.connex");

    @Test
    void everyDiagnosticCodeDeclaredOnDiagnosticsIsReadByAProductionClassOtherThanTheCatalogItself() {
        assertThat(diagnosticCodeFieldsOf(PRODUCTION.get(DIAGNOSTICS_CLASS)))
                .as("the catalog must declare at least one DiagnosticCode field, or this rule "
                        + "checks nothing")
                .isNotEmpty();

        assertThat(codesNoClassButTheirOwnCatalogReads(PRODUCTION, DIAGNOSTICS_CLASS))
                .as("what this proves is a read - a getstatic somewhere in the reactor - and not a "
                        + "report: ArchUnit models an access to a field, not the journey of that "
                        + "field's value into the argument of a call, so a code loaded into a "
                        + "variable and never handed to CollectedProblems or to a "
                        + "ProtocolViolationException passes here. Nobody should read this rule as "
                        + "saying more than it does. A code nothing in the reactor even reads, "
                        + "though, can be declared and reported by nobody while every module's own "
                        + "tests stay green; give it a reader or remove the constant")
                .isEmpty();
    }

    // DoNotIncludeTests is what makes "read by a production class" the true claim rather than a read
    // by anybody at all - without it, this class's own fixtures package would satisfy the rule for a
    // code that nothing outside a test source ever touches. This is proven directly rather than
    // argued: every class this fixtures package declares is compiled into this module's own
    // target/test-classes, which is the exact location DoNotIncludeTests excludes, so importing that
    // package under the same option the production test uses finds nothing to read at all - including
    // the catalog class itself. A code whose only reader lives at that location is therefore
    // invisible to everyDiagnosticCodeDeclaredOnDiagnosticsIsReadByAProductionClassOtherThanTheCatalogItself
    // no matter how many times that reader accesses it.
    @Test
    void aClassUnderThisModulesOwnTestSourcesIsInvisibleUnderTheSameImportOptionTheProductionCheckUses() {
        final JavaClasses excluded = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages(FIXTURES);

        assertThat(excluded)
                .as("this module has no src/main/java at all, so every class under " + FIXTURES
                        + " - catalog and reader alike - compiles into target/test-classes; deleting "
                        + "DoNotIncludeTests from the production check above would make a test's own "
                        + "read of a code count the same as a real production reader's")
                .isEmpty();
    }

    @Test
    void aCodeReadOnlyByTheCatalogThatDeclaresItCountsAsUnread() {
        assertThat(codesNoClassButTheirOwnCatalogReads(fixtures(), FIXTURE_CATALOGUE))
                .as("a catalog that holds a list of every code it declares reads every one of them "
                        + "itself, which would satisfy a rule that only asked for an access and make "
                        + "it vacuous for the whole catalog at once")
                .contains("READ_ONLY_BY_ITS_OWN_CATALOGUE");
    }

    @Test
    void aCodeNothingReadsAtAllCountsAsUnread() {
        assertThat(codesNoClassButTheirOwnCatalogReads(fixtures(), FIXTURE_CATALOGUE))
                .contains("READ_BY_NOBODY");
    }

    @Test
    void aCodeReadOnlyFromANestedClassOfItsCatalogCountsAsUnread() {
        assertThat(codesNoClassButTheirOwnCatalogReads(fixtures(), FIXTURE_CATALOGUE))
                .as("a code read only from a class nested inside the catalog - the shape a "
                        + "List.of(every code) holder would take if it were nested rather than "
                        + "written at top level - is still a self-read and must not satisfy the rule")
                .contains("READ_ONLY_BY_A_NESTED_HOLDER");
    }

    @Test
    void aCodeAnotherClassReadsDoesNotCountAsUnread() {
        assertThat(codesNoClassButTheirOwnCatalogReads(fixtures(), FIXTURE_CATALOGUE))
                .as("excluding a self-read must not turn into excluding every read, which would "
                        + "report the whole catalog and be noticed only by whoever deleted the rule")
                .doesNotContain("READ_BY_ANOTHER_CLASS");
    }

    @Test
    void noProductionClassOutsideTheCatalogConstructsADiagnosticCode() {
        final List<String> constructing = classesConstructingADiagnosticCode(PRODUCTION);

        assertThat(constructing)
                .as("the catalog itself constructs every code it declares, so it must appear "
                        + "here; if it does not, this scan is looking for a call nothing makes any "
                        + "more and would report the whole reactor clean whatever it contained")
                .contains(DIAGNOSTICS_CLASS);

        assertThat(outsideTheCatalog(constructing, DIAGNOSTICS_CLASS))
                .as("a DiagnosticCode is a public record over an int, so a class that constructs "
                        + "one has invented a number the catalog never declared and is a second "
                        + "declaration site whatever it is called; read the constant off "
                        + DIAGNOSTICS_CLASS + " instead, or add it there first")
                .isEmpty();
    }

    // The bytecode scan above sees a call in a class file. The processor reports twice over: once
    // from its own bytecode, when it refuses a declaration at compile time, and once through the
    // text it emits, because the decode it generates throws AC2007 in the developer's build rather
    // than in this one. That second site is a string literal here and a class file nowhere, so it is
    // read as source or it is not read at all.
    @Test
    void noProductionSourceOutsideTheCatalogConstructsADiagnosticCodeInCodeOrInTheTextItEmits()
            throws IOException {
        final Path root = RepositoryRoot.path();
        assertThat(CODE_CONSTRUCTION.matcher(codeOutsideComments(read(root.resolve(CATALOGUE_SOURCE)))).find())
                .as("the catalog's own source must match the pattern this scan searches for, or "
                        + "the pattern has drifted from how a code is written and every other "
                        + "source reads clean for the wrong reason")
                .isTrue();

        final SourceScan scan = scanSources(root, mainSourceRoots(root));

        assertThat(scan.scanned())
                .as("must have scanned at least one production Java source under " + root)
                .isNotEmpty();
        assertThat(scan.constructing())
                .as("a code constructed anywhere but the catalog is a number nothing declares, "
                        + "and a code constructed inside emitted text reaches a compiler this build "
                        + "never runs; name a constant on " + DIAGNOSTICS_CLASS + " in the emitted "
                        + "source instead. Two limits of this scan, stated where somebody hitting "
                        + "them will read them. It cannot tell emitted Java from English, so a "
                        + "sentence in a message that happens to say new DiagnosticCode(1234) is "
                        + "reported here too, and the only fix for that one is to write the sentence "
                        + "without the call in it - name the constant instead. And it does not catch "
                        + "a construction split across two string literals inside an identifier: the "
                        + "wrapping style this repository actually emits with is caught, a "
                        + "deliberate split is not, and no scan over source text would be")
                .isEmpty();
    }

    // Route 3, and the reason the two constructor scans are not enough on their own. error() renders
    // code.id() into a Messager message, so the way this processor's refusals actually reach a
    // developer is as text; a refusal written with the number spelled out constructs nothing and is
    // seen by neither constructor scan.
    @Test
    void noProductionSourceNamesADiagnosticNumberTheCatalogDoesNotDeclare() throws IOException {
        final Path root = RepositoryRoot.path();
        final Set<String> declared = declaredCodeIds();

        assertThat(declared)
                .as("the declared set is read off " + DIAGNOSTICS_CLASS + " reflectively; if it "
                        + "came back empty or without a code the catalog plainly declares, this "
                        + "rule would report every number in the reactor or none of them")
                .isNotEmpty()
                .contains(Diagnostics.PACKET_TYPE_PHASE_INVALID.id());

        assertThat(scanSources(root, mainSourceRoots(root)).undeclared())
                .as("an AC#### written into a message is a reporting site that constructs no "
                        + "DiagnosticCode at all, so it is refused here or by nothing; add the "
                        + "constant to " + DIAGNOSTICS_CLASS + " and render its id() rather than "
                        + "spelling the number into the text")
                .isEmpty();
    }

    // The detect fixture for the source half. Without one, the walk can be blinded - a guard that
    // never fires, an exemption widened to every module - and all of the assertions above stay green
    // on an empty result. The tree written here is synthetic and each file carries one evasion the
    // scan is claimed to close, so a change that stops closing it fails here rather than passing
    // quietly. The module directory is named the way a real one is, so widening the catalog
    // exemption to a name prefix blinds this fixture too.
    @Test
    void aSyntheticSourceTreeIsReadByTheSameWalkTheProductionScanUses(@TempDir final Path fixtureRoot)
            throws IOException {
        final Path sources = fixtureRoot.resolve("aether-connex-probe/src/main/java/probe");
        Files.createDirectories(sources);
        writeFixture(sources, "Qualified.java", QUALIFIED_CONSTRUCTION);
        writeFixture(sources, "WrappedEmission.java", WRAPPED_EMISSION);
        writeFixture(sources, "CommentBracketedEmission.java", COMMENT_BRACKETED_EMISSION);
        writeFixture(sources, "MarkerInAnEmittedLine.java", MARKER_IN_AN_EMITTED_LINE);
        writeFixture(sources, "NumberInAMessage.java", NUMBER_IN_A_MESSAGE);
        writeFixture(sources, "Innocent.java", INNOCENT);

        final SourceScan scan = scanSources(fixtureRoot, mainSourceRoots(fixtureRoot));

        assertThat(scan.scanned())
                .as("the walk must reach every source under a module's src/main/java, or a file it "
                        + "never opened reads clean")
                .hasSize(6);

        assertThat(scan.constructing())
                .as("a construction written through the whole package path, one wrapped across two "
                        + "lines.add calls the way the processor's own emission wraps, one bracketed "
                        + "by emitted comment markers that are string literals rather than comments, "
                        + "and one on the same line as an emitted // that is a literal too - each of "
                        + "these escaped an earlier version of this scan")
                .containsExactlyInAnyOrder(
                        "aether-connex-probe/src/main/java/probe/Qualified.java",
                        "aether-connex-probe/src/main/java/probe/WrappedEmission.java",
                        "aether-connex-probe/src/main/java/probe/CommentBracketedEmission.java",
                        "aether-connex-probe/src/main/java/probe/MarkerInAnEmittedLine.java");

        assertThat(scan.undeclared())
                .as("a number rendered into a message constructs nothing, which is how the "
                        + "processor's refusals actually reach a developer")
                .containsExactly(
                        "aether-connex-probe/src/main/java/probe/NumberInAMessage.java names AC9989");
    }

    @Test
    void aSourceNamingOnlyCodesTheCatalogDeclaresIsNotReportedByTheSourceScan(
            @TempDir final Path fixtureRoot) throws IOException {
        final Path sources = fixtureRoot.resolve("aether-connex-probe/src/main/java/probe");
        Files.createDirectories(sources);
        writeFixture(sources, "Innocent.java", INNOCENT);

        final SourceScan scan = scanSources(fixtureRoot, mainSourceRoots(fixtureRoot));

        assertThat(scan.scanned()).hasSize(1);
        assertThat(scan.undeclared())
                .as("a message naming a code the catalog does declare is the ordinary case and "
                        + "must not be reported, or the rule is a rule against writing a code down")
                .isEmpty();
        assertThat(scan.constructing()).isEmpty();
    }

    // The rule this is named after has two halves and each has its own notion of scope: the bytecode
    // half scans the classes PRODUCTION imports, the source half scans the files mainSourceRoots
    // walks. Both scopes are read here, from the same expressions the rules use, so narrowing either
    // one back to a single package or a single module fails this test rather than leaving it green
    // with its name still claiming both.
    @Test
    void theReportingSitesThisRuleCoversIncludeTheProcessorsAndTheRuntimes() throws IOException {
        assertThat(namesOf(PRODUCTION))
                .as("the bytecode half scans exactly what PRODUCTION imported; a code invented in a "
                        + "class outside that import is refused by nothing")
                .contains(PACKET_PROCESSOR_CLASS, PACKET_REGISTRY_CLASS);

        assertThat(classesHandingADiagnosticCodeToACodeUnit(PRODUCTION))
                .as("a rule over one half of the build is half a rule: the compile-time reporter "
                        + "and the runtime reporter both have to be among the classes the rule "
                        + "above scans, or a code invented on the side it cannot see is refused by "
                        + "nothing")
                .contains(PACKET_PROCESSOR_CLASS, PACKET_REGISTRY_CLASS);

        final Path root = RepositoryRoot.path();
        assertThat(scanSources(root, mainSourceRoots(root)).scanned())
                .as("the source half scans exactly the files this walk opened, and the two "
                        + "reporters' own sources are the ones it exists for")
                .contains(PACKET_PROCESSOR_SOURCE, PACKET_REGISTRY_SOURCE);
    }

    @Test
    void theCodeForAnAnnotatedTypeThatIsNotAPacketIsReadByBothTheProcessorAndTheRegistry() {
        assertThat(classesReading(PRODUCTION, DIAGNOSTICS_CLASS, "NOT_A_PACKET_CLASS"))
                .as("the package documentation of aether-connex-apt says the processor and the "
                        + "registry report one number for this mistake; a second number spent on "
                        + "either side makes that sentence false")
                .contains(PACKET_PROCESSOR_CLASS, PACKET_REGISTRY_CLASS);
    }

    @Test
    void theCodeForATypeThatCannotBeAConcretePacketIsReadByBothTheProcessorAndTheRegistry() {
        assertThat(classesReading(PRODUCTION, DIAGNOSTICS_CLASS, "PACKET_TYPE_NOT_CONCRETE"))
                .as("the package documentation of aether-connex-apt says the processor and the "
                        + "registry report one number for this mistake; a second number spent on "
                        + "either side makes that sentence false")
                .contains(PACKET_PROCESSOR_CLASS, PACKET_REGISTRY_CLASS);
    }

    // The processor module's package documentation says nothing there declares a code of its own and
    // that a refusal reads its number out of the catalog. Both halves of that sentence are checked
    // here rather than left as prose: a static field of this type declared anywhere in the
    // processor's own package is the alias shape the sentence forbids, and it would carry no new
    // number while still being a second place to look.
    //
    // What separates an alias from a payload is being a record component, and the difference is not
    // cosmetic. A component of a record is a code traveling on a value somebody returns - the
    // schema parser's problem carries the code that names a mistake alongside the line and column
    // that produced it - and nobody looks a number up there, because the value was handed to them
    // with the number already in it. Anything else is a second lookup site: a name in this module
    // that stands for a number the catalog also names, and being an instance field rather than a
    // static one makes it no less of one.
    //
    // A record's instance fields are exactly its components - the language allows a record no other
    // one - so a non-static field of a record is a component and nothing else has to be read to know
    // it.
    @Test
    void noClassInTheProcessorModuleDeclaresADiagnosticCodeFieldThatIsNotAPayload() {
        final List<String> declaring = new ArrayList<>();
        for (final JavaClass candidate : PRODUCTION) {
            if (!candidate.getPackageName().startsWith(PROCESSOR_PACKAGE)) {
                continue;
            }
            for (final JavaField field : diagnosticCodeFieldsOf(candidate)) {
                if (!isARecordComponent(candidate, field)) {
                    declaring.add(candidate.getName() + "#" + field.getName());
                }
            }
        }

        assertThat(declaring)
                .as("a field of this type in " + PROCESSOR_PACKAGE + " that is not a record "
                        + "component is a second place a number is looked up, whether or not it "
                        + "invents one and whether or not it is static: read " + DIAGNOSTICS_CLASS
                        + " at the site that reports")
                .isEmpty();
    }

    @Test
    void anInstanceFieldOutsideARecordIsFoundByTheAliasRule() {
        final JavaClasses aliases = new ClassFileImporter().importClasses(
                InstanceFieldAliasFixture.class, PayloadRecordFixture.class);

        final List<String> declaring = new ArrayList<>();
        for (final JavaClass candidate : aliases) {
            for (final JavaField field : diagnosticCodeFieldsOf(candidate)) {
                if (!isARecordComponent(candidate, field)) {
                    declaring.add(candidate.getName() + "#" + field.getName());
                }
            }
        }

        assertThat(declaring)
                .as("an instance field standing for a code is the same second lookup site a static "
                        + "one is, and a rule written against the static modifier passes it")
                .containsExactly(InstanceFieldAliasFixture.class.getName() + "#phaseInvalid");
    }

    // The band belongs to the module and not to one class in it. It was written against the
    // processor because the processor was the only thing in aether-connex-apt that reported
    // anything; the schema parser beside it reports a mistake found at the same point in a build,
    // in text nothing compiled, and reads its numbers out of the same catalog. What the rule is
    // actually for survives that: a code in this band that no production class of the module reads
    // is reported somewhere the module's documentation does not describe, or reported nowhere.
    @Test
    void everyCodeInTheProcessorModulesOwnBandIsReadByAProductionClassOfThatModule() {
        final List<String> unreadInTheModule = new ArrayList<>();
        int inBand = 0;
        for (final JavaField field : diagnosticCodeFieldsOf(PRODUCTION.get(DIAGNOSTICS_CLASS))) {
            if (!isInTheProcessorBand(field.getName())) {
                continue;
            }
            inBand++;
            if (classesReading(PRODUCTION, DIAGNOSTICS_CLASS, field.getName()).stream()
                    .noneMatch(reader -> reader.startsWith(PROCESSOR_PACKAGE + "."))) {
                unreadInTheModule.add(field.getName());
            }
        }

        assertThat(inBand)
                .as("the band this checks must have codes in it, or the rule passes by looking at "
                        + "nothing")
                .isPositive();
        assertThat(unreadInTheModule)
                .as("the package documentation of aether-connex-apt says a refusal there reads its "
                        + "number out of the catalog, and the AC5000 band is that module's own; "
                        + "a code in that band no class of the module reads is either reported "
                        + "somewhere the documentation does not describe or reported nowhere")
                .isEmpty();
    }

    // What broadening the band rule to the module lost is which half of the band belongs to whom,
    // and three published sentences say it: this module's package documentation, the schema
    // package's own, and the catalog's note on its fourth and fifth carriers. Asserting that both
    // reporters exist leaves all three of them free to become false - move a schema code's only
    // read into the processor and nothing here would have noticed. So the split is what is
    // asserted, off the reads the catalog's own fields carry.
    @Test
    void theProcessorReadsTheFirstHalfOfTheBandAndTheSchemaParserReadsTheRest() {
        final List<String> misplaced = new ArrayList<>();
        int processorCodes = 0;
        int parserCodes = 0;
        for (final JavaField field : diagnosticCodeFieldsOf(PRODUCTION.get(DIAGNOSTICS_CLASS))) {
            if (!isInTheProcessorBand(field.getName())) {
                continue;
            }
            final List<String> readers = classesReading(PRODUCTION, DIAGNOSTICS_CLASS, field.getName());
            final boolean processorReads = readBy(readers, PACKET_PROCESSOR_CLASS);
            final boolean parserReads = readBy(readers, SCHEMA_PARSER_CLASS);
            final int number = numberOf(field.getName());
            if (number <= LAST_PROCESSOR_CODE
                    || number >= FIRST_PROCESSOR_CODE_ABOVE_THE_PARSERS_RUN) {
                processorCodes++;
                if (!processorReads || parserReads) {
                    misplaced.add(field.getName() + " is read by " + readers);
                }
            } else {
                parserCodes++;
                if (!parserReads || processorReads) {
                    misplaced.add(field.getName() + " is read by " + readers);
                }
            }
        }

        assertThat(processorCodes)
                .as("both halves must have codes in them, or this rule passes by looking at nothing")
                .isPositive();
        assertThat(parserCodes).isPositive();
        assertThat(misplaced)
                .as("three published sentences say which part of the AC5000 band belongs to whom: "
                        + PACKET_PROCESSOR_CLASS + " reports AC" + PROCESSOR_BAND_FIRST + " to AC"
                        + LAST_PROCESSOR_CODE + " and AC" + FIRST_PROCESSOR_CODE_ABOVE_THE_PARSERS_RUN
                        + " upward through a Messager against an element, and " + SCHEMA_PARSER_CLASS
                        + " reports the run between them on a value it answers a parse with. A code "
                        + "read from the other side makes those sentences false while every "
                        + "count-based rule stays green")
                .isEmpty();
    }

    // A code reported from two places is a code a reader has to find twice, which this project
    // forbids: two paths that need one code share the method that raises it. Counting classes
    // cannot see this - one class reporting one code three times reads exactly like one class
    // reporting it once - so this counts the code units inside the
    // class that read the field.
    //
    // What a code unit is, measured against ArchUnit rather than assumed. A method is one, and
    // every switch arm and every branch inside it belongs to that one: three reports of one code
    // from three arms of one switch pass here, and the rule is a constraint on how many methods
    // report a code rather than on how many statements do. An access written inside a lambda
    // belongs to the method that declares the lambda, so a lambda is not a second site and moving
    // a read into one changes nothing. A nested class, an anonymous class and a static initializer
    // are each their own code unit, and each is a second site.
    //
    // The scope is one module's reads rather than the whole reactor's, because a code reported by
    // this module and by the runtime alike is a decision the processor's own package documentation
    // states: a mistake the processor shares with the runtime is reported under the runtime's
    // number, so AC1006 and AC1014 are read once here and once in PacketRegistry. One place means
    // one place per reporter, and a reactor-wide count would refuse a sentence three files publish.
    //
    // The way to satisfy this count without sharing a raiser is to read the code once into a name
    // of the module's own and report from that name twice; that shape is not left to this rule,
    // because noClassInTheProcessorModuleDeclaresADiagnosticCodeFieldThatIsNotAPayload above
    // refuses the name itself.
    @Test
    void eachCodeTheProcessorModuleReadsIsReadFromExactlyOnePlaceInIt() {
        final List<String> readTwice = new ArrayList<>();
        int processorCodes = 0;
        int parserCodes = 0;
        for (final JavaField field : diagnosticCodeFieldsOf(PRODUCTION.get(DIAGNOSTICS_CLASS))) {
            final Set<String> sites = new TreeSet<>();
            final List<String> owners = new ArrayList<>();
            for (final JavaFieldAccess access : PRODUCTION.get(DIAGNOSTICS_CLASS)
                    .getField(field.getName()).getAccessesToSelf()) {
                if (access.getAccessType() == AccessType.GET
                        && access.getOriginOwner().getName().startsWith(PROCESSOR_PACKAGE + ".")) {
                    sites.add(access.getOrigin().getFullName());
                    owners.add(access.getOriginOwner().getName());
                }
            }
            if (readBy(owners, PACKET_PROCESSOR_CLASS)) {
                processorCodes++;
            }
            if (readBy(owners, SCHEMA_PARSER_CLASS)) {
                parserCodes++;
            }
            if (sites.size() > 1) {
                readTwice.add(field.getName() + " is read from " + sites);
            }
        }

        assertThat(processorCodes)
                .as("the processor's own reads must be in scope, or this rule covers half the "
                        + "module and reads as though it covered all of it")
                .isPositive();
        assertThat(parserCodes)
                .as("the schema parser's reads must be in scope for the same reason")
                .isPositive();
        assertThat(readTwice)
                .as("a code is reported from exactly one place; two paths that need one code share "
                        + "the method that raises it, so the field is read once and the sentences "
                        + "travel to it")
                .isEmpty();
    }

    @Test
    void aClassOutsideTheCatalogThatConstructsItsOwnCodeIsFoundByTheRule() {
        assertThat(outsideTheCatalog(classesConstructingADiagnosticCode(fixtureAndItsCatalog()),
                FIXTURE_CATALOGUE))
                .as("the shape the rule exists for: a class that mints a number and reports it, "
                        + "which compiles, runs, and is declared by no catalog anywhere")
                .containsExactly(UndeclaredCodeFixture.class.getName());
    }

    // The assertion is on what the finder produced, not on what the filter returned: asking whether
    // outsideTheCatalog(names, catalog) contains catalog asks a question the helper answers by
    // construction and would pass with the fixture deleted.
    @Test
    void aCatalogConstructingTheCodesItDeclaresIsNotFoundByTheRule() {
        final List<String> constructing = classesConstructingADiagnosticCode(fixtureAndItsCatalog());

        assertThat(constructing)
                .as("the fixture catalog declares its codes by constructing them, so the finder "
                        + "must see it; if it does not, the exclusion below is excluding a name "
                        + "that was never there")
                .contains(FIXTURE_CATALOGUE);

        assertThat(outsideTheCatalog(constructing, FIXTURE_CATALOGUE))
                .as("declaring a code is constructing one, so a rule that reported the catalog "
                        + "would report the only class allowed to do this and be deleted by the "
                        + "next person who read it")
                .doesNotContain(FIXTURE_CATALOGUE);
    }

    private static final String QUALIFIED_CONSTRUCTION = """
            package probe;

            final class Qualified {

                static Object mint() {
                    return new de.splatgames.aether.connex.api.diagnostic.DiagnosticCode(9999);
                }
            }
            """;

    private static final String WRAPPED_EMISSION = """
            package probe;

            import java.util.List;

            final class WrappedEmission {

                static void emit(final List<String> lines) {
                    lines.add("    throw new ProtocolViolationException(new");
                    lines.add("            DiagnosticCode(9998), \\"Too many elements.\\");");
                }
            }
            """;

    private static final String COMMENT_BRACKETED_EMISSION = """
            package probe;

            import java.util.List;

            final class CommentBracketedEmission {

                static void emit(final List<String> lines) {
                    lines.add("    /* the read below refuses an overrun");
                    lines.add("       and this line closes the note */ throw new "
                            + "ProtocolViolationException(new DiagnosticCode(9997), \\"x\\");");
                }
            }
            """;

    private static final String MARKER_IN_AN_EMITTED_LINE = """
            package probe;

            import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
            import java.util.List;

            final class MarkerInAnEmittedLine {

                static void emit(final List<String> lines, final String name) {
                    lines.add("// Generated from " + name + new DiagnosticCode(9995));
                }
            }
            """;

    // AC9989 is outside every band the catalog's own table declares, which is what makes this
    // fixture stable. It named AC5007 until the schema parser spent that number, at which point the
    // fixture stopped being an undeclared code and this rule passed by finding nothing. A fixture
    // that borrows "the next unused number" retires itself the day the next unit allocates one, so
    // an invented number here is always taken from the 999x range the other fixtures in this file
    // use and never from a band a real code will ever reach.
    private static final String NUMBER_IN_A_MESSAGE = """
            package probe;

            final class NumberInAMessage {

                static String refuse() {
                    return "AC9989: probe.Probe declares two phases. Fix: declare one.";
                }
            }
            """;

    private static final String INNOCENT = """
            package probe;

            // A note about new DiagnosticCode(9996) in a comment, which is not code.
            final class Innocent {

                static String refuse() {
                    return "AC1006: probe.Probe is annotated as a packet but is not one.";
                }
            }
            """;

    // A class outside the catalog that invents a code and hands it to a reporting site. It is
    // nested in this test rather than added to the fixtures package so the number it invents sits
    // beside the rule it proves; DoNotIncludeTests keeps it out of the production scans either way,
    // and 9994 continues the fixture catalog's own numbering outside every band Diagnostics
    // allocates from, so a search for a real code never lands here.
    private static final class UndeclaredCodeFixture {

        private UndeclaredCodeFixture() {
        }

        static ProtocolViolationException report() {
            return new ProtocolViolationException(new DiagnosticCode(9994),
                    "A code no catalog declares reached a reporting site.");
        }
    }

    // The shape the alias rule exists for, written as an instance field rather than a static one:
    // it invents no number, it holds no line and no column, and it is a second name for something
    // the catalog already names.
    private static final class InstanceFieldAliasFixture {

        private final DiagnosticCode phaseInvalid = Diagnostics.PACKET_TYPE_PHASE_INVALID;

        private DiagnosticCode code() {
            return this.phaseInvalid;
        }
    }

    // The shape the rule must not report: a code traveling on a value, which is what every schema
    // problem the parser answers with carries.
    private record PayloadRecordFixture(DiagnosticCode code, int line) {
    }

    private record SourceScan(List<String> scanned, List<String> constructing, List<String> undeclared) {
    }

    private static void writeFixture(final Path directory, final String name, final String content)
            throws IOException {
        Files.writeString(directory.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static JavaClasses fixtureAndItsCatalog() {
        return new ClassFileImporter()
                .importClasses(UndeclaredCodeFixture.class, SelfReadCatalogFixture.class);
    }

    private static JavaClasses fixtures() {
        return new ClassFileImporter().importPackages(FIXTURES);
    }

    private static List<String> namesOf(final JavaClasses classes) {
        final List<String> names = new ArrayList<>();
        for (final JavaClass candidate : classes) {
            names.add(candidate.getName());
        }
        return names;
    }

    private static List<String> classesConstructingADiagnosticCode(final JavaClasses classes) {
        final List<String> constructing = new ArrayList<>();
        for (final JavaClass candidate : classes) {
            for (final JavaConstructorCall call : candidate.getConstructorCallsFromSelf()) {
                if (call.getTargetOwner().getName().equals(DIAGNOSTIC_CODE_CLASS)) {
                    constructing.add(candidate.getName());
                    break;
                }
            }
        }
        return constructing;
    }

    private static List<String> classesHandingADiagnosticCodeToACodeUnit(final JavaClasses classes) {
        final List<String> reporting = new ArrayList<>();
        for (final JavaClass candidate : classes) {
            for (final JavaCodeUnitAccess<?> access : candidate.getCodeUnitAccessesFromSelf()) {
                if (takesADiagnosticCode(access.getTarget())) {
                    reporting.add(candidate.getName());
                    break;
                }
            }
        }
        return reporting;
    }

    private static boolean takesADiagnosticCode(final CodeUnitAccessTarget target) {
        for (final JavaClass parameter : target.getRawParameterTypes()) {
            if (parameter.getName().equals(DIAGNOSTIC_CODE_CLASS)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> classesReading(final JavaClasses classes,
                                               final String catalogClass,
                                               final String field) {
        final List<String> readers = new ArrayList<>();
        for (final JavaFieldAccess access : classes.get(catalogClass).getField(field).getAccessesToSelf()) {
            if (access.getAccessType() == AccessType.GET) {
                readers.add(access.getOriginOwner().getName());
            }
        }
        return readers;
    }

    private static List<String> outsideTheCatalog(final List<String> names, final String catalog) {
        final List<String> outside = new ArrayList<>();
        for (final String name : names) {
            if (!name.equals(catalog) && !name.startsWith(catalog + "$")) {
                outside.add(name);
            }
        }
        return outside;
    }

    private static List<Path> mainSourceRoots(final Path root) throws IOException {
        final List<Path> roots = new ArrayList<>();
        try (Stream<Path> entries = Files.list(root)) {
            entries.filter(Files::isDirectory)
                    .map(module -> module.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .forEach(roots::add);
        }
        return roots;
    }

    private static SourceScan scanSources(final Path root, final List<Path> sourceRoots) throws IOException {
        final Set<String> declared = declaredCodeIds();
        final List<String> scanned = new ArrayList<>();
        final List<String> constructing = new ArrayList<>();
        final List<String> undeclared = new ArrayList<>();
        for (final Path sourceRoot : sourceRoots) {
            try (Stream<Path> files = Files.walk(sourceRoot)) {
                final List<Path> sources = files.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(".java"))
                        .sorted()
                        .toList();
                for (final Path file : sources) {
                    final String relative = relativeName(root, file);
                    scanned.add(relative);
                    final String source = read(file);
                    final String code = codeOutsideComments(source);
                    final String literals = concatenatedStringLiterals(source);
                    if (!CATALOGUE_SOURCE.equals(relative)
                            && (CODE_CONSTRUCTION.matcher(code).find()
                            || CODE_CONSTRUCTION.matcher(literals).find())) {
                        constructing.add(relative);
                    }
                    for (final String id : codeNumbersIn(code, literals)) {
                        if (!declared.contains(id)) {
                            undeclared.add(relative + " names " + id);
                        }
                    }
                }
            }
        }
        return new SourceScan(scanned, constructing, undeclared);
    }

    private static Set<String> codeNumbersIn(final String code, final String literals) {
        final Set<String> found = new TreeSet<>();
        collectCodeNumbers(code, found);
        collectCodeNumbers(literals, found);
        return found;
    }

    private static void collectCodeNumbers(final String text, final Set<String> found) {
        final Matcher matcher = CODE_NUMBER.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group());
        }
    }

    private static Set<String> declaredCodeIds() {
        final Set<String> ids = new TreeSet<>();
        for (final Field field : Diagnostics.class.getDeclaredFields()) {
            if (!field.getType().equals(DiagnosticCode.class)) {
                continue;
            }
            try {
                ids.add(((DiagnosticCode) field.get(null)).id());
            } catch (final IllegalAccessException unreadable) {
                throw new IllegalStateException("Failed to read " + field.getName()
                        + " off the catalog", unreadable);
            }
        }
        return ids;
    }

    private static boolean isInTheProcessorBand(final String field) {
        final int number = numberOf(field);
        return number >= PROCESSOR_BAND_FIRST && number <= PROCESSOR_BAND_LAST;
    }

    private static int numberOf(final String field) {
        try {
            return ((DiagnosticCode) Diagnostics.class.getField(field).get(null)).number();
        } catch (final IllegalAccessException | NoSuchFieldException unreadable) {
            throw new IllegalStateException("Failed to read " + field + " off the catalog", unreadable);
        }
    }

    // A read from inside a nested class compiles to an access whose origin owner is that nested
    // class - the parser's own recognizer is one - so a reader is the class itself or something
    // declared inside it.
    private static boolean readBy(final List<String> readers, final String className) {
        return readers.stream()
                .anyMatch(reader -> reader.equals(className) || reader.startsWith(className + "$"));
    }

    // A record's instance fields are exactly its components, so a non-static field of a record is a
    // payload and every other field of this type is a name standing for a number.
    private static boolean isARecordComponent(final JavaClass owner, final JavaField field) {
        return owner.isRecord() && !field.getModifiers().contains(JavaModifier.STATIC);
    }

    private static String relativeName(final Path root, final Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    // Comments are removed by walking the source rather than by matching a pattern over it. The two
    // patterns this replaced were wrong in both directions on live code: a // inside a string
    // literal deleted the rest of a real line, and a /* and a */ that were themselves string
    // literals - which is exactly what a processor emitting a comment writes - deleted everything
    // between them, construction included.
    private static String codeOutsideComments(final String source) {
        return lex(source, false);
    }

    // Every string literal of the file, end to end and in order. A construction wrapped across two
    // lines.add calls is two literals in the source and one token sequence here, which is the
    // wrapping style the processor's own emission uses. This view says nothing about where a literal
    // ends, so two unrelated literals that happen to abut into the pattern are reported as well.
    private static String concatenatedStringLiterals(final String source) {
        return lex(source, true);
    }

    private static String lex(final String source, final boolean literalsOnly) {
        final StringBuilder out = new StringBuilder(source.length());
        final int length = source.length();
        int at = 0;
        while (at < length) {
            final char current = source.charAt(at);
            if (current == '/' && at + 1 < length && source.charAt(at + 1) == '/') {
                while (at < length && source.charAt(at) != '\n') {
                    at++;
                }
                append(out, literalsOnly, "\n");
            } else if (current == '/' && at + 1 < length && source.charAt(at + 1) == '*') {
                at += 2;
                while (at + 1 < length && !(source.charAt(at) == '*' && source.charAt(at + 1) == '/')) {
                    at++;
                }
                at = Math.min(at + 2, length);
                append(out, literalsOnly, " ");
            } else if (current == '"' && at + 2 < length && source.charAt(at + 1) == '"'
                    && source.charAt(at + 2) == '"') {
                at += 3;
                final int start = at;
                while (at < length && !isTextBlockEnd(source, at)) {
                    at += source.charAt(at) == '\\' ? 2 : 1;
                }
                final int end = Math.min(at, length);
                appendLiteral(out, literalsOnly, source.substring(start, end));
                at = Math.min(end + 3, length);
            } else if (current == '"') {
                at++;
                final int start = at;
                while (at < length && source.charAt(at) != '"') {
                    at += source.charAt(at) == '\\' ? 2 : 1;
                }
                final int end = Math.min(at, length);
                appendLiteral(out, literalsOnly, source.substring(start, end));
                at = Math.min(end + 1, length);
            } else if (current == '\'') {
                final int start = at;
                at++;
                while (at < length && source.charAt(at) != '\'') {
                    at += source.charAt(at) == '\\' ? 2 : 1;
                }
                at = Math.min(at + 1, length);
                append(out, literalsOnly, source.substring(start, at));
            } else {
                append(out, literalsOnly, String.valueOf(current));
                at++;
            }
        }
        return out.toString();
    }

    private static boolean isTextBlockEnd(final String source, final int at) {
        return source.charAt(at) == '"' && at + 2 < source.length()
                && source.charAt(at + 1) == '"' && source.charAt(at + 2) == '"';
    }

    private static void appendLiteral(final StringBuilder out,
                                      final boolean literalsOnly,
                                      final String content) {
        if (literalsOnly) {
            out.append(content);
        } else {
            out.append('"').append(content).append('"');
        }
    }

    private static void append(final StringBuilder out, final boolean literalsOnly, final String text) {
        if (!literalsOnly) {
            out.append(text);
        }
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + file, e);
        }
    }

    private static List<String> codesNoClassButTheirOwnCatalogReads(final JavaClasses classes,
                                                                     final String catalogClass) {
        final JavaClass catalog = classes.get(catalogClass);
        final List<String> unread = new ArrayList<>();
        for (final JavaField field : diagnosticCodeFieldsOf(catalog)) {
            final boolean readElsewhere = field.getAccessesToSelf().stream()
                    .anyMatch(access -> access.getAccessType() == AccessType.GET
                            && !isCatalogOrNestedInIt(access.getOriginOwner(), catalog));
            if (!readElsewhere) {
                unread.add(field.getName());
            }
        }
        return unread;
    }

    // A nested, anonymous or local class compiles to its own JavaClass whose binary name is the
    // catalog's name with "$..." appended, and its origin owner is that nested class rather than
    // the catalog itself, so plain equality misses it. A lambda body is different: javac owns the
    // synthetic method to the enclosing class, so a lambda's access is already excluded by the plain
    // equality check and needs no special case here.
    private static boolean isCatalogOrNestedInIt(final JavaClass owner, final JavaClass catalog) {
        return owner.equals(catalog) || owner.getName().startsWith(catalog.getName() + "$");
    }

    private static List<JavaField> diagnosticCodeFieldsOf(final JavaClass catalog) {
        final List<JavaField> fields = new ArrayList<>();
        for (final JavaField field : catalog.getFields()) {
            if (field.getRawType().getName().equals(DIAGNOSTIC_CODE_CLASS)) {
                fields.add(field);
            }
        }
        return fields;
    }
}
