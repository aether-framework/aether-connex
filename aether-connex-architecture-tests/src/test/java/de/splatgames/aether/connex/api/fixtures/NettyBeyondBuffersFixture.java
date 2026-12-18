package de.splatgames.aether.connex.api.fixtures;

import io.netty.util.concurrent.EventExecutor;

/**
 * A deliberate violation of {@code apiUsesNoNettyBeyondBuffers}, compiled outside the real
 * {@code aether-connex-api} module so that {@link de.splatgames.aether.connex.architecture.ModuleBoundaryFixtureTest}
 * can prove the rule still fires, without giving the real api module a real reason to depend on
 * {@code io.netty.util..}.
 *
 * <p>This class is never imported by {@link de.splatgames.aether.connex.architecture.ModuleBoundaryTest}
 * itself: it lives under {@code src/test/java}, which {@code ImportOption.DoNotIncludeTests} filters
 * out of that rule's own import. {@link de.splatgames.aether.connex.architecture.ModuleBoundaryFixtureTest}
 * imports it explicitly.
 */
public final class NettyBeyondBuffersFixture {

    private NettyBeyondBuffersFixture() {
    }

    /**
     * Returns nothing useful; the point of this method is the parameter type.
     *
     * @param executor an engine type the api module must never see in a signature
     */
    public static void referencesEngineType(final EventExecutor executor) {
        // Body left empty on purpose: the dependency the rule detects is in the signature above.
    }
}
