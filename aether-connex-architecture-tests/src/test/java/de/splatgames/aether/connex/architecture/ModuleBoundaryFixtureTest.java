package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that each rule in {@link ModuleBoundaryTest} can actually detect the shape of violation it
 * was written for, by evaluating it against fixtures compiled specifically to break it.
 *
 * <p>{@code archRule.failOnEmptyShould=true} proves a rule's {@code that()} clause matched some
 * class in the real codebase; it says nothing about whether the {@code should()} clause is capable
 * of reporting a violation at all. A {@code should()} clause built on the wrong predicate - a method
 * name instead of a signature, a package list missing an entry, a field access check that cannot see
 * a method call - passes forever on a codebase that never happens to do the forbidden thing, and the
 * only earlier evidence that any of these four rules could fire was a reviewer breaking each one by
 * hand and reverting the break. This class turns that one-time observation into something the build
 * re-checks on every run.
 *
 * <p>The fixtures live under {@code src/test/java} in packages {@link ModuleBoundaryTest} never
 * imports itself, because {@code ImportOption.DoNotIncludeTests} filters test sources out of that
 * import universe entirely. This class imports them explicitly with its own {@link ClassFileImporter}
 * so the fixtures never leak into {@link ModuleBoundaryTest}'s own evaluation and never need an
 * exclusion carved into a rule meant to guard production code.
 */
class ModuleBoundaryFixtureTest {

    @Test
    void apiUsesNoNettyBeyondBuffersFiresOnAnEngineTypeInAnApiSignature() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages("de.splatgames.aether.connex.api.fixtures");

