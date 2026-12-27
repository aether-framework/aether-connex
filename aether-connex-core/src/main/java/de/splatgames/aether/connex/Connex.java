package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.util.concurrent.Future;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.UnresolvedAddressException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The front door: one call opens a server, one call opens a client.
 *
 * <p>Both calls take the same four things - the protocol, the address, the largest frame either end
 * will accept and what builds a connection's listeners - and both hand back something that closes
 * what they opened. Nothing else is required, and nothing about Netty has to be named to use them:
 * the bootstrap, the channel type and the threads that serve the sockets belong to the call that
 * made them. An overload of each takes a fifth, the most bytes that may wait to be written to one
 * peer that reads slowly, and the four-argument form uses
 * {@link ConnexChannel#DEFAULT_MAX_PENDING_WRITE_BYTES}.
 *
 * <h2>What each call decides for you</h2>
 *
 * <p>The direction, which is the one decision a bootstrap can make on a caller's behalf without
 * guessing. A server accepted its connections, so it reads what a peer sends
 * {@link PacketDirection#TO_ACCEPTOR} and writes {@link PacketDirection#TO_INITIATOR}; a client
 * opened its connection, so it reads and writes the other way round. Both ends are handed the same
 * {@link Protocol} and use opposite halves of it, which is what that type is for.
 *
 * <p>The transport, which is the best one {@link Transports#select()} finds on the class path and
 * this machine can run - Java's own non-blocking one where nothing else is there, and epoll, kqueue
 * or io_uring where {@code aether-connex-transport-platform} and its native library are - and the
 * threads that run it. {@link Transports#describe()} says which one it is, and the system property
 * {@value Transports#PIN_PROPERTY} pins one by name. A server owns one event loop group serving
 * both the listening socket and every connection accepted on it; a client owns one event loop
 * thread, serving its one connection. {@link Server#close()} and
 * {@link Connection#close()} are what give those threads back, and an application that opens
 * connections faster than it closes them is one that wanted its own bootstrap - see below.
 *
 * <p>The threads a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is handled on, which
 * are a second pool and not the loops above. They are deliberately not daemon threads, so a virtual
 * machine whose application has finished does not exit while any of them is still running, and each
 * of these two calls builds at most one such pool - one, for the one thing it opened, if its protocol
 * declares an offloaded phase at all, and none if it does not. Nothing else has to be remembered to
 * give a pool back either: the same two calls that give the loops back give any pool back with them,
 * and an application that only ever touches this class has stopped every thread this class started
 * once it has closed what each call handed it.
 *
 * <h2>What is checked before a socket is opened, and what cannot be</h2>
 *
 * <p>The protocol, the frame limit, the limit for waiting bytes and every argument being present are
 * checked first, before a thread is started or an address is bound, so a mistake in any of them is
 * reported at the call that made it and leaves nothing running behind it.
 *
 * <p>The listeners cannot be. A {@link ListenerFactory} is asked for a listener once per declared
 * phase while a connection is being installed, and a connection is what it needs to be asked at
 * all - so a factory that throws, and a factory that has no listener for some phase it is asked
 * about, are found when a connection arrives rather than when the bootstrap runs. For
 * {@link #client(Protocol, InetSocketAddress, int, ListenerFactory)} that is still inside the call,
 * because the connection it installs is the one it was asked for: the socket is connected by then,
 * and the failure closes it again before the call throws. For
 * {@link #server(Protocol, InetSocketAddress, int, ListenerFactory)} it is necessarily after the
 * socket is listening, once per accepted connection, and nothing here can bring it forward: the
 * refusal closes that one connection and leaves the server accepting the next one. Netty logs the
 * refusal where it happened, as a warning with the exception and its stack trace: through SLF4J
 * where a provider is bound, and otherwise through the next logging library Netty finds - with none
 * on the class path that is {@code java.util.logging}, which writes the warning to standard error.
 * The lines this framework writes itself, such as the checks at start-up and the warning about a
 * blocked event loop, go through SLF4J alone and are printed only where a provider is bound. This
 * class offers an application no other channel for a per-connection install failure to reach it:
 * the log line and the server accepting the next connection are all that is visible from outside.
 * A factory whose behavior depends on the phase it is handed is worth a test of its own for
 * exactly this reason.
 *
 * <h2>When to reach for {@link ConnexChannel} instead</h2>
 *
 * <p>This class does nothing an application could not write by hand, and it deliberately exposes no
 * way to configure the bootstrap it built. An application that already owns its event loop groups,
 * that needs a channel option, a TLS handler or a handler of its own beside the framework's, or that
 * serves many connections from one pool, keeps its own bootstrap and installs the protocol into the
 * channel with {@link ConnexChannel#install(Channel, ListenerFactory)}. That is the same engine
 * these two calls assemble, reached one layer lower down.
 *
 * <p>What comes with the engine on that path is the shutdown of it. A {@link ConnexChannel} an
 * application built itself may serve connections from more than one bootstrap, so nothing here can
 * know when its offloaded phases are finished with; whoever built it calls
 * {@link ConnexChannel#shutdownOffloadedDelivery()} when they are. These two calls can only do it on
 * their caller's behalf because each of them builds a channel of its own, for the one server or the
 * one connection it opened, and hands it to nothing else.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Both methods are static, hold nothing between calls and may be called from any thread. Both
 * block until the socket is bound or connected - a call is made from a thread that can afford to
 * wait, typically the one starting the application up - and a thread interrupted while it waits
 * keeps its interrupt flag and finishes the wait. What they hand back is safe to use from any
 * thread, which is {@link Connection}'s own promise and, for {@link Server}, that class's.
 *
 * {@snippet lang=java :
 * // One protocol definition, read by both ends, which use opposite halves of it.
 * PhaseId login = PhaseId.of("login");
 * Protocol protocol = new PacketRegistry()
 *         .declarePhase(login)
 *         .declareInitialPhase(login)
 *         .register(login, PacketDirection.TO_ACCEPTOR, 0x00, Hello.class, HelloListener.class, helloCodec)
 *         .register(login, PacketDirection.TO_INITIATOR, 0x00, Greeting.class, GreetingListener.class, greetingCodec)
 *         .build();
 *
 * // The server: one call, one listening socket, one listener built per accepted connection.
 * Connex.Server server = Connex.server(protocol, new InetSocketAddress(25565), 64 * 1024,
 *         (phase, connection) -> new ServerSideHandler(connection));
 *
 * // The client: one call, one connection, ready to send the moment it returns.
 * Connection connection = Connex.client(protocol, new InetSocketAddress("localhost", 25565), 64 * 1024,
 *         (phase, established) -> new ClientSideHandler(established));
 * connection.send(new Hello("ada"));
 *
 * // Both ends are shut down by closing what the call handed back.
 * connection.close();
 * server.close();
 * }
 *
 * @author Erik Pförtner
 * @see ConnexChannel
 * @see de.splatgames.aether.connex.api.connection.Connection
 * @since 0.1.0
 */
public final class Connex {

    /**
     * How long a shutdown started here waits for the loops it owns to stop before giving up on them,
     * matching the two seconds a connection's own close waits for its last write to leave.
     */
    private static final long SHUTDOWN_TIMEOUT_MILLIS = 2_000L;

    /**
     * How long a shutdown started here waits for a loop to go quiet before beginning it: not at all.
     *
     * <p>Netty's own default is two seconds of silence, which is meant for a pool an application
     * keeps handing work to while it shuts down. Nothing hands work to a group this class owns after
     * the socket it served has been closed, so the wait would be a wait for nothing.
     */
    private static final long SHUTDOWN_QUIET_PERIOD_MILLIS = 0L;

    /**
     * How many event loop threads a client owns: one, because it has one connection to serve and a
     * connection belongs to one loop for its whole life whatever the pool size is.
     */
    private static final int CLIENT_EVENT_LOOP_THREADS = 1;

    /**
     * Prevents instantiation.
     *
     * <p>The class is two entry points; an instance would hold nothing.
     */
    private Connex() {
    }

    /**
     * Opens a server socket, speaks this protocol on every connection it accepts, and hands back the
     * handle that closes it again.
     *
     * <p>The protocol is frozen and the arguments are checked before anything is opened, so a mistake
     * in them leaves no socket bound and no thread running. What cannot be checked that early is in
     * this class's own documentation, under "What is checked before a socket is opened, and what
     * cannot be": a listener factory is asked per accepted connection, and one that refuses closes
     * that connection rather than the server.
     *
     * <p>Every accepted connection reads {@link PacketDirection#TO_ACCEPTOR} and writes
     * {@link PacketDirection#TO_INITIATOR}, because this end accepted it.
     *
     * @param protocol       the definition every accepted connection speaks
     * @param address        the address to listen on, whose port may be zero for an ephemeral one,
     *                       which {@link Server#localAddress()} then reports
     * @param maxFrameLength the largest frame an accepted connection accepts or sends, in bytes, from
     *                       {@code 1} through {@code 2097151}, and normally the same number every
     *                       peer was built with
     * @param listeners      what builds the listener for each declared phase of each accepted
     *                       connection, asked once per phase per connection
     * @return the handle over the listening socket, the threads serving it and the pool any
     *         offloaded phase of this protocol is handled on
     * @throws NullPointerException     if the protocol, the address or the factory is {@code null}
     * @throws IllegalArgumentException if the frame limit is not greater than zero, or is larger than
     *                                  any length the wire format's three-byte length prefix can
     *                                  spell
     * @throws IOException              if the address could not be bound, which a port already in use
     *                                  reports as {@link java.net.BindException} and an unresolved
     *                                  address reports naming that address
     */
    public static @NotNull Server server(final @NotNull Protocol protocol,
                                         final @NotNull InetSocketAddress address,
                                         final int maxFrameLength,
                                         final @NotNull ListenerFactory listeners) throws IOException {
        return server(protocol, address, maxFrameLength, ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES, listeners);
    }

    /**
     * Opens a server socket as {@link #server(Protocol, InetSocketAddress, int, ListenerFactory)}
     * does, with a limit of the caller's own for the bytes that may wait to be written to each
     * accepted connection.
     *
     * <p>A connection whose peer reads more slowly than it is written to, or not at all, is closed
     * with {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics#PENDING_WRITES_ABOVE_LIMIT
     * AC4014} once more than {@code maxPendingWriteBytes} wait for it, as
     * {@link ConnexChannel#forProtocol(Protocol, PacketDirection, int, long)} describes. The overload
     * without this parameter uses {@link ConnexChannel#DEFAULT_MAX_PENDING_WRITE_BYTES}.
     *
     * {@snippet lang=java :
     * // A room of many members: at most 256 KiB wait for any one of them.
     * Connex.Server server = Connex.server(protocol, new InetSocketAddress(25565), 64 * 1024,
     *         256 * 1024, (phase, connection) -> new RoomListener(connection));
     * }
     *
     * @param protocol             the definition every accepted connection speaks
     * @param address              the address to listen on, whose port may be zero for an ephemeral one
     * @param maxFrameLength       the largest frame an accepted connection accepts or sends, in bytes,
     *                             from {@code 1} through {@code 2097151}
     * @param maxPendingWriteBytes how many bytes may wait to be written to one accepted connection's
     *                             peer, at least {@code maxFrameLength}
     * @param listeners            what builds the listener for each declared phase of each accepted
     *                             connection
     * @return the handle over the listening socket, the threads serving it and the pool any
     *         offloaded phase of this protocol is handled on
     * @throws NullPointerException     if the protocol, the address or the factory is {@code null}
     * @throws IllegalArgumentException if the frame limit is out of range, or the limit for waiting
     *                                  bytes is smaller than the frame limit
     * @throws IOException              if the address could not be bound
     * @since 0.1.1
     */
    public static @NotNull Server server(final @NotNull Protocol protocol,
                                         final @NotNull InetSocketAddress address,
                                         final int maxFrameLength,
                                         final long maxPendingWriteBytes,
                                         final @NotNull ListenerFactory listeners) throws IOException {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(listeners, "listeners");
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                maxFrameLength, maxPendingWriteBytes);
        // The transport is chosen here rather than named, once per server, and the same driver
        // supplies both the event loop and the channel type: Netty refuses a channel its event loop
        // cannot drive, and it refuses it at bind rather than at construction.
        final TransportDriver transport = Transports.select();
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(transport.ioHandlerFactory());
        final Set<Connection> connections = ConcurrentHashMap.newKeySet();
        try {
            final ChannelFuture bound = new ServerBootstrap()
                    .group(group)
                    .channel(transport.serverChannelType())
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel accepted) {
                            // An accepted channel is connected and its initializer runs on its own
                            // event loop before the first read, which is what install requires.
                            final Connection connection = connex.install(accepted, listeners);
                            connections.add(connection);
                            connection.onClose(closed -> connections.remove(closed));
                        }
                    })
                    .bind(address);
            return new Server(completed(bound, "The address " + address + " could not be bound."), group,
                    connections, connex);
        } catch (final IOException | RuntimeException | Error failure) {
            // Nothing was accepted here, so connex's own pool, if it has one, never handed an
            // executor out - shutdownOffloadedDelivery() answers that with an already-succeeded
            // future and touches nothing of its own, which is what makes calling it here cheap
            // regardless of whether this protocol declares an offloaded phase at all. It is called
            // regardless so that every way out of this method gives back everything the method
            // built, which is one invariant rather than a case analysis a later edit has to get
            // right again. shutDown(group) is in the finally below rather than beside this call so
            // that a failure from the shutdown above cannot replace the failure this method is
            // already reporting, or skip giving the event loop group back.
            try {
                stopOffloadThreads(connex);
            } finally {
                shutDown(group);
            }
            throw failure;
        }
    }

    /**
     * Opens a connection to a peer speaking this protocol, and hands back the connection itself.
     *
     * <p>The call returns once the socket is connected and the protocol is installed on it, so the
     * connection it hands back is ready to {@link Connection#send(de.splatgames.aether.connex.api.packet.Packet)}
     * through immediately, and a peer that speaks first is not read before there is anything to
     * decode it.
     *
     * <p>The connection reads {@link PacketDirection#TO_INITIATOR} and writes
     * {@link PacketDirection#TO_ACCEPTOR}, because this end opened it.
     *
     * <p>The event loop thread this call starts belongs to the connection and is given back when the
     * connection ends, however it ended: closing the connection is the whole of shutting a client
     * down, and nothing else has to be remembered to do it.
     *
     * <p>So are the threads an offloaded phase of this protocol is handled on, and by the same close.
     * This call builds the engine behind the connection for that one connection and hands it to
     * nothing else, so the connection ending is the end of everything that engine was built for and
     * there is no other connection left for stopping its threads to starve - which is what makes
     * {@link Connection#close()} the right place for it rather than a second call an application has
     * to remember. What that close does to work already handed over: a packet given to an offload
     * thread before it is handled rather than dropped part-way through a conversation, because the
     * shutdown is graceful - but the connection itself is closed first and the pool is stopped
     * second, so that packet is handled against a connection that has already ended. Anything its
     * listener tries to write back through {@link Connection#send(de.splatgames.aether.connex.api.packet.Packet)}
     * is discarded rather than sent, the same way any other send after close is; a listener's own
     * failure on that packet is discarded the same way, for the same reason. The close returns once
     * the shutdown has been asked for rather than once the last handler has finished. An application
     * that needs to know when the last of them has finished is one that builds its own
     * {@link ConnexChannel} and waits on {@link ConnexChannel#shutdownOffloadedDelivery()}.
     *
     * @param protocol       the definition this connection speaks
     * @param address        the address of the peer to connect to
     * @param maxFrameLength the largest frame this connection accepts or sends, in bytes, from
     *                       {@code 1} through {@code 2097151}, and normally the same number the peer
     *                       was built with
     * @param listeners      what builds the listener for each declared phase, asked once per phase
     *                       while this call installs the protocol
     * @return the connection speaking this protocol to that peer
     * @throws NullPointerException     if the protocol, the address or the factory is {@code null},
     *                                  or if the factory answers {@code null} for some phase
     * @throws IllegalArgumentException if the frame limit is not greater than zero, or is larger than
     *                                  any length the wire format's three-byte length prefix can
     *                                  spell, or if some phase's listener does not implement every
     *                                  listener interface an id registered in that phase and this
     *                                  connection's own reading direction declared
     * @throws RuntimeException         if the listener factory throws one while building a phase's
     *                                  listener, propagated exactly as it was thrown, or if the
     *                                  install finds the channel in a state it should never be in -
     *                                  the connection this call installs is the one it was asked
     *                                  for, so the refusal reaches this call rather than only a log,
     *                                  unlike the same refusal on {@link #server}
     * @throws IOException              if the peer could not be reached, which a refused connection
     *                                  reports as {@link java.net.ConnectException}
     */
    public static @NotNull Connection client(final @NotNull Protocol protocol,
                                             final @NotNull InetSocketAddress address,
                                             final int maxFrameLength,
                                             final @NotNull ListenerFactory listeners) throws IOException {
        return client(protocol, address, maxFrameLength, ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES, listeners);
    }

    /**
     * Opens a connection as {@link #client(Protocol, InetSocketAddress, int, ListenerFactory)} does,
     * with a limit of the caller's own for the bytes that may wait to be written to the peer.
     *
     * <p>Once more than {@code maxPendingWriteBytes} wait because the peer reads more slowly than it
     * is written to, the connection is closed with
     * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics#PENDING_WRITES_ABOVE_LIMIT
     * AC4014}. The overload without this parameter uses
     * {@link ConnexChannel#DEFAULT_MAX_PENDING_WRITE_BYTES}.
     *
     * @param protocol             the definition this connection speaks
     * @param address              the address of the peer to connect to
     * @param maxFrameLength       the largest frame this connection accepts or sends, in bytes, from
     *                             {@code 1} through {@code 2097151}
     * @param maxPendingWriteBytes how many bytes may wait to be written to the peer, at least
     *                             {@code maxFrameLength}
     * @param listeners            what builds the listener for each declared phase
     * @return the connection speaking this protocol to that peer
     * @throws NullPointerException     if the protocol, the address or the factory is {@code null},
     *                                  or if the factory answers {@code null} for some phase
     * @throws IllegalArgumentException if either limit is out of range, or if some phase's listener
     *                                  does not implement what that phase registers
     * @throws RuntimeException         if the listener factory throws one, or the install refuses the
     *                                  channel, as for the overload without the limit
     * @throws IOException              if the peer could not be reached
     * @since 0.1.1
     */
    public static @NotNull Connection client(final @NotNull Protocol protocol,
                                             final @NotNull InetSocketAddress address,
                                             final int maxFrameLength,
                                             final long maxPendingWriteBytes,
                                             final @NotNull ListenerFactory listeners) throws IOException {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(listeners, "listeners");
        final ConnexChannel connex = ConnexChannel.forOneConnection(protocol, PacketDirection.TO_INITIATOR,
                maxFrameLength, maxPendingWriteBytes);
        final TransportDriver transport = Transports.select();
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(CLIENT_EVENT_LOOP_THREADS,
                transport.ioHandlerFactory());
        Channel channel = null;
        try {
            // Reading is off until the protocol is installed: a channel that opened a connection has
            // no peer address to install against until the connect has finished, and bytes a peer
            // that speaks first sends in that window would reach a pipeline with nothing in it and
            // be dropped at its tail.
            channel = completed(new Bootstrap()
                    .group(group)
                    .channel(transport.clientChannelType())
                    .option(ChannelOption.AUTO_READ, false)
                    .handler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel connecting) {
                            // Nothing goes in here; the initializer exists because a client bootstrap
                            // requires a handler and removes itself once it has run.
                        }
                    })
                    .connect(address), "The peer at " + address + " could not be reached.");
            final Connection connection = installOnTheEventLoop(connex, channel, listeners);
            // The engine was built above for this one connection and handed to nothing else, so the
            // connection ending is the end of everything it serves and stopping its offload threads
            // here can starve no other connection. If that ever stops being true - if one of these
            // channels is ever shared - this hook is wrong and the shutdown belongs to whoever
            // shares it.
            connection.onClose(closed -> {
                stopOffloadThreads(connex);
                shutDown(group);
            });
            return connection;
        } catch (final IOException | RuntimeException | Error failure) {
            if (channel != null) {
                channel.close();
            }
            // shutDown(group) is in a finally so that a failure from shutting the offload pool down
            // cannot replace the failure this method is already reporting, or skip giving the event
            // loop group back.
            try {
                stopOffloadThreads(connex);
            } finally {
                shutDown(group);
            }
            throw failure;
        }
    }

    /**
     * Installs the protocol on the channel's own event loop and reads back what it produced.
     *
     * <p>{@link ConnexChannel#install(Channel, ListenerFactory)} belongs on the channel's event loop
     * and the caller is not on it, so the install is handed over as a task and waited for. Reading is
     * turned back on inside that same task, so nothing arrives between the install finishing and the
     * pipeline being ready to decode it.
     *
     * @param connex    the installer for the protocol this connection speaks
     * @param channel   the connected channel to install into
     * @param listeners what builds the listener for each declared phase
     * @return the connection the install produced
     * @throws IOException if the install failed with something that is neither an unchecked exception
     *                     nor an {@link Error}, which leaves the cause attached
     */
    private static @NotNull Connection installOnTheEventLoop(final @NotNull ConnexChannel connex,
                                                             final @NotNull Channel channel,
                                                             final @NotNull ListenerFactory listeners)
            throws IOException {
        final Future<Connection> installed = channel.eventLoop().submit(() -> {
            final Connection connection = connex.install(channel, listeners);
            channel.setOption(ChannelOption.AUTO_READ, true);
            return connection;
        });
        installed.awaitUninterruptibly();
        if (installed.isSuccess()) {
            return installed.getNow();
        }
        throw rethrown(installed.cause(), "The protocol could not be installed on " + channel + ".");
    }

    /**
     * Waits for a bind or a connect and answers with the channel it produced.
     *
     * <p>Package-private rather than {@code private} only so a test can drive it directly against a
     * future built over a channel that never reached registration - the shape Netty's own bootstrap
     * produces when a {@code channelFactory} throws before a channel exists to register, which this
     * class cannot provoke through its own public entry points without exhausting a real resource
     * such as file descriptors.
     *
     * @param future what the bootstrap returned
     * @param what   what failed, for the report a caller reads when the cause carries no message of
     *               its own
     * @return the channel, bound or connected
     * @throws IOException if the operation failed with something that is neither an unchecked
     *                     exception nor an {@link Error}, which leaves the cause attached
     */
    static @NotNull Channel completed(final @NotNull ChannelFuture future,
                                      final @NotNull String what) throws IOException {
        // Uninterruptibly, and Netty restores the interrupt flag before this returns: a caller
        // interrupted while a socket is being opened still has a socket to close afterwards, which a
        // wait that abandoned the future halfway would have leaked.
        future.awaitUninterruptibly();
        if (future.isSuccess()) {
            return future.channel();
        }
        final Channel channel = future.channel();
        // A channel that failed before it was ever registered - channelFactory.newChannel() itself
        // threw - answers eventLoop() with an IllegalStateException rather than a usable one, and
        // close() reaches eventLoop() on the way to doing nothing. Closing it would replace the
        // real cause below with that IllegalStateException instead of reporting it; a channel this
        // call actually registered is always safe to close and is closed so nothing is left bound.
        if (channel.isRegistered()) {
            channel.close();
        }
        throw rethrown(future.cause(), what);
    }

    /**
     * Turns what a Netty future failed with into something this class's own signature declares.
     *
     * <p>An {@link IOException} is thrown as it stands, because opening a socket is what these calls
     * do and the JDK's own type for a refused connection or an occupied port is what a caller catches
     * for it. A {@link ChannelException} and an {@link UnresolvedAddressException} are network
     * failures in spirit even though Netty and the JDK spell them unchecked, so both are wrapped as
     * the {@link IOException} this method's own callers already declare - carrying the cause's own
     * message when it has one, and {@code what} when it does not, which is the case
     * {@code UnresolvedAddressException} always leaves for this method to fill, since its own
     * {@code getMessage()} answers {@code null} and names neither the address nor the operation. Any
     * other unchecked failure is thrown as it stands, because it is a mistake in the call rather than
     * in the network. Anything else is wrapped in an {@link IOException} built from {@code what},
     * so that nothing leaves these methods that their signatures do not name.
     *
     * @param cause what the future failed with, or {@code null} if it was cancelled, which nothing
     *              here does
     * @param what  what failed, for the report a caller reads when the cause carries no message of
     *              its own
     * @return the exception to throw, so that a caller can write {@code throw rethrown(...)} and the
     *         compiler can see that the path ends
     * @throws RuntimeException if the cause was one other than a {@link ChannelException} or an
     *                          {@link UnresolvedAddressException}, rethrown rather than wrapped
     * @throws Error            if the cause was one, rethrown rather than wrapped
     */
    private static @NotNull IOException rethrown(final @Nullable Throwable cause,
                                                 final @NotNull String what) {
        if (cause instanceof final IOException socketFailure) {
            return socketFailure;
        }
        if (cause instanceof ChannelException || cause instanceof UnresolvedAddressException) {
            final String message = cause.getMessage() != null ? cause.getMessage() : what;
            return new IOException(message, cause);
        }
        if (cause instanceof final RuntimeException mistake) {
            throw mistake;
        }
        if (cause instanceof final Error fatal) {
            throw fatal;
        }
        return new IOException(what, cause);
    }

    /**
     * Gives back the threads of the offloaded phases of an engine this class built, without waiting
     * for them to stop and without a quiet period, for the same reason {@link #shutDown} has none:
     * it is called once every connection the engine served has ended.
     *
     * @param connex the engine whose offload threads are to stop
     */
    private static void stopOffloadThreads(final @NotNull ConnexChannel connex) {
        connex.shutdownOffloadedDelivery(SHUTDOWN_QUIET_PERIOD_MILLIS, SHUTDOWN_TIMEOUT_MILLIS,
                TimeUnit.MILLISECONDS);
    }

    /**
     * Gives back the threads of a group this class started, without waiting for them to stop.
     *
     * @param group the event loop group to shut down
     */
    private static void shutDown(final @NotNull EventLoopGroup group) {
        group.shutdownGracefully(SHUTDOWN_QUIET_PERIOD_MILLIS, SHUTDOWN_TIMEOUT_MILLIS,
                TimeUnit.MILLISECONDS);
    }

    /**
     * A listening socket opened by {@link Connex#server(Protocol, InetSocketAddress, int, ListenerFactory)},
     * and the threads serving it.
     *
     * <p>There is nothing here to accept a connection with and nothing to enumerate the accepted
     * ones: a connection announces itself to the {@link ListenerFactory} the server was built with,
     * which is handed the {@link Connection} while it is being installed and is where an application
     * keeps whatever it wants to keep about it. What this handle is for is the two things nothing
     * else can answer - which address the socket actually bound to, and shutting it down again.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Both methods may be called from any thread and {@link #close()} may be called any number of
     * times.
     *
     * {@snippet lang=java :
     * // Port zero binds an ephemeral port, and this is how a caller learns which one.
     * Connex.Server server = Connex.server(protocol, new InetSocketAddress(0), 64 * 1024, listeners);
     * int port = server.localAddress().getPort();
     *
     * // Later: the socket stops listening and the threads are given back.
     * server.close();
     * }
     *
     * @author Erik Pförtner
     * @see Connex#server(Protocol, InetSocketAddress, int, ListenerFactory)
     * @since 0.1.0
     */
    public static final class Server implements AutoCloseable {

        /**
         * The listening socket, which this class closes and otherwise never hands out.
         */
        private final Channel listening;

        /**
         * The event loop group serving the listening socket and every connection accepted on it.
         */
        private final EventLoopGroup group;

        /**
         * Every connection this server has accepted and not yet seen end, so {@link #close()} can
         * close each one the same way a caller closes one directly rather than letting the group
         * shutdown below force them closed with whatever was already handed to
         * {@link Connection#send} still unsent.
         */
        private final Set<Connection> connections;

        /**
         * The engine every accepted connection was installed from, held for the one thing this class
         * has to do with it: stopping the threads its offloaded phases are handled on.
         *
         * <p>Owned exclusively, which is what makes stopping them this handle's business at all. The
         * server call that built this one built it for this server and passed it to nothing but its
         * own {@code childHandler}, so no connection outside this server was ever installed from it
         * and none can be starved by stopping it. An application that shares one engine across
         * bootstraps has built that engine itself and keeps the shutdown with it - see
         * {@link ConnexChannel#shutdownOffloadedDelivery()}.
         */
        private final ConnexChannel connex;

        /**
         * Holds what one server call opened.
         *
         * @param listening   the socket that is already bound
         * @param group       the group serving it, owned by this handle from here on
         * @param connections the connections accepted so far, shared with the childHandler that
         *                    keeps adding to and removing from it
         * @param connex      the engine every accepted connection is installed from, owned by this
         *                    handle from here on
         */
        private Server(final @NotNull Channel listening, final @NotNull EventLoopGroup group,
                       final @NotNull Set<Connection> connections, final @NotNull ConnexChannel connex) {
            this.listening = listening;
            this.group = group;
            this.connections = connections;
            this.connex = connex;
        }

        /**
         * Returns the address this server is listening on.
         *
         * <p>The address the socket actually bound to rather than the one it was asked for, so a
         * server built on port zero reports the ephemeral port the operating system chose.
         *
         * @return the bound address
         */
        public @NotNull InetSocketAddress localAddress() {
            return (InetSocketAddress) this.listening.localAddress();
        }

        /**
         * Stops listening, ends the connections this server accepted and gives its threads back.
         *
         * <p>Idempotent, safe from any thread, and asynchronous the way
         * {@link Connection#close()} is: it returns once the shutdown has been requested rather than
         * once every connection has actually ended. The listening socket stops accepting first,
         * asynchronously and without this call waiting for that to finish, before the connections
         * accepted so far are read into the list this call actually closes - a connection accepted
         * concurrently with this call, after that list was read, is not in it and is not covered by
         * this call at all; it is closed only when a later call to this method reads a list that
         * includes it, or by the group shutdown below once that connection's own loop is torn down.
         * Every connection in the list this call did read is then closed the same way a caller closes
         * one directly - each gets its own up-to-two-second drain for whatever was already handed to
         * {@link Connection#send} before this call - and only once every one of them has actually
         * ended, or that bound has passed, do the event loop threads themselves stop; a zero-length
         * quiet period on the group shutdown would otherwise force every still-registered connection
         * closed the moment this call reached it, the exact failure of already-sent packets this
         * class exists to avoid. A connection's own close listeners run as those connections end, so
         * an application that has cleaning up to do does it there rather than after this call.
         *
         * <p>The threads any offloaded phase of this server's protocol was handled on stop with
         * them, and stop last, after every connection this call closed has ended: a packet of such a
         * phase that arrived while the pool was already stopping would end its own connection rather
         * than be handled. What was already handed to an offload thread before this call is handled
         * rather than dropped part-way through a conversation, which is what makes the shutdown
         * graceful - but every connection this call closed has, by then, already ended, so that
         * packet is handled against a connection that is no longer there. Anything its listener
         * tries to write back through {@link Connection#send} is discarded rather than sent, the same
         * way any other send after close is; a listener's own failure on that packet is discarded the
         * same way, for the same reason. This call returns once the shutdown has been asked for
         * rather than once the last handler has finished - the same asynchrony every other thing this
         * method does has. Those threads are not daemon threads, so this is what lets a virtual
         * machine that has closed its server exit; a caller who needs to know when the last handler
         * has actually finished builds its own {@link ConnexChannel} and waits on
         * {@link ConnexChannel#shutdownOffloadedDelivery()}, which this class holds privately and
         * does not hand out.
         */
        @Override
        public void close() {
            this.listening.close();
            final List<Connection> accepted = new ArrayList<>(this.connections);
            if (accepted.isEmpty()) {
                giveBackTheThreads();
                return;
            }
            final AtomicInteger remaining = new AtomicInteger(accepted.size());
            for (final Connection connection : accepted) {
                connection.onClose(closed -> {
                    if (remaining.decrementAndGet() == 0) {
                        giveBackTheThreads();
                    }
                });
                connection.close();
            }
        }

        /**
         * Gives back both sets of threads this server started, in the order that leaves neither a
         * connection nor a packet behind.
         *
         * <p>Called once every accepted connection has ended, which is usually on the thread that
         * saw the last of them end rather than on the caller of {@link #close()}. Neither shutdown
         * is waited for, which is what makes the thread it is called on nobody's problem: waiting on
         * the offload pool is the one thing that has a wrong thread to do it from, and
         * {@link ConnexChannel#shutdownOffloadedDelivery()} documents which one. The event loop
         * group's own shutdown is in a {@code finally} so that a failure from stopping the offload
         * pool cannot skip giving the event loop group back, which would be exactly the leak this
         * class exists to close.
         */
        private void giveBackTheThreads() {
            try {
                stopOffloadThreads(this.connex);
            } finally {
                shutDown(this.group);
            }
        }

        /**
         * Returns a description naming the address this server is listening on.
         *
         * @return a description for a log line rather than for parsing
         */
        @Override
        public @NotNull String toString() {
            return "Connex.Server[listening=" + this.listening.localAddress() + "]";
        }
    }
}
