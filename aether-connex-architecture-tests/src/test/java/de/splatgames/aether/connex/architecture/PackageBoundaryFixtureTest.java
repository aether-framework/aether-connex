package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that each rule in {@link PackageBoundaryTest} can actually detect the shape of violation
 * it was written for, by evaluating it against fixtures compiled specifically to break it.
 *
 * <p>{@code archRule.failOnEmptyShould=true} proves a rule's {@code that()} clause matched some
 * class in the real codebase; it says nothing about whether the {@code should()} clause is capable
 * of reporting a violation at all. Both rules here are built by a library out of package-name
 * patterns, which is precisely the kind of clause that goes quiet without going red: a package
 * renamed one segment deep, a {@code ..} that stopped matching what it used to, and the rule keeps
 * passing on a codebase that never happens to do the forbidden thing. Four rules in this repository
 * have already been found in that state, so a new one arrives with a fixture or it does not arrive.
 *
 * <p>The fixtures live under {@code src/test/java}, which {@code ImportOption.DoNotIncludeTests}
 * filters out of {@link PackageBoundaryTest}'s own import universe entirely. This class imports
 * them explicitly with its own {@link ClassFileImporter} so they never leak into that evaluation
 * and never need an exclusion carved into a rule meant to guard production code.
 */
class PackageBoundaryFixtureTest {

    @Test
    void apiPackagesDependInOneDirectionFiresWhenTheLowestPackageReachesUpwards() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.packet");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("apiPackagesDependInOneDirection must report a violation for a class in "
                        + "api.protocol that depends on api.diagnostic")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must be the layer-access one, naming the fixture and "
                        + "the diagnostic type it reaches; naming the fixture alone was satisfied "
                        + "by a containment message for years, while mayNotAccessAnyLayer could "
                        + "have been deleted with this test still green")
                .contains("ReachesDiagnosticFixture.reachUpwards()> has return type "
                        + "<de.splatgames.aether.connex.api.diagnostic.DiagnosticCode>");
    }

    @Test
    void apiPackagesDependInOneDirectionFiresWhenTheCodecLayerReachesThePacketLayer() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.codec",
                        "de.splatgames.aether.connex.api.packet");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("apiPackagesDependInOneDirection must report a violation for a class in "
                        + "api.codec that depends on api.packet")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must be the layer-access one, naming the fixture and "
                        + "the packet type it reaches; a containment message about some other "
                        + "class in the same import universe must not be able to satisfy this")
                .contains("ReachesPacketFixture.reachSideways(java.lang.Object)> has return type "
                        + "<de.splatgames.aether.connex.api.packet.PacketListener>");
    }

    @Test
    void apiPackagesDependInOneDirectionFiresWhenTheRegistryLayerReachesTheBufferLayer() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.codec",
                        "de.splatgames.aether.connex.api.packet",
                        "de.splatgames.aether.connex.api.registry");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("apiPackagesDependInOneDirection must report a violation for a class in "
                        + "api.registry that depends on api.buffer, the one layer of the six that "
                        + "clause does not grant it")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must be the layer-access one, naming the fixture and "
                        + "the buffer type it reaches; this is the rule's only clause naming more "
                        + "than one layer, so a fifth argument added by accident or the clause "
                        + "deleted outright has to fail here rather than pass quietly")
                .contains("ReachesBufferFixture.reachDownwards(java.lang.Object)> has return type "
                        + "<de.splatgames.aether.connex.api.buffer.PacketBuffer>");
    }

    @Test
    void apiPackagesDependInOneDirectionReportsAnApiClassBelongingToNoneOfTheFourPackages() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.packet",
                        "de.splatgames.aether.connex.api.fixtures");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("a class under de.splatgames.aether.connex.api.. that belongs to none of the "
                        + "four declared packages must be reported as a violation, not merely "
                        + "mentioned somewhere in the report")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must name both the fixture that sits outside the "
                        + "architecture and ArchUnit's own containment message, so that this test "
                        + "cannot be satisfied by an unrelated failure the same import universe "
                        + "happens to also produce")
                .contains("NettyBeyondBuffersFixture")
                .contains("is not contained in architecture");
    }

    @Test
    void apiPackagesDependInOneDirectionReportsAClassInTheBareApiPackageItself() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.packet",
                        "de.splatgames.aether.connex.api");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("every layer is named one segment below api, so a class in api itself belongs "
                        + "to none of them; the two other containment fixtures both sit one level "
                        + "further down and neither covers this shape")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must name the fixture that sits in the bare package "
                        + "and ArchUnit's own containment message")
                .contains("BareApiPackageFixture")
                .contains("is not contained in architecture");
    }

    @Test
    void apiPackagesDependInOneDirectionReportsAClassNestedOneLevelUnderADeclaredLayer() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.api.protocol",
                        "de.splatgames.aether.connex.api.diagnostic",
                        "de.splatgames.aether.connex.api.buffer",
                        "de.splatgames.aether.connex.api.packet",
                        "de.splatgames.aether.connex.api.packet.registry");

        final EvaluationResult result = PackageBoundaryTest.apiPackagesDependInOneDirection
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("a class nested one package below a declared layer - api.packet.registry, a "
                        + "genuinely fifth concern - must be reported rather than silently "
                        + "absorbed into the packet layer and inheriting its access rights")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported violation must name the fixture that sits one level below a "
                        + "declared layer and ArchUnit's own containment message")
                .contains("SubPackageNewcomerFixture")
                .contains("is not contained in architecture");
    }

    @Test
    void noPackageDependsOnAPackageThatDependsOnItBackFiresOnTwoPackagesThatNameEachOther() {
        final JavaClasses fixture = new ClassFileImporter()
                .importPackages(
                        "de.splatgames.aether.connex.architecture.fixtures.cycle.upstream",
                        "de.splatgames.aether.connex.architecture.fixtures.cycle.downstream");

        final EvaluationResult result = PackageBoundaryTest.noPackageDependsOnAPackageThatDependsOnItBack
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.hasViolation())
                .as("noPackageDependsOnAPackageThatDependsOnItBack must report a violation for two "
                        + "packages each of which names a type from the other")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .as("the reported cycle must name both halves of the fixture pair")
                .contains("UpstreamCycleFixture")
                .contains("DownstreamCycleFixture");
    }
}
