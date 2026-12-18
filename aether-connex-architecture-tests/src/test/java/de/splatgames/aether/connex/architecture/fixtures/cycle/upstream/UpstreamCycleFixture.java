package de.splatgames.aether.connex.architecture.fixtures.cycle.upstream;

import de.splatgames.aether.connex.architecture.fixtures.cycle.downstream.DownstreamCycleFixture;

/**
 * One half of a deliberate package cycle, used to prove that
 * {@code noPackageDependsOnAPackageThatDependsOnItBack} can actually report one.
 *
 * <p>The dependency is expressed as a return type rather than as a call, because neither half is
 * ever executed: a cycle drawn with two calls would be an infinite recursion if anything ever
 * invoked it, and the rule reads the constant pool rather than the control flow.
 *
 * @see de.splatgames.aether.connex.architecture.fixtures.cycle.downstream.DownstreamCycleFixture
 */
public final class UpstreamCycleFixture {

    private UpstreamCycleFixture() {
    }

    public static DownstreamCycleFixture reachDownstream() {
        return null;
    }
}
