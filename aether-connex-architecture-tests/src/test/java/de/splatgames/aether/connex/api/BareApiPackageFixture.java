package de.splatgames.aether.connex.api;

/**
 * A deliberate violation of {@code apiPackagesDependInOneDirection}'s containment clause: a class in
 * {@code de.splatgames.aether.connex.api} itself, which is under {@code api..} and therefore not
 * ignored, and in none of the six layers, which are all named one segment deeper.
 *
 * <p>Both existing containment fixtures sit one level below a layer -
 * {@code api.fixtures.NettyBeyondBuffersFixture} beside the six, {@code api.packet.registry
 * .SubPackageNewcomerFixture} under one of them. Neither is this shape. The bare package is where a
 * type lands when somebody adds one to the module without deciding which concern it serves, which
 * is the case the containment clause is most worth having and was the one case nothing proved it
 * caught.
 *
 * <p>Compiled here rather than in the real module so that {@code PackageBoundaryFixtureTest} can
 * prove the clause still fires without {@code aether-connex-api} actually holding a homeless type.
 * {@code ImportOption.DoNotIncludeTests} keeps it out of the rule's own import.
 */
public final class BareApiPackageFixture {

    private BareApiPackageFixture() {
    }

    public static String belongsToNoLayer() {
        return "nor to any package that has decided what it is for";
    }
}
