/**
 * The ancestor of this module's internal engine, and, today, an empty one.
 *
 * <p>This package used to claim the seam: embedding Aether Connex into an existing Netty application,
 * driving a connection without this framework's server, or inspecting a live connection would all
 * happen through types here. That could not be built as written.
 * {@code ModuleBoundaryTest.internalsAreNotReachedFromOutside} exempts a dependency on
 * {@code core.internal} only from the root package of the module that holds it, and this module's
 * root package is {@link de.splatgames.aether.connex}, one package above this one - not this one. A
 * type placed in this package would be neither that root package nor inside {@code core.internal}
 * itself, so it could reach the engine underneath it no more freely than a class in a different
 * module could; this is provably the one package in this module that cannot hold the seam.
 * {@link de.splatgames.aether.connex.ConnexChannel} is the seam instead, and it lives one package up.
 *
 * <h2>The out-of-phase check costs nothing</h2>
 *
 * <p>A protocol freezes into a table per phase and direction, each holding codecs indexed by wire id.
 * The dispatch handler keeps a direct reference to the table for the current phase, so asking whether
 * a packet is legal here is the array bounds check that reading the codec performs anyway. There is no
 * separate test, which is why the registry has to be immutable: nothing needs a lock, a volatile read
 * or a defensive copy.
 *
 * <h2>Rejection is a cold path and can afford to be helpful</h2>
 *
 * <p>A rejected packet is reported with which of the three things went wrong, and, when the id is
 * known elsewhere, which phases and directions do accept it. None of the implementations surveyed
 * while designing this framework says that, and it is the difference between an hour of debugging and
 * ten seconds. Both paragraphs above describe {@code core.internal}, reachable only from
 * {@link de.splatgames.aether.connex.ConnexChannel}, not from anything in this package.
 */
package de.splatgames.aether.connex.core;
