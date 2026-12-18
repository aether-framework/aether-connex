/**
 * Choosing what a connection's sockets actually run on.
 *
 * <p>Netty can drive a socket four ways on the platforms this framework targets, and which one is
 * best is a property of the machine rather than of the build. This package is the seam:
 * {@link de.splatgames.aether.connex.transport.TransportDriver} is what a transport contributes,
 * {@link de.splatgames.aether.connex.transport.Transports} is what finds them and decides, and
 * {@link de.splatgames.aether.connex.Connex} is what asks.
 *
 * <h2>Why this is discovery rather than configuration</h2>
 *
 * <p>A transport is chosen by putting an artifact on the class path. Nothing has to be configured,
 * because the alternative - a setting that names a transport - is a setting that is wrong on the
 * machine the artifact was not deployed to. An application that genuinely has to overrule the choice
 * sets one system property, and a pinned transport that cannot run is refused rather than replaced.
 *
 * <h2>What is here and what is not</h2>
 *
 * <p>The portable driver, {@link de.splatgames.aether.connex.transport.NioTransportDriver}, is in
 * this package because {@code aether-connex-core} already depends on the Netty artifact it needs,
 * and because a selection has to have a floor it cannot fall through. The native drivers - epoll,
 * io_uring and kqueue - are in {@code aether-connex-transport-platform}, because their classes are
 * what a consumer chooses to add.
 *
 * <p>Nothing here opens a socket, holds a channel or knows what a packet is. A driver answers three
 * questions and is finished.
 */
package de.splatgames.aether.connex.transport;
