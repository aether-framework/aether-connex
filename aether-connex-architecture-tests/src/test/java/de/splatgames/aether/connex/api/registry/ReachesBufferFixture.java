package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;

/**
 * A deliberate violation of {@code apiPackagesDependInOneDirection}: a class in {@code registry},
 * which may reach {@code packet}, {@code codec}, {@code diagnostic} and {@code protocol}, naming a
 * type in {@code buffer} - the one layer that clause does not grant it.
 *
 * <p>{@code registry} is the first layer in this rule whose {@code mayOnlyAccessLayers} names more
 * than one layer, and a clause with four arguments can go wrong in a way a clause with one cannot:
 * a fifth argument added by accident, or the whole clause deleted, leaves every real dependency in
 * {@code api.registry} still legal and the rule still green. This fixture is what fails when that
 * happens.
 *
 * <p>Declared in the layer's own package rather than in a nested {@code fixtures} one. A class one
 * level under a declared layer belongs to no layer at all, so the only violation it can produce is
 * the containment one - which {@code SubPackageNewcomerFixture} already covers and which would say
 * nothing about which layers {@code registry} is allowed to reach.
 *
 * <p>Compiled here rather than in the real module so that {@code PackageBoundaryFixtureTest} can
 * prove the rule still fires without giving {@code aether-connex-api} a reason to draw that arrow.
 * {@code ImportOption.DoNotIncludeTests} keeps it out of the rule's own import.
 */
public final class ReachesBufferFixture {

    private ReachesBufferFixture() {
    }

    public static PacketBuffer reachDownwards(final Object candidate) {
        return candidate instanceof PacketBuffer buffer ? buffer : null;
    }
}
