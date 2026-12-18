package de.splatgames.aether.connex.transport.platform;

import de.splatgames.aether.connex.transport.TransportDriver;
import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.uring.IoUring;
import io.netty.channel.uring.IoUringIoHandler;
import io.netty.channel.uring.IoUringServerSocketChannel;
import io.netty.channel.uring.IoUringSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Linux's newer submission-queue interface, through io_uring.
 *
 * <p>Where a kernel can run it, io_uring replaces the read-write-poll cycle with a pair of shared
 * ring buffers, so a busy connection crosses the system-call boundary far less often than under
 * epoll. That is why it is preferred where both can run.
 *
 * <p>It is also the transport with the most ways to be unavailable on a machine that looks capable:
 * a kernel too old for the operations Netty submits, a distribution that disabled the syscall, a
 * seccomp profile that filters it, or a container whose memlock limit is below what the rings need.
 * Every one of those is a runtime answer, which is what {@link #unavailabilityCause()} carries.
 *
 * <h2>Availability</h2>
 *
 * <p>Linux kernels new enough for the operations Netty submits, with the limits they need. Asked of {@link IoUring}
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
public final class IoUringTransportDriver implements TransportDriver {

    /**
     * The name this transport is pinned by.
     */
    public static final String NAME = "io_uring";

    /**
     * Creates the driver.
     *
     * <p>Public and no-argument because {@link java.util.ServiceLoader} constructs it, and holds
     * nothing.
     */
    public IoUringTransportDriver() {
    }

    @Override
    public @NotNull String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@link TransportDriver#PREFERENCE_NATIVE_PREFERRED}: chosen ahead of epoll wherever this one
     * can actually run. Where it cannot, the selection walks past it to epoll without a word, which is
     * the behavior that lets one artifact deploy to both kernels.
     */
    @Override
    public int preference() {
        return PREFERENCE_NATIVE_PREFERRED;
    }

    @Override
    public boolean isAvailable() {
        return IoUring.isAvailable();
    }

    @Override
    public @Nullable Throwable unavailabilityCause() {
        return IoUring.unavailabilityCause();
    }

    @Override
    public @NotNull IoHandlerFactory ioHandlerFactory() {
        return IoUringIoHandler.newFactory();
    }

    @Override
    public @NotNull Class<? extends ServerChannel> serverChannelType() {
        return IoUringServerSocketChannel.class;
    }

    @Override
    public @NotNull Class<? extends Channel> clientChannelType() {
        return IoUringSocketChannel.class;
    }
}
