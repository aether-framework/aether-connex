/**
 * The native transport drivers: epoll, io_uring and kqueue.
 *
 * <p>Three implementations of
 * {@link de.splatgames.aether.connex.transport.TransportDriver}, registered as services and found by
 * {@link de.splatgames.aether.connex.transport.Transports}. Putting this artifact on the class path
 * is the whole of what an application does to get a native transport; nothing is configured, and
 * nothing has to be called.
 *
 * <p>This module is named for the platform rather than for being native because {@code native} is a
 * Java keyword and cannot appear in a package name; naming the artifact, the module and the package
 * alike was worth more than matching Netty's artifact naming.
 *
 * <h2>Which one runs</h2>
 *
 * <p>The highest preference that can actually run here.
 * {@link de.splatgames.aether.connex.transport.platform.IoUringTransportDriver} asks hardest and is
 * chosen where a kernel can run it,
 * {@link de.splatgames.aether.connex.transport.platform.EpollTransportDriver} and
 * {@link de.splatgames.aether.connex.transport.platform.KQueueTransportDriver} ask equally because
 * no machine offers both, and the portable transport in {@code aether-connex-core} is the floor
 * beneath all three.
 *
 * <h2>Only the classes, not the binaries</h2>
 *
 * <p>The dependencies here are the {@code netty-transport-classes-*} artifacts. The native binaries
 * ship as classifier artifacts and are the consuming application's choice, because which ones are
 * needed depends on where it runs, not on what this library was built against. A binary that is not
 * there is one of the ways a driver is unavailable, and it is reported like any other.
 *
 * <h2>Availability is a runtime question</h2>
 *
 * <p>A platform transport can fail to load for reasons that have nothing to do with the code: a
 * kernel older than io_uring requires, a missing kernel option, a seccomp profile that filters the
 * syscall, or a container memlock limit too low. The last of those produces a message that explains
 * nothing on its own, so each driver reports Netty's stated cause rather than silently falling back
 * - {@link de.splatgames.aether.connex.transport.Transports#describe()} is where a deployment reads
 * it, and it answers the question a deployment actually asks, which is never "which transports
 * exist" but "why am I not on the fast one".
 */
package de.splatgames.aether.connex.transport.platform;
