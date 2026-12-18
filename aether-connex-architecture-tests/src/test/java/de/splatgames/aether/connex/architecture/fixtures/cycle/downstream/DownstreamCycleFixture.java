package de.splatgames.aether.connex.architecture.fixtures.cycle.downstream;

import de.splatgames.aether.connex.architecture.fixtures.cycle.upstream.UpstreamCycleFixture;

/**
 * The other half of a deliberate package cycle, used to prove that
 * {@code noPackageDependsOnAPackageThatDependsOnItBack} can actually report one.
 *
 * <p>Neither half of the cycle would be a violation on its own. Together they close the loop the
 * rule exists to find, which is why both are needed and why neither is useful anywhere else.
 *
 * @see de.splatgames.aether.connex.architecture.fixtures.cycle.upstream.UpstreamCycleFixture
 */
public final class DownstreamCycleFixture {

    private DownstreamCycleFixture() {
    }

    public static UpstreamCycleFixture reachUpstream() {
        return null;
    }
}
