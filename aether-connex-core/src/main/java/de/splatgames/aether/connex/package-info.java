/**
 * This module's front door.
 *
 * <p>{@link de.splatgames.aether.connex.ConnexChannel} lives here, and it is the type that assembles
 * this module's engine - built from {@code core.internal} types no other package may touch - and
 * installs it into a Netty pipeline. {@link de.splatgames.aether.connex.PipelineSlots} lives here
 * too, naming the pipeline positions {@code ConnexChannel} installs into.
 *
 * <p>{@code PhaseSwitch} lives here too, and not beside the engine types it moves, for the same
 * reason as the two above: it has to reach {@code ConnexChannel}'s own package-private seam for the
 * third, safely-published copy of a connection's phase, and a type in {@code core.internal} reaching
 * back into this package would close the cycle {@code PackageBoundaryTest} forbids between two
 * packages of one module - {@code ConnexChannel} already imports {@code core.internal}, so the
 * import can only run the one way it already does.
 *
 * <p>{@link de.splatgames.aether.connex.Connex} lives here as well, and it is the one type in this
 * package that <em>is</em> "an ordinary client of a published core API that can do nothing a user
 * could not do by hand" - it opens a socket and hands the channel to {@code ConnexChannel}, which is
 * that API. The other three are not clients of anything: they construct the engine directly, and
 * they are allowed to because they sit in the root package of the very module that holds the
 * internals they reach - the one shape
 * {@code ModuleBoundaryTest.internalsAreNotReachedFromOutside} narrows an exemption for, and no
 * wider, since a class here reaching into a different module's internals is still refused.
 *
 * <p>That exemption is a package, so it would cover {@code Connex} too if nothing else said
 * otherwise. Something else does: {@code ModuleBoundaryTest.theFacadeReachesNothingInternal} holds
 * this package to the stricter rule, naming {@code ConnexChannel} and {@code PhaseSwitch} as the
 * seams and refusing the reach to everything else here, the facade included.
 *
 * <h2>Netty is reachable, not hidden</h2>
 *
 * <p>The pipeline handler names this framework installs are public API, because an escape hatch that
 * cannot address them is not an escape hatch. Reserved slots exist for user handlers, and the
 * framework never touches those, so a phase change or an encryption handover cannot silently overwrite
 * someone else's work.
 */
package de.splatgames.aether.connex;
