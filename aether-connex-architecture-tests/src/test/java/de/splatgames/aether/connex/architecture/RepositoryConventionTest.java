package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.Source;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.lang.module.ModuleDescriptor;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Repository-wide conventions no ArchUnit rule can see, because they are properties of the file
 * system and the build rather than of imported bytecode: a module descriptor anywhere in the tree,
 * the forbidden word in a source file, a module holding source that {@link ModuleBoundaryTest}'s
 * importer cannot reach, and a {@code maven.javadoc.skip} concession that has outlived its reason.
 *
 * <p>Every check starts from {@link RepositoryRoot#path()} rather than
 * {@code maven.multiModuleProjectDirectory}: this repository carries no {@code .mvn} directory, so
 * that property falls back to the working directory and a check built on it reports success having
 * scanned nothing when run from inside a submodule. Every check also asserts a non-zero count of
 * what it scanned, for the same reason.
 *
 * <p>One gap, recorded rather than assumed closed. {@code doclint=all} in the root {@code pom.xml}
 * is not quite the same statement as "the repository is under strict doclint": the javadoc execution
 * runs per module, and a module could exempt itself with {@code maven.javadoc.skip}, which is what
 * {@link #javadocSkipFlagIsAbsentFromEveryModuleThatPublishesAPublicType()} keeps bounded - no module
 * sets it today. And nothing here detects a module that sets {@code <doclint>none</doclint>} or
 * {@code <failOnWarnings>false</failOnWarnings>} of its own; no module does today.
 */
class RepositoryConventionTest {

    /**
     * Matches a top-level public type declaration at the beginning of a line, which is how every
     * top-level type in this repository is written. A {@code package-info.java} declares a package and
     * no type, so it does not match.
     */
    private static final Pattern PUBLIC_TYPE_DECLARATION = Pattern.compile(
            "(?m)^public\\s+(?:[A-Za-z]+\\s+)*(?:class|interface|enum|record|@interface)\\s+\\w");

    private static final Pattern MODULE_ELEMENT = Pattern.compile("<module>([^<]+)</module>");
    private static final Pattern MODULES_BLOCK = Pattern.compile("<modules>(.*?)</modules>", Pattern.DOTALL);
    private static final Pattern MODULE_INFO_FILE = Pattern.compile("module-info\\..+");
    private static final String AUTOMATIC_MODULE_NAME_MARKER = "Automatic-Module-Name";
    private static final String MAVEN_JAVADOC_SKIP_PROPERTY = "<maven.javadoc.skip>true</maven.javadoc.skip>";
    private static final Pattern JAVADOC_PLUGIN_BLOCK = Pattern.compile(
            "<artifactId>\\s*maven-javadoc-plugin\\s*</artifactId>.*?</plugin>", Pattern.DOTALL);
    // Case-insensitive because Plexus converts a boolean parameter case-insensitively: <skip>TRUE</skip>
    // disables the execution exactly as <skip>true</skip> does, and a pattern that only matches the
    // lower-case spelling reports the rule healthy while the plugin has already turned it off.
    private static final Pattern PLUGIN_SKIP_ELEMENT = Pattern.compile(
            "<skip>\\s*true\\s*</skip>", Pattern.CASE_INSENSITIVE);
    /**
     * Matches the end of one doc comment followed by the start of another with only whitespace in
     * between. Javadoc binds a comment to the next declaration, so the first of the two documents
     * nothing and the declaration it was written for is silently undocumented.
     */
    private static final Pattern CONSECUTIVE_DOC_COMMENTS = Pattern.compile("\\*/\\s*/\\*\\*");
    /**
     * Matches an {@code @FuzzTest} annotation together with the declaration it applies to, allowing
     * for exactly what a routine edit produces between the two: arguments on the annotation itself
     * (say {@code maxDuration}), and one or more further annotations before the method signature. A
     * fixed-size line window breaks on both of those, which is why this matches across the whole
     * (comment-stripped) source instead. The capturing group sits inside a repeated group so that,
     * of every word between the annotation and the opening parenthesis, the last one - the method
     * name - is what survives as its captured value.
     */
    private static final Pattern FUZZ_TEST_METHOD = Pattern.compile(
            "@FuzzTest\\b(?:\\([^)]*\\))?(?:\\s*@\\w+(?:\\([^)]*\\))?)*(?:\\s+(\\w+))+\\s*\\(",
            Pattern.DOTALL);
    private static final String GIT_ATTRIBUTES_FILE = ".gitattributes";
    /**
     * The suffix a generated-code golden is committed under, hand-maintained rather than derived:
     * {@code GeneratedIdentityTest.REFERENCE_CODECS} builds its nine reference names through record
     * constructors, not as string literals, so a regular expression cannot recover them reliably the
     * way it recovers the two names in {@code SchemaCodeGeneratorTest.GENERATED_TYPES}. This constant
     * has to match the pattern in the root {@code .gitattributes} exactly - a golden committed under
     * any other suffix is invisible to both.
     */
    private static final String GOLDEN_TEXT_SUFFIX = ".java.txt";
    private static final String TEXT_ATTRIBUTE = "text";
    private static final String EOL_ATTRIBUTE = "eol";
    private static final String LINE_FEED_ENDINGS = "lf";
    private static final String ATTRIBUTE_SET = "set";
    private static final String ATTRIBUTE_UNSET = "unset";
    private static final String ATTRIBUTE_UNSPECIFIED = "unspecified";
    // Below the 509 files this repository tracks today, but far above what a scan that walked
    // nothing and fell back to the pom.xml paths this test supplies itself could ever reach - the
    // floor a vacuous non-empty check on a hand-supplied list was previously able to clear.
    private static final int TRACKED_FILE_COUNT_FLOOR = 400;
    // Jazzer writes a reproducer into its method's corpus directory under this name, and no such
    // file is committed yet. The attributes are read for this path rather than for a file on disk
    // because the exemption has to already cover the first reproducer that arrives: it is copied
    // in from a fuzzing run, by somebody who is not editing .gitattributes at the same time.
    private static final String REPRODUCER_YET_TO_ARRIVE = "crash-0da39a3ee5e6b4b0d3255bfef95601890";
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final String BUILD_ENVIRONMENT_EXECUTION_ID = "enforce-build-environment";
    /**
     * Matches the whole {@code enforce-build-environment} execution rather than only the
     * {@code bannedDependencies} rule inside it: {@code <fail>} and whether the {@code enforce} goal
     * is even bound both sit outside that inner block, and a rule nobody's execution runs enforces
     * nothing. Tolerant of an attribute on the tag for the reason
     * {@link #DIALECT_CONFINEMENT_EXECUTION_BLOCK} is.
     */
    private static final Pattern ENFORCER_EXECUTION_BLOCK = Pattern.compile(
            "<execution\\b[^>]*>\\s*<id>" + BUILD_ENVIRONMENT_EXECUTION_ID + "</id>.*?</execution>",
            Pattern.DOTALL);
    // Read as a whole block for the same reason the one above is: the rule inside an execution says
    // nothing about whether anything runs it. Tolerant of an attribute on the tag for the same
    // reason its two siblings are, and worth no more than they are - see
    // DIALECT_CONFINEMENT_EXECUTION_BLOCK for what that reason turned out to be worth.
    private static final Pattern API_MIGRATION_BAN_EXECUTION_BLOCK = Pattern.compile(
            "<execution\\b[^>]*>\\s*<id>enforce-api-migration-ban</id>.*?</execution>", Pattern.DOTALL);
    private static final String DIALECT_CONFINEMENT_EXECUTION_ID = "enforce-datafixers-dialect-confinement";
    // The dialect-confinement rule is declared once in the root pom and inherited by every module,
    // so one pattern reads both the root's full execution and the two-line override a module writes
    // to unbind it. Nothing in the text tells those two apart - only which pom it was read from
    // does, which is why every check below opens a file it names rather than scanning for a shape.
    // <execution\b[^>]*> rather than a bare <execution> tolerates an attribute on the tag. The
    // reason first written here was that a merge attribute Maven itself recognizes - combine.self,
    // combine.children - is not a deletion of the execution. That reason is false, measured on
    // 2026-09-09 against Maven 3.6.3: an execution carrying one is refused outright, "Malformed POM:
    // Unknown attribute 'combine.self' for tag 'execution'", so the pom never reaches a rule at all.
    // Those attributes are read on a <configuration>'s children, not on a model element. The
    // tolerance stays because it costs a pattern nothing and a reader nothing, and because a pattern
    // that cannot match past an attribute would report a ban as deleted for a reason that has
    // nothing to do with the ban - but nothing exercises it, and nothing can: a fixture carrying one
    // is a pom Maven will not read. All three execution patterns read alike for that reason rather
    // than because one of them guards something the others do not.
    private static final Pattern DIALECT_CONFINEMENT_EXECUTION_BLOCK = Pattern.compile(
            "<execution\\b[^>]*>\\s*<id>" + DIALECT_CONFINEMENT_EXECUTION_ID + "</id>.*?</execution>",
            Pattern.DOTALL);
    // The exclude value bans the whole groupId with or without the trailing wildcard: Maven's own
    // coordinate pattern treats an omitted artifactId as "any", so de.splatgames.aether.datafixers
    // alone bans exactly as much as de.splatgames.aether.datafixers:* does. A pattern that demanded
    // the wildcard reported a working ban as deleted.
    // Reads the coordinate out of every <exclude> an execution block carries, so the set of
    // bans can be compared against the set this test names rather than each one being looked
    // for on its own and a fifth going unnoticed.
    // Shaped rather than literal, so a machine written out in a second file is caught whatever
    // hardware it names - a check keyed to today's processor would pass the day somebody pasted a
    // different one.
    private static final Pattern MAIN_METHOD = Pattern.compile(
            "public\\s+static\\s+void\\s+main\\s*\\(");

    private static final Pattern WORKFLOW_GATE = Pattern.compile("^\\s*- (\\w+)\\s*$", Pattern.MULTILINE);

    private static final Pattern REFERENCE_MACHINE = Pattern.compile(
            "(?:Intel|AMD|Apple)\\s+\\S*\\s*(?:Core|Ryzen|EPYC|M[0-9])[^\\n]*");

    private static final Pattern EXCLUDE_ELEMENT = Pattern.compile(
            "<exclude>([^<]*)</exclude>");
    private static final Pattern DATAFIXERS_EXCLUDE_COORDINATE = Pattern.compile(
            "<exclude>\\s*de\\.splatgames\\.aether\\.datafixers(:\\*)?\\s*</exclude>");
    private static final Pattern UNBOUND_PHASE_ELEMENT = Pattern.compile("<phase>\\s*none\\s*</phase>");
    // <inherited>false</inherited> unbinds an execution from every child module without touching
    // the execution's own rule, goal or phase - the same class of neutering <skip> is, one level
    // higher. Case-insensitive for the same reason PLUGIN_SKIP_ELEMENT is.
    private static final Pattern INHERITED_FALSE_ELEMENT = Pattern.compile(
            "<inherited>\\s*false\\s*</inherited>", Pattern.CASE_INSENSITIVE);
    // An <includes> block inside bannedDependencies re-permits whatever coordinate it names,
    // regardless of what the surrounding <excludes> still bans - the execution stays present,
    // bound and failing, and the coordinate reaches a module anyway.
    private static final Pattern INCLUDES_ELEMENT = Pattern.compile("<includes>", Pattern.CASE_INSENSITIVE);
    // rulesToSkip lists a rule by its short name (bannedDependencies here) and removes it from what
    // the plugin runs without touching the rule's own declaration; failIfNoRules=false is what stops
    // the enforcer objecting that an execution with every rule skipped ran nothing.
    private static final Pattern RULES_TO_SKIP_BANNED_DEPENDENCIES = Pattern.compile(
            "<rulesToSkip>(?:(?!</rulesToSkip>).)*bannedDependencies(?:(?!</rulesToSkip>).)*</rulesToSkip>",
            Pattern.DOTALL);
    private static final Pattern FAIL_IF_NO_RULES_FALSE = Pattern.compile(
            "<failIfNoRules>\\s*false\\s*</failIfNoRules>", Pattern.CASE_INSENSITIVE);
    // Unlike RULES_TO_SKIP_BANNED_DEPENDENCIES, which is keyed to one rule's short name because the
    // dialect-confinement execution carries exactly one, enforce-build-environment carries five -
    // the Java floor, the Maven floor, banDuplicatePomDependencyVersions, requirePluginVersions and
    // the whole banned-dependency list, which is itself the netty-all ban, the Netty version floor
    // GHSA-p85m-gvr3-788c is the reason for, the commons-collections ban and the net.jqwik ban - and
    // naming any single one of them here runs nothing while every other check in this class keeps
    // reading that rule's own written-down configuration and reporting it healthy.
    // (?s) is written into the pattern itself rather than passed as Pattern.DOTALL: AssertJ's
    // containsPattern/doesNotContainPattern take the pattern's string form and recompile it with no
    // flags of their own, and the real rulesToSkip element this guards against is written across
    // several lines, which a "." that stops at a newline would never span.
    private static final Pattern RULES_TO_SKIP_ELEMENT = Pattern.compile(
            "(?s)<rulesToSkip>.*?</rulesToSkip>");
    private static final String ENFORCER_SKIP_PROPERTY = "enforcer.skip";
    // The second spelling that turns an enforcer rule off from a <properties> block and names no
    // plugin either, the property form of the two elements above: enforcer.skipRules drops a rule
    // from what the plugin runs by its short name, and enforcer.failIfNoRules=false is what stops
    // the enforcer objecting that an execution left with no rules ran nothing. Set together they
    // leave the migration ban written down, bound, and enforcing nothing.
    // enforcer.skipRules is named here although ENFORCER_SKIP_PROPERTY is already a prefix of it,
    // so that a reading later tightened to the element spelling <enforcer.skip> keeps recognizing
    // this one rather than losing it by accident: a guard that reads every occurrence of one
    // spelling and none of the other is the same defect one level down.
    private static final String ENFORCER_SKIP_RULES_PROPERTY = "enforcer.skipRules";
    private static final String ENFORCER_FAIL_IF_NO_RULES_PROPERTY = "enforcer.failIfNoRules";
    // Keyed to the value that actually disables something, not to the property's name alone:
    // <enforcer.failIfNoRules>true</enforcer.failIfNoRules> is the plugin's own documented default,
    // and <enforcer.skip>false</enforcer.skip> is the defensive line spelling out that nothing here
    // is skipped. A name-only check flags both, describing an input that disables nothing.
    private static final Pattern ENFORCER_SKIP_PROPERTY_TRUE = Pattern.compile(
            "<enforcer\\.skip>\\s*true\\s*</enforcer\\.skip>", Pattern.CASE_INSENSITIVE);
    // rulesToSkip is a list; bannedDependencies may sit beside other rule names in it. Flagged on
    // its own, independent of whether failIfNoRules is also written here: this check's honesty rests
    // on the enforcer's own failIfNoRules parameter keeping its documented default of true when the
    // pom does not name it at all, in which case rulesToSkip alone still fails the build loudly
    // rather than silently - but a pom that writes this and is trusted to also never write
    // failIfNoRules=false anywhere the enforcer reads is not a trust this guard extends.
    private static final Pattern ENFORCER_SKIP_RULES_NAMES_BANNED_DEPENDENCIES = Pattern.compile(
            "(?s)<enforcer\\.skipRules>(?:(?!</enforcer\\.skipRules>).)*bannedDependencies"
                    + "(?:(?!</enforcer\\.skipRules>).)*</enforcer\\.skipRules>");
    private static final Pattern ENFORCER_FAIL_IF_NO_RULES_FALSE_PROPERTY = Pattern.compile(
            "<enforcer\\.failIfNoRules>\\s*false\\s*</enforcer\\.failIfNoRules>", Pattern.CASE_INSENSITIVE);
    // Strips an XML comment before any of the patterns above ever see the text. Without this, an
    // author can wrap a whole <execution> in <!-- --> (legal XML, since the block contains no "--")
    // and every check that only asks "is the shape present" reads the comment and reports health;
    // the same blindness lets a single <exclude> line be commented out alone, leaving
    // bannedDependencies with nothing left to ban. Comments the guard is not allowed to be fooled by
    // are stripped before matching, which is also why a check whose whole point is to prove a
    // legitimate use of a comment still reads (moving the explanatory comment inside the execution
    // element) survives this unchanged: the comment simply is not there any more once this runs.
    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    // The two modules that carry the dialect library on purpose, each saying so in its own pom.
    // Naming them here is what lets the scan accept exactly these two overrides and no third.
    private static final List<String> MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT = List.of(
            "aether-connex-migration-datafixers", "aether-connex-architecture-tests");
    private static final String MAVEN_ENFORCER_ARTIFACT_ID = "maven-enforcer-plugin";
    // A plugin-level <skip> (or one on the whole maven-enforcer-plugin block) disables every
    // execution the plugin declares, including the migration-ban rule, without touching a single
    // <execution> element that a narrower check would read.
    private static final Pattern ENFORCER_PLUGIN_BLOCK = Pattern.compile(
            "<artifactId>\\s*" + MAVEN_ENFORCER_ARTIFACT_ID + "\\s*</artifactId>.*?</plugin>",
            Pattern.DOTALL);
    // Where the plugin element has to sit for anything it declares to run: under <build><plugins>,
    // read as the ancestry of the element rather than as text, because the text is identical
    // wherever it sits. Under <build><pluginManagement><plugins> the same element is inherited as
    // configuration for a plugin nothing binds, and every rule this build runs at validate is gone
    // while mvn verify stays green.
    private static final String ENFORCER_PLUGIN_BINDING_PATH = "project/build/plugins";
    // The two executions this class reads by name, each with its own guards below. Equality against
    // what the root pom actually declares is the tripwire: a third execution added here runs in
    // every module and nothing would read its goal, its phase or its rules until somebody widens
    // this list on purpose.
    private static final List<String> ENFORCER_EXECUTIONS_THIS_TEST_NAMES = List.of(
            BUILD_ENVIRONMENT_EXECUTION_ID, DIALECT_CONFINEMENT_EXECUTION_ID);
    // The id Maven gives an execution that declares none, so an execution added without one is
    // still an execution the enumeration above has to report rather than pass over.
    private static final String DEFAULT_EXECUTION_ID = "default";
    // A pom's first dependencies block is the top-level one that declares what the module depends
    // on; the later ones belong to plugins.
    private static final Pattern DEPENDENCIES_BLOCK = Pattern.compile(
            "<dependencies>(.*?)</dependencies>", Pattern.DOTALL);
    private static final String NETTY_VERSION_FLOOR = "4.2.17.Final";
    private static final Pattern NETTY_VERSION_PROPERTY = Pattern.compile(
            "<netty\\.version>\\s*([0-9.]+)\\.Final\\s*</netty\\.version>");
    // The literal word lives only here, in a single named constant, rather than repeated in every
    // place this class talks about the rule; every javadoc comment below refers to "the forbidden
    // word" instead, which is also why this class does not need excluding from its own check on
    // that account.
    private static final String FORBIDDEN_WORD = "Minecraft";

    @Test
    void thePublicTypePatternMatchesARealPublicTypeAndNotAPackageInfo() throws IOException {
        final Path root = RepositoryRoot.path();
        final Path aKnownPublicType = root.resolve(
                "aether-connex-api/src/main/java/de/splatgames/aether/connex/api/protocol/PhaseId.java");
        final Path aKnownPackageInfo = root.resolve(
                "aether-connex-codec/src/main/java/de/splatgames/aether/connex/codec/package-info.java");

        assertThat(Files.isRegularFile(aKnownPublicType)).as("fixture file must exist: " + aKnownPublicType).isTrue();
        assertThat(Files.isRegularFile(aKnownPackageInfo)).as("fixture file must exist: " + aKnownPackageInfo).isTrue();

        assertThat(PUBLIC_TYPE_DECLARATION.matcher(readFile(aKnownPublicType)).find())
                .as("the public-type pattern must match a real public type")
                .isTrue();
        assertThat(PUBLIC_TYPE_DECLARATION.matcher(readFile(aKnownPackageInfo)).find())
                .as("the public-type pattern must not match a package-info.java")
                .isFalse();
    }

    @Test
    void everyApiPackageHoldingATypeDocumentsItselfAndNoOrphanedPackageDocumentationRemains()
            throws IOException {
        final Path sourceRoot = RepositoryRoot.path().resolve("aether-connex-api/src/main/java");
        assertThat(Files.isDirectory(sourceRoot))
                .as("fixture directory must exist: " + sourceRoot)
                .isTrue();

        final PackageDocumentationWalkResult result = walkPackageDocumentation(sourceRoot);

        assertThat(result.packagesHoldingAType())
                .as("must have found at least one package holding a type under " + sourceRoot)
                .isNotEmpty();
        assertThat(result.undocumented())
                .as("every package in aether-connex-api that holds a type needs a "
                        + "package-info.java saying what that package holds")
                .isEmpty();
        assertThat(result.documentedButEmpty())
                .as("a package-info.java in a directory holding no type documents nothing; the "
                        + "types it used to describe have moved and it describes a module rather "
                        + "than a package")
                .isEmpty();
    }

    @Test
    void theWalkDetectsAnUndocumentedPackageAndAnOrphanedPackageDocument(@TempDir final Path root)
            throws IOException {
        final Path undocumentedPackage = root.resolve("de/example/undocumented");
        Files.createDirectories(undocumentedPackage);
        Files.writeString(undocumentedPackage.resolve("SomeType.java"),
                "package de.example.undocumented;\n\npublic class SomeType {\n}\n");

        final Path orphanedPackage = root.resolve("de/example/orphaned");
        Files.createDirectories(orphanedPackage);
        Files.writeString(orphanedPackage.resolve("package-info.java"),
                "/** Nothing lives here any more. */\npackage de.example.orphaned;\n");

        final PackageDocumentationWalkResult result = walkPackageDocumentation(root);

        assertThat(result.undocumented())
                .as("a directory holding a type but no package-info.java must be reported")
                .containsExactly(undocumentedPackage);
        assertThat(result.documentedButEmpty())
                .as("a package-info.java in a directory holding no type must be reported")
                .containsExactly(orphanedPackage.resolve("package-info.java"));
    }

    /**
     * {@code overview.html} is a third enumeration of the api module's packages, independent of
     * {@link PackageBoundaryTest}'s layered rule and of
     * {@link #noApiFileImportsAPackageOutsideItsOwnAndTheLayersItIsAllowedToReach()}'s own map, and
     * nothing gated it before this test: a package added to the module without a matching sentence
     * in the overview page used to compile, pass every other check, and leave the page's own count
     * of the module's packages false the moment an eighth one arrived.
     */
    @Test
    void everyApiPackageHoldingATypeIsNamedInTheModuleOverview() throws IOException {
        final Path sourceRoot = RepositoryRoot.path().resolve("aether-connex-api/src/main/java");
        final Path overview = sourceRoot.resolve("overview.html");
        assertThat(Files.isDirectory(sourceRoot))
                .as("fixture directory must exist: " + sourceRoot)
                .isTrue();
        assertThat(Files.isRegularFile(overview))
                .as("fixture file must exist: " + overview)
                .isTrue();

        final List<String> packages = apiPackagesHoldingAType(sourceRoot);
        final String overviewText = readFile(overview);

        assertThat(packages)
                .as("must have found at least one api package holding a type under " + sourceRoot)
                .isNotEmpty();
        assertThat(packagesMissingFrom(packages, overviewText))
                .as("every api package that holds a type must be named, fully qualified, in "
                        + "overview.html; add it there or the page's own count of the module's "
                        + "packages goes stale silently")
                .isEmpty();
    }

    @Test
    void theOverviewCheckDetectsAPackageTheOverviewPageDoesNotName(@TempDir final Path root)
            throws IOException {
        final Path packageDir = root.resolve("de/splatgames/aether/connex/api/undocumented");
        Files.createDirectories(packageDir);
        Files.writeString(packageDir.resolve("SomeType.java"),
                "package de.splatgames.aether.connex.api.undocumented;\n\n"
                        + "public class SomeType {\n}\n");
        Files.writeString(root.resolve("overview.html"),
                "<html><body>Says nothing about the new package.</body></html>\n");

        final List<String> packages = apiPackagesHoldingAType(root);
        final String overviewText = readFile(root.resolve("overview.html"));

        assertThat(packagesMissingFrom(packages, overviewText)).containsExactly("undocumented");
    }

    private static List<String> packagesMissingFrom(final List<String> packages, final String overviewText) {
        return packages.stream()
                .filter(name -> !overviewText.contains("de.splatgames.aether.connex.api." + name))
                .collect(Collectors.toList());
    }

    private static List<String> apiPackagesHoldingAType(final Path sourceRoot) throws IOException {
        final Path apiRoot = sourceRoot.resolve("de/splatgames/aether/connex/api");
        if (!Files.isDirectory(apiRoot)) {
            return List.of();
        }
        final List<String> names = new ArrayList<>();
        try (Stream<Path> directories = Files.walk(apiRoot)) {
            directories.filter(Files::isDirectory)
                    .filter(RepositoryConventionTest::holdsATypeDirectly)
                    .forEach(directory -> {
                        final String name = relativePath(apiRoot, directory).replace('/', '.');
                        if (!name.isEmpty()) {
                            names.add(name);
                        }
                    });
        }
        return names;
    }

    private record PackageDocumentationWalkResult(
            List<Path> packagesHoldingAType,
            List<Path> undocumented,
            List<Path> documentedButEmpty) {
    }

    private static PackageDocumentationWalkResult walkPackageDocumentation(final Path sourceRoot)
            throws IOException {
        final List<Path> packagesHoldingAType = new ArrayList<>();
        final List<Path> undocumented = new ArrayList<>();
        final List<Path> documentedButEmpty = new ArrayList<>();
        try (Stream<Path> directories = Files.walk(sourceRoot)) {
            directories.filter(Files::isDirectory).forEach(directory -> {
                final Path packageInfo = directory.resolve("package-info.java");
                final boolean documented = Files.isRegularFile(packageInfo);
                final boolean holdsAType = holdsATypeDirectly(directory);
                if (holdsAType) {
                    packagesHoldingAType.add(directory);
                    if (!documented) {
                        undocumented.add(directory);
                    }
                } else if (documented) {
                    documentedButEmpty.add(packageInfo);
                }
            });
        }
        return new PackageDocumentationWalkResult(packagesHoldingAType, undocumented, documentedButEmpty);
    }

    private static boolean holdsATypeDirectly(final Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .anyMatch(name -> name.endsWith(".java") && !"package-info.java".equals(name));
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to list " + directory, e);
        }
    }

    @Test
    void noApiFileImportsAPackageOutsideItsOwnAndTheLayersItIsAllowedToReach() throws IOException {
        final Path sourceRoot = RepositoryRoot.path().resolve("aether-connex-api/src/main/java");
        assertThat(Files.isDirectory(sourceRoot))
                .as("fixture directory must exist: " + sourceRoot)
                .isTrue();

        // One layer below stopped being the whole story when api.codec and api.packet came to sit
        // side by side on buffer, and stopped entirely with api.registry, which reaches four. The
        // map holds a set per package rather than a single name, and the alternation in both
        // patterns is built from its keys instead of being spelled out twice - a package added to
        // the map and not to a regex was invisible here, which is how api.registry could have been
        // scanned and never checked.
        final Map<String, Set<String>> allowedBelow = new LinkedHashMap<>();
        allowedBelow.put("protocol", Set.of());
        allowedBelow.put("diagnostic", Set.of("protocol"));
        allowedBelow.put("buffer", Set.of("diagnostic"));
        allowedBelow.put("codec", Set.of("buffer"));
        allowedBelow.put("packet", Set.of("buffer"));
        allowedBelow.put("registry", Set.of("packet", "codec", "diagnostic", "protocol"));
        allowedBelow.put("connection", Set.of("packet", "protocol"));
        allowedBelow.put("annotation", Set.of("protocol"));

        final String anyKnownPackage = String.join("|", allowedBelow.keySet());
        final Pattern ownPackage = ownPackagePattern(anyKnownPackage);
        final Pattern anyApiPackage = anyApiPackagePattern();
        final Pattern crossPackageImport = crossPackageImportPattern(anyKnownPackage);

        final List<Path> scanned = new ArrayList<>();
        final List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .filter(file -> !"package-info.java".equals(file.getFileName().toString()))
                    .forEach(file -> {
                        scanned.add(file);
                        final String content = readFile(file);
                        final Matcher ownPackageMatcher = ownPackage.matcher(content);
                        if (!ownPackageMatcher.find()) {
                            // Not one of the packages this map knows. Skipping silently is what let
                            // a whole new package go unchecked here, so an api package absent from
                            // the map is a violation of this test rather than an exemption from it.
                            final Matcher anyMatcher = anyApiPackage.matcher(content);
                            if (anyMatcher.find()) {
                                final String segment = anyMatcher.group(1);
                                violations.add(file + " declares package api"
                                        + (segment == null ? "" : segment)
                                        + ", which this test's layer map does not know, so nothing "
                                        + "here checks its imports; add it to allowedBelow with the "
                                        + "packages it may reach");
                            }
                            return;
                        }
                        final String own = ownPackageMatcher.group(1);
                        final Set<String> reachable = allowedBelow.get(own);
                        final Matcher importMatcher = crossPackageImport.matcher(content);
                        while (importMatcher.find()) {
                            final String imported = importMatcher.group(1);
                            if (imported.equals(own) || reachable.contains(imported)) {
                                continue;
                            }
                            violations.add(file + " (in api." + own + ") imports api." + imported
                                    + ", which is neither its own package nor one of the layers it "
                                    + "may reach (" + reachable + "); qualify the reference instead "
                                    + "of importing it");
                        }
                    });
        }

        assertThat(scanned)
                .as("must have scanned at least one file under " + sourceRoot)
                .isNotEmpty();
        assertThat(violations)
                .as("no file may import a type from a package outside its own and the "
                        + "layers it is allowed to reach, and no api package may be unknown to "
                        + "this test's layer map")
                .isEmpty();
    }

    private static Pattern ownPackagePattern(final String anyKnownPackage) {
        return Pattern.compile(
                "^package\\s+de\\.splatgames\\.aether\\.connex\\.api\\."
                        + "(" + anyKnownPackage + ")\\s*;",
                Pattern.MULTILINE);
    }

    // The segment after "api" is optional, so that a file declaring the bare
    // de.splatgames.aether.connex.api package matches this pattern and is reported as unknown to
    // the layer map. Requiring a segment made such a file match neither pattern: it was counted as
    // scanned and nothing checked it, which is the hole this test exists to close for a seventh
    // package, left open for the zeroth.
    private static Pattern anyApiPackagePattern() {
        return Pattern.compile(
                "^package\\s+de\\.splatgames\\.aether\\.connex\\.api(\\.[A-Za-z0-9_.]+)?\\s*;",
                Pattern.MULTILINE);
    }

    // Both import forms are listed because they are two ways to write the same dependency and only
    // one of them used to be seen here. A static import of a compile-time constant is the case that
    // matters: javac inlines the value, so no reference to the declaring class survives into the
    // class file, and the ArchUnit layer rule sees nothing either. That leaves this test as the
    // only thing between a static import and a cycle, and it was matching "import de." alone.
    private static Pattern crossPackageImportPattern(final String anyKnownPackage) {
        return Pattern.compile(
                "^import\\s+(?:static\\s+)?de\\.splatgames\\.aether\\.connex\\.api\\."
                        + "(" + anyKnownPackage + ")\\.",
                Pattern.MULTILINE);
    }

    @Test
    void theImportPatternMatchesAPlainImportAndAStaticImportAlike() {
        final Pattern pattern = crossPackageImportPattern("registry|packet");

        assertThat(pattern.matcher("import de.splatgames.aether.connex.api.registry.Protocol;").find())
                .as("a plain import of another layer must be seen")
                .isTrue();
        assertThat(pattern.matcher(
                "import static de.splatgames.aether.connex.api.registry.PacketRegistry.SOME;").find())
                .as("a static import of a constant is the same dependency, and the one neither "
                        + "this test nor the layer rule could see")
                .isTrue();
        assertThat(pattern.matcher("import de.splatgames.aether.connex.api.buffer.PacketBuffer;").find())
                .as("a package outside the alternation is not this pattern's business")
                .isFalse();
    }

    @Test
    void thePackageDeclarationPatternMatchesTheBareApiPackageAndOneBelowIt() {
        final Matcher bare = anyApiPackagePattern()
                .matcher("package de.splatgames.aether.connex.api;");
        final Matcher nested = anyApiPackagePattern()
                .matcher("package de.splatgames.aether.connex.api.registry;");

        assertThat(bare.find())
                .as("a class in the bare api package belongs to no layer and must not be scanned "
                        + "and then skipped")
                .isTrue();
        assertThat(bare.group(1)).as("there is no segment after api to name").isNull();
        assertThat(nested.find()).isTrue();
        assertThat(nested.group(1)).isEqualTo(".registry");
    }

    @Test
    void nothingInTheRepositoryPointsAtThePlanningFolder() throws IOException {
        final Path root = RepositoryRoot.path();
        final List<String> modules = readRootModuleNames(root);
        assertThat(modules).as("must have read a non-trivial module list from the root pom.xml")
                .hasSizeGreaterThanOrEqualTo(10);

        final List<Path> roots = new ArrayList<>();
        for (final String module : modules) {
            final Path moduleSrc = root.resolve(module).resolve("src");
            if (Files.isDirectory(moduleSrc)) {
                roots.add(moduleSrc);
            }
        }
        roots.add(root.resolve("build-config"));

        final List<Path> scanned = new ArrayList<>();
        final List<String> offenders = new ArrayList<>();
        for (final Path scanRoot : roots) {
            try (Stream<Path> files = Files.walk(scanRoot)) {
                files.filter(Files::isRegularFile).forEach(file -> {
                    scanned.add(file);
                    final String text = readFile(file);
                    if (text.contains(PLANNING_FOLDER)) {
                        offenders.add(root.relativize(file).toString());
                    }
                });
            }
        }
        // Every documentation and build file at the repository root, found rather than listed. A
        // README is one of the shapes this rule exists to catch, and the root now carries several
        // more - a contributing guide, a security policy, a changelog - so a list of the files that
        // happen to exist today would stop watching the place the next one arrives.
        try (Stream<Path> rootFiles = Files.walk(root, 1)) {
            rootFiles.filter(Files::isRegularFile)
                    .filter(file -> {
                        final String name = file.getFileName().toString();
                        return name.endsWith(".md") || name.endsWith(".xml");
                    })
                    .forEach(file -> {
                        scanned.add(file);
                        if (readFile(file).contains(PLANNING_FOLDER)) {
                            offenders.add(root.relativize(file).toString());
                        }
                    });
        }

        assertThat(scanned).as("must have scanned the module sources, the build configuration and "
                + "the root documentation rather than an empty tree").hasSizeGreaterThan(200);
        assertThat(offenders).as("The planning folder is a one-way street: it may reference the "
                        + "repository, and nothing in the repository may reference it, so that the "
                        + "shipped project stays completely understandable without it. A comment or a "
                        + "document naming it resolves to nothing for a reader who has only the "
                        + "published sources. Say the thing itself instead, or point at a file that "
                        + "ships.")
                .isEmpty();
    }

    @Test
    void noModuleDescriptorOrAutomaticModuleNameExistsAnywhereInTheRepository() throws IOException {
        final Path root = RepositoryRoot.path();
        final List<String> modules = readRootModuleNames(root);
        assertThat(modules).as("must have read a non-trivial module list from the root pom.xml")
                .hasSizeGreaterThanOrEqualTo(10);

        final List<Path> scannedSourceFiles = new ArrayList<>();
        final List<Path> descriptorsFound = new ArrayList<>();
        for (final String module : modules) {
            final Path moduleSrc = root.resolve(module).resolve("src");
            if (!Files.isDirectory(moduleSrc)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(moduleSrc)) {
                files.filter(Files::isRegularFile).forEach(file -> {
                    scannedSourceFiles.add(file);
                    if (MODULE_INFO_FILE.matcher(file.getFileName().toString()).matches()) {
                        descriptorsFound.add(file);
                    }
                });
            }
        }
        assertThat(scannedSourceFiles)
                .as("must have walked at least one file under a module's src tree")
                .isNotEmpty();
        assertThat(descriptorsFound)
                .as("no module-info.java or module-info.class may exist anywhere in the repository")
                .isEmpty();

        final List<Path> pomsWithAutomaticModuleName = new ArrayList<>();
        final List<Path> poms = new ArrayList<>();
        poms.add(root.resolve("pom.xml"));
        for (final String module : modules) {
            poms.add(root.resolve(module).resolve("pom.xml"));
        }
        for (final Path pom : poms) {
            if (!Files.isRegularFile(pom)) {
                continue;
            }
            if (readFile(pom).contains(AUTOMATIC_MODULE_NAME_MARKER)) {
                pomsWithAutomaticModuleName.add(pom);
            }
        }
        assertThat(pomsWithAutomaticModuleName)
                .as("no pom.xml may declare an Automatic-Module-Name manifest entry")
                .isEmpty();
    }

    @Test
    void theForbiddenWordAppearsNowhereInJavaSources() throws IOException {
        final Path root = RepositoryRoot.path();
        final Path self = selfPath(root);
        final List<String> modules = readRootModuleNames(root);

        final List<Path> scanned = new ArrayList<>();
        final List<Path> offending = new ArrayList<>();
        for (final String module : modules) {
            final Path moduleDir = root.resolve(module);
            if (!Files.isDirectory(moduleDir.resolve("src"))) {
                continue;
            }
            try (Stream<Path> files = Files.walk(moduleDir.resolve("src"))) {
                files.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(".java"))
                        .forEach(file -> {
                            final Path absolute = file.toAbsolutePath().normalize();
                            if (absolute.equals(self)) {
                                return;
                            }
                            scanned.add(absolute);
                            if (readFile(absolute).contains(FORBIDDEN_WORD)) {
                                offending.add(absolute);
                            }
                        });
            }
        }

        assertThat(scanned).as("must have scanned at least one Java source file").isNotEmpty();
        assertThat(offending)
                .as("the word " + FORBIDDEN_WORD + " must not appear in a Java source file")
                .isEmpty();
    }

    @Test
    void everyModuleWithMainSourcesIsOnTheArchitectureTestsClasspath() throws IOException {
        final Path root = RepositoryRoot.path();
        final List<String> modules = readRootModuleNames(root);

        final List<String> modulesWithMainSources = new ArrayList<>();
        for (final String module : modules) {
            if ("aether-connex-architecture-tests".equals(module)) {
                continue;
            }
            final Path mainJava = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(mainJava)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(mainJava)) {
                if (files.anyMatch(file -> file.getFileName().toString().endsWith(".java"))) {
                    modulesWithMainSources.add(module);
                }
            }
        }
        assertThat(modulesWithMainSources)
                .as("must have found at least one module with real main sources on disk")
                .isNotEmpty();

        final JavaClasses imported = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex");

        final List<String> unreachable = modulesWithMainSources.stream()
                .filter(module -> imported.stream().noneMatch(belongsToModule(module)))
                .collect(Collectors.toList());

        assertThat(unreachable)
                .as("every module holding main sources must contribute at least one class this "
                        + "module's importer can see; add the missing module as a test-scope "
                        + "dependency of aether-connex-architecture-tests")
                .isEmpty();
    }

    @Test
    void javadocSkipFlagIsAbsentFromEveryModuleThatPublishesAPublicType() throws IOException {
        final Path root = RepositoryRoot.path();
        final List<String> modules = readRootModuleNames(root);

        final List<String> scanned = new ArrayList<>();
        final List<String> flaggedModulesWithAPublicType = new ArrayList<>();
        for (final String module : modules) {
            final Path pom = root.resolve(module).resolve("pom.xml");
            if (!Files.isRegularFile(pom)) {
                continue;
            }
            scanned.add(module);
            if (!skipsJavadoc(readFile(pom))) {
                continue;
            }
            if (declaresAPublicType(root.resolve(module).resolve("src/main/java"))) {
                flaggedModulesWithAPublicType.add(module);
            }
        }

        // What this counts is the scan rather than the flag. It used to require that some module
        // still carried maven.javadoc.skip, which was a statement about the repository on the day
        // it was written: the two modules that had the flag were the transport modules, which held
        // a package-info and nothing else. One of them now ships three drivers and the other is
        // gone, so no module carries it - and a control phrased that way would fail for the rule
        // having been satisfied everywhere. That the check itself still fires is proved by
        // theJavadocSkipCheckWouldFailOnAFlaggedModuleWhoseOnlyPublicTypeIsInternal below, against
        // a module built for the purpose.
        assertThat(scanned)
                .as("must have read the module poms rather than passing over an empty list")
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(flaggedModulesWithAPublicType)
                .as("a module may not set maven.javadoc.skip while holding any public type; the "
                        + "flag exists for a module javadoc would fail on for having nothing to "
                        + "document, and an internal package has plenty. What doclint buys is a "
                        + "resolved {@link} and a well-formed comment, and an internal type's "
                        + "reader needs both exactly as much as a published one's does")
                .isEmpty();
    }

    @Test
    void theJavadocSkipCheckWouldFailOnAFlaggedModuleWhoseOnlyPublicTypeIsInternal(
            @TempDir final Path module) throws IOException {
        final Path internal = module.resolve("src/main/java/de/splatgames/aether/connex/x/internal");
        Files.createDirectories(internal);
        Files.writeString(module.resolve("pom.xml"),
                "<project><properties>" + MAVEN_JAVADOC_SKIP_PROPERTY + "</properties></project>\n");
        Files.writeString(internal.resolve("package-info.java"),
                "package de.splatgames.aether.connex.x.internal;\n");

        assertThat(declaresAPublicType(module.resolve("src/main/java")))
                .as("a module holding nothing but a package-info.java is the one this flag is for")
                .isFalse();

        Files.writeString(internal.resolve("Frozen.java"),
                "package de.splatgames.aether.connex.x.internal;\n\npublic final class Frozen {\n}\n");

        assertThat(declaresAPublicType(module.resolve("src/main/java")))
                .as("the same module one internal public type later is a module javadoc can "
                        + "document, and the previous wording exempted it for the word in its path")
                .isTrue();
    }

    @Test
    void theEnforcerRefusesEveryNettyArtifactBelowTheVersionFloorTheTlsStageRestsOn() throws IOException {
        final String rootPom = readFile(RepositoryRoot.path().resolve("pom.xml"));
        // Reads through the same "strip comments, collect every match" helper the count check
        // (theRootPomHasNoSecondBuildEnvironmentExecutionAddedByAProfile) already uses, rather than
        // a fresh single find() over unstripped text: a decoy execution wrapped whole in a comment
        // above the real one is legal XML, matches nothing once stripped, and would otherwise be
        // exactly what this find() reads instead of the real, uncommented execution below it.
        final List<String> executionBlocks = allBuildEnvironmentExecutionBlocksIn(rootPom);

        assertThat(executionBlocks)
                .as("the root pom.xml must still carry the enforce-build-environment execution for "
                        + "this check to read at all")
                .isNotEmpty();
        final String executionBlock = executionBlocks.get(0);

        // <fail>, <searchTransitive> and whether the enforce goal is bound at all sit outside the
        // <bannedDependencies> block a narrower regex used to check alone; each one is a way to
        // leave the rule written but not enforced, verified by setting it and watching this check
        // stay the only one to notice.
        assertThat(executionBlock)
                .as("a rule bound to no goal enforces nothing")
                .containsPattern("<goal>\\s*enforce\\s*</goal>");
        assertThat(executionBlock)
                .as("<phase>none</phase> unbinds the execution from the build while every rule "
                        + "stays written down, and every one of this test's other assertions "
                        + "would still read them and pass")
                .containsPattern("<phase>\\s*validate\\s*</phase>");
        assertThat(executionBlock)
                .as("<skip>true</skip> disables the whole execution while every rule stays "
                        + "written down")
                .doesNotContainPattern(PLUGIN_SKIP_ELEMENT.pattern());
        assertThat(executionBlock)
                .as("<fail>false</fail> reports every violation and enforces none of them")
                .containsPattern("<fail>\\s*true\\s*</fail>");
        assertThat(executionBlock)
                .as("without searchTransitive the excluded floor only catches a direct dependency, "
                        + "and Netty artifacts mostly arrive transitively through each other")
                .containsPattern("<searchTransitive>\\s*true\\s*</searchTransitive>");
        assertThat(executionBlock)
                .as("TLS here is Netty's SSL handler over a caller's trust manager, and "
                        + "GHSA-p85m-gvr3-788c is where hostname verification was lost for a plain "
                        + "one; " + NETTY_VERSION_FLOOR + " is the floor above it. The property "
                        + "below can be overridden on a command line, so the floor that holds is "
                        + "the one the enforcer refuses to resolve past. Whitespace-tolerant so a "
                        + "reformatted pom does not fail this check for a reason that is not the "
                        + "rule")
                .containsPattern("<exclude>\\s*io\\.netty:\\*:\\[,\\s*"
                        + Pattern.quote(NETTY_VERSION_FLOOR) + "\\s*\\)\\s*</exclude>");
        final Matcher nettyVersion = NETTY_VERSION_PROPERTY.matcher(rootPom);
        assertThat(nettyVersion.find())
                .as("the root pom.xml must still name one final Netty version, or the comparison "
                        + "below has nothing to read")
                .isTrue();
        assertThat(ModuleDescriptor.Version.parse(nettyVersion.group(1)))
                .as("and the version this project builds with must be at or above that floor, "
                        + "compared as numbers because 4.2.9 is older than 4.2.17")
                .isGreaterThanOrEqualTo(ModuleDescriptor.Version.parse(
                        NETTY_VERSION_FLOOR.replace(".Final", "")));

        // Read in both directions on purpose. Three of these four were named in comments here and
        // asserted nowhere, so deleting one from the pom changed no test result at all - measured on
        // 2026-09-09 by removing the jqwik line and re-running every test in this class, which
        // produced an identical report. A one-way list of expected bans has the same failure mode
        // one step along: it goes stale the day a ban is added and nobody adds a line here. Equality
        // fails in both directions, so a ban removed from the pom fails, and a ban added to the pom
        // without being named here fails as uncovered rather than passing unseen.
        assertThat(excludedCoordinatesIn(executionBlock))
                .as("every dependency this execution bans is named here and every name here is "
                        + "still banned there. net.jqwik is a standing decision of this project's "
                        + "owner and is enforced at validate; io.netty:netty-all is the shaded jar "
                        + "that would pull the whole engine past the api module's allowlist; "
                        + "commons-collections is banned for its deserialisation history; the "
                        + "fourth is the floor GHSA-p85m-gvr3-788c is the reason for, asserted "
                        + "above as well because its version matters and not only its presence")
                .containsExactlyInAnyOrder(
                        "io.netty:netty-all",
                        "io.netty:*:[," + NETTY_VERSION_FLOOR + ")",
                        "commons-collections:commons-collections",
                        "net.jqwik:*");
    }

    private static Set<String> excludedCoordinatesIn(final String executionBlock) {
        final Set<String> excluded = new TreeSet<>();
        final Matcher exclude = EXCLUDE_ELEMENT.matcher(executionBlock);
        while (exclude.find()) {
            excluded.add(exclude.group(1).trim());
        }
        return excluded;
    }

    @Test
    void theNettyFloorReadIsNotFooledByADecoyExecutionCommentedOutAboveTheRealOne() {
        final String decoyAboveRealExecution = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <!--
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                        <goals><goal>enforce</goal></goals>
                        <configuration>
                          <rules><bannedDependencies><excludes>
                            <exclude>io.netty:*:[,4.0.0.Final)</exclude>
                          </excludes></bannedDependencies></rules>
                          <fail>true</fail>
                        </configuration>
                      </execution>
                      -->
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                        <goals><goal>enforce</goal></goals>
                        <configuration>
                          <rules><bannedDependencies>
                            <excludes><exclude>io.netty:*:[,4.2.17.Final)</exclude></excludes>
                            <searchTransitive>true</searchTransitive>
                          </bannedDependencies></rules>
                          <fail>true</fail>
                        </configuration>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        final List<String> executionBlocks = allBuildEnvironmentExecutionBlocksIn(decoyAboveRealExecution);
        assertThat(executionBlocks)
                .as("comments are stripped before this list is built, so the decoy - whole legal "
                        + "XML with a Netty exclude well below the real floor - contributes nothing "
                        + "to it; a single find() over unstripped text would have matched the "
                        + "decoy's own closing </execution> tag first and never read the real one "
                        + "below it at all")
                .hasSize(1);
        assertThat(executionBlocks.get(0))
                .containsPattern("<exclude>\\s*io\\.netty:\\*:\\[,\\s*"
                        + Pattern.quote(NETTY_VERSION_FLOOR) + "\\s*\\)\\s*</exclude>");
    }

    @Test
    void theBuildEnvironmentExecutionRulesAreNeverAddedToRulesToSkip() {
        final List<String> executionBlocks = allBuildEnvironmentExecutionBlocksIn(readFile(rootPom()));
        assertThat(executionBlocks)
                .as("the root pom.xml must still carry the enforce-build-environment execution for "
                        + "this check to read at all")
                .isNotEmpty();
        assertThat(executionBlocks.get(0))
                .as("rulesToSkip names one of this execution's five rules by its short name and "
                        + "removes it from what the plugin runs without touching the rule's own "
                        + "declaration; the Java floor, the Maven floor, "
                        + "banDuplicatePomDependencyVersions, requirePluginVersions and the whole "
                        + "banned-dependency list - the netty-all ban, the Netty version floor "
                        + "GHSA-p85m-gvr3-788c is the reason for, the commons-collections ban and "
                        + "the net.jqwik ban - are all reachable this way, one at a time, without "
                        + "any other check in this class noticing")
                .doesNotContainPattern(RULES_TO_SKIP_ELEMENT.pattern());
    }

    @Test
    void theRulesToSkipElementPatternMatchesAnyRuleNamedThere() {
        final String withRulesToSkip = """
                <execution>
                  <id>enforce-build-environment</id>
                  <configuration>
                    <rulesToSkip>
                      <rule>requireJavaVersion</rule>
                    </rulesToSkip>
                  </configuration>
                </execution>
                """;
        assertThat(RULES_TO_SKIP_ELEMENT.matcher(withRulesToSkip).find())
                .as("naming any single one of this execution's rules here is the shape "
                        + "theBuildEnvironmentExecutionRulesAreNeverAddedToRulesToSkip has to fail on")
                .isTrue();
    }

    @Test
    void noModuleRebindsTheBuildEnvironmentExecutionToAnUnboundPhase() throws IOException {
        final Map<String, String> poms = modulePoms(RepositoryRoot.path());
        assertThat(poms)
                .as("must have found the poms of the repository's own modules")
                .hasSizeGreaterThanOrEqualTo(10);

        final List<String> offenders = poms.entrySet().stream()
                .filter(entry -> unbindsTheBuildEnvironmentExecution(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());

        assertThat(offenders)
                .as("a module rebinding enforce-build-environment to <phase>none</phase> in its "
                        + "own pom uses exactly the technique aether-connex-migration-datafixers "
                        + "legitimately uses for the dialect-confinement execution, and reads as "
                        + "house style for exactly that reason; unlike the dialect confinement, "
                        + "nothing in this repository has a reason for this execution to be unbound "
                        + "anywhere, so there is no exemption list here at all. This execution is "
                        + "what runs the Java floor, the Maven floor, requirePluginVersions and the "
                        + "netty and jqwik bans in every module that holds code, and a module "
                        + "unbinding it runs none of them")
                .isEmpty();
    }

    @Test
    void theRebindScanDetectsAThirdModuleUnbindingTheBuildEnvironmentExecution() {
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-core", """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution combine.self="override">
                        <id>enforce-build-environment</id>
                        <phase>none</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        final List<String> offenders = poms.entrySet().stream()
                .filter(entry -> unbindsTheBuildEnvironmentExecution(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());

        assertThat(offenders)
                .as("this is the shape noModuleRebindsTheBuildEnvironmentExecutionToAnUnboundPhase "
                        + "has to fail on, reached here without editing a real module's pom")
                .containsExactly("aether-connex-core");
    }

    // What this guard is, and what it is not, decided 2026-09-09 after two review rounds each found
    // new ways past it - a declaration moved into an inactive profile, an artifactId written as a
    // property reference, a stray closing tag inside a CDATA value, a skip written above the
    // artifactId, an entity-encoded true, an attribute on the properties tag, the plugin moved under
    // pluginManagement. Each was closed. The pattern is the point: this reads pom sources, and
    // ordinary XML with ordinary Maven keeps producing new spellings.
    //
    // It stays a source reader anyway, and the reason is what it is for. It is not a wall against
    // somebody who wants the ban gone - such a person owns the repository and can delete the
    // execution outright, which this guard reports and which no mechanism could prevent. It is a
    // guard against the ban being lost by accident, in a diff nobody read closely, and for that a
    // reader of the file a human edits is the right thing: it fails on the change itself rather than
    // on a consequence, and it names the file and the line.
    //
    // What it cannot see is written here rather than left to be discovered: a property a parent pom
    // interpolates, a profile activated by a file or a JDK or an operating system, anything Maven
    // resolves rather than reads, and a setting in a settings.xml outside the checkout. A check that
    // saw those would have to build the effective model, which means running Maven from a test and
    // making this module's build depend on that working - a larger machine than the risk, for a
    // repository whose poms are all read here.
    //
    // The one thing outside the poms that would defeat every rule below at once is a committed
    // .mvn/maven.config, which is read before any pom. MavenConfigTest covers that, deliberately as
    // its own check rather than as another pattern here.
    // A benchmark nothing runs is a budget nobody checks. The gates in aether-connex-benchmarks
    // assert on allocation per operation and exit non-zero when one is missed, and until
    // benchmarks.yml existed nothing invoked them: mvn verify paid the module's compile cost on
    // every run and bought none of the assertion.
    //
    // The workflow names its gates rather than discovering them, and this is what stops that list
    // going stale. Read in both directions, the way the ban list is: an entry point added to the
    // module and not to the workflow is a gate nothing runs, and a name in the workflow matching no
    // entry point is a job that fails for a reason that is not a regression.
    @Test
    void everyBenchmarkEntryPointIsRunByTheWorkflowAndEveryNameThereIsOne() throws IOException {
        final Path module = RepositoryRoot.path().resolve("aether-connex-benchmarks")
                .resolve("src").resolve("main").resolve("java").resolve("de").resolve("splatgames")
                .resolve("aether").resolve("connex").resolve("benchmarks");
        final Set<String> entryPoints = new TreeSet<>();
        // list rather than walk, and that is the point rather than an economy: the two drivers in
        // subpackages carry a main and are not gates - they print measurements and assert no budget -
        // so walking would demand the workflow run something that cannot fail.
        try (var files = Files.list(module)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                final String name = file.getFileName().toString();
                if (!name.endsWith(".java")) {
                    continue;
                }
                if (MAIN_METHOD.matcher(readFile(file)).find()) {
                    entryPoints.add(name.substring(0, name.length() - ".java".length()));
                }
            }
        }
        final String workflow = readFile(RepositoryRoot.path().resolve(".github")
                .resolve("workflows").resolve("benchmarks.yml"));
        final Set<String> named = new TreeSet<>();
        final Matcher gate = WORKFLOW_GATE.matcher(workflow);
        while (gate.find()) {
            named.add(gate.group(1));
        }

        assertThat(entryPoints)
                .as("must have found this module's entry points for either side of this to mean "
                        + "anything")
                .isNotEmpty();
        assertThat(named)
                .as("every entry point this module carries is run by the nightly workflow, and every "
                        + "name the workflow runs is one. An entry point missing there is a budget "
                        + "nothing checks; a name there matching nothing is a job that fails for a "
                        + "reason that is not a regression. Two entry points sit in subpackages and "
                        + "are drivers rather than gates - they print measurements and assert no "
                        + "budget - so this reads only the module's own package, which is where a "
                        + "gate lives")
                .containsExactlyInAnyOrderElementsOf(entryPoints);
    }

    // A figure is only meaningful beside the machine it was read on, and a machine written out
    // beside every figure is a machine nobody maintains: the day one of them is re-read elsewhere,
    // the others still claim the old hardware and nothing says which is stale. The figures stay
    // where they are - each belongs beside the assertion it justifies - and the machine is one
    // statement they point at.
    @Test
    void theBenchmarkModuleNamesItsReferenceMachineInExactlyOnePlace() throws IOException {
        final Path benchmarks = RepositoryRoot.path().resolve("aether-connex-benchmarks").resolve("src");
        final List<String> naming = new ArrayList<>();
        try (var files = Files.walk(benchmarks)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                if (REFERENCE_MACHINE.matcher(readFile(file)).find()) {
                    naming.add(relativePath(RepositoryRoot.path(), file));
                }
            }
        }

        assertThat(naming)
                .as("every figure this module records was read on one machine, and each of them says "
                        + "so by pointing at the module's package documentation rather than by "
                        + "repeating the hardware. A second file naming it is a second thing to edit "
                        + "when the machine changes, and the one nobody edits is the one that goes on "
                        + "claiming a figure was read somewhere it was not")
                .containsExactly("aether-connex-benchmarks/src/main/java/de/splatgames/aether/connex/"
                        + "benchmarks/package-info.java");
    }

    @Test
    void theEnforcerRefusesEveryMigrationArtifactAsADependencyOfTheApiModule() throws IOException {
        final String apiPom = readFile(apiPom());

        assertApiPomDependenciesNameNoMigrationArtifact(apiPom);

        // Every declaration of this execution rather than the first, and comments stripped before
        // any of them is read: a <profile> further down declares its own copy, Maven merges the two
        // by id, and the copy that wins at build time is the one a check stopping at the first
        // match never reaches.
        final String executionBlock = onlyApiMigrationBanExecutionBlockIn(apiPom);

        assertThat(executionBlock)
                .as("a rule bound to no goal enforces nothing")
                .containsPattern("<goal>\\s*enforce\\s*</goal>");
        assertThat(executionBlock)
                .as("a goal bound to no phase never runs, and <phase>none</phase> is how an "
                        + "execution is unbound while every rule stays written down")
                .containsPattern("<phase>\\s*validate\\s*</phase>");
        assertThat(executionBlock)
                .as("<skip>true</skip> disables the whole execution while every rule stays "
                        + "written down")
                .doesNotContainPattern(PLUGIN_SKIP_ELEMENT.pattern());
        assertThat(executionBlock)
                .as("<fail>false</fail> reports every violation and enforces none of them")
                .containsPattern("<fail>\\s*true\\s*</fail>");
        assertThat(executionBlock)
                .as("a direct dependency on migration would already fail the reactor as a cycle, "
                        + "so the arrival worth banning is the transitive one through a third "
                        + "artifact, and without searchTransitive that is exactly what is missed")
                .containsPattern("<searchTransitive>\\s*true\\s*</searchTransitive>");
        assertThat(executionBlock)
                .as("the SPI itself is what may not arrive here")
                .containsPattern("<exclude>\\s*de\\.splatgames\\.aether\\.connex:"
                        + "aether-connex-migration\\s*</exclude>");
        assertThat(executionBlock)
                .as("and so is a dialect of it, which carries the SPI along with it")
                .containsPattern("<exclude>\\s*de\\.splatgames\\.aether\\.connex:"
                        + "aether-connex-migration-datafixers\\s*</exclude>");
        assertThat(executionBlock)
                .as("rulesToSkip naming bannedDependencies removes the only rule this execution "
                        + "runs, without touching a single line of the execution's own declaration "
                        + "read above")
                .doesNotContainPattern(RULES_TO_SKIP_BANNED_DEPENDENCIES.pattern());
        assertThat(executionBlock)
                .as("failIfNoRules=false in this execution's own <configuration> is what stops the "
                        + "enforcer objecting once rulesToSkip has left it with nothing to run, and "
                        + "reaches the same green build with a banned artifact present that a "
                        + "plugin-level <skip> reaches")
                .doesNotContainPattern(FAIL_IF_NO_RULES_FALSE.pattern());

        // <skip>true</skip> on the plugin itself (rather than on one execution) disables every
        // execution the plugin declares, the migration-ban rule included, without touching a
        // single <execution> element the checks above read.
        assertApiPomHasNoPluginLevelEnforcerSkip(apiPom);

        // <enforcer.skip>true</enforcer.skip> in this module's own properties opens the same hole
        // as a plugin-level <skip>, and it is bound by the plugin's default skip parameter without
        // this pom's enforcer configuration saying so anywhere near it. Read across every
        // <properties> block the pom declares, because a <profile> writes one of its own and it is
        // exactly as effective once the profile activates - and that block is never the first one
        // PROPERTIES_BLOCK finds.
        assertApiPomPropertiesDoNotDisableTheEnforcer(apiPom);
    }

    @Test
    void theApiPomHasNoSecondMigrationBanExecutionAddedByAProfile() {
        onlyApiMigrationBanExecutionBlockIn(readFile(apiPom()));
    }

    @Test
    void theMigrationBanExecutionCountDetectsASecondDeclarationAddedInAProfile() {
        final String pomWithProfileOverride = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-api-migration-ban</id>
                        <phase>validate</phase>
                        <goals><goal>enforce</goal></goals>
                        <configuration>
                          <rules><bannedDependencies>
                            <excludes>
                              <exclude>de.splatgames.aether.connex:aether-connex-migration</exclude>
                            </excludes>
                            <searchTransitive>true</searchTransitive>
                          </bannedDependencies></rules>
                          <fail>true</fail>
                        </configuration>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>enforce-api-migration-ban</id>
                            <phase>none</phase>
                          </execution>
                        </executions>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allApiMigrationBanExecutionBlocksIn(pomWithProfileOverride))
                .as("this is the shape theApiPomHasNoSecondMigrationBanExecutionAddedByAProfile has "
                        + "to fail on: the first declaration reads as the real one does, goal, "
                        + "phase, exclude and <fail>true</fail> included, while the profile's copy "
                        + "rebinds the same id to <phase>none</phase>; reached here without editing "
                        + "aether-connex-api/pom.xml")
                .hasSize(2);
        assertThatThrownBy(() -> onlyApiMigrationBanExecutionBlockIn(pomWithProfileOverride))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a single Matcher.find() over this pom - the shape the "
                        + "call used to take - stops at the first declaration, which reads as clean "
                        + "as the real one does, and would never throw")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPluginReadDetectsASkipInASecondEnforcerDeclarationAddedInAProfile() {
        final String pomWithProfileCopy = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-api-migration-ban</id>
                        <phase>validate</phase>
                        <goals><goal>enforce</goal></goals>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <configuration><skip>true</skip></configuration>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(boundEnforcerPluginDeclarationPathsIn(pomWithProfileCopy))
                .as("the mutation is a second declaration rather than an edit to the first: the "
                        + "block the api-ban read used to stop at still carries the migration-ban "
                        + "execution and no <skip> anywhere in it - counted by the same reader "
                        + "assertApiPomHasNoPluginLevelEnforcerSkip's own precondition uses, so "
                        + "reverting that reader is caught here too")
                .hasSize(2);
        assertThat(carriesAPluginLevelEnforcerSkip(pomWithProfileCopy))
                .as("Maven merges the profile's copy into the first declaration and pushes its "
                        + "<skip> down into the executions kept from it, so the migration ban runs "
                        + "nothing while a read stopping at the first block reports the pom clean")
                .isTrue();
        assertThatThrownBy(() -> assertApiPomHasNoPluginLevelEnforcerSkip(pomWithProfileCopy))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a single Matcher.find() over the first block - the "
                        + "shape the call used to take - reads no <skip> there at all and would "
                        + "never throw")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPluginReadDetectsTheWholeEnforcerPluginMovedIntoAnInactiveProfile() {
        final String movedIntoAnInactiveProfile = """
                <project>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>enforce-api-migration-ban</id>
                            <phase>validate</phase>
                            <goals><goal>enforce</goal></goals>
                          </execution>
                        </executions>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(boundEnforcerPluginDeclarationPathsIn(movedIntoAnInactiveProfile))
                .as("the mutation carries no <pluginManagement> anywhere, so the plugin's only path "
                        + "still counts as \"bound\" under a filter that excludes pluginManagement "
                        + "alone; this pom's whole enforcer declaration nonetheless never runs by "
                        + "default, because a <profile> with no <activation> is inactive unless a "
                        + "caller opts in with -P or an activation this pom does not declare")
                .containsExactly("project/profiles/profile/build/plugins");
        assertThatThrownBy(() -> assertApiPomHasNoPluginLevelEnforcerSkip(movedIntoAnInactiveProfile))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a check asking only whether some bound-looking path "
                        + "exists, rather than whether project/build/plugins itself is among them, "
                        + "reads this pom as carrying a real declaration and never throws, the same "
                        + "way carriesAPluginLevelEnforcerSkip finds no <skip> here at all because "
                        + "none was written - the plugin was moved, not skipped")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPluginReadDetectsASkipOnASecondPluginWhoseArtifactIdIsAPropertyReference() {
        final String secondDeclarationBehindAProperty = """
                <project>
                  <build><plugins>
                    <plugin>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-api-migration-ban</id>
                          <phase>validate</phase>
                          <goals><goal>enforce</goal></goals>
                        </execution>
                      </executions>
                    </plugin>
                    <plugin>
                      <artifactId>${build.enforcer.artifact}</artifactId>
                      <configuration><skip>true</skip></configuration>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        assertThat(carriesAPluginLevelEnforcerSkip(secondDeclarationBehindAProperty))
                .as("Maven interpolates ${build.enforcer.artifact} into the plugin coordinates "
                        + "before resolving them, so this second <plugin> is a maven-enforcer-plugin "
                        + "declaration exactly as much as one spelling the artifactId literally is, "
                        + "and its <skip>true</skip> turns off the migration ban the same way; "
                        + "enforcerPluginElementsIn cannot resolve the property without a full model "
                        + "build, so it treats a plugin element whose artifactId contains ${ as a "
                        + "candidate rather than passing over it silently - no plugin in this "
                        + "repository's real poms uses a property-referenced artifactId today, so "
                        + "this candidacy costs nothing there")
                .isTrue();
        assertThatThrownBy(() -> assertApiPomHasNoPluginLevelEnforcerSkip(secondDeclarationBehindAProperty))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a read that recognizes only the literal spelling "
                        + "maven-enforcer-plugin never treats this second <plugin> as a candidate at "
                        + "all and would never throw")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPluginSkipReadSeesSkipWrittenBeforeTheArtifactId() {
        final String skipBeforeArtifactId = """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <configuration><skip>true</skip></configuration>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-api-migration-ban</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        assertThat(carriesAPluginLevelEnforcerSkip(skipBeforeArtifactId))
                .as("ENFORCER_PLUGIN_BLOCK is anchored on <artifactId> and captures nothing written "
                        + "earlier in the same element, so a check built on that regex would miss "
                        + "this <skip> the moment it is written before rather than after the "
                        + "artifact id, which Maven's own model reader does not care about; "
                        + "carriesAPluginLevelEnforcerSkip reads the parsed element instead")
                .isTrue();
    }

    @Test
    void theMigrationBanPluginSkipReadResolvesAnEntityEncodedTrue() {
        final String entityEncodedSkip = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <configuration><skip>&#116;rue</skip></configuration>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(carriesAPluginLevelEnforcerSkip(entityEncodedSkip))
                .as("Maven's own model reader resolves this numeric character reference to the "
                        + "literal word true before deciding whether to skip; PLUGIN_SKIP_ELEMENT "
                        + "wants the literal spelling and reads this pom clean, while a parsed "
                        + "element's getTextContent() resolves the entity the same way Maven does")
                .isTrue();
    }

    @Test
    void theMigrationBanPropertiesReadSeesEnforcerSkipInsideAProfileNotOnlyTheTopLevelBlock() {
        final String pomWithProfileSkip = """
                <project>
                  <properties>
                    <maven.compiler.release>21</maven.compiler.release>
                  </properties>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <properties>
                        <enforcer.skip>true</enforcer.skip>
                      </properties>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithProfileSkip))
                .as("a <properties> block inside a profile is not the first one PROPERTIES_BLOCK "
                        + "finds, so the api-ban guard's own first-match read never reached it "
                        + "while <enforcer.skip>true</enforcer.skip> written there disables the "
                        + "migration-ban execution as completely as a plugin-level <skip> does")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
        assertThatThrownBy(() -> assertApiPomPropertiesDoNotDisableTheEnforcer(pomWithProfileSkip))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a single Matcher.find() over the top-level block - "
                        + "the shape the call used to take - never reaches the profile's own "
                        + "<properties> and would never throw")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPropertiesReadSeesAPropertiesBlockCarryingANamespaceAttribute() {
        final String pomWithNamespacedProperties = """
                <project>
                  <properties xmlns="http://maven.apache.org/POM/4.0.0">
                    <enforcer.skip>true</enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithNamespacedProperties))
                .as("PROPERTIES_BLOCK anchored on the bare <properties> tag would miss this whole "
                        + "block, and every property inside it, the moment it carries an attribute - "
                        + "legal XML a profile-generating tool can emit - for a reason that has "
                        + "nothing to do with what the block contains")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    @Test
    void theMigrationBanPropertiesReadSeesTheSkipRulesSpellingNamingTheBannedDependenciesRule() {
        final String pomWithSkippedRule = """
                <project>
                  <properties>
                    <enforcer.skipRules>bannedDependencies</enforcer.skipRules>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithSkippedRule))
                .as("enforcer.skipRules names bannedDependencies - the migration ban's only rule - "
                        + "and drops it from what the execution runs; this read has to recognize it "
                        + "by name rather than by ENFORCER_SKIP_PROPERTY happening to be a prefix "
                        + "of it")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
        assertThatThrownBy(() -> assertApiPomPropertiesDoNotDisableTheEnforcer(pomWithSkippedRule))
                .as(ENFORCER_SKIP_RULES_PROPERTY + " naming bannedDependencies is the branch this "
                        + "fixture is about, and the guard's message names that property")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(ENFORCER_SKIP_RULES_PROPERTY);
    }

    @Test
    void theMigrationBanPropertiesReadSeesFailIfNoRulesFalseWithNoSkipRulesBesideIt() {
        // enforcer.skipRules always contains the substring enforcer.skip, so a fixture pairing the
        // two, as the real bypass does, cannot by itself show that the failIfNoRules branch is what
        // catches it rather than the skip branch happening to match a prefix. This is the fixture
        // that isolates it: no enforcer.skip, no enforcer.skipRules, failIfNoRules=false alone.
        final String pomWithFailIfNoRulesAlone = """
                <project>
                  <properties>
                    <enforcer.failIfNoRules>false</enforcer.failIfNoRules>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithFailIfNoRulesAlone))
                .as("failIfNoRules=false is what stops the enforcer objecting that an execution "
                        + "left with no rules by enforcer.skipRules ran nothing; deleting this "
                        + "branch alone from disablesTheEnforcerThroughAProperty has to fail here, "
                        + "on a block neither of the other two branches recognizes")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
        assertThatThrownBy(() -> assertApiPomPropertiesDoNotDisableTheEnforcer(pomWithFailIfNoRulesAlone))
                .as(ENFORCER_FAIL_IF_NO_RULES_PROPERTY + "=false is the branch this fixture is about, "
                        + "and the guard's message names that property")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(ENFORCER_FAIL_IF_NO_RULES_PROPERTY);
    }

    @Test
    void theMigrationBanPropertiesReadIgnoresTheHarmlessValuesOfTheSameThreeProperties() {
        // failIfNoRules=true is the plugin's own documented default, and enforcer.skip=false is the
        // defensive line spelling out that nothing is skipped; neither turns anything off, and a
        // check keyed to the property's bare name rather than to the value that actually disables
        // something fails the guard on an input that disables nothing.
        final String pomWithHarmlessValues = """
                <project>
                  <properties>
                    <enforcer.skip>false</enforcer.skip>
                    <enforcer.failIfNoRules>true</enforcer.failIfNoRules>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithHarmlessValues))
                .noneMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
        assertApiPomPropertiesDoNotDisableTheEnforcer(pomWithHarmlessValues);
    }

    @Test
    void theMigrationBanPropertiesReadSeesAPropertyWrittenAfterAStrayCdataClosingTag() {
        final String pomWithStrayCdataClose = """
                <project>
                  <properties>
                    <some.note><![CDATA[see </properties> in the schema]]></some.note>
                    <enforcer.skip>true</enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithStrayCdataClose))
                .as("PROPERTIES_BLOCK's own non-greedy regex stops at the first literal "
                        + "\"</properties>\" it sees, including one written as ordinary CDATA "
                        + "text with no XML meaning at all, so <enforcer.skip>true</enforcer.skip> "
                        + "written after it lands in no captured block whatsoever; a parsed "
                        + "document has no such notion, because CDATA is data rather than markup "
                        + "to a real XML parser")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
        assertThatThrownBy(() -> assertApiPomPropertiesDoNotDisableTheEnforcer(pomWithStrayCdataClose))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; PROPERTIES_BLOCK.matcher(pomContent).find() - the "
                        + "shape a regex-only block extraction takes - would capture only the "
                        + "text up to the stray closing tag and never reach the real skip")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theMigrationBanPropertiesReadResolvesAnEntityEncodedTrue() {
        final String pomWithEntityEncodedSkip = """
                <project>
                  <properties>
                    <enforcer.skip>&#116;rue</enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithEntityEncodedSkip))
                .as("ENFORCER_SKIP_PROPERTY_TRUE wants the literal spelling true and reads this "
                        + "numeric character reference as something else entirely, while a parsed "
                        + "element's getTextContent() resolves it the same way Maven's own model "
                        + "reader does, exactly as carriesAPluginLevelEnforcerSkip already relies "
                        + "on for the plugin-level <skip>")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    @Test
    void theMigrationBanPropertiesReadResolvesATrueValueWrittenAsCdata() {
        final String pomWithCdataSkip = """
                <project>
                  <properties>
                    <enforcer.skip><![CDATA[true]]></enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithCdataSkip))
                .as("a CDATA section is data, not markup, and Maven's own model reader reads its "
                        + "content as the property's value exactly as it would the bare text true; "
                        + "a regex over raw text sees the CDATA wrapper rather than the word it "
                        + "carries and never matches ENFORCER_SKIP_PROPERTY_TRUE here")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    @Test
    void theMigrationBanPropertiesReadSeesAValueOnATagCarryingTrailingWhitespace() {
        final String pomWithTrailingWhitespace = """
                <project>
                  <properties>
                    <enforcer.skip >true</enforcer.skip >
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithTrailingWhitespace))
                .as("whitespace before the closing angle bracket of a tag is ordinary XML and "
                        + "means nothing to a parser; a parsed element's tag name is still "
                        + "enforcer.skip regardless")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    @Test
    void theMigrationBanPropertiesReadSeesAValueOnATagCarryingAnXmlSpaceAttribute() {
        final String pomWithXmlSpaceAttribute = """
                <project>
                  <properties>
                    <enforcer.skip xml:space="preserve">true</enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithXmlSpaceAttribute))
                .as("an xml:space attribute changes how whitespace inside the element is treated, "
                        + "not the element's tag name, so a parsed document still finds this "
                        + "property named enforcer.skip with the value true")
                .anyMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    @Test
    void theDependenciesReadDetectsAMigrationCoordinateHiddenBehindADependencyManagementBlock() {
        final String pomWithDecoyAbove = """
                <project>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>de.splatgames.aether.connex</groupId>
                        <artifactId>aether-connex-api-support</artifactId>
                        <version>1.0.0</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                  <dependencies>
                    <dependency>
                      <groupId>de.splatgames.aether.connex</groupId>
                      <artifactId>aether-connex-migration</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """;

        assertThat(allBlocksMatching(DEPENDENCIES_BLOCK, pomWithDecoyAbove))
                .as("a <dependencyManagement><dependencies> block written above the module's own "
                        + "dependency list takes the first match and is clean here; the real "
                        + "dependency list, naming the migration artifact, is the second block, and "
                        + "DEPENDENCIES_BLOCK.matcher(pom).find() - the shape the api-ban read used "
                        + "to take - stops at the clean block and never reaches it")
                .hasSize(2);
        assertThatThrownBy(() -> assertApiPomDependenciesNameNoMigrationArtifact(pomWithDecoyAbove))
                .as("this is the exact call theEnforcerRefusesEveryMigrationArtifactAsADependencyOf"
                        + "TheApiModule makes; a single first-match read over unstripped text would "
                        + "either read the dependencyManagement block above and never see the real "
                        + "one, or, reading past it, still miss a profile-declared block entirely")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theDependenciesReadDetectsAMigrationCoordinateDeclaredInAProfile() {
        final String pomWithProfileDependency = """
                <project>
                  <dependencies>
                    <dependency>
                      <groupId>de.splatgames.aether.connex</groupId>
                      <artifactId>aether-connex-api-support</artifactId>
                    </dependency>
                  </dependencies>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <dependencies>
                        <dependency>
                          <groupId>de.splatgames.aether.connex</groupId>
                          <artifactId>aether-connex-migration</artifactId>
                          <version>1.0.0</version>
                        </dependency>
                      </dependencies>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allBlocksMatching(DEPENDENCIES_BLOCK, pomWithProfileDependency))
                .as("a profile's own <dependencies> block is not the first one DEPENDENCIES_BLOCK "
                        + "finds, so a first-match read never reaches it while Maven adds it to the "
                        + "reactor once the profile activates")
                .hasSize(2);
        assertThatThrownBy(() -> assertApiPomDependenciesNameNoMigrationArtifact(pomWithProfileDependency))
                .as("aether-connex-migration is the coordinate this fixture hides in the profile's "
                        + "own <dependencies> block, and the guard's message names it")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("aether-connex-migration");
    }

    @Test
    void theRootPomCarriesTheDialectConfinementExecutionAndTheCoordinateItBans() {
        assertThat(rootDialectConfinementExecution())
                .as("an execution that excludes nothing is the ban deleted with its wrapper left "
                        + "behind, and every other check in this guard would still read that "
                        + "wrapper and pass")
                .containsPattern(DATAFIXERS_EXCLUDE_COORDINATE.pattern());
    }

    @Test
    void theExcludeCoordinatePatternAcceptsTheBareGroupIdAsWellAsTheWildcardSpelling() {
        assertThat(DATAFIXERS_EXCLUDE_COORDINATE.matcher(
                        "<exclude>de.splatgames.aether.datafixers</exclude>").find())
                .as("Maven's own coordinate matcher treats a missing artifactId as \"any\", so this "
                        + "spelling bans exactly as much as the :* form; a pattern that demanded the "
                        + "wildcard reported a working ban as deleted")
                .isTrue();
        assertThat(DATAFIXERS_EXCLUDE_COORDINATE.matcher(
                        "<exclude>de.splatgames.aether.datafixers:*</exclude>").find())
                .isTrue();
    }

    @Test
    void theDialectConfinementCheckReportsTheExecutionMissingFromARootPomThatDroppedIt() {
        final String withTheExecution = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                      </execution>
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;
        final String withoutTheExecution = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(dialectConfinementExecutionIn(withTheExecution))
                .as("the extraction has to find the execution while it is there, or the assertion "
                        + "below reports a deletion that never happened")
                .isNotNull();
        assertThat(dialectConfinementExecutionIn(withoutTheExecution))
                .as("deleting the execution from the root pom leaves every module inheriting "
                        + "nothing while the build stays green, so this is the shape the guard has "
                        + "to be able to see")
                .isNull();
    }

    @Test
    void theExtractionTreatsAnExecutionWrappedWholeInAnXmlCommentAsDeleted() {
        final String commentedOut = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <!--
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                        <configuration>
                          <rules><bannedDependencies>
                            <excludes><exclude>de.splatgames.aether.datafixers:*</exclude></excludes>
                          </bannedDependencies></rules>
                        </configuration>
                      </execution>
                      -->
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(dialectConfinementExecutionIn(commentedOut))
                .as("commenting out the whole execution is legal XML - the block contains no \"--\" - "
                        + "and a check that does not strip comments before matching reads the comment "
                        + "and reports the ban present; this is the same deletion "
                        + "theDialectConfinementCheckReportsTheExecutionMissingFromARootPomThatDroppedIt "
                        + "already has to see, reached a different way")
                .isNull();
    }

    @Test
    void theExtractionTreatsACommentedOutExcludeAsARuleThatBansNothing() {
        final String excludeCommentedOut = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                        <configuration>
                          <rules><bannedDependencies>
                            <excludes>
                              <!-- <exclude>de.splatgames.aether.datafixers:*</exclude> -->
                            </excludes>
                            <searchTransitive>true</searchTransitive>
                          </bannedDependencies></rules>
                          <fail>true</fail>
                        </configuration>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        final String executionBlock = dialectConfinementExecutionIn(excludeCommentedOut);
        assertThat(executionBlock)
                .as("the execution itself is still there, bound and failing - only the one line that "
                        + "does the banning was commented out, which is why this is a distinct shape "
                        + "from the execution being deleted wholesale")
                .isNotNull();
        assertThat(executionBlock)
                .as("bannedDependencies with its only <exclude> commented out bans nothing; a check "
                        + "that does not strip comments still sees the exclude's raw text and reports "
                        + "the ban present")
                .doesNotContainPattern(DATAFIXERS_EXCLUDE_COORDINATE.pattern());
    }

    @Test
    void theExtractionSurvivesAMergeAttributeOnTheExecutionElement() {
        final String withAttribute = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution combine.self="override">
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(dialectConfinementExecutionIn(withAttribute))
                .as("a merge attribute on <execution> is not a deletion of it; a pattern that can "
                        + "only match a bare <execution> tag fails this the moment somebody adds one "
                        + "for an unrelated reason, and reports the ban gone while it is right there")
                .isNotNull();
    }

    @Test
    void theExtractionSurvivesTheExplanatoryCommentMovedInsideTheExecutionElement() {
        final String commentInside = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <!-- Bans the dialect library everywhere but its own adapter module. -->
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(dialectConfinementExecutionIn(commentInside))
                .as("stripping comments before matching is what lets an explanatory comment live "
                        + "right beside the <id> it explains without breaking the one pattern this "
                        + "whole guard is built on")
                .isNotNull();
    }

    @Test
    void theDialectConfinementExecutionStaysBoundToTheEnforceGoal() {
        assertThat(rootDialectConfinementExecution())
                .as("a rule bound to no goal enforces nothing")
                .containsPattern("<goal>\\s*enforce\\s*</goal>");
    }

    @Test
    void theDialectConfinementExecutionStaysBoundToTheValidatePhaseInTheRootPom() {
        assertThat(rootDialectConfinementExecution())
                .as("<phase>none</phase> unbinds the execution while every rule stays written down; "
                        + "in the root pom that unbinds it for every module at once, which is why "
                        + "the same shape is read here as neutering and in the two named modules "
                        + "as the override they declare on purpose")
                .containsPattern("<phase>\\s*validate\\s*</phase>");
    }

    @Test
    void theDialectConfinementExecutionCarriesNoSkipOfItsOwn() {
        assertThat(rootDialectConfinementExecution())
                .as("<skip>true</skip> inside the execution disables it while every rule stays "
                        + "written down")
                .doesNotContainPattern(PLUGIN_SKIP_ELEMENT.pattern());
    }

    @Test
    void theSkipElementPatternMatchesRegardlessOfCase() {
        assertThat(PLUGIN_SKIP_ELEMENT.matcher("<skip>TRUE</skip>").find())
                .as("Plexus converts the skip parameter case-insensitively, so <skip>TRUE</skip> "
                        + "disables the execution exactly as the lower-case spelling does; a pattern "
                        + "that only matches lower case reported the rule healthy while it was off")
                .isTrue();
    }

    @Test
    void theDialectConfinementExecutionFailsTheBuildRatherThanOnlyReportingTheViolation() {
        assertThat(rootDialectConfinementExecution())
                .as("<fail>false</fail> reports every violation and enforces none of them")
                .containsPattern("<fail>\\s*true\\s*</fail>");
    }

    @Test
    void theDialectConfinementExecutionSearchesTransitiveDependenciesForTheDialectLibrary() {
        assertThat(rootDialectConfinementExecution())
                .as("the dialect library reaches a module through the adapter that speaks it rather "
                        + "than as anyone's direct dependency, so without searchTransitive the ban "
                        + "misses the one way it actually arrives")
                .containsPattern("<searchTransitive>\\s*true\\s*</searchTransitive>");
    }

    @Test
    void theDialectConfinementExecutionCarriesNoInheritedFalseOfItsOwn() {
        assertThat(rootDialectConfinementExecution())
                .as("<inherited>false</inherited> on the execution unbinds it from every child module "
                        + "without touching the rule, the goal or the phase a narrower check reads")
                .doesNotContainPattern(INHERITED_FALSE_ELEMENT.pattern());
    }

    @Test
    void theExtractionDetectsInheritedFalseOnTheExecutionElement() {
        final String inheritedFalse = """
                <execution>
                  <id>enforce-datafixers-dialect-confinement</id>
                  <phase>validate</phase>
                  <inherited>false</inherited>
                </execution>
                """;
        assertThat(INHERITED_FALSE_ELEMENT.matcher(inheritedFalse).find())
                .as("this shape must be visible to the pattern the real check reads the execution "
                        + "block through")
                .isTrue();
    }

    @Test
    void theDialectConfinementExecutionPermitsNoIncludesReExemptingTheCoordinate() {
        assertThat(rootDialectConfinementExecution())
                .as("an <includes> block inside bannedDependencies re-permits whatever coordinate it "
                        + "names regardless of what excludes still bans; the execution stays present, "
                        + "bound and failing, and the coordinate reaches a module anyway")
                .doesNotContainPattern(INCLUDES_ELEMENT.pattern());
    }

    @Test
    void theExtractionDetectsAnIncludesBlockReExemptingTheCoordinate() {
        final String withIncludes = """
                <bannedDependencies>
                  <excludes><exclude>de.splatgames.aether.datafixers:*</exclude></excludes>
                  <includes><include>de.splatgames.aether.datafixers:*</include></includes>
                </bannedDependencies>
                """;
        assertThat(INCLUDES_ELEMENT.matcher(withIncludes).find()).isTrue();
    }

    @Test
    void theDialectConfinementRuleIsNeverAddedToRulesToSkip() {
        assertThat(rootDialectConfinementExecution())
                .as("rulesToSkip names a rule by its short name and removes it from what the plugin "
                        + "runs, leaving the execution itself present, bound and reporting success")
                .doesNotContainPattern(RULES_TO_SKIP_BANNED_DEPENDENCIES.pattern());
    }

    @Test
    void theEnforcerPluginNeverSetsFailIfNoRulesFalse() {
        // Read from the parsed element rather than ENFORCER_PLUGIN_BLOCK's own regex: that pattern
        // is anchored on <artifactId> and captures nothing written earlier in the same <plugin>, so
        // a check built on it would miss <failIfNoRules>false</failIfNoRules> the moment it sits
        // before the artifact id rather than after it.
        final List<Element> enforcerPlugins = enforcerPluginElementsIn(readFile(rootPom()));
        assertThat(enforcerPlugins)
                .as("the root pom.xml must still carry a maven-enforcer-plugin block for this check "
                        + "to read at all")
                .isNotEmpty();
        assertThat(enforcerPlugins)
                .as("failIfNoRules=false is what keeps the enforcer quiet when rulesToSkip has "
                        + "removed every rule an execution declared; together they are how an "
                        + "execution keeps running, keeps passing and enforces nothing")
                .noneMatch(plugin -> anyDescendantElementHasText(plugin, "failIfNoRules", "false"));
    }

    @Test
    void theRulesToSkipAndFailIfNoRulesPatternsSeeTheirOwnShapes() {
        assertThat(RULES_TO_SKIP_BANNED_DEPENDENCIES.matcher(
                        "<rulesToSkip><rule>bannedDependencies</rule></rulesToSkip>").find())
                .isTrue();
        assertThat(FAIL_IF_NO_RULES_FALSE.matcher("<failIfNoRules>false</failIfNoRules>").find())
                .isTrue();
    }

    @Test
    void theEnforcerPluginInTheRootPomCarriesNoPluginLevelSkip() {
        // Same reason as theEnforcerPluginNeverSetsFailIfNoRulesFalse: a regex anchored on
        // <artifactId> cannot see <configuration><skip>true</skip></configuration> written before
        // it in the same <plugin> element, and Maven's own model reader does not care which order
        // they are written in.
        final List<Element> enforcerPlugins = enforcerPluginElementsIn(readFile(rootPom()));

        assertThat(enforcerPlugins)
                .as("the root pom.xml must still carry a maven-enforcer-plugin block for this check "
                        + "to read at all")
                .isNotEmpty();
        assertThat(enforcerPlugins)
                .as("<skip>true</skip> on the plugin rather than on one of its executions turns off "
                        + "the dialect-confinement rule in the pom every module inherits it from, "
                        + "without touching a single <execution> element the checks above read")
                .noneMatch(plugin -> anyDescendantElementHasText(plugin, "skip", "true"));
    }

    @Test
    void theEnforcerPluginInTheRootPomIsNotMarkedNonInherited() {
        final List<Element> enforcerPlugins = enforcerPluginElementsIn(readFile(rootPom()));

        assertThat(enforcerPlugins)
                .as("the root pom.xml must still carry a maven-enforcer-plugin block for this check "
                        + "to read at all")
                .isNotEmpty();
        assertThat(enforcerPlugins)
                .as("<inherited>false</inherited> on the plugin element stops every child module "
                        + "inheriting any of its executions, the dialect-confinement rule included, "
                        + "without a single <execution> the checks above read ever changing")
                .noneMatch(plugin -> anyDescendantElementHasText(plugin, "inherited", "false"));
    }

    @Test
    void thePluginLevelSkipCheckSeesSkipWrittenBeforeTheArtifactId() {
        final String skipBeforeArtifactId = """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <configuration><skip>true</skip></configuration>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        final List<Element> plugins = enforcerPluginElementsIn(skipBeforeArtifactId);
        assertThat(plugins)
                .as("this fixture must still be recognized as an enforcer plugin element")
                .hasSize(1);
        assertThat(plugins)
                .as("ENFORCER_PLUGIN_BLOCK's own regex is anchored on <artifactId> and never sees "
                        + "text written earlier in the same <plugin>; Maven's model reader does not "
                        + "care about the order, so this is exactly the shape "
                        + "theEnforcerPluginInTheRootPomCarriesNoPluginLevelSkip has to fail on")
                .anyMatch(plugin -> anyDescendantElementHasText(plugin, "skip", "true"));
    }

    @Test
    void thePluginLevelInheritedFalseCheckSeesInheritedWrittenBeforeTheArtifactId() {
        final String inheritedBeforeArtifactId = """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <inherited>false</inherited>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        assertThat(enforcerPluginElementsIn(inheritedBeforeArtifactId))
                .as("this is the shape theEnforcerPluginInTheRootPomIsNotMarkedNonInherited has to "
                        + "fail on: <inherited>false</inherited> written before <artifactId> rather "
                        + "than after it, which a regex anchored on the artifact id cannot see at "
                        + "all")
                .anyMatch(plugin -> anyDescendantElementHasText(plugin, "inherited", "false"));
    }

    @Test
    void thePluginLevelFailIfNoRulesCheckSeesItWrittenBeforeTheArtifactId() {
        final String failIfNoRulesBeforeArtifactId = """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <configuration><failIfNoRules>false</failIfNoRules></configuration>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        assertThat(enforcerPluginElementsIn(failIfNoRulesBeforeArtifactId))
                .as("this is the shape theEnforcerPluginNeverSetsFailIfNoRulesFalse has to fail on")
                .anyMatch(plugin -> anyDescendantElementHasText(plugin, "failIfNoRules", "false"));
    }

    @Test
    void thePluginLevelSkipCheckIsNotFooledByADecoyCommentedOutAboveTheRealPlugin() {
        final String decoyAboveRealSkip = """
                <project>
                  <build><plugins>
                    <!--
                    <plugin>
                      <artifactId>maven-enforcer-plugin</artifactId>
                    </plugin>
                    -->
                    <plugin>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <configuration><skip>true</skip></configuration>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                  </plugins></build>
                </project>
                """;

        assertThat(enforcerPluginElementsIn(decoyAboveRealSkip))
                .as("a plugin element wrapped whole in <!-- --> is a comment node, never returned "
                        + "by getElementsByTagName, so the real plugin below it - the one this whole "
                        + "check exists to read - is what a parsed document actually sees, with no "
                        + "strip step of its own required")
                .hasSize(1)
                .anyMatch(plugin -> anyDescendantElementHasText(plugin, "skip", "true"));
    }

    @Test
    void theEnforcerPluginIsDeclaredUnderBuildPluginsRatherThanUnderPluginManagement() {
        assertThat(enforcerPluginDeclarationPathsIn(readFile(rootPom())))
                .as("moving this one element into <pluginManagement> leaves it inherited as "
                        + "configuration for a plugin nothing binds, which retires every rule this "
                        + "build runs at validate at once - the Java and Maven floor, "
                        + "banDuplicatePomDependencyVersions, requirePluginVersions, the netty-all "
                        + "ban and the Netty version floor GHSA-p85m-gvr3-788c is the reason for - "
                        + "and mvn verify stays green. Every other enforcer check in this class "
                        + "reads the block's text and would keep passing, because the text does not "
                        + "change; only the element it sits inside does. Declaring it inside a "
                        + "<profile> fails here too, and deliberately: a rule the build runs only "
                        + "when a profile is active is not the gate everything else stands on. "
                        + "Asserted with contains rather than containsExactly: this pom's other "
                        + "thirteen plugins all pin their version in pluginManagement as well as "
                        + "declaring the plugin under build/plugins, and doing the same for the "
                        + "enforcer plugin is a real second declaration under pluginManagement, not "
                        + "a retirement of the one under build/plugins that actually binds it - a "
                        + "stricter equality here would fail on the repository's own dominant "
                        + "convention and report every rule retired when none of them are")
                .contains(ENFORCER_PLUGIN_BINDING_PATH);
    }

    @Test
    void thePlacementCheckToleratesTheEnforcerVersionAlsoPinnedInPluginManagement() {
        final String pinnedInBothPlaces = """
                <project>
                  <build>
                    <pluginManagement>
                      <plugins>
                        <plugin>
                          <groupId>org.apache.maven.plugins</groupId>
                          <artifactId>maven-enforcer-plugin</artifactId>
                          <version>3.5.0</version>
                        </plugin>
                      </plugins>
                    </pluginManagement>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>enforce-build-environment</id>
                            <phase>validate</phase>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """;

        assertThat(enforcerPluginDeclarationPathsIn(pinnedInBothPlaces))
                .as("pinning the enforcer plugin's version in pluginManagement, the way this pom's "
                        + "other thirteen plugins are pinned, must not be read as every rule "
                        + "retired - the plugin is still bound under build/plugins, which is the "
                        + "arrangement this fixture has to keep passing")
                .contains(ENFORCER_PLUGIN_BINDING_PATH);
    }

    @Test
    void thePlacementCheckSeesTheWholePluginMovedIntoPluginManagement() {
        final String movedIntoPluginManagement = """
                <project>
                  <build>
                    <pluginManagement>
                      <plugins>
                        <plugin>
                          <groupId>org.apache.maven.plugins</groupId>
                          <artifactId>maven-enforcer-plugin</artifactId>
                          <executions>
                            <execution>
                              <id>enforce-build-environment</id>
                              <phase>validate</phase>
                              <goals><goal>enforce</goal></goals>
                            </execution>
                          </executions>
                        </plugin>
                      </plugins>
                    </pluginManagement>
                    <plugins>
                      <plugin>
                        <artifactId>maven-checkstyle-plugin</artifactId>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """;

        assertThat(ENFORCER_PLUGIN_BLOCK.matcher(stripXmlComments(movedIntoPluginManagement)).find())
                .as("the pattern every other enforcer check in this class reads the plugin through "
                        + "still matches, and matches the same text it matches today: it stops at "
                        + "the first </plugin> and has no notion of what wraps it, which is why "
                        + "this one question is answered from a parsed document instead")
                .isTrue();
        assertThat(enforcerPluginDeclarationPathsIn(movedIntoPluginManagement))
                .as("this is the mutation theEnforcerPluginIsDeclaredUnderBuildPluginsRatherThan"
                        + "UnderPluginManagement has to fail on, reached here without editing the "
                        + "real root pom")
                .containsExactly("project/build/pluginManagement/plugins");
    }

    @Test
    void thePlacementCheckReadsNoPluginDeclarationOutOfAnXmlComment() {
        final String commentedOut = """
                <project>
                  <build>
                    <plugins>
                      <!--
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-enforcer-plugin</artifactId>
                      </plugin>
                      -->
                    </plugins>
                  </build>
                </project>
                """;

        assertThat(enforcerPluginDeclarationPathsIn(commentedOut))
                .as("a plugin element wrapped whole in <!-- --> is legal XML and declares nothing, "
                        + "the same deletion theExtractionTreatsAnExecutionWrappedWholeInAnXmlComment"
                        + "AsDeleted has to see for an execution; a parsed document reports it as a "
                        + "comment node rather than an element, so this check needs no strip step of "
                        + "its own and cannot be fooled by one being forgotten. This property holds "
                        + "for any implementation that parses XML at all - including one that "
                        + "returns an empty list unconditionally, which would pass this assertion "
                        + "having read nothing - so it is kept here as a tripwire against a "
                        + "regression back to a regex over raw text rather than as proof that this "
                        + "extraction actually works; the tests around it that assert a non-empty "
                        + "result for a real declaration are what carry that weight")
                .isEmpty();
    }

    @Test
    void theBuildEnvironmentExecutionCarriesNoInheritedFalseOfItsOwn() {
        final List<String> executionBlocks = allBuildEnvironmentExecutionBlocksIn(readFile(rootPom()));

        assertThat(executionBlocks)
                .as("the root pom.xml must still carry the " + BUILD_ENVIRONMENT_EXECUTION_ID
                        + " execution for this check to read at all")
                .isNotEmpty();
        assertThat(executionBlocks)
                .as("<inherited>false</inherited> on this execution leaves the Java and Maven "
                        + "floor, banDuplicatePomDependencyVersions, requirePluginVersions and the "
                        + "whole banned-dependency list running in the root module alone and in "
                        + "none of the modules that hold the code, without touching a rule, a goal "
                        + "or a phase any other check in this class reads")
                .noneMatch(block -> INHERITED_FALSE_ELEMENT.matcher(block).find());
    }

    @Test
    void everyEnforcerExecutionTheRootPomDeclaresIsOneThisTestNames() {
        assertThat(enforcerExecutionIdsIn(readFile(rootPom())))
                .as("an execution added to the root pom's enforcer plugin runs in every module and "
                        + "nothing here would know its name. Widening ENFORCER_EXECUTIONS_THIS_TEST_"
                        + "NAMES in RepositoryConventionTest.java is what makes this pass again, and "
                        + "it is expected to come with a guard reading the new execution's own goal, "
                        + "phase, fail flag and rules, the way the two named here each have one")
                .containsExactlyInAnyOrderElementsOf(ENFORCER_EXECUTIONS_THIS_TEST_NAMES);
    }

    @Test
    void theExecutionIdScanReportsAThirdExecutionNobodyWroteAGuardFor() {
        final String pomWithAThirdExecution = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                      </execution>
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                      </execution>
                      <execution>
                        <id>enforce-something-nobody-reads</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(enforcerExecutionIdsIn(pomWithAThirdExecution))
                .as("this is the shape everyEnforcerExecutionTheRootPomDeclaresIsOneThisTestNames "
                        + "has to fail on: an execution present, bound and unread by any guard")
                .containsExactly(BUILD_ENVIRONMENT_EXECUTION_ID, DIALECT_CONFINEMENT_EXECUTION_ID,
                        "enforce-something-nobody-reads");
    }

    @Test
    void theExecutionIdScanNamesAnExecutionOmittingItsIdByTheIdMavenGivesIt() {
        final String executionWithoutAnId = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <phase>validate</phase>
                        <goals><goal>enforce</goal></goals>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;

        assertThat(enforcerExecutionIdsIn(executionWithoutAnId))
                .as("an execution declaring no <id> is named \"default\" by Maven and runs exactly "
                        + "as any other does; a scan that only collected the ids written down would "
                        + "pass over it and let an unguarded execution in without a name. Asserted "
                        + "against the literal string rather than against DEFAULT_EXECUTION_ID "
                        + "itself: the constant is what the production code under test substitutes, "
                        + "so comparing the result to the same constant passes no matter what value "
                        + "the constant holds")
                .containsExactly("default");
    }

    @Test
    void theDefaultExecutionIdConstantMatchesTheNameMavenActuallyGives() {
        assertThat(DEFAULT_EXECUTION_ID)
                .as("\"default\" is the literal id maven-model's own bytecode substitutes for an "
                        + "execution declaring none, verified against that bytecode directly; this "
                        + "is the assertion that actually pins the constant to Maven's own behavior, "
                        + "since theExecutionIdScanNamesAnExecutionOmittingItsIdByTheIdMavenGivesIt "
                        + "only ever compares the constant to itself")
                .isEqualTo("default");
    }

    @Test
    void theRootPomHasNoSecondEnforcerPluginDeclarationAddedByAProfile() {
        // Counted by bound declaration path rather than by allEnforcerPluginBlocksIn's raw block
        // count: a <plugin> element under <pluginManagement> - this pom's own version pin for its
        // other thirteen plugins is exactly this shape - supplies configuration for whatever
        // declares the same coordinates elsewhere and binds nothing by itself, so it is not the
        // risk this check exists to catch and must not be counted as a second declaration.
        assertThat(boundEnforcerPluginDeclarationPathsIn(readFile(rootPom())))
                .as("a second maven-enforcer-plugin element actually bound under <build><plugins> "
                        + "anywhere in the root pom - most plausibly inside a <profile> - is merged "
                        + "into the first by Maven, so a <skip>, an <inherited>false</inherited> or "
                        + "a rebound phase written there wins at build time while every check in "
                        + "this class reading the first match keeps reporting what the first "
                        + "declaration says")
                .hasSize(1);
    }

    @Test
    void theBoundDeclarationCountDetectsASecondEnforcerPluginAddedInAProfile() {
        final String pomWithProfileCopy = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <configuration><skip>true</skip></configuration>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(boundEnforcerPluginDeclarationPathsIn(pomWithProfileCopy))
                .as("this is the shape theRootPomHasNoSecondEnforcerPluginDeclarationAddedByAProfile "
                        + "has to fail on: a second bound declaration, reached here without editing "
                        + "the real root pom")
                .hasSize(2);
    }

    @Test
    void theBoundDeclarationCountIgnoresTheVersionPinnedInPluginManagement() {
        final String pinnedInPluginManagement = """
                <project>
                  <build>
                    <pluginManagement>
                      <plugins>
                        <plugin>
                          <artifactId>maven-enforcer-plugin</artifactId>
                          <version>3.5.0</version>
                        </plugin>
                      </plugins>
                    </pluginManagement>
                    <plugins><plugin>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin></plugins>
                  </build>
                </project>
                """;

        assertThat(boundEnforcerPluginDeclarationPathsIn(pinnedInPluginManagement))
                .as("pinning the enforcer plugin's version in pluginManagement, the way this pom's "
                        + "other thirteen plugins are pinned, is a real second element in the "
                        + "document but binds nothing; treating it as a second declaration would "
                        + "fail this check on the repository's own dominant convention and report "
                        + "every rule this build runs at validate as retired, which is false")
                .hasSize(1);
    }

    @Test
    void theRootPomHasNoSecondBuildEnvironmentExecutionAddedByAProfile() {
        assertThat(allBuildEnvironmentExecutionBlocksIn(readFile(rootPom())))
                .as("a second declaration of this execution id lets Maven's own merge-by-id take "
                        + "whichever one an active profile prefers; every check above reads the "
                        + "first match and would keep reporting the first declaration's phase, "
                        + "goal and rules while a profile further down overrides them at build time")
                .hasSize(1);
    }

    @Test
    void theBuildEnvironmentExecutionCountDetectsASecondDeclarationAddedInAProfile() {
        // The profile's copy carries a merge attribute on the tag, which is the shape a pattern
        // matching a bare <execution> cannot see past: without the tolerance this count reads one
        // declaration and reports the pom clean.
        final String pomWithProfileOverride = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-build-environment</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <executions>
                          <execution combine.self="override">
                            <id>enforce-build-environment</id>
                            <phase>none</phase>
                          </execution>
                        </executions>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allBuildEnvironmentExecutionBlocksIn(pomWithProfileOverride))
                .as("this is the shape theRootPomHasNoSecondBuildEnvironmentExecutionAddedByAProfile "
                        + "has to fail on, reached here without editing the real root pom")
                .hasSize(2);
    }

    @Test
    void theRootPomHasNoSecondDialectConfinementExecutionAddedByAProfile() {
        assertThat(allDialectConfinementExecutionBlocksIn(readFile(rootPom())))
                .as("a second declaration of this execution id anywhere in the root pom - most "
                        + "plausibly inside a <profile> - lets Maven's own merge-by-id pick whichever "
                        + "one an active profile prefers; every check above reads only the first "
                        + "match and would keep reporting the first declaration's phase, goal and "
                        + "exclude while a profile further down silently overrides them at build time")
                .hasSize(1);
    }

    @Test
    void theExecutionCountDetectsASecondDeclarationAddedInAProfile() {
        final String pomWithProfileOverride = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>validate</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <build><plugins><plugin>
                        <artifactId>maven-enforcer-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>enforce-datafixers-dialect-confinement</id>
                            <phase>none</phase>
                          </execution>
                        </executions>
                      </plugin></plugins></build>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allDialectConfinementExecutionBlocksIn(pomWithProfileOverride))
                .as("this is exactly the shape theRootPomHasNoSecondDialectConfinementExecutionAdded"
                        + "ByAProfile has to fail on, reached here without editing the real root pom")
                .hasSize(2);
    }

    @Test
    void theRootPomPropertiesDoNotTurnEveryEnforcerExecutionOffAtOnce() {
        final List<Element> propertiesElements = allPropertiesElementsIn(readFile(rootPom()));

        assertThat(propertiesElements)
                .as("the root pom.xml must still carry at least one <properties> block for this "
                        + "check to read at all")
                .isNotEmpty();
        assertThat(propertiesElements)
                .as("<enforcer.skip>true</enforcer.skip> in any <properties> block the root pom "
                        + "declares - the top-level one or one written inside a <profile>, which the "
                        + "first-match-only reading this replaces could never see - is inherited by "
                        + "every module and disables every enforcer execution this build declares, "
                        + "the dialect-confinement rule included, from a line that names no plugin")
                .noneMatch(RepositoryConventionTest::namesEnforcerSkipProperty);
    }

    @Test
    void thePropertiesScanSeesEnforcerSkipInsideAProfileNotOnlyTheTopLevelBlock() {
        final String pomWithProfileSkip = """
                <project>
                  <properties>
                    <java.version>21</java.version>
                  </properties>
                  <profiles>
                    <profile>
                      <id>quietly-open-the-door</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <properties>
                        <enforcer.skip>true</enforcer.skip>
                      </properties>
                    </profile>
                  </profiles>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithProfileSkip))
                .as("a properties block inside a profile is not the first one PROPERTIES_BLOCK "
                        + "finds, so a check reading only the first match never sees it")
                .anyMatch(RepositoryConventionTest::namesEnforcerSkipProperty);
    }

    @Test
    void theRootPomPropertiesScanSeesAPropertyNameHiddenBehindAStrayCdataClosingTag() {
        final String pomWithStrayCdataClose = """
                <project>
                  <properties>
                    <some.note><![CDATA[see </properties> in the schema]]></some.note>
                    <enforcer.skip>true</enforcer.skip>
                  </properties>
                </project>
                """;

        assertThat(allPropertiesElementsIn(pomWithStrayCdataClose))
                .as("PROPERTIES_BLOCK's own non-greedy regex stops at the first literal "
                        + "\"</properties>\" it sees, including one written as ordinary CDATA text "
                        + "with no XML meaning at all, so <enforcer.skip> written after it lands in "
                        + "no captured block whatsoever - this is theRootPomPropertiesDoNotTurn"
                        + "EveryEnforcerExecutionOffAtOnce's own reader, exercised here against a "
                        + "synthetic pom rather than the real root pom")
                .anyMatch(RepositoryConventionTest::namesEnforcerSkipProperty);
    }

    @Test
    void theModuleListReadsEveryModulesBlockNotOnlyTheFirst(final @TempDir Path root) throws IOException {
        Files.writeString(root.resolve("pom.xml"), """
                <project>
                  <modules>
                    <module>aether-connex-core</module>
                  </modules>
                  <profiles>
                    <profile>
                      <id>quietly-add-a-module</id>
                      <modules>
                        <module>aether-connex-sneaky</module>
                      </modules>
                    </profile>
                  </profiles>
                </project>
                """);

        assertThat(readRootModuleNames(root))
                .as("a profile adding its own <modules> block is how a module reaches the reactor "
                        + "invisibly to a scan that stops at the first <modules> element; the module "
                        + "this row's own dossier used as the example of a hidden pom - one carrying "
                        + "an override this guard's third-module scan never visits - arrives exactly "
                        + "this way")
                .containsExactly("aether-connex-core", "aether-connex-sneaky");
    }

    @Test
    void theTwoModulesNamedExemptFromTheDialectConfinementEachOverrideItInTheirOwnPom() {
        // Left as an inert literal-against-literal assertion deliberately: it is a diff tripwire, not
        // a check that can fail against reality by itself. The loop below it is the load-bearing
        // half, reading each named module's own pom and failing if the override it declares is not
        // actually there. Widening this list for a legitimate third consumer is expected to make this
        // assertion itself fail - that is the point, so the addition shows up in the diff - and the
        // fix is to update this literal to match, provided the new module's own pom carries a
        // written reason next to its <phase>none</phase> override, the same way the two named here
        // do.
        assertThat(MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT)
                .as("the module the dialect is adapted in, and the module whose tests examine that "
                        + "one from outside, are the two with a reason to carry the library; this "
                        + "check reads them by name because nothing in an override's own text "
                        + "distinguishes it from a ban somebody unbound. Adding a third legitimate "
                        + "consumer means widening MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT in "
                        + "RepositoryConventionTest.java to include it and updating this literal to "
                        + "match, together with a written reason for the override in the new "
                        + "module's own pom.xml, beside the dependency that needs it")
                .containsExactly("aether-connex-migration-datafixers", "aether-connex-architecture-tests");

        final Path root = RepositoryRoot.path();
        for (final String module : MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT) {
            final Path pom = root.resolve(module).resolve("pom.xml");
            assertThat(Files.isRegularFile(pom)).as("fixture file must exist: " + pom).isTrue();
            assertThat(unbindsTheDialectConfinement(readFile(pom)))
                    .as(module + " states its exemption by rebinding the inherited execution to "
                            + "<phase>none</phase> in its own pom, beside the dependency that needs "
                            + "it, rather than widening the root rule for everyone")
                    .isTrue();
        }
    }

    @Test
    void noModuleBeyondTheTwoNamedOnesNamesTheDialectConfinementExecutionInItsOwnPom() throws IOException {
        final Map<String, String> poms = modulePoms(RepositoryRoot.path());

        assertThat(poms)
                .as("must have found the poms of the repository's own modules")
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(modulesOverridingTheDialectConfinement(poms))
                .as("a module naming this execution in its own pom is a module editing a rule "
                        + "written to apply to it. Two are named exempt, with their reasons, in "
                        + "RepositoryConventionTest.java's MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT "
                        + "constant; a third module named here is not that guard's business to fix "
                        + "quietly. If this module genuinely needs the dialect library, widening that "
                        + "constant to include it - together with a written reason for the override "
                        + "in this module's own pom.xml, beside the dependency that needs it, the "
                        + "same way the two existing exemptions do - is the legitimate move, and it "
                        + "is expected to also update "
                        + "theTwoModulesNamedExemptFromTheDialectConfinementEachOverrideItInTheirOwnPom's "
                        + "own literal in this same file")
                .isEmpty();
    }

    @Test
    void theOverrideScanReportsAThirdModuleExemptingItselfFromTheDialectConfinement() {
        final String overridingPom = """
                <project>
                  <build><plugins><plugin>
                    <artifactId>maven-enforcer-plugin</artifactId>
                    <executions>
                      <execution>
                        <id>enforce-datafixers-dialect-confinement</id>
                        <phase>none</phase>
                      </execution>
                    </executions>
                  </plugin></plugins></build>
                </project>
                """;
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-migration-datafixers", overridingPom);
        poms.put("aether-connex-architecture-tests", overridingPom);
        poms.put("aether-connex-core", overridingPom);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        assertThat(modulesOverridingTheDialectConfinement(poms))
                .as("byte for byte the same override, legitimate in the two named modules and a "
                        + "self-exemption anywhere else; which pom it sits in is the whole of what "
                        + "tells them apart")
                .containsExactly("aether-connex-core");
    }

    @Test
    void theOverrideScanIgnoresAModuleThatOnlyMentionsTheExecutionIdInsideAComment() {
        // The most plausible place someone documents the boundary in prose is exactly the module
        // whose own dependencies do not reach the dialect library: a comment explaining why it needs
        // no override. A scan that flags any pom merely containing the execution id's text would
        // flag that explanation as a self-exemption; comment-stripping is what tells the two apart.
        final String documentingWhyNoOverrideIsNeeded = """
                <project>
                  <!-- This module depends on nothing enforce-datafixers-dialect-confinement bans,
                       so it carries no override of its own. -->
                </project>
                """;
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-migration", documentingWhyNoOverrideIsNeeded);

        assertThat(modulesOverridingTheDialectConfinement(poms))
                .as("a comment naming the execution id to explain why no override is needed is not "
                        + "an override; only an actual <execution> element for this id, outside a "
                        + "comment, is")
                .isEmpty();
    }

    @Test
    void noModuleOtherThanTheTwoNamedExemptOnesSetsEnforcerSkipInItsOwnProperties() throws IOException {
        final Map<String, String> poms = modulePoms(RepositoryRoot.path());
        assertThat(poms).as("must have found the poms of the repository's own modules")
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(poms.values().stream().flatMap(pom -> allPropertiesElementsIn(pom).stream()).count())
                .as("at least one of the repository's own module poms must carry a <properties> "
                        + "block for this check to read at all - an empty read here reports every "
                        + "module clean whether or not any of them names enforcer.skip")
                .isGreaterThan(0L);

        assertThat(modulesNamingEnforcerSkipInOwnProperties(poms))
                .as("<enforcer.skip>true</enforcer.skip> in a module's own <properties> turns off "
                        + "every enforcer execution the root pom binds there, the dialect-confinement "
                        + "rule included, without naming this rule or MODULES_EXEMPT_FROM_THE_DIALECT_"
                        + "CONFINEMENT anywhere - the scan on the execution id alone cannot see this "
                        + "shape at all")
                .isEmpty();
    }

    @Test
    void theOverrideScanDetectsEnforcerSkipInAThirdModulesOwnProperties() {
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-core", """
                <project>
                  <properties>
                    <enforcer.skip>true</enforcer.skip>
                  </properties>
                </project>
                """);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        assertThat(modulesNamingEnforcerSkipInOwnProperties(poms))
                .as("this is the shape noModuleOtherThanTheTwoNamedExemptOnesSetsEnforcerSkipInItsOwn"
                        + "Properties has to fail on, reached here without editing a real module's pom")
                .containsExactly("aether-connex-core");
    }

    @Test
    void theOverrideScanDetectsEnforcerSkipHiddenBehindAStrayCdataClosingTagInAThirdModulesOwnProperties() {
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-core", """
                <project>
                  <properties>
                    <some.note><![CDATA[see </properties> in the schema]]></some.note>
                    <enforcer.skip>true</enforcer.skip>
                  </properties>
                </project>
                """);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        assertThat(modulesNamingEnforcerSkipInOwnProperties(poms))
                .as("PROPERTIES_BLOCK's own non-greedy regex stops at the first literal "
                        + "\"</properties>\" it sees, including one written as ordinary CDATA text "
                        + "with no XML meaning at all, so <enforcer.skip> written after it lands in "
                        + "no captured block whatsoever - this is noModuleOtherThanTheTwoNamed"
                        + "ExemptOnesSetsEnforcerSkipInItsOwnProperties's own reader, exercised here "
                        + "against a synthetic module pom rather than a real one")
                .containsExactly("aether-connex-core");
    }

    @Test
    void noModuleOtherThanTheTwoNamedExemptOnesCarriesAPluginLevelEnforcerSkipInItsOwnPom()
            throws IOException {
        final Map<String, String> poms = modulePoms(RepositoryRoot.path());
        assertThat(poms).as("must have found the poms of the repository's own modules")
                .hasSizeGreaterThanOrEqualTo(10);

        assertThat(modulesCarryingAPluginLevelEnforcerSkip(poms))
                .as("a module-level maven-enforcer-plugin entry carrying <skip>true</skip> - with or "
                        + "without any <executions> of its own, and whether it is the pom's first "
                        + "such entry or a second one written beside it or inside a <profile> - "
                        + "disables every enforcer execution the root pom binds there, the "
                        + "dialect-confinement rule included, and does so without naming this rule "
                        + "anywhere the id-based scan reads")
                .isEmpty();
    }

    @Test
    void theOverrideScanDetectsAPluginLevelSkipInAThirdModulesOwnPom() {
        final Map<String, String> poms = new LinkedHashMap<>();
        poms.put("aether-connex-core", """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <configuration><skip>true</skip></configuration>
                    </plugin>
                  </plugins></build>
                </project>
                """);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        assertThat(modulesCarryingAPluginLevelEnforcerSkip(poms))
                .as("this is the shape noModuleOtherThanTheTwoNamedExemptOnesCarriesAPluginLevel"
                        + "EnforcerSkipInItsOwnPom has to fail on: a module-level skip with no "
                        + "<executions> at all must still be seen, reached here without editing a "
                        + "real module's pom")
                .containsExactly("aether-connex-core");
    }

    @Test
    void theOverrideScanDetectsAPluginLevelSkipInAModulesSecondEnforcerDeclaration() {
        final Map<String, String> poms = new LinkedHashMap<>();
        // Two sibling <plugin> elements for the same coordinates. Maven does not reject this: it
        // warns that the declaration is not unique, merges the second into the first, keeps the
        // first's executions and pushes the second's <skip> down into them, and builds green with
        // every rule those executions carry turned off.
        poms.put("aether-connex-core", """
                <project>
                  <build><plugins>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <executions>
                        <execution>
                          <id>enforce-build-environment</id>
                          <phase>validate</phase>
                        </execution>
                      </executions>
                    </plugin>
                    <plugin>
                      <groupId>org.apache.maven.plugins</groupId>
                      <artifactId>maven-enforcer-plugin</artifactId>
                      <configuration><skip>true</skip></configuration>
                    </plugin>
                  </plugins></build>
                </project>
                """);
        poms.put("aether-connex-api", "<project>\n</project>\n");

        assertThat(modulesCarryingAPluginLevelEnforcerSkip(poms))
                .as("this is the shape noModuleOtherThanTheTwoNamedExemptOnesCarriesAPluginLevel"
                        + "EnforcerSkipInItsOwnPom has to fail on, and the declaration the scan used "
                        + "to stop at - the first one - carries no <skip> at all; reached here "
                        + "without editing a real module's pom")
                .containsExactly("aether-connex-core");
    }

    @Test
    void noSourceFileClosesOneDocCommentAndOpensAnotherWithNothingBetweenThem() throws IOException {
        final Path root = RepositoryRoot.path();
        // Exempt for the same reason this class is exempt from its own forbidden-word check: the
        // test below has to spell out the shape to prove the pattern sees it.
        final Path self = selfPath(root);
        final List<Path> scanned = new ArrayList<>();
        final List<Path> offending = new ArrayList<>();
        forEachJavaSource(root, file -> {
            if (file.equals(self)) {
                return;
            }
            scanned.add(file);
            if (CONSECUTIVE_DOC_COMMENTS.matcher(readFile(file)).find()) {
                offending.add(file);
            }
        });

        assertThat(scanned).as("must have found the repository's own Java sources").isNotEmpty();
        assertThat(offending)
                .as("javadoc binds a doc comment to the declaration that follows it, so two in a "
                        + "row means the first one documents nothing and whatever it described is "
                        + "now undocumented; a member inserted between a comment and its own "
                        + "declaration is how that happens and it compiles cleanly")
                .isEmpty();
    }

    @Test
    void theConsecutiveDocCommentScanSeesAMemberInsertedBetweenACommentAndItsDeclaration() {
        final String orphaned = """
                /**
                 * The order registrations are published in.
                 */
                /**
                 * The largest id a registration may carry.
                 */
                private static final int MAX_PACKET_ID = 2_097_151;

                private static final Comparator<Registration> CANONICAL_ORDER = null;
                """;
        final String repaired = """
                /**
                 * The order registrations are published in.
                 */
                private static final Comparator<Registration> CANONICAL_ORDER = null;

                /**
                 * The largest id a registration may carry.
                 */
                private static final int MAX_PACKET_ID = 2_097_151;
                """;

        assertThat(CONSECUTIVE_DOC_COMMENTS.matcher(orphaned).find()).isTrue();
        assertThat(CONSECUTIVE_DOC_COMMENTS.matcher(repaired).find()).isFalse();
    }

    /**
     * A {@code @FuzzTest} method is renamed by an IDE refactoring the way any other method is: the
     * identifier changes and nothing that lives outside the source tree follows it. Jazzer resolves
     * a method's committed corpus by a directory named after that identifier, so the rename above
     * silently orphans every reproducer that used to be found - the CI fuzz workflow's own discovery
     * step stops seeing the old name, and nothing else in the build reads the directory at all. This
     * check is the only thing that reads both sides and complains when they disagree, which is also
     * what makes deleting the whole {@code src/test/resources} tree (finding 7) and adding a second
     * {@code @FuzzTest} class nowhere wired into {@code fuzz.yml} (finding 5) visible: both leave a
     * {@code @FuzzTest} method with no matching directory, exactly like a rename does.
     */
    @Test
    void everyFuzzTestMethodHasACommittedInputDirectoryAndEveryDirectoryNamesOne() throws IOException {
        final Path root = RepositoryRoot.path();
        // Exempt for the same reason this class is exempt from its own forbidden-word check: the
        // tests below spell the annotation and a method name in a text block to prove the pattern
        // sees them, and that text block is not the class's own fuzz target.
        final Path self = selfPath(root);
        final Map<Path, Set<String>> expectedByInputsDirectory = new LinkedHashMap<>();
        forEachJavaSource(root, file -> {
            if (file.equals(self)) {
                return;
            }
            final String content = stripComments(readFile(file));
            if (!content.contains("@FuzzTest")) {
                return;
            }
            final Set<String> methods = fuzzTestMethodNames(content);
            if (methods.isEmpty()) {
                return;
            }
            final Path inputsDirectory = resourceInputsDirectoryFor(root, file);
            if (inputsDirectory != null) {
                expectedByInputsDirectory.merge(inputsDirectory, methods, (existing, added) -> {
                    existing.addAll(added);
                    return existing;
                });
            }
        });
        assertThat(expectedByInputsDirectory)
                .as("must have found at least one @FuzzTest method in the repository")
                .isNotEmpty();

        final Map<Path, Set<String>> actualByInputsDirectory = new LinkedHashMap<>();
        for (final String module : readRootModuleNames(root)) {
            final Path resources = root.resolve(module).resolve("src/test/resources");
            if (!Files.isDirectory(resources)) {
                continue;
            }
            try (Stream<Path> directories = Files.walk(resources)) {
                directories
                        .filter(Files::isDirectory)
                        .filter(dir -> dir.getFileName().toString().endsWith("Inputs"))
                        .forEach(dir -> {
                            try (Stream<Path> children = Files.list(dir)) {
                                actualByInputsDirectory.put(dir.toAbsolutePath().normalize(),
                                        children.filter(Files::isDirectory)
                                                .map(child -> child.getFileName().toString())
                                                .collect(Collectors.toCollection(TreeSet::new)));
                            } catch (final IOException e) {
                                throw new UncheckedIOException("Failed to list " + dir, e);
                            }
                        });
            }
        }

        final Set<Path> allDirectories = new TreeSet<>();
        allDirectories.addAll(expectedByInputsDirectory.keySet());
        allDirectories.addAll(actualByInputsDirectory.keySet());

        final List<String> mismatches = new ArrayList<>();
        for (final Path directory : allDirectories) {
            final Set<String> expected = expectedByInputsDirectory.getOrDefault(directory, Set.of());
            final Set<String> actual = actualByInputsDirectory.getOrDefault(directory, Set.of());
            final Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(actual);
            final Set<String> orphaned = new TreeSet<>(actual);
            orphaned.removeAll(expected);
            if (!missing.isEmpty() || !orphaned.isEmpty()) {
                mismatches.add(root.relativize(directory) + ": missing " + missing + ", orphaned " + orphaned);
            }
        }

        assertThat(mismatches)
                .as("a @FuzzTest method with no directory has no committed corpus, and a directory "
                        + "with no @FuzzTest method is a reproducer nothing replays - both are what a "
                        + "rename that touches only the Java identifier produces")
                .isEmpty();
    }

    @Test
    void theFuzzTestMethodPatternSeesArgumentsOnTheAnnotationAndAFurtherAnnotationBeforeTheMethod() {
        final String multiLineArguments = """
                @FuzzTest(maxDuration = "30m")
                void fuzzesTheDecoder(final byte @NotNull [] data) {
                """;
        final String interveningAnnotation = """
                @FuzzTest
                @Tag("slow")
                void fuzzesTheDecoder(final byte @NotNull [] data) {
                """;

        assertThat(fuzzTestMethodNames(multiLineArguments)).containsExactly("fuzzesTheDecoder");
        assertThat(fuzzTestMethodNames(interveningAnnotation)).containsExactly("fuzzesTheDecoder");
    }

    @Test
    void theFuzzTestMethodPatternIgnoresAMentionInsideAComment() {
        final String commentedOut = """
                // @FuzzTest
                // void aDisabledFuzzTarget(final byte @NotNull [] data) {
                // }

                /**
                 * Mentions {@code @FuzzTest} without being one.
                 */
                void notAFuzzTarget(final byte @NotNull [] data) {
                }
                """;

        assertThat(fuzzTestMethodNames(stripComments(commentedOut))).isEmpty();
    }

    @Test
    void everyFileInTheTreeResolvesToTheLineEndingPolicyTheRepositoryDeclares() throws IOException {
        final Path root = RepositoryRoot.path();
        assertGitattributesExists(root);

        final List<String> scanned = gitLsFiles(root);
        assertThat(scanned)
                .as("must have found this checkout's own tracked files through 'git ls-files', or "
                        + "this check reports every file covered having looked at none - a floor "
                        + "well above what a hand-supplied list of paths in this test could reach on "
                        + "its own, since that was previously enough to satisfy a non-empty check "
                        + "that had walked nothing")
                .hasSizeGreaterThan(TRACKED_FILE_COUNT_FLOOR);

        final Map<String, Map<String, String>> resolved =
                gitCheckAttr(root, List.of(TEXT_ATTRIBUTE, EOL_ATTRIBUTE), scanned);
        final List<String> undeclared = new ArrayList<>();
        for (final String path : scanned) {
            final Map<String, String> attributes = resolved.get(path);
            final String text = attributes.get(TEXT_ATTRIBUTE);
            final String eol = attributes.get(EOL_ATTRIBUTE);
            if (ATTRIBUTE_UNSET.equals(text)) {
                continue;
            }
            if (!LINE_FEED_ENDINGS.equals(eol) || !("auto".equals(text) || ATTRIBUTE_SET.equals(text))) {
                undeclared.add(path + " resolves to text=" + text + " eol=" + eol);
            }
        }

        assertThat(undeclared)
                .as("a file that resolves to neither a line-feed declaration nor an exemption is left "
                        + "to whatever core.autocrlf and core.eol are set to on the machine that "
                        + "checked it out, which is the configuration this file exists to stop "
                        + "mattering - resolved through 'git check-attr', the same mechanism a real "
                        + "checkout uses, not a re-implementation of it")
                .isEmpty();
    }

    @Test
    void everyFileComparedByteForByteIsExemptFromConversionAndEveryExemptionCoversOne() throws IOException {
        final Path root = RepositoryRoot.path();
        assertGitattributesExists(root);

        final Set<String> goldens = goldenTextPaths(root);
        final Set<String> corpus = fuzzingCorpusPaths(root);
        assertThat(goldens)
                .as("must have found the committed golden text a generator's output is compared "
                        + "against, or this check reports every golden protected having looked at none")
                .isNotEmpty();
        assertThat(corpus)
                .as("must have found a corpus path behind a @FuzzTest method, or this check reports "
                        + "every reproducer protected having looked at none")
                .isNotEmpty();

        final Set<String> byteForByte = new TreeSet<>(goldens);
        byteForByte.addAll(corpus);

        final Map<String, Map<String, String>> resolvedByteForByte =
                gitCheckAttr(root, List.of(TEXT_ATTRIBUTE), byteForByte);
        final List<String> converted = byteForByte.stream()
                .filter(path -> !ATTRIBUTE_UNSET.equals(resolvedByteForByte.get(path).get(TEXT_ATTRIBUTE)))
                .toList();
        assertThat(converted)
                .as("each of these is compared byte for byte - a golden against what the generator "
                        + "renders, a reproducer against the crash it replays - so a checkout that "
                        + "rewrites one line ending in it fails a comparison for a reason that has "
                        + "nothing to do with what the comparison is about - resolved through "
                        + "'git check-attr', not a hand-written pattern reader")
                .isEmpty();

        // The reverse direction: every tracked file 'git check-attr' resolves as exempt from
        // conversion (text unset) has to be accounted for by a golden or a corpus path this check
        // derived from source. A pattern reaching further than intended - or a typo that still
        // happens to match something unrelated - shows up here as a file that is unexpectedly
        // exempt, which is the only way an over-broad or misdirected rule below is distinguishable
        // from one that covers exactly what it should.
        final List<String> scanned = gitLsFiles(root);
        final Map<String, Map<String, String>> resolvedTracked =
                gitCheckAttr(root, List.of(TEXT_ATTRIBUTE), scanned);
        final List<String> exemptButUnexpected = scanned.stream()
                .filter(path -> ATTRIBUTE_UNSET.equals(resolvedTracked.get(path).get(TEXT_ATTRIBUTE)))
                .filter(path -> !byteForByte.contains(path))
                .toList();
        assertThat(exemptButUnexpected)
                .as("a tracked file exempted from line-ending conversion that is neither a golden nor "
                        + "a corpus path this check derived protects something nobody asked for, which "
                        + "is what a pattern reaching further than intended looks like from here")
                .isEmpty();
    }

    private static void assertGitattributesExists(final Path root) {
        final Path attributesFile = root.resolve(GIT_ATTRIBUTES_FILE);
        assertThat(attributesFile)
                .as("a checkout with core.autocrlf=true - the Windows default - rewrites the line "
                        + "endings of every text file it writes unless the repository says "
                        + "otherwise, and " + GIT_ATTRIBUTES_FILE + " is where this repository "
                        + "declares that policy; Git also honors one committed in any subdirectory, "
                        + "which is why every check below asks 'git check-attr' rather than reading "
                        + "only this file")
                .isRegularFile();
    }

    @Test
    void aGitattributesInASubdirectoryOverridesTheOneAtTheRootForFilesBeneathIt(final @TempDir Path repository)
            throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "* text=auto eol=lf\n");
        final Path nested = repository.resolve("sub");
        Files.createDirectories(nested.resolve("x"));
        writeFile(nested.resolve(GIT_ATTRIBUTES_FILE), "*.java.txt text eol=crlf\n");
        writeFile(nested.resolve("x/Nested.java.txt"), "content\n");

        final Map<String, Map<String, String>> resolved = gitCheckAttr(repository,
                List.of(TEXT_ATTRIBUTE, EOL_ATTRIBUTE), List.of("sub/x/Nested.java.txt"));

        assertThat(resolved.get("sub/x/Nested.java.txt"))
                .as("the .gitattributes committed under sub/ covers this file and the root's does not, "
                        + "so the deeper rule - not the root's - is what a checkout actually applies")
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_SET)
                .containsEntry(EOL_ATTRIBUTE, "crlf");
    }

    @Test
    void aLeadingSlashAnchorsAPatternToItsGitattributesDirectoryRatherThanMatchingEveryDepth(
            final @TempDir Path repository) throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "* text=auto eol=lf\n/pom.xml -text\n");
        Files.createDirectories(repository.resolve("nested"));
        writeFile(repository.resolve("pom.xml"), "content\n");
        writeFile(repository.resolve("nested/pom.xml"), "content\n");

        final Map<String, Map<String, String>> resolved =
                gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE), List.of("pom.xml", "nested/pom.xml"));

        assertThat(resolved.get("pom.xml"))
                .as("/pom.xml is anchored to the .gitattributes directory, so the root pom.xml is exempt")
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET);
        assertThat(resolved.get("nested/pom.xml"))
                .as("a leading slash does not gain a **/ alternative - Git does not treat /pom.xml as "
                        + "matching a pom.xml at every depth, only the one beside the declaration")
                .containsEntry(TEXT_ATTRIBUTE, "auto");
    }

    @Test
    void aBracketClassGitAcceptsLiterallyDoesNotFailTheCheck(final @TempDir Path repository) throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "* text=auto eol=lf\n[0-9 -text\n");
        writeFile(repository.resolve("anything.txt"), "content\n");

        final Map<String, Map<String, String>> resolved =
                gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE), List.of("anything.txt"));

        assertThat(resolved.get("anything.txt"))
                .as("Git's wildmatch treats an unbalanced bracket as a literal rather than raising a "
                        + "pattern-syntax error, and this pattern matches nothing that exists here, so "
                        + "the file falls through to the default rule instead of the check crashing")
                .containsEntry(TEXT_ATTRIBUTE, "auto");
    }

    @Test
    void aBraceGroupIsMatchedLiterallyRatherThanExpanded(final @TempDir Path repository) throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "* text=auto eol=lf\n{a,b}.txt -text\n");
        writeFile(repository.resolve("{a,b}.txt"), "content\n");
        writeFile(repository.resolve("a.txt"), "content\n");

        final Map<String, Map<String, String>> resolved = gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE),
                List.of("{a,b}.txt", "a.txt"));

        assertThat(resolved.get("{a,b}.txt"))
                .as("Git's wildmatch has no brace-group syntax, so {a,b}.txt matches only a file "
                        + "literally named that")
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET);
        assertThat(resolved.get("a.txt"))
                .as("a.txt is not what {a,b}.txt matches once braces are not expanded")
                .containsEntry(TEXT_ATTRIBUTE, "auto");
    }

    @Test
    void aQuotedPatternIsCUnquotedBeforeMatching(final @TempDir Path repository) throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "* text=auto eol=lf\n\"foo bar.txt\" -text\n");
        writeFile(repository.resolve("foo bar.txt"), "content\n");

        final Map<String, Map<String, String>> resolved =
                gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE), List.of("foo bar.txt"));

        assertThat(resolved.get("foo bar.txt"))
                .as("Git C-unquotes a leading-quote pattern before matching, so the quotes are not "
                        + "part of the file name the pattern names")
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET);
    }

    @Test
    void theDeepestDeclarationDecidesAndBinaryUnsetsTextDiffAndMerge(final @TempDir Path repository)
            throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), """
                * text=auto eol=lf
                *.java.txt -text
                **/*Inputs/** binary
                """);
        Files.createDirectories(repository.resolve("a/src/test/resources/p/BufferFuzzTestInputs/m"));
        Files.createDirectories(repository.resolve("aether-connex-api"));
        writeFile(repository.resolve("aether-connex-api/pom.xml"), "content\n");
        writeFile(repository.resolve("a/src/test/resources/p/ScalarsCodec.java.txt"), "content\n");
        writeFile(repository.resolve("a/src/test/resources/p/BufferFuzzTestInputs/m/crash-01"), "content\n");

        final Map<String, Map<String, String>> resolved = gitCheckAttr(repository,
                List.of(TEXT_ATTRIBUTE, EOL_ATTRIBUTE, "diff", "merge"),
                List.of("aether-connex-api/pom.xml", "a/src/test/resources/p/ScalarsCodec.java.txt",
                        "a/src/test/resources/p/BufferFuzzTestInputs/m/crash-01"));

        assertThat(resolved.get("aether-connex-api/pom.xml"))
                .containsEntry(TEXT_ATTRIBUTE, "auto")
                .containsEntry(EOL_ATTRIBUTE, LINE_FEED_ENDINGS);
        assertThat(resolved.get("a/src/test/resources/p/ScalarsCodec.java.txt"))
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET)
                .containsEntry(EOL_ATTRIBUTE, LINE_FEED_ENDINGS);
        assertThat(resolved.get("a/src/test/resources/p/BufferFuzzTestInputs/m/crash-01"))
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET)
                .containsEntry("diff", ATTRIBUTE_UNSET)
                .containsEntry("merge", ATTRIBUTE_UNSET);
    }

    @Test
    void aDeclarationCarryingNoSlashMatchesAFileOfThatNameAtEveryDepth(final @TempDir Path repository)
            throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "*.java.txt -text\n");
        Files.createDirectories(repository.resolve("a/b/c"));
        writeFile(repository.resolve("ScalarsCodec.java.txt"), "content\n");
        writeFile(repository.resolve("a/b/c/ScalarsCodec.java.txt"), "content\n");
        writeFile(repository.resolve("a/b/c/ScalarsCodec.java"), "content\n");

        final Map<String, Map<String, String>> resolved = gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE),
                List.of("ScalarsCodec.java.txt", "a/b/c/ScalarsCodec.java.txt", "a/b/c/ScalarsCodec.java"));

        assertThat(resolved.get("ScalarsCodec.java.txt")).containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET);
        assertThat(resolved.get("a/b/c/ScalarsCodec.java.txt")).containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET);
        assertThat(resolved.get("a/b/c/ScalarsCodec.java"))
                .as("no rule names this file, so it resolves unspecified rather than as though the "
                        + "*.java.txt rule above had matched it")
                .containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSPECIFIED);
    }

    // Git answers while it still reads, so a question and an answer that each outgrow the pipe between
    // the two processes end in both sides waiting for the other. A pipe holds about 4 KiB on Windows,
    // where this repository's own files are enough, and 64 KiB on Linux.
    @Test
    void aQuestionLargerThanAPipeHoldsIsStillAnswered(final @TempDir Path repository) throws IOException {
        initGitRepository(repository);
        writeFile(repository.resolve(GIT_ATTRIBUTES_FILE), "*.txt -text\n");
        final List<String> paths = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            paths.add("a/directory/with/a/name/of/some/length/file-" + i + ".txt");
        }

        final Map<String, Map<String, String>> resolved = gitCheckAttr(repository, List.of(TEXT_ATTRIBUTE), paths);

        assertThat(resolved).hasSize(paths.size());
        assertThat(resolved.values())
                .allSatisfy(attributes -> assertThat(attributes).containsEntry(TEXT_ATTRIBUTE, ATTRIBUTE_UNSET));
    }

    private static void initGitRepository(final Path directory) throws IOException {
        runGit(directory, "init", "-q");
    }

    private static void writeFile(final Path file, final String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static void runGit(final Path directory, final String... arguments) throws IOException {
        final List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile());
        final Process process;
        try {
            process = builder.start();
        } catch (final IOException e) {
            throw new UncheckedIOException(gitRequirementMessage(directory), e);
        }
        final String errorOutput;
        try {
            errorOutput = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.getInputStream().close();
        }
        final int exit = awaitGit(process);
        if (exit != 0) {
            throw new IllegalStateException("'git " + String.join(" ", arguments) + "' exited " + exit
                    + " in " + directory + ": " + errorOutput);
        }
    }

    private static String gitRequirementMessage(final Path root) {
        return "Could not run 'git' in " + root + "; this check asks git itself how a checkout "
                + "resolves .gitattributes rather than re-implementing its pattern matching, which "
                + "means it requires git on PATH inside a checkout of this repository - something the "
                + "rest of this build already assumes, since " + RepositoryRoot.class.getSimpleName()
                + " requires a source tree above the working directory in the first place";
    }

    private static int awaitGit(final Process process) {
        try {
            return process.waitFor();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for git", e);
        }
    }

    // 'git ls-files' rather than walking each module's declared <modules> list by hand: the previous
    // walk only ever looked under a module's src/, so every tracked file outside a module's source
    // tree - the build configuration directory, the workflow directory, the root documentation and
    // license files, .gitignore, every shell script - was never scanned, and a non-empty guard over
    // that list was satisfied by the pom.xml paths this file supplies itself even when the walk found
    // nothing on disk. 'git ls-files' answers "what does this checkout actually track" directly, so
    // the scanned set can no longer come from literals this test wrote rather than from the tree.
    private static List<String> gitLsFiles(final Path root) {
        final List<String> command = List.of("git", "ls-files", "-z");
        final ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile());
        final Process process;
        try {
            process = builder.start();
        } catch (final IOException e) {
            throw new UncheckedIOException(gitRequirementMessage(root), e);
        }
        try {
            process.getOutputStream().close();
            final byte[] output = process.getInputStream().readAllBytes();
            final String errorOutput = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            final int exit = awaitGit(process);
            if (exit != 0) {
                throw new IllegalStateException("'git ls-files' exited " + exit + " in " + root + ": "
                        + errorOutput);
            }
            final String decoded = new String(output, StandardCharsets.UTF_8);
            return decoded.isEmpty() ? List.of() : List.of(decoded.split("\0"));
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read 'git ls-files' output", e);
        }
    }

    // The oracle for what a checkout does with a path is git itself, not a hand-written glob reader.
    // A correctness review found the previous reader missing a .gitattributes committed below the
    // root, mis-anchoring a leading-slash pattern into matching every depth, expanding a brace group
    // Git does not, raising a PatternSyntaxException on a bracket class Git accepts literally, and
    // ignoring a quoted pattern Git un-quotes before matching - five ways to disagree with the
    // checkout this class exists to protect, each one silent because the check reported success
    // regardless. This repository already requires a git checkout to build - RepositoryRoot walks
    // upward looking for the aggregator pom, which only exists in one - so requiring git on PATH
    // inside that checkout is not a new environment assumption; a check about .gitattributes that
    // cannot ask git how it resolves .gitattributes is not testing the thing it claims to.
    private static Map<String, Map<String, String>> gitCheckAttr(final Path root, final List<String> attributes,
                                                                   final Collection<String> paths) {
        if (paths.isEmpty()) {
            return Map.of();
        }
        final List<String> command = new ArrayList<>();
        command.add("git");
        command.add("check-attr");
        command.add("--stdin");
        command.add("-z");
        command.addAll(attributes);
        command.add("--");
        final Path question;
        try {
            question = Files.createTempFile("check-attr", ".paths");
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to create the file 'git check-attr' reads the paths from", e);
        }
        try {
            // Read from a file rather than written through a pipe: git answers while it still reads.
            writeFile(question, String.join("\0", paths) + "\0");
            final ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile())
                    .redirectInput(question.toFile());
            final Process process;
            try {
                process = builder.start();
            } catch (final IOException e) {
                throw new UncheckedIOException(gitRequirementMessage(root), e);
            }
            final byte[] output = process.getInputStream().readAllBytes();
            final String errorOutput = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            final int exit = awaitGit(process);
            if (exit != 0) {
                throw new IllegalStateException("'git check-attr' exited " + exit + " in " + root + ": "
                        + errorOutput);
            }
            return parseCheckAttrOutput(new String(output, StandardCharsets.UTF_8), paths);
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to talk to 'git check-attr'", e);
        } finally {
            try {
                Files.deleteIfExists(question);
            } catch (final IOException e) {
                throw new UncheckedIOException("Failed to delete " + question, e);
            }
        }
    }

    // check-attr -z writes three NUL-terminated fields per (path, attribute) pair, in the order both
    // were given: the path, the attribute name, and its resolved value ("set", "unset",
    // "unspecified", or the literal string an attribute was assigned, e.g. eol=lf). Every path
    // queried is pre-populated with an empty map first, so a path git said nothing at all about -
    // which does not happen in practice, since every query returns a triple per attribute requested -
    // still resolves to unspecified rather than a null map entry.
    private static Map<String, Map<String, String>> parseCheckAttrOutput(final String output,
                                                                           final Collection<String> paths) {
        final Map<String, Map<String, String>> resolved = new LinkedHashMap<>();
        for (final String path : paths) {
            resolved.put(path, new LinkedHashMap<>());
        }
        final String[] fields = output.isEmpty() ? new String[0] : output.split("\0");
        for (int i = 0; i + 3 <= fields.length; i += 3) {
            resolved.computeIfAbsent(fields[i], key -> new LinkedHashMap<>()).put(fields[i + 1], fields[i + 2]);
        }
        return resolved;
    }

    private static Set<String> goldenTextPaths(final Path root) throws IOException {
        final Set<String> goldens = new TreeSet<>();
        for (final String module : readRootModuleNames(root)) {
            final Path resources = root.resolve(module).resolve("src/test/resources");
            if (!Files.isDirectory(resources)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(resources)) {
                files.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(GOLDEN_TEXT_SUFFIX))
                        .map(file -> relativePath(root, file))
                        .forEach(goldens::add);
            }
        }
        return goldens;
    }

    private static Set<String> fuzzingCorpusPaths(final Path root) throws IOException {
        final Path self = selfPath(root);
        final Set<String> corpus = new TreeSet<>();
        forEachJavaSource(root, file -> {
            if (file.equals(self)) {
                return;
            }
            final String content = stripComments(readFile(file));
            if (!content.contains("@FuzzTest")) {
                return;
            }
            final Path inputsDirectory = resourceInputsDirectoryFor(root, file);
            if (inputsDirectory == null) {
                return;
            }
            // A reproducer placed directly in <Class>Inputs/ - not inside a method subdirectory - is
            // not ignored for that; it is seeded into every method of the class (see this module's own
            // BufferFuzzTestInputs/README.md). The placeholder and the walk below both cover the class
            // directory itself, not only the method subdirectories under it, or a pattern narrowed to
            // require one more path segment than the class directory would leave that location
            // unprotected while every derived check here stayed green.
            corpus.add(relativePath(root, inputsDirectory.resolve(REPRODUCER_YET_TO_ARRIVE)));
            for (final String method : fuzzTestMethodNames(content)) {
                corpus.add(relativePath(root, inputsDirectory.resolve(method).resolve(REPRODUCER_YET_TO_ARRIVE)));
            }
            if (!Files.isDirectory(inputsDirectory)) {
                return;
            }
            try (Stream<Path> committed = Files.walk(inputsDirectory)) {
                committed.filter(Files::isRegularFile)
                        .map(entry -> relativePath(root, entry))
                        .forEach(corpus::add);
            } catch (final IOException e) {
                throw new UncheckedIOException("Failed to list " + inputsDirectory, e);
            }
        });
        return corpus;
    }

    private static String relativePath(final Path root, final Path file) {
        return root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private static Set<String> fuzzTestMethodNames(final String content) {
        final Set<String> methods = new TreeSet<>();
        final Matcher matcher = FUZZ_TEST_METHOD.matcher(content);
        while (matcher.find()) {
            methods.add(matcher.group(1));
        }
        return methods;
    }

    private static String stripComments(final String content) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(content).replaceAll("")).replaceAll("");
    }

    /**
     * The directory a {@code @FuzzTest} class's corpus is expected under, following the one
     * convention this repository uses: {@code <module>/src/test/resources/<package>/<Class>Inputs}
     * beside {@code <module>/src/test/java/<package>/<Class>.java}. Returns {@code null} for a Java
     * file that is not itself under a {@code src/test/java} tree.
     */
    private static Path resourceInputsDirectoryFor(final Path root, final Path javaFile) {
        final String relative = root.relativize(javaFile).toString().replace('\\', '/');
        final String marker = "/src/test/java/";
        final int markerIndex = relative.indexOf(marker);
        if (markerIndex < 0) {
            return null;
        }
        final String modulePart = relative.substring(0, markerIndex);
        final String afterMarker = relative.substring(markerIndex + marker.length());
        final String withoutExtension = afterMarker.substring(0, afterMarker.length() - ".java".length());
        final int lastSlash = withoutExtension.lastIndexOf('/');
        final String packageDirectory = lastSlash >= 0 ? withoutExtension.substring(0, lastSlash) : "";
        final String className = lastSlash >= 0 ? withoutExtension.substring(lastSlash + 1) : withoutExtension;
        return root.resolve(modulePart)
                .resolve("src/test/resources")
                .resolve(packageDirectory)
                .resolve(className + "Inputs")
                .toAbsolutePath()
                .normalize();
    }

    private static @NotNull Path rootPom() {
        return RepositoryRoot.path().resolve("pom.xml");
    }

    private static @NotNull Path apiPom() {
        return RepositoryRoot.path().resolve("aether-connex-api/pom.xml");
    }

    private static @NotNull String rootDialectConfinementExecution() {
        final String executionBlock = dialectConfinementExecutionIn(readFile(rootPom()));
        assertThat(executionBlock)
                .as("the root pom.xml must still carry the " + DIALECT_CONFINEMENT_EXECUTION_ID
                        + " execution for this check to read at all")
                .isNotNull();
        return executionBlock;
    }

    // Comments are stripped before this or any other pattern in this class ever sees the text: a
    // whole <execution> wrapped in <!-- --> is legal XML (the block contains no "--"), and reading
    // it unstripped reports the ban present when it has been commented away, exactly as reading an
    // <exclude> commented out alone reports a rule that bans nothing as still banning something.
    private static @Nullable String dialectConfinementExecutionIn(final @NotNull String pomContent) {
        final Matcher execution = DIALECT_CONFINEMENT_EXECUTION_BLOCK.matcher(stripXmlComments(pomContent));
        return execution.find() ? execution.group() : null;
    }

    private static @NotNull List<String> allDialectConfinementExecutionBlocksIn(final @NotNull String pomContent) {
        return allBlocksMatching(DIALECT_CONFINEMENT_EXECUTION_BLOCK, pomContent);
    }

    private static @NotNull List<String> allApiMigrationBanExecutionBlocksIn(final @NotNull String pomContent) {
        return allBlocksMatching(API_MIGRATION_BAN_EXECUTION_BLOCK, pomContent);
    }

    // The api-ban guard's own read of its execution block, shared between
    // theEnforcerRefusesEveryMigrationArtifactAsADependencyOfTheApiModule (fed the real pom) and
    // theMigrationBanExecutionCountDetectsASecondDeclarationAddedInAProfile (fed a pom carrying a
    // second declaration, expecting this to throw) so that reverting this method back to a single
    // Matcher.find() - the shape it used to be - is caught by the latter: the real pom carries
    // exactly one declaration and cannot itself tell the two readings apart.
    private static @NotNull String onlyApiMigrationBanExecutionBlockIn(final @NotNull String pomContent) {
        final List<String> executionBlocks = allApiMigrationBanExecutionBlocksIn(pomContent);
        assertThat(executionBlocks)
                .as("the rule keeping that edge out is an enforcer execution in this module's own "
                        + "pom, declared exactly once; a second declaration - most plausibly inside "
                        + "a <profile> - lets Maven's own merge-by-id take whichever copy an active "
                        + "profile prefers, so the goal, the phase, the excludes and the <fail> read "
                        + "off the first declaration are not what runs at build time")
                .hasSize(1);
        return executionBlocks.get(0);
    }

    // Shared the same way onlyApiMigrationBanExecutionBlockIn is: called with the real api pom by
    // theEnforcerRefusesEveryMigrationArtifactAsADependencyOfTheApiModule and with a mutated copy,
    // expected to throw, by theMigrationBanPluginReadDetectsASkipInASecondEnforcerDeclarationAdded
    // InAProfile.
    private static void assertApiPomHasNoPluginLevelEnforcerSkip(final @NotNull String pomContent) {
        assertThat(boundEnforcerPluginDeclarationPathsIn(pomContent))
                .as("aether-connex-api/pom.xml must still carry a maven-enforcer-plugin declaration "
                        + "bound at " + ENFORCER_PLUGIN_BINDING_PATH + " itself for this check to "
                        + "read at all - not merely at some path that is not <pluginManagement>, "
                        + "which a <profile> with no <activation> also satisfies while never binding "
                        + "anything a plain \"mvn verify\" runs. The same distinction "
                        + "theEnforcerPluginIsDeclaredUnderBuildPluginsRatherThanUnderPluginManagement "
                        + "draws for the root pom, and for the same reason: a rule the build runs "
                        + "only when a profile is active is not the gate everything else stands on")
                .contains(ENFORCER_PLUGIN_BINDING_PATH);
        assertThat(carriesAPluginLevelEnforcerSkip(pomContent))
                .as("<skip>true</skip> in any maven-enforcer-plugin block this pom declares - the "
                        + "one the build reads first, a sibling declaration Maven merges into it "
                        + "with a model-builder warning, or one written inside a <profile>, which "
                        + "Maven merges the same way but with no warning at all - turns off the "
                        + "migration-ban execution along with every other one this plugin runs here")
                .isFalse();
    }

    // Shared the same way the two methods above are: called with the real api pom by
    // theEnforcerRefusesEveryMigrationArtifactAsADependencyOfTheApiModule and with mutated content,
    // expected to throw, by the properties-read fixture tests below it.
    private static void assertApiPomPropertiesDoNotDisableTheEnforcer(final @NotNull String pomContent) {
        assertThat(allPropertiesElementsIn(pomContent))
                .as("aether-connex-api/pom.xml must not name " + ENFORCER_SKIP_PROPERTY + "=true, "
                        + ENFORCER_SKIP_RULES_PROPERTY + " naming bannedDependencies, or "
                        + ENFORCER_FAIL_IF_NO_RULES_PROPERTY + "=false in any <properties> block it "
                        + "declares, the top-level one or one inside a <profile>: the first disables "
                        + "every enforcer execution bound here, including the migration-ban rule, "
                        + "the same hole a plugin-level <skip> opens, and the other two together "
                        + "leave that execution running no rules and failing on nothing. None of the "
                        + "three has a use in this module")
                .noneMatch(RepositoryConventionTest::disablesTheEnforcerThroughAProperty);
    }

    // Shared the same way the three methods above are: called with the real api pom by
    // theEnforcerRefusesEveryMigrationArtifactAsADependencyOfTheApiModule and with mutated content,
    // expected to throw, by theDependenciesReadDetectsAMigrationCoordinateHiddenBehindADependency
    // ManagementBlock and theDependenciesReadDetectsAMigrationCoordinateDeclaredInAProfile.
    // Every <dependencies> block rather than the first, comments stripped: a <dependencyManagement>
    // block written above the module's own dependency list, or a <profile> declaring its own
    // <dependencies> further down, both stand in front of a single first-match read.
    private static void assertApiPomDependenciesNameNoMigrationArtifact(final @NotNull String pomContent) {
        final List<String> dependenciesBlocks = allBlocksMatching(DEPENDENCIES_BLOCK, pomContent);
        assertThat(dependenciesBlocks)
                .as("aether-connex-api/pom.xml must still carry a dependencies block for this check "
                        + "to read at all")
                .isNotEmpty();
        assertThat(dependenciesBlocks)
                .as("migration reads and rewrites what this module defines, so the dependency runs "
                        + "that way and never back; an application that never migrates anything "
                        + "still has to be able to define packet types. Every <dependencies> block "
                        + "this pom declares - not only the first, which a <dependencyManagement> "
                        + "block written above it or a <profile> declaring its own further down can "
                        + "both stand in front of - has to keep this clear")
                .noneMatch(block -> block.contains("aether-connex-migration"));
    }

    // Any of the pom's maven-enforcer-plugin declarations carrying a plugin-level <skip>true</skip>,
    // not only the first one the text offers, and read from the parsed document rather than
    // ENFORCER_PLUGIN_BLOCK's own regex for the same reason theEnforcerPluginInTheRootPomCarriesNo
    // PluginLevelSkip is: that pattern is anchored on <artifactId> and captures nothing written
    // earlier in the same <plugin>, and a plain string compare on its matched text does not resolve
    // an entity the way a parsed element's getTextContent() does. A second <plugin> element for
    // these coordinates is a model-builder warning rather than an error: Maven merges it into the
    // first, keeping the first declaration's executions and pushing the second's <skip> down into
    // them, so the declaration that turns the rules off is routinely not the declaration a
    // first-match read stops at - which enforcerPluginElementsIn does not stop at either.
    private static boolean carriesAPluginLevelEnforcerSkip(final @NotNull String pomContent) {
        return enforcerPluginElementsIn(pomContent).stream()
                .anyMatch(plugin -> anyDescendantElementHasText(plugin, "skip", "true"));
    }

    // The module-wide plugin-level skip scan's own filter, shared with both fixture tests that
    // demonstrate it (a third module's own pom, and a second declaration added beside the first in
    // one module's pom) so that reverting this method back to a single match per pom is caught by
    // them rather than only by a real module pom neither fixture may edit.
    private static @NotNull List<String> modulesCarryingAPluginLevelEnforcerSkip(
            final @NotNull Map<String, String> poms) {
        return poms.entrySet().stream()
                .filter(entry -> !MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT.contains(entry.getKey()))
                .filter(entry -> carriesAPluginLevelEnforcerSkip(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    // Whether one <properties> element names any of the three properties that leave an enforcer
    // rule declared and unenforced, each keyed to the value that actually disables something rather
    // than to the property's bare name: enforcer.failIfNoRules=true is the plugin's own documented
    // default and enforcer.skip=false is the defensive line spelling out that nothing is skipped,
    // and neither turns anything off. Read from the parsed element's own text content rather than a
    // regex over raw text for the same reason carriesAPluginLevelEnforcerSkip is: getTextContent()
    // resolves an entity-encoded value and a CDATA-wrapped one exactly as Maven's own model reader
    // does, and neither an attribute on the tag (xml:space) nor whitespace before its closing
    // bracket changes what tag name or text a parsed element reports.
    private static boolean disablesTheEnforcerThroughAProperty(final @NotNull Element propertiesElement) {
        final String skip = firstChildElementText(propertiesElement, ENFORCER_SKIP_PROPERTY);
        if (skip != null && "true".equalsIgnoreCase(skip)) {
            return true;
        }
        final String skipRules = firstChildElementText(propertiesElement, ENFORCER_SKIP_RULES_PROPERTY);
        if (skipRules != null && skipRules.contains("bannedDependencies")) {
            return true;
        }
        final String failIfNoRules = firstChildElementText(propertiesElement,
                ENFORCER_FAIL_IF_NO_RULES_PROPERTY);
        return failIfNoRules != null && "false".equalsIgnoreCase(failIfNoRules);
    }

    // Whether a <properties> element has a child element named enforcer.skip at all, regardless of
    // its value: the root-pom and module-wide scans below are a coarser backstop than the api-ban
    // guard's own value-based disablesTheEnforcerThroughAProperty, deliberately keyed to the
    // property's bare name rather than to what actually disables something - the same thing
    // block.contains(ENFORCER_SKIP_PROPERTY) checked before this method existed, kept unchanged in
    // meaning and only moved off a regex that a stray CDATA closing tag could defeat.
    private static boolean namesEnforcerSkipProperty(final @NotNull Element propertiesElement) {
        return firstChildElementText(propertiesElement, ENFORCER_SKIP_PROPERTY) != null;
    }

    // The module-wide enforcer.skip-in-properties scan's own filter, shared with both fixture tests
    // that demonstrate it (a third module's own pom, and the same pom with the property hidden
    // behind a stray CDATA closing tag) so that reverting this method back to the regex it replaced
    // is caught by them rather than only by a real module pom neither fixture may edit.
    private static @NotNull List<String> modulesNamingEnforcerSkipInOwnProperties(
            final @NotNull Map<String, String> poms) {
        return poms.entrySet().stream()
                .filter(entry -> !MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT.contains(entry.getKey()))
                .filter(entry -> allPropertiesElementsIn(entry.getValue()).stream()
                        .anyMatch(RepositoryConventionTest::namesEnforcerSkipProperty))
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    private static @NotNull List<String> allBuildEnvironmentExecutionBlocksIn(final @NotNull String pomContent) {
        return allBlocksMatching(ENFORCER_EXECUTION_BLOCK, pomContent);
    }

    // Every occurrence of a block rather than the first: a <profile> at the end of a pom declares
    // its own copy of a plugin or an execution, Maven merges it by id, and the copy that wins at
    // build time is the one a check stopping at the first match never reads.
    private static @NotNull List<String> allBlocksMatching(final @NotNull Pattern pattern,
                                                           final @NotNull String pomContent) {
        final Matcher matcher = pattern.matcher(stripXmlComments(pomContent));
        final List<String> blocks = new ArrayList<>();
        while (matcher.find()) {
            blocks.add(matcher.group());
        }
        return blocks;
    }

    // Which element each maven-enforcer-plugin declaration sits inside, as the ancestry of the
    // plugin element with the document's root first. No pattern in this class can answer this and
    // none can be written to: ENFORCER_PLUGIN_BLOCK stops at the first </plugin> and matches the
    // same text whether the element sits under <build><plugins>, where it is bound to a phase and
    // runs, or under <build><pluginManagement><plugins>, where it is inherited as configuration for
    // a plugin nothing binds. A regular expression cannot count brackets, and which bracket the
    // element sits inside is the whole of the question, so this one reads a parsed document.
    private static @NotNull List<String> enforcerPluginDeclarationPathsIn(final @NotNull String pomContent) {
        final List<String> paths = new ArrayList<>();
        for (final Element plugin : enforcerPluginElementsIn(pomContent)) {
            final List<String> ancestors = new ArrayList<>();
            Node parent = plugin.getParentNode();
            while (parent instanceof Element element) {
                ancestors.add(0, element.getTagName());
                parent = element.getParentNode();
            }
            paths.add(String.join("/", ancestors));
        }
        return paths;
    }

    // Every declaration path this pom actually binds, excluding whatever sits under
    // <pluginManagement>: a <plugin> element there supplies configuration for a coordinate declared
    // elsewhere and binds nothing by itself - this pom's own version pin for its other thirteen
    // plugins is exactly that shape - so a second one appearing there is not the risk
    // theRootPomHasNoSecondEnforcerPluginDeclarationAddedByAProfile exists to catch, which is a
    // second declaration actually bound under <build><plugins> letting Maven's own merge-by-id pick
    // whichever one an active profile prefers.
    private static @NotNull List<String> boundEnforcerPluginDeclarationPathsIn(
            final @NotNull String pomContent) {
        return enforcerPluginDeclarationPathsIn(pomContent).stream()
                .filter(path -> !path.contains("pluginManagement"))
                .collect(Collectors.toList());
    }

    // Every execution id declared by every maven-enforcer-plugin element in the pom, wherever it
    // sits: an execution added inside a profile's own copy of the plugin runs exactly as one added
    // to the plugin the build binds, and this list is what has to name it.
    private static @NotNull List<String> enforcerExecutionIdsIn(final @NotNull String pomContent) {
        final List<String> ids = new ArrayList<>();
        for (final Element plugin : enforcerPluginElementsIn(pomContent)) {
            final NodeList executions = plugin.getElementsByTagName("execution");
            for (int i = 0; i < executions.getLength(); i++) {
                final String id = firstChildElementText((Element) executions.item(i), "id");
                ids.add(id == null ? DEFAULT_EXECUTION_ID : id);
            }
        }
        return ids;
    }

    // A plugin element whose <artifactId> is a property reference (${...}) is treated as a
    // candidate rather than skipped: Maven interpolates ${...} into plugin coordinates before
    // resolving them, so a coordinate spelled this way can still be maven-enforcer-plugin at build
    // time, and this class has no full model build to resolve it with. Treating it as a candidate
    // rather than failing outright costs nothing against a real pom - no plugin in this repository
    // spells its artifactId this way today - and, unlike passing over it silently, it lets a real
    // <skip> hiding behind one be caught by the same DOM-based checks every other candidate is.
    private static @NotNull List<Element> enforcerPluginElementsIn(final @NotNull String pomContent) {
        final NodeList candidates = parsePom(pomContent).getElementsByTagName("plugin");
        final List<Element> plugins = new ArrayList<>();
        for (int i = 0; i < candidates.getLength(); i++) {
            final Element candidate = (Element) candidates.item(i);
            final String artifactId = firstChildElementText(candidate, "artifactId");
            if (MAVEN_ENFORCER_ARTIFACT_ID.equals(artifactId)
                    || (artifactId != null && artifactId.contains("${"))) {
                plugins.add(candidate);
            }
        }
        return plugins;
    }

    private static @Nullable String firstChildElementText(final @NotNull Element parent,
                                                          final @NotNull String childName) {
        final NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child && childName.equals(child.getTagName())) {
                return child.getTextContent().trim();
            }
        }
        return null;
    }

    // Reads every descendant element with this tag name, at any depth under the given element and
    // regardless of what sits before or after it inside <plugin> - Maven's own model reader does
    // not care whether <configuration><skip>true</skip></configuration> is written before or after
    // <artifactId>, and a check keyed to ENFORCER_PLUGIN_BLOCK's own regex (anchored on
    // <artifactId>) would miss anything written earlier in the same element entirely. A comment
    // wrapping any of this is simply not part of the parsed tree, so this needs no strip step of
    // its own either.
    private static boolean anyDescendantElementHasText(final @NotNull Element element,
                                                        final @NotNull String tagName,
                                                        final @NotNull String expectedText) {
        final NodeList found = element.getElementsByTagName(tagName);
        for (int i = 0; i < found.getLength(); i++) {
            if (expectedText.equalsIgnoreCase(found.item(i).getTextContent().trim())) {
                return true;
            }
        }
        return false;
    }

    private static @NotNull Document parsePom(final @NotNull String pomContent) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // Refusing a DOCTYPE keeps this parser from resolving an external entity out of a build
            // file it reads from disk; no pom in this repository declares one.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(pomContent)));
        } catch (final ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalStateException("Failed to parse a pom this check reads", e);
        }
    }

    // Every <properties> element a pom declares, read from the parsed document rather than by
    // regex: PROPERTIES_BLOCK's own non-greedy match ends at the first literal "</properties>" it
    // sees, and a CDATA section - ordinary data to a real XML parser - is as capable of containing
    // that literal text as any other property value is, which stops the regex's capture dead and
    // hides every property written after it. A parsed document has no such notion of a "premature"
    // close: CDATA is not markup to it, only its resolved text content is. This is also what lets
    // disablesTheEnforcerThroughAProperty resolve an entity-encoded or CDATA-wrapped enforcer.skip
    // value the same way Maven's own model reader does.
    private static @NotNull List<Element> allPropertiesElementsIn(final @NotNull String pomContent) {
        final NodeList candidates = parsePom(pomContent).getElementsByTagName("properties");
        final List<Element> elements = new ArrayList<>();
        for (int i = 0; i < candidates.getLength(); i++) {
            elements.add((Element) candidates.item(i));
        }
        return elements;
    }

    private static @NotNull String stripXmlComments(final @NotNull String content) {
        return XML_COMMENT.matcher(content).replaceAll("");
    }

    private static boolean unbindsTheDialectConfinement(final @NotNull String pomContent) {
        final String executionBlock = dialectConfinementExecutionIn(pomContent);
        return executionBlock != null && UNBOUND_PHASE_ELEMENT.matcher(executionBlock).find();
    }

    // Comments stripped for the same reason dialectConfinementExecutionIn strips them: a module
    // wrapping this execution's own override whole in <!-- --> would otherwise still read as
    // present to a single find() over the raw text.
    private static @Nullable String buildEnvironmentExecutionIn(final @NotNull String pomContent) {
        final Matcher execution = ENFORCER_EXECUTION_BLOCK.matcher(stripXmlComments(pomContent));
        return execution.find() ? execution.group() : null;
    }

    private static boolean unbindsTheBuildEnvironmentExecution(final @NotNull String pomContent) {
        final String executionBlock = buildEnvironmentExecutionIn(pomContent);
        return executionBlock != null && UNBOUND_PHASE_ELEMENT.matcher(executionBlock).find();
    }

    // Keyed on the execution actually being present, comments stripped, rather than on the id's raw
    // text appearing anywhere in the pom: a module documenting in a comment why it needs no override
    // - the most plausible place to write that down is the module the boundary is drawn around, not
    // one of the two that cross it - mentions the id without declaring the execution, and must not
    // be reported as a self-exemption.
    private static @NotNull List<String> modulesOverridingTheDialectConfinement(
            final @NotNull Map<String, String> pomsByModule) {
        return pomsByModule.entrySet().stream()
                .filter(pom -> !MODULES_EXEMPT_FROM_THE_DIALECT_CONFINEMENT.contains(pom.getKey()))
                .filter(pom -> dialectConfinementExecutionIn(pom.getValue()) != null)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    private static @NotNull Map<String, String> modulePoms(final @NotNull Path root) throws IOException {
        final Map<String, String> poms = new LinkedHashMap<>();
        for (final String module : readRootModuleNames(root)) {
            final Path pom = root.resolve(module).resolve("pom.xml");
            if (Files.isRegularFile(pom)) {
                poms.put(module, readFile(pom));
            }
        }
        return poms;
    }

    private static boolean skipsJavadoc(final String pomContent) {
        if (pomContent.contains(MAVEN_JAVADOC_SKIP_PROPERTY)) {
            return true;
        }
        final Matcher pluginBlock = JAVADOC_PLUGIN_BLOCK.matcher(pomContent);
        while (pluginBlock.find()) {
            if (PLUGIN_SKIP_ELEMENT.matcher(pluginBlock.group()).find()) {
                return true;
            }
        }
        return false;
    }

    private static Path selfPath(final Path root) {
        return root.resolve("aether-connex-architecture-tests/src/test/java/de/splatgames/aether/"
                        + "connex/architecture/RepositoryConventionTest.java")
                .toAbsolutePath().normalize();
    }

    private static void forEachJavaSource(final Path root, final Consumer<Path> action) throws IOException {
        for (final String module : readRootModuleNames(root)) {
            final Path sources = root.resolve(module).resolve("src");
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

    private static boolean declaresAPublicType(final Path sourceRoot) throws IOException {
        if (!Files.isDirectory(sourceRoot)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .filter(file -> !file.getFileName().toString().equals("package-info.java"))
                    .anyMatch(file -> PUBLIC_TYPE_DECLARATION.matcher(readFile(file)).find());
        }
    }

    private static Predicate<JavaClass> belongsToModule(final String module) {
        final Pattern reactorOutput = Pattern.compile(".*/" + Pattern.quote(module) + "/target/classes/.*");
        final Pattern packagedJar = Pattern.compile(".*/" + Pattern.quote(module) + "-[0-9][^/]*\\.jar!.*");
        return javaClass -> javaClass.getSource()
                .map(Source::getUri)
                .map(URI::toString)
                .map(uri -> reactorOutput.matcher(uri).matches() || packagedJar.matcher(uri).matches())
                .orElse(false);
    }

    // Reads every <modules> block the root pom declares, not only the first: a <profile> writes its
    // own <modules> block distinct from the top-level one, and a module reactor gains that way is a
    // module every check keyed off this list - the third-module scan among them - never visits.
    private static List<String> readRootModuleNames(final Path root) throws IOException {
        final String rootPom = readFile(root.resolve("pom.xml"));
        final Matcher modulesBlock = MODULES_BLOCK.matcher(rootPom);
        final List<String> names = new ArrayList<>();
        boolean foundAModulesBlock = false;
        while (modulesBlock.find()) {
            foundAModulesBlock = true;
            final Matcher moduleElements = MODULE_ELEMENT.matcher(modulesBlock.group(1));
            while (moduleElements.find()) {
                final String name = moduleElements.group(1).trim();
                if (!names.contains(name)) {
                    names.add(name);
                }
            }
        }
        if (!foundAModulesBlock) {
            throw new IllegalStateException("The root pom.xml has no <modules> element.");
        }
        return names;
    }

    /**
     * The one directory the repository may not name. Spelled from its parts so that this test does not
     * itself become the match it forbids.
     */
    private static final String PLANNING_FOLDER = "ai" + "-docs";

    /**
     * Reads a file as text, substituting for bytes that are not text rather than refusing them.
     *
     * <p>Some of what these checks walk is not UTF-8 and is not meant to be. A fuzzing corpus holds
     * crash reproducers, which are arbitrary bytes by construction, and
     * {@link java.nio.file.Files#readString(Path, java.nio.charset.Charset)} raises a
     * {@code MalformedInputException} on the first one. That would turn the build red for a reason
     * unrelated to the rule being checked, and - because the offending file is the evidence of a bug
     * rather than the bug - fixing the bug would not turn it green again. Substituting keeps the
     * scan looking for the one string it is looking for, which no byte sequence can hide from a
     * replacement character.
     *
     * @param file the file to read
     * @return its content, with unmappable bytes replaced
     */
    private static String readFile(final Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + file, e);
        }
    }
}
