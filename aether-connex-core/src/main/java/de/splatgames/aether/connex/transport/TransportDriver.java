package de.splatgames.aether.connex.transport;

import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * One way of running a socket: the event-loop implementation and the two channel types that belong
 * to it.
 *
 * <p>A driver is discovered rather than named. {@link Transports} loads every implementation on the
 * class path through {@link java.util.ServiceLoader}, asks each whether it can run here, and takes
 * the one with the highest {@linkplain #preference() preference} that answers yes. An application
 * chooses a transport by putting its artifact on the class path, and pins one by name only when it
 * has a reason to overrule that.
 *
 * <h2>The three answers have to belong together</h2>
 *
 * <p>An {@link IoHandlerFactory} and a channel type are not independent: Netty refuses a channel
 * whose implementation the event loop does not know how to drive, and it refuses it at bind or
 * connect rather than at construction. A driver is the unit that keeps the three consistent, which
 * is why it hands over all three rather than being asked for them separately.
 *
 * <h2>Availability is a runtime question, and so is why not</h2>
 *
 * <p>{@link #isAvailable()} may be false for reasons that have nothing to do with the code: a kernel
 * older than the transport needs, a missing kernel option, a container memlock limit too low. Some
 * of those produce a message that explains nothing on its own, which is why a driver also answers
 * with {@link #unavailabilityCause()} rather than only with a boolean. The selector never swallows
 * that cause: it is what {@link Transports#describe()} prints and what a refusal to honor a pinned
 * name carries.
 *
 * <p>Asking is expected to be cheap and repeatable. Netty's own availability checks cache their
 * answer, and an implementation of this interface that did real work per call would be asked it
 * once per selection anyway.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An implementation must be safe to use from any thread and must hold no per-connection state. A
 * driver is discovered once and asked by whatever thread builds a server or a client.
 *
 * {@snippet lang=java :
 * // What a driver for a hypothetical transport looks like. Register it in
 * // META-INF/services/de.splatgames.aether.connex.transport.TransportDriver.
 * public final class AcmeTransportDriver implements TransportDriver {
 *
 *     @Override
 *     public String name() {
 *         return "acme";
 *     }
 *
 *     @Override
 *     public int preference() {
 *         return 150;   // above kqueue, below epoll
 *     }
 *
 *     @Override
 *     public boolean isAvailable() {
 *         return Acme.isAvailable();
 *     }
 *
 *     @Override
 *     public Throwable unavailabilityCause() {
 *         return Acme.unavailabilityCause();
 *     }
 *
 *     @Override
 *     public IoHandlerFactory ioHandlerFactory() {
 *         return AcmeIoHandler.newFactory();
 *     }
 *
 *     @Override
 *     public Class<? extends ServerChannel> serverChannelType() {
 *         return AcmeServerSocketChannel.class;
 *     }
 *
 *     @Override
 *     public Class<? extends Channel> clientChannelType() {
 *         return AcmeSocketChannel.class;
 *     }
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Transports
 * @since 0.1.0
 */
public interface TransportDriver {

    /**
     * The preference of the portable transport, which every conforming Java platform has.
     *
     * <p>Zero, and the floor: a driver that answers with less than this asks to be chosen only when
     * nothing at all is available, which is a driver that will never be chosen.
     */
    int PREFERENCE_PORTABLE = 0;

    /**
     * The preference of a native transport that is the platform's own but not its newest.
     */
    int PREFERENCE_NATIVE = 200;

    /**
     * The preference of a native transport that a platform offers in addition to
     * {@link #PREFERENCE_NATIVE}, and that is chosen ahead of it where both can run.
     */
    int PREFERENCE_NATIVE_PREFERRED = 300;

    /**
     * The name this transport is pinned by.
     *
     * <p>Lower case, stable, and the same word the artifact and the documentation use, because it is
     * what an operator writes into a system property when they need to overrule the selection.
     *
     * @return the name, never empty
     */
    @NotNull String name();

    /**
     * How strongly this driver asks to be chosen, higher first.
     *
     * <p>Compared only against drivers that are {@linkplain #isAvailable() available}, so a number
     * expresses which transport is wanted where several could run rather than which one usually can.
     *
     * @return the preference; see the constants on this interface for the values the shipped drivers
     *         use
     */
    int preference();

    /**
     * Whether this transport can run on this machine, in this process, right now.
     *
     * @return whether the transport is usable
     */
    boolean isAvailable();

    /**
     * Why this transport cannot run, or {@code null} where it can.
     *
     * <p>Answering {@code null} while {@link #isAvailable()} is {@code false} is allowed and means
     * only that the implementation has nothing to add; it is not a promise that the transport works.
     *
     * @return the cause, or {@code null}
     */
    @Nullable Throwable unavailabilityCause();

    /**
     * A factory for the event-loop implementation this transport is driven by.
     *
     * <p>Called once per event-loop group. An implementation must not cache the factory across
     * groups: a factory belongs to the group that consumes it.
     *
     * @return the factory
     * @throws IllegalStateException if the transport is not available, which a caller avoids by
     *                               asking {@link #isAvailable()} first
     */
    @NotNull IoHandlerFactory ioHandlerFactory();

    /**
     * The channel type a server binds with.
     *
     * @return the type, which must be one the event loop of {@link #ioHandlerFactory()} can drive
     */
    @NotNull Class<? extends ServerChannel> serverChannelType();

    /**
     * The channel type a client connects with.
     *
     * @return the type, which must be one the event loop of {@link #ioHandlerFactory()} can drive
     */
    @NotNull Class<? extends Channel> clientChannelType();
}
