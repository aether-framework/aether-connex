package de.splatgames.aether.connex.transport.platform;

import de.splatgames.aether.connex.transport.TransportDriver;
import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.epoll.EpollSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Linux's own event notification, through epoll.
 *
 * <p>The native transport Linux has had for two decades. It reads and writes through the same
 * system calls the platform's own servers use, allocates its buffers off the Java heap by default,
 * and supports the socket options a portable transport cannot name.
 *
 * <h2>Availability</h2>
 *
 * <p>Linux only, and only where the native binary for this architecture is loadable. Asked of {@link Epoll} rather
 * than decided here, so this driver reports what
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
public final class EpollTransportDriver implements TransportDriver {

    /**
     * The name this transport is pinned by.
     */
    public static final String NAME = "epoll";

    /**
     * Creates the driver.
     *
     * <p>Public and no-argument because {@link java.util.ServiceLoader} constructs it, and holds
     * nothing.
     */
    public EpollTransportDriver() {
    }

    @Override
    public @NotNull String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@link TransportDriver#PREFERENCE_NATIVE}: ahead of the portable transport, behind io_uring
     * where a kernel can run that one.
     */
    @Override
    public int preference() {
        return PREFERENCE_NATIVE;
    }

    @Override
    public boolean isAvailable() {
        return Epoll.isAvailable();
    }

    @Override
    public @Nullable Throwable unavailabilityCause() {
        return Epoll.unavailabilityCause();
    }

    @Override
    public @NotNull IoHandlerFactory ioHandlerFactory() {
        return EpollIoHandler.newFactory();
    }

    @Override
    public @NotNull Class<? extends ServerChannel> serverChannelType() {
        return EpollServerSocketChannel.class;
    }

    @Override
    public @NotNull Class<? extends Channel> clientChannelType() {
        return EpollSocketChannel.class;
    }
}
