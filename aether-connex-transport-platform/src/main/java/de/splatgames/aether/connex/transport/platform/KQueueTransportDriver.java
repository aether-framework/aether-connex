package de.splatgames.aether.connex.transport.platform;

import de.splatgames.aether.connex.transport.TransportDriver;
import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.kqueue.KQueue;
import io.netty.channel.kqueue.KQueueIoHandler;
import io.netty.channel.kqueue.KQueueServerSocketChannel;
import io.netty.channel.kqueue.KQueueSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The BSD family's own event notification, through kqueue.
 *
 * <p>What epoll is on Linux, kqueue is on macOS and the BSDs. It is the native transport on every
 * platform that has no epoll, which is why it asks for the same preference: the two never compete,
 * because no machine offers both.
 *
 * <h2>Availability</h2>
 *
 * <p>macOS and the BSDs, and only where the native binary for this architecture is loadable. Asked of {@link KQueue}
 * rather than decided here, so this driver reports what
 * Netty itself found rather than a second opinion that could disagree with it.
 *
 * <p>The classes this driver names are on the class path whenever this artifact is, but the native
 * binary they load is a classifier artifact the consuming application chooses. A missing binary is
 * one of the reasons {@link #isAvailable()} answers {@code false} with a cause rather than
 * throwing, and it is why the selection continues past it instead of failing a start-up on a machine
 * that never wanted this transport.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No state. Safe to use from any thread, and discovered once per class loader.
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.transport.Transports
 * @since 0.1.0
 */
public final class KQueueTransportDriver implements TransportDriver {

    /**
     * The name this transport is pinned by.
     */
    public static final String NAME = "kqueue";

    /**
     * Creates the driver.
     *
     * <p>Public and no-argument because {@link java.util.ServiceLoader} constructs it, and holds
     * nothing.
     */
    public KQueueTransportDriver() {
    }

    @Override
    public @NotNull String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@link TransportDriver#PREFERENCE_NATIVE}: the same number epoll asks for, because a machine
     * that has one never has the other. Where two drivers ask equally the selection breaks the tie by
     * name, so the order is the same on every machine rather than the order a class loader happened
     * to produce.
     */
    @Override
    public int preference() {
        return PREFERENCE_NATIVE;
    }

    @Override
    public boolean isAvailable() {
        return KQueue.isAvailable();
    }

    @Override
    public @Nullable Throwable unavailabilityCause() {
        return KQueue.unavailabilityCause();
    }

    @Override
    public @NotNull IoHandlerFactory ioHandlerFactory() {
        return KQueueIoHandler.newFactory();
    }

    @Override
    public @NotNull Class<? extends ServerChannel> serverChannelType() {
        return KQueueServerSocketChannel.class;
    }

    @Override
    public @NotNull Class<? extends Channel> clientChannelType() {
        return KQueueSocketChannel.class;
    }
}
