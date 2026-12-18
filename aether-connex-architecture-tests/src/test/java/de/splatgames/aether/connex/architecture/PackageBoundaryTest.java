package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Rules about the packages inside a module, which {@link ModuleBoundaryTest} deliberately says
 * nothing about: the direction the {@code aether-connex-api} packages depend in, and cycle-freedom
 * across every package this repository ships.
 *
 * <p>{@code @AnalyzeClasses} is configured exactly as {@link ModuleBoundaryTest} configures it, so
 * {@link ModuleBoundaryImportTest}'s proof that the importer sees production classes covers this
 * class too, and {@link PackageBoundaryFixtureTest} proves each rule can still detect the shape it
 * was written for.
 */
@AnalyzeClasses(
        packages = "de.splatgames.aether.connex",
        importOptions = ImportOption.DoNotIncludeTests.class)
// ArchUnit rules are declared as static final fields, and the library's own convention names them
// in lower camel case so the declaration reads as the sentence it is. That collides with the
// constant naming rule, and renaming these to SCREAMING_SNAKE would make every rule harder to read
// in exchange for consistency with constants they have nothing in common with.
@SuppressWarnings("checkstyle:ConstantName")
class PackageBoundaryTest {

    /**
     * A layer may reach only the layers named for it, and never one it would reach transitively
     * through them. {@code api/packet/package-info.java} says a packet names no phase, no direction
     * and no diagnostic; permitting the transitive reach would let {@code Packet} name a
     * {@code PhaseId} through {@code buffer} while the build stayed green and the published javadoc
     * turned false.
     *
     * <p>Five of the eight layers name exactly one layer, which is what this rule looked like until
     * {@code registry} arrived. That one names four, and it is not an exception to the sentence
     * above so much as the first layer that needed more than one argument to say it: a registration
     * is the one place a packet, a codec, a phase and a diagnostic meet, so it declares an edge to
     * each of the four. Four direct edges are still not a transitive reach - {@code registry} naming
     * {@code Codec} does not hand it whatever {@code codec} itself may name - and {@code buffer} is
     * the layer it is deliberately not granted, because no signature in {@code api.registry} has a
     * buffer in it.
     *
     * <p>{@code connection} is the seventh, and it sits beside {@code registry} rather than on it.
     * It names {@code packet} because a packet is what a connection sends, and {@code protocol}
     * because a phase identity is what it answers with; it names no {@code registry}, because a
     * connection is handed a protocol that was frozen before it existed and never looks one up, and
     * no {@code buffer}, because nothing a user does through a connection hands them bytes. Nothing
     * may access it in return: a packet does not know which connection carried it and a
     * registration does not know that connections exist, which is what stops a layer this high from
     * closing a cycle.
     *
     * <p>{@code annotation} is the eighth and it is a leaf on both sides. It names {@code protocol}
     * alone, because a direction is the one thing an annotation element can be typed as rather than
     * spelled as a name - a phase travels through it as a {@code String}, since an annotation
     * element may not be a {@code PhaseId}. Nothing names it in return and nothing is expected to:
     * every type in it is retained in source only, so no runtime type in this module can reach one
     * even if it wanted to. It sits above {@code protocol} rather than beside it for the same
     * reason {@code diagnostic} does, and being reached by nothing is what keeps an eighth layer
     * from being an eighth way round the order.
     *
     * <p>The order stopped being a single chain when {@code codec} arrived. {@code Codec} names a
     * {@code PacketBuffer} and nothing above it, and {@code Packet} reaches {@code PacketBuffer}
     * through {@code Writable}, the capability {@code write} now lives on, rather than declaring
     * {@code write} directly - so {@code codec} and {@code packet} both rest on {@code buffer} and
     * sit beside each other rather than one on top of the other. Neither
     * may name the other, which is the statement both package documents make in prose: a packet does
     * not know how it is decoded, and a codec does not know which packet it ended up in. Declaring
     * {@code codec} between {@code buffer} and {@code packet} while letting {@code packet} keep
     * {@code buffer} would have granted {@code packet} a reach into {@code codec} that nothing uses
     * and the packet documentation forbids, so the permission was not granted.
     *
     * <p>Layer membership is exact rather than transitive - {@code definedBy} takes the eight
     * package names with no trailing {@code ..} - so a package nested under one of the eight does
     * not inherit its access rights. It falls to
     * {@code ensureAllClassesAreContainedInArchitectureIgnoring} instead, which makes a ninth
     * package a build failure and a decision about which concern it serves rather than the flat bag
     * this module used to be, growing back one type at a time. {@code api.connection} and
     * {@code api.annotation} are what that clause has caught so far: each arrived as a directory
     * and had to be argued into the order above before the build would go green again.
     *
     * <p>What this rule sees, and the whole of what it sees, is a compiled dependency: an import, a
     * signature, a field type, a constant read out of another class. A javadoc {@code {@link}} is
     * none of those when it is written fully qualified, and several packages here carry one upward
     * on purpose - {@code api.protocol} names {@code api.diagnostic}, {@code api.packet} names
     * {@code api.codec}, {@code api.diagnostic} names {@code api.registry} so the catalog can say
     * which class reports each code, and {@code api.buffer} names both {@code api.packet} and
     * {@code api.codec} through {@code Writable}'s own documentation of {@code Packet} and of
     * {@code Codec#decoding}, the factory {@code Writable} exists to let. Those are cross-references
     * between documents rather than arrows in a graph, and reading them as violations would mean a
     * catalog may not name the code that reports into it. The rule is worded below in terms of
     * dependencies for that reason.
     *
     * <p>Written as an architecture rather than six {@code noClasses()} clauses because an empty
     * layer is reported: renaming one of the packages fails here instead of switching the rule off.
     */
    @ArchTest
    static final ArchRule apiPackagesDependInOneDirection = layeredArchitecture()
            .consideringOnlyDependenciesInAnyPackage("de.splatgames.aether.connex.api..")
            .layer("protocol").definedBy("de.splatgames.aether.connex.api.protocol")
            .layer("diagnostic").definedBy("de.splatgames.aether.connex.api.diagnostic")
            .layer("buffer").definedBy("de.splatgames.aether.connex.api.buffer")
            .layer("codec").definedBy("de.splatgames.aether.connex.api.codec")
            .layer("packet").definedBy("de.splatgames.aether.connex.api.packet")
            .layer("registry").definedBy("de.splatgames.aether.connex.api.registry")
            .layer("connection").definedBy("de.splatgames.aether.connex.api.connection")
            .layer("annotation").definedBy("de.splatgames.aether.connex.api.annotation")
            .whereLayer("protocol").mayNotAccessAnyLayer()
            .whereLayer("diagnostic").mayOnlyAccessLayers("protocol")
            .whereLayer("buffer").mayOnlyAccessLayers("diagnostic")
            .whereLayer("codec").mayOnlyAccessLayers("buffer")
            .whereLayer("packet").mayOnlyAccessLayers("buffer")
            .whereLayer("registry").mayOnlyAccessLayers("packet", "codec", "diagnostic", "protocol")
            .whereLayer("connection").mayOnlyAccessLayers("packet", "protocol")
            .whereLayer("annotation").mayOnlyAccessLayers("protocol")
            .ensureAllClassesAreContainedInArchitectureIgnoring(
                    resideOutsideOfPackage("de.splatgames.aether.connex.api.."))
            .because("the api module's packages are ordered protocol, diagnostic, buffer, then "
                    + "codec and packet side by side on top of buffer, and registry above all four "
                    + "because a registration is the one place a packet, a codec, a phase and a "
                    + "diagnostic meet, with connection beside registry at the top naming only what "
                    + "a live conversation answers with and annotation off to the side naming a "
                    + "direction and nothing else; each layer may take a compiled dependency "
                    + "only on the layers named for it and never on one it would reach through "
                    + "them, and that order is what keeps them acyclic - a fully qualified javadoc "
                    + "link is not such a dependency and several packages carry one upward on "
                    + "purpose");

    /**
     * The scope is every package rather than the four the api module was split into: a cycle is a
     * property of a pair of packages, and the pair that closes one is usually the pair nobody was
     * watching.
     *
     * <p>Slices are cut per package rather than per top-level group, so {@code api.buffer} and
     * {@code api.diagnostic} are two slices. That is stricter than usual and it is the point - a
     * cycle inside one module crosses no module boundary and would otherwise never be seen.
     */
    @ArchTest
    static final ArchRule noPackageDependsOnAPackageThatDependsOnItBack = slices()
            .matching("de.splatgames.aether.connex.(**)")
            .should().beFreeOfCycles()
            .because("two packages that need each other are one package that has not admitted it");
}
