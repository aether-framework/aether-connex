package de.splatgames.aether.connex.api.codec;

import de.splatgames.aether.connex.api.packet.PacketListener;

/**
 * A deliberate violation of {@code apiPackagesDependInOneDirection}: a class in {@code codec}, which
 * may reach {@code buffer} and nothing else, naming a type in {@code packet}.
 *
 * <p>Declared in the layer's own package rather than in a nested {@code fixtures} one, so that the
 * violation reported is the layer-access violation this fixture is for. A class one level under a
 * declared layer belongs to no layer at all and would be reported by the containment check instead,
 * which {@code SubPackageNewcomerFixture} already covers and which would say nothing about whether
 * {@code codec} is allowed to reach {@code packet}.
 *
 * <p>Compiled here rather than in the real module so that {@code PackageBoundaryFixtureTest} can
 * prove the rule still fires without giving {@code aether-connex-api} a reason to draw that arrow.
 * {@code ImportOption.DoNotIncludeTests} keeps it out of the rule's own import.
 */
public final class ReachesPacketFixture {

    private ReachesPacketFixture() {
    }

    public static PacketListener reachSideways(final Object candidate) {
        return candidate instanceof PacketListener listener ? listener : null;
    }
}
