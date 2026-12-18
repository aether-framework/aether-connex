package de.splatgames.aether.connex.transport;

import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The portable transport, driven by Java's own non-blocking I/O.
 *
 * <p>Always available, on every platform, with no native library and no kernel feature to check. It
 * is the floor the selection rests on: {@link Transports} can promise to answer with a transport
 * because this one cannot fail to be there.
 *
 * <h2>Why this driver lives here and not in an artifact of its own</h2>
 *
 * <p>{@code aether-connex-core} already compiles and runs against {@code netty-transport}, which is
 * where every type named below comes from, so a separate artifact would have carried a dependency
 * its consumers already had and a driver they could already load. The native transports are the ones
 * that need an artifact, because their classes are what a consumer chooses to put on the class path.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No state. Safe to use from any thread, and discovered once per class loader.
 *
 * @author Erik Pförtner
 * @see Transports
 * @since 0.1.0
 */
public final class NioTransportDriver implements TransportDriver {

    /**
     * The name this transport is pinned by.
     */
    public static final String NAME = "nio";

    /**
     * Creates the driver.
     *
     * <p>Public and no-argument because {@link java.util.ServiceLoader} constructs it, and holds
     * nothing, so constructing a second one costs nothing either.
     */
    public NioTransportDriver() {
    }

    @Override
    public @NotNull String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@link TransportDriver#PREFERENCE_PORTABLE}: chosen when nothing native can run, and never
     * ahead of something that can.
     */
    @Override
    public int preference() {
        return PREFERENCE_PORTABLE;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Always {@code true}. Non-blocking I/O is part of the Java platform rather than a native
     * library that may be missing, so there is no condition under which this answers otherwise.
     */
    @Override
    public boolean isAvailable() {
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Always {@code null}, because {@link #isAvailable()} is always {@code true}.
     */
    @Override
    public @Nullable Throwable unavailabilityCause() {
        return null;
    }

    @Override
    public @NotNull IoHandlerFactory ioHandlerFactory() {
        return NioIoHandler.newFactory();
    }

    @Override
    public @NotNull Class<? extends ServerChannel> serverChannelType() {
        return NioServerSocketChannel.class;
    }

    @Override
    public @NotNull Class<? extends Channel> clientChannelType() {
        return NioSocketChannel.class;
    }
}
