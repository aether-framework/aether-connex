package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lookup path is read on every packet, from every event loop, without coordination of any kind:
 * the frozen table is built once, published once and never written again, which is the whole reason
 * a phase check can be an array bounds check. A {@code volatile} read, a lock, a synchronizer or a
 * {@code synchronized} anything there does not merely cost time - it is evidence that something is
 * still being written, and that the shape below is no longer true of the code.
 *
 * <p><b>The path is a named set of types rather than a package.</b> A package would be the shorter
 * rule and it would be the wrong one: {@code core.internal} is where the frame decoder, the
 * compression state and the encryption switch are going, and any of those may legitimately need
 * coordination, at which point a rule scoped to the package gets suppressed rather than obeyed. The
 * set below is also the only way the path can leave one package: it already has, because
 * {@code ProtocolTable.phaseIndex} calls {@code PhaseId.equals}, so a {@code synchronized} modifier
 * on that method one module away would put a monitor on this path with nothing looking at the file.
 * A unit that adds a type to the path adds it here, and {@link #everyTypeOnTheLookupPathIsAType()}
 * is what stops the set from quietly resolving to nothing after a rename.
 *
 * <p>Five of the six shapes are class-file modifiers or dependencies and are checked by ArchUnit;
 * {@link LookupPathFixtureTest} proves each of those five can still fire, against a fixture of its
 * own rather than one shared, because a rule that ORs two conditions passes a fixture test on
 * either one. The sixth is not checkable there at all. A {@code synchronized} <em>block</em>
 * compiles to bare {@code monitorenter} and {@code monitorexit} instructions inside a method body,
 * and ArchUnit's domain model exposes accesses, calls and references but no raw instruction -
 * {@code JavaModifier.SYNCHRONIZED} applies to a method and never to a block. No predicate in that
 * library can see one. So the block is looked for in source, in the same way
 * {@link RepositoryConventionTest} looks for the things no imported class file carries, and the
 * scan proves itself against files written to contain one.
 */
@AnalyzeClasses(
        packages = "de.splatgames.aether.connex",
        importOptions = ImportOption.DoNotIncludeTests.class)
// ArchUnit rules are declared as static final fields, and the library's own convention names them
// in lower camel case so the declaration reads as the sentence it is. That collides with the
// constant naming rule, and renaming these to SCREAMING_SNAKE would make every rule harder to read
// in exchange for consistency with constants they have nothing in common with.
@SuppressWarnings("checkstyle:ConstantName")
class LookupPathTest {

    // Every type a packet's own arrival reads, and the one type that publishes them.
    // ProtocolTable is the structure itself, read per packet. ProtocolTables never appears on a
    // lookup, but it is the table's only writer, and a monitor there would say the publication
    // happens more than once. PhaseId is compared by phaseIndex once per phase entry, and
    // PacketDirection is read by ordinal() on every single lookup. PacketDispatcher is the caller
    // that makes the lookup, and the only one of the five that has state of its own - the phase, the
    // index it resolves to, the policy and the listener beside it - written by its own code on its
    // own event loop; a fence on any of those would say that state is shared, which is the same
    // claim the other four make about the structure they read.
    //
    // These rules constrain types, and their reasons talk about a path. Those were the same thing
    // until they were not: offloaded delivery needed a per-connection counter, PacketDispatcher is
    // named here, and the rule refused it - correctly by its own words and for a reason that did not
    // apply, because the counter is not on the lookup. It went onto the backlog beside the pool
    // instead, which is where it belonged anyway, and the question stayed open until now.
    //
    // It is answered by naming the approximation rather than by pretending it is not one, because
    // the path reading is not expressible here. ArchUnit reads declarations, and whether a field is
    // read while a packet is being looked up is a question about a call chain at runtime; a rule
    // that tried would have to name the methods on the path, which is a second list going stale
    // beside this one. What these rules actually assert is that no type on this list holds
    // coordinating state at all, which is stronger than the reason says and deliberately so: every
    // one of the five is small enough that state it holds is on the lookup or should not be there.
    // A type that grows a legitimate reason to coordinate off the path has outgrown this list, and
    // the answer then is to take it off and say why - not to weaken the rule for the other four.
    static final Set<String> LOOKUP_PATH_TYPES = new LinkedHashSet<>(List.of(
            "de.splatgames.aether.connex.core.internal.PacketDispatcher",
            "de.splatgames.aether.connex.core.internal.ProtocolTable",
            "de.splatgames.aether.connex.core.internal.ProtocolTables",
            "de.splatgames.aether.connex.api.protocol.PhaseId",
            "de.splatgames.aether.connex.api.protocol.PacketDirection"));

    // Scoped into the rules alongside the real path so that LookupPathFixtureTest has something to
    // evaluate them against. ImportOption.DoNotIncludeTests keeps this package out of the rules'
    // own import, so nothing here is ever reported by a run over the codebase.
    private static final String FIXTURE_PACKAGE = "de.splatgames.aether.connex.core.internal.fixtures";

    static final DescribedPredicate<JavaClass> areOnTheLookupPath =
            new DescribedPredicate<>("on the lookup path") {
                @Override
                public boolean test(final JavaClass javaClass) {
                    return LOOKUP_PATH_TYPES.contains(javaClass.getFullName())
                            || FIXTURE_PACKAGE.equals(javaClass.getPackageName());
                }
            };

    @ArchTest
    static final ArchRule theLookupPathHoldsNoVolatileField = noFields()
            .that().areDeclaredInClassesThat(areOnTheLookupPath)
            .should().haveModifier(JavaModifier.VOLATILE)
            .because("a frozen table is published once and read without coordination; a volatile "
                    + "field there says something is still being written to it");

    @ArchTest
    static final ArchRule theLookupPathHasNoSynchronizedMethod = noMethods()
            .that().areDeclaredInClassesThat(areOnTheLookupPath)
            .should().haveModifier(JavaModifier.SYNCHRONIZED)
            .because("every connection reads this table from its own event loop, and a monitor on "
                    + "the read would serialize all of them behind one object header");

    @ArchTest
    static final ArchRule theLookupPathTakesNoLock = noClasses()
            .that(areOnTheLookupPath)
            .should().dependOnClassesThat().resideInAnyPackage("java.util.concurrent.locks..")
            .because("a lock on a structure nothing writes to is a design change rather than a "
                    + "detail, and belongs in a row of its own");

    // The root of java.util.concurrent rather than a list of class names, so that a synchronizer
    // the JDK adds later is covered by the rule that was written before it. Nothing else in that
    // package - an executor, a concurrent map, a future - has any business on a path whose whole
    // claim is that it needs no coordination.
    @ArchTest
    static final ArchRule theLookupPathWaitsOnNoSynchronizer = noClasses()
            .that(areOnTheLookupPath)
            .should().dependOnClassesThat().resideInAPackage("java.util.concurrent")
            .because("a Semaphore, a CountDownLatch, a CyclicBarrier, a Phaser or an Exchanger "
                    + "around a lookup is the same statement a lock makes, and passes a rule that "
                    + "only knows about java.util.concurrent.locks");

    // An AtomicReference field in place of a final one gives every read volatile semantics with no
    // VOLATILE access flag anywhere for the modifier rule to see, which is precisely the
    // substitution that would slip past the two rules above it.
    @ArchTest
    static final ArchRule theLookupPathHoldsNoAtomicState = noClasses()
            .that(areOnTheLookupPath)
            .should().dependOnClassesThat().resideInAnyPackage("java.util.concurrent.atomic..")
            .because("an atomic holding what a final field held is a volatile read the class file "
                    + "no longer declares as one, and a field somebody intends to write again");

    // VarHandle.getVolatile is the same story one layer lower: no modifier, no dependency on a lock
    // or an atomic, and a fence on every read.
    @ArchTest
    static final ArchRule theLookupPathReachesForNoVarHandle = noClasses()
            .that(areOnTheLookupPath)
            .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.invoke.VarHandle")
            .because("a VarHandle is how a field is read with volatile semantics without being "
                    + "declared volatile, so a rule reading access flags cannot see it");

    // A block, unlike a method, carries no modifier into the class file: it is monitorenter and
    // monitorexit and nothing else, which is why this one check reads source instead of bytecode.
    private static final Pattern SYNCHRONIZED_BLOCK = Pattern.compile("\\bsynchronized\\s*\\(");

    private static final Pattern MODULE_ELEMENT = Pattern.compile("<module>([^<]+)</module>");

    private static final Pattern MODULES_BLOCK = Pattern.compile("<modules>(.*?)</modules>", Pattern.DOTALL);

    @Test
    void everyTypeOnTheLookupPathIsAType() {
        final List<String> imported = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex")
                .stream()
                .map(JavaClass::getFullName)
                .toList();

        assertThat(LOOKUP_PATH_TYPES)
                .as("a set that resolves to nothing is six rules reporting green over an empty "
                        + "codebase, which is how a renamed or moved type takes its own rules with "
                        + "it; name the type where it is now, or take it off the path deliberately")
                .isNotEmpty()
                .allSatisfy(type -> assertThat(imported).contains(type));
    }

    @Test
    void noSourceFileOnTheLookupPathOpensASynchronizedBlock() throws IOException {
        final Path root = RepositoryRoot.path();
        final List<Path> scanned = new ArrayList<>();
        final List<Path> offending = new ArrayList<>();

        for (final String type : LOOKUP_PATH_TYPES) {
            final Path source = sourceOf(root, type);
            scanned.add(source);
            if (opensASynchronizedBlock(readFile(source))) {
                offending.add(source);
            }
        }

        assertThat(scanned)
                .as("every type on the lookup path has to have been read")
                .hasSameSizeAs(LOOKUP_PATH_TYPES);
        assertThat(offending)
                .as("a synchronized block on the lookup path is the one shape the ArchUnit rules "
                        + "above cannot see, and it means the same thing they do: something is "
                        + "still being written to a structure that is supposed to be frozen")
                .isEmpty();
    }

    @Test
    void theSynchronizedBlockScanSeesABlockWhateverIsWrittenBetweenTheKeywordAndTheParenthesis() {
        assertThat(opensASynchronizedBlock("void read() { synchronized (this) { } }")).isTrue();
        assertThat(opensASynchronizedBlock("void read() { synchronized(this) { } }")).isTrue();
        assertThat(opensASynchronizedBlock("void read() { synchronized /* why */ (this) { } }"))
                .as("a comment between the keyword and its argument is still a monitor, and a "
                        + "pattern reading raw source is exactly what a comment hides from")
                .isTrue();
        assertThat(opensASynchronizedBlock("void read() {\n    synchronized\n            (this) { }\n}"))
                .isTrue();
    }

    @Test
    void theSynchronizedBlockScanIgnoresTheWordWhereItIsNotCode() {
        assertThat(opensASynchronizedBlock("synchronized void read() { }"))
                .as("the modifier is left to the ArchUnit rule that can actually see it")
                .isFalse();
        assertThat(opensASynchronizedBlock("// nothing here is synchronized (ever)\nvoid read() { }"))
                .isFalse();
        assertThat(opensASynchronizedBlock("/**\n * {@snippet : synchronized (this) { } }\n */\nclass A { }"))
                .as("a javadoc example showing what not to write must not be reported as having "
                        + "written it")
                .isFalse();
        assertThat(opensASynchronizedBlock("String s = \"synchronized (this)\";"))
                .isFalse();
        assertThat(opensASynchronizedBlock("String s = \"\"\"\n    synchronized (this)\n    \"\"\";"))
                .isFalse();
        assertThat(opensASynchronizedBlock("void read() { resynchronized(this); }"))
                .as("the word has to be the keyword and not the end of an identifier")
                .isFalse();
    }

    @Test
    void theSynchronizedBlockScanReadsTheFileTheTypeIsDeclaredIn(@TempDir final Path root) throws IOException {
        final Path module = root.resolve("aether-connex-core/src/main/java/de/splatgames/aether/connex/core/internal");
        Files.createDirectories(module);
        Files.writeString(root.resolve("pom.xml"),
                "<project><modules><module>aether-connex-core</module></modules></project>\n");
        Files.writeString(module.resolve("ProtocolTable.java"),
                "package de.splatgames.aether.connex.core.internal;\n\nfinal class ProtocolTable { }\n");

        assertThat(sourceOf(root, "de.splatgames.aether.connex.core.internal.ProtocolTable"))
                .as("the scan finds a type's source by its own name across every declared module, "
                        + "so a type that moves to another module or another package is followed "
                        + "rather than silently dropped out of the scan")
                .isEqualTo(module.resolve("ProtocolTable.java"));
    }

    private static boolean opensASynchronizedBlock(final String source) {
        return SYNCHRONIZED_BLOCK.matcher(codeOf(source)).find();
    }

    private static Path sourceOf(final Path root, final String type) {
        final String relative = type.replace('.', '/') + ".java";
        final List<Path> found = new ArrayList<>();
        for (final String module : readRootModuleNames(root)) {
            final Path candidate = root.resolve(module).resolve("src/main/java").resolve(relative);
            if (Files.isRegularFile(candidate)) {
                found.add(candidate);
            }
        }
        assertThat(found)
                .as("the source of " + type + " must be findable under exactly one module; a scan "
                        + "that cannot find a file reports nothing about it")
                .hasSize(1);
        return found.get(0);
    }

    // Replaces every comment, string literal and character literal with something inert, so a
    // pattern applied to the result can only match code. A raw pattern went wrong both ways: it
    // missed a comment written between the keyword and its argument, and it reported a javadoc
    // snippet showing the shape the rule forbids. A comment becomes one space rather than nothing,
    // so the keyword and its parenthesis stay exactly as far apart as they were.
    private static String codeOf(final String source) {
        final StringBuilder code = new StringBuilder(source.length());
        int index = 0;
        while (index < source.length()) {
            final char current = source.charAt(index);
            if (source.startsWith("//", index)) {
                index = endOfLineComment(source, index);
                code.append(' ');
            } else if (source.startsWith("/*", index)) {
                index = endOfBlockComment(source, index);
                code.append(' ');
            } else if (source.startsWith("\"\"\"", index)) {
                index = endOfTextBlock(source, index);
                code.append("\"\"");
            } else if (current == '"' || current == '\'') {
                index = endOfQuoted(source, index, current);
                code.append(current).append(current);
            } else {
                code.append(current);
                index++;
            }
        }
        return code.toString();
    }

    private static int endOfLineComment(final String source, final int start) {
        final int end = source.indexOf('\n', start);
        return end < 0 ? source.length() : end;
    }

    private static int endOfBlockComment(final String source, final int start) {
        final int end = source.indexOf("*/", start + 2);
        return end < 0 ? source.length() : end + 2;
    }

    private static int endOfTextBlock(final String source, final int start) {
        int index = start + 3;
        while (index < source.length()) {
            if (source.charAt(index) == '\\') {
                index += 2;
            } else if (source.startsWith("\"\"\"", index)) {
                return index + 3;
            } else {
                index++;
            }
        }
        return source.length();
    }

    private static int endOfQuoted(final String source, final int start, final char quote) {
        int index = start + 1;
        while (index < source.length()) {
            final char current = source.charAt(index);
            if (current == '\\') {
                index += 2;
            } else if (current == quote || current == '\n') {
                return index + 1;
            } else {
                index++;
            }
        }
        return source.length();
    }

    private static List<String> readRootModuleNames(final Path root) {
        final Matcher modulesBlock = MODULES_BLOCK.matcher(readFile(root.resolve("pom.xml")));
        if (!modulesBlock.find()) {
            throw new IllegalStateException("The root pom.xml has no <modules> element.");
        }
        final Matcher moduleElements = MODULE_ELEMENT.matcher(modulesBlock.group(1));
        final List<String> names = new ArrayList<>();
        while (moduleElements.find()) {
            names.add(moduleElements.group(1).trim());
        }
        return names;
    }

    private static String readFile(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + file, e);
        }
    }
}