        final EvaluationResult result = ModuleBoundaryTest.apiUsesNoNettyBeyondBuffers
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("apiUsesNoNettyBeyondBuffers must report a violation for a class in the api "
                        + "package that depends on io.netty.util..")
                .isTrue();
    }

    @Test
    void coreReachesNothingInMigrationFiresOnAnEngineClassThatNamesAMigrationType() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages("de.splatgames.aether.connex.core.fixtures");

        final EvaluationResult result = ModuleBoundaryTest.coreReachesNothingInMigration
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.getFailureReport().toString())
                .as("a class under de.splatgames.aether.connex that is neither migration itself nor "
                        + "this module naming a migration type is exactly the edge this rule "
                        + "refuses, and the enforcer half of the boundary cannot see it because an "
                        + "import leaves no coordinate behind")
                .contains("ReachesMigrationFixture");
    }

    @Test
    void theDatafixersLibraryRuleFiresOnAConnexClassOutsideTheDialectModuleThatReachesTheLibrary() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages("de.splatgames.aether.connex.architecture.fixtures.datafixers");

        final EvaluationResult result = ModuleBoundaryTest.theDatafixersLibraryStaysInsideItsOwnDialectModule
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.getFailureReport().toString())
                .as("a class outside de.splatgames.aether.connex.migration.datafixers that depends on "
                        + "de.splatgames.aether.datafixers is exactly the leak this rule is written "
                        + "for, and a package merely ending in the same word must not be exempt")
                .contains("ReachesTheDatafixersLibraryFixture");
    }

    @Test
    void theDatafixersLibraryRuleDoesNotFireOnTheDialectModuleItself() {
        final JavaClasses dialect = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex.migration.datafixers");

        assertThat(dialect)
                .as("an empty import would make the assertion below true without the dialect having "
                        + "been examined at all")
                .extracting(JavaClass::getName)
                .contains("de.splatgames.aether.connex.migration.datafixers.DatafixersMigrator");

        final EvaluationResult result = ModuleBoundaryTest.theDatafixersLibraryStaysInsideItsOwnDialectModule
                .allowEmptyShould(true)
                .evaluate(dialect);

        assertThat(result.getFailureReport().getDetails())
                .as("the one module whose whole purpose is to adapt the library is the one place the "
                        + "library belongs")
                .isEmpty();
    }

    @Test
    void internalsAreNotReachedFromOutsideFiresForAnyInternalPackageNotOnlyCoreInternal() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.architecture.fixtures.internal",
                        "de.splatgames.aether.connex.architecture.fixtures.outside");

        final EvaluationResult result = ModuleBoundaryTest.internalsAreNotReachedFromOutside
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("internalsAreNotReachedFromOutside must report a violation for a class outside "
                        + "any internal package that reaches into one")
                .isTrue();
    }

    @Test
    void theFacadeRuleFiresForAHelperInTheFacadesPackageButNotForTheNamedSeamItExempts(
            final @TempDir Path modules) throws IOException {
        // One pretend module holding the facade's own bare root package - which, in this fixture,
        // holds a violating helper and a class standing in for the one name the rule exempts - plus
        // the internal package both of them reach into. Built with moduleHolding rather than a plain
        // ClassFileImporter().importPackages(...) precisely because the latter would also pick up the
        // real de.splatgames.aether.connex.ConnexChannel that aether-connex-core publishes on this
        // module's own classpath, which is exactly the collision this fixture has to avoid.
        final Path module = moduleHolding(modules, "facade",
                "de.splatgames.aether.connex",
                "de.splatgames.aether.connex.architecture.fixtures.internal");

        final EvaluationResult result = ModuleBoundaryTest.theFacadeReachesNothingInternal
                .allowEmptyShould(true)
                .evaluate(new ClassFileImporter().importPaths(module));

        assertThat(result.getFailureReport().toString())
                .as("a helper under any name but the one this rule exempts, reaching an internal "
                        + "package directly, is exactly the shape a name-scoped rule let through - "
                        + "and the exempted name itself must not be reported alongside it")
                .contains("BootstrapsHelperFixture")
                .doesNotContain("ConnexChannel.reach()");
    }

    @Test
    void theNarrowedRuleStillRefusesAPackageThatIsNeitherARootPackageNorInternal(
            final @TempDir Path modules) throws IOException {
        // One pretend module holding both packages, so the root package it has to be judged against
        // is what the two share: neither of them is it, and reaching in from a sibling is still the
        // shape the rule was written for.
        final Path module = moduleHolding(modules, "sibling",
                "de.splatgames.aether.connex.architecture.fixtures.internal",
                "de.splatgames.aether.connex.architecture.fixtures.outside");

        final EvaluationResult result = ModuleBoundaryTest.internalsAreNotReachedFromOutside
                .allowEmptyShould(true)
                .evaluate(new ClassFileImporter().importPaths(module));

        assertThat(result.getFailureReport().toString())
                .as("fixtures.outside is a sibling of fixtures.internal rather than the root package "
                        + "of the module holding it, so the narrowing must not have reached it")
                .contains("ReachesInternalFixture");
    }

    @Test
    void theNarrowedRuleAllowsAClassInAModulesRootPackageToReachThatModulesOwnInternals(
            final @TempDir Path modules) throws IOException {
        final Path module = moduleHolding(modules, "frontdoor",
                "de.splatgames.aether.connex.architecture.fixtures.frontdoor",
                "de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal");

        final JavaClasses fixture = new ClassFileImporter().importPaths(module);

        assertThat(fixture)
                .as("an empty import would make the assertion below true without the exemption "
                        + "having been reached at all")
                .extracting(JavaClass::getName)
                .contains(
                        "de.splatgames.aether.connex.architecture.fixtures.frontdoor.OwnRootPackageFixture",
                        "de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal"
                                + ".FrontDoorInternalFixture");

        final EvaluationResult result = ModuleBoundaryTest.internalsAreNotReachedFromOutside
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.getFailureReport().getDetails())
                .as("a module's root package is the ancestor of its own internals rather than "
                        + "another module or a sibling package, and it is where the module's front "
                        + "door goes")
                .isEmpty();
    }

    @Test
    void theNarrowedRuleStillRefusesAClassInOneModulesRootPackageThatReachesAnotherModulesInternals(
            final @TempDir Path modules) throws IOException {
        // The same two classes as the test above plus a third, and the only thing that tells the
        // permitted reach from the forbidden one is which directory each class was loaded from:
        // both origins sit in the root package of the module holding them.
        final Path owner = moduleHolding(modules, "frontdoor",
                "de.splatgames.aether.connex.architecture.fixtures.frontdoor",
                "de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal");
        final Path neighbor = moduleHolding(modules, "neighbor",
                "de.splatgames.aether.connex.architecture.fixtures.neighbor");

        final EvaluationResult result = ModuleBoundaryTest.internalsAreNotReachedFromOutside
                .allowEmptyShould(true)
                .evaluate(new ClassFileImporter().importPaths(owner, neighbor));

        assertThat(result.getFailureReport().toString())
                .as("a front door in one module reaching another module's internals is the hole a "
                        + "narrowing that merely spelled out a package name would have opened")
                .contains("NeighborRootPackageFixture")
                .doesNotContain("OwnRootPackageFixture");
    }

    // Copies the compiled fixture classes of the named packages into a directory of their own, so
    // that ArchUnit reads them as one module: what tells two modules apart is the location their
    // class files were loaded from, and every fixture in this repository is otherwise compiled into
    // the one target/test-classes directory.
    private static Path moduleHolding(final Path modules, final String name, final String... packages)
            throws IOException {
        final Path module = Files.createDirectories(modules.resolve(name));
        for (final String packageName : packages) {
            final String relative = packageName.replace('.', '/');
            final Path target = Files.createDirectories(module.resolve(relative));
            try (Stream<Path> files = Files.list(compiledTestClasses().resolve(relative))) {
                for (final Path file : files.filter(ModuleBoundaryFixtureTest::isClassFile).toList()) {
                    Files.copy(file, target.resolve(file.getFileName().toString()));
                }
            }
        }
        return module;
    }

    private static boolean isClassFile(final Path file) {
        return Files.isRegularFile(file) && file.getFileName().toString().endsWith(".class");
    }

    private static Path compiledTestClasses() {
        final CodeSource codeSource = ModuleBoundaryFixtureTest.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("this test class must have been loaded from a location on disk").isNotNull();
        try {
            return Path.of(codeSource.getLocation().toURI());
        } catch (final URISyntaxException cause) {
            throw new AssertionError("The compiled test classes have to be readable from disk.", cause);
        }
    }

    @Test
    void noJavaSerializationFiresOnAHookNamedMethodWithTheWrongSignatureButNotOnTheRealHook() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages("de.splatgames.aether.connex.architecture.fixtures");

        final EvaluationResult result = ModuleBoundaryTest.noJavaSerialization
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("noJavaSerialization must report a violation for a method named readObject "
                        + "whose signature does not match the JDK's hook")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must name the hazard method, not the declared hook")
                .contains("SerializationHazardFixture.readObject([B)")
                .doesNotContain("readObject(java.io.ObjectInputStream)");
    }

    @Test
    void noPrintingToStandardStreamsFiresOnPrintStackTrace() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages("de.splatgames.aether.connex.architecture.fixtures");

        final EvaluationResult result = ModuleBoundaryTest.noPrintingToStandardStreams
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("noPrintingToStandardStreams must report a violation for a call to "
                        + "Throwable#printStackTrace, which is not a field access on System")
                .isTrue();
    }
}
