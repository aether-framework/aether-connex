package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.channel.Channel;
import io.netty.channel.DefaultChannelPipeline;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.AttributeKey;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps the first failure a listener raised on either end of one tier, so that the tier can raise
 * it from its {@code closeTheTier()} instead of letting it pass unseen.
 *
 * <p>A listener that throws ends its connection: the dispatcher fires the throwable into the pipeline
 * and closes the channel. Nothing hands it to the test. At the local and the socket tier it reached
 * only Netty's last handler, which logs it, and at the embedded tier the relay caught it and dropped
 * it. A test whose listener failed an assertion was therefore green at all three tiers.
 *
 * <p>This class keeps the first such throwable where it ends: at the tail of the pipeline. The local
 * and the socket tier open their channels as the subclasses nested here, whose pipeline records what
 * reaches its tail and then logs it as before. The embedded tier records what an end's
 * {@code writeInbound} throws, which is the same throwable recorded by the embedded channel's own
 * tail. No handler is added to any pipeline: a pipeline of this framework holds only the slots
 * {@link de.splatgames.aether.connex.PipelineSlots} names, and the one slot left free belongs to the
 * test.
 *
 * <p>Two kinds of throwable are left alone, because a test provokes them on purpose or cannot avoid
 * them. A {@link ProtocolViolationException} is the framework refusing what a peer sent, which is
 * what a test of a refusal is about. An {@link IOException} is the transport reporting a connection
 * the other end has already closed, which a socket test sees whenever one end closes while the other
 * is still writing. Everything else - an assertion that failed inside a listener, an exception a
 * listener or a codec threw - is a failure of the code under test.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Safe from any thread: the handler runs on each end's event loop, and the tier reads and clears
 * the record from the thread running the test.
 *
 * @author Erik Pförtner
 * @since 0.1.1
 */
final class ListenerFailures {

    /**
     * Where a channel opened by a tier finds the record its pipeline's tail writes into.
     *
     * <p>An attribute rather than a field of the channel subclasses below: a channel creates its
     * pipeline inside its own constructor, before a field of a subclass is assigned.
     */
    private static final AttributeKey<ListenerFailures> RECORD =
            AttributeKey.valueOf(ListenerFailures.class, "record");

    /**
     * The first failure recorded since the tier was connected, or {@code null} if there was none.
     */
    private final AtomicReference<Throwable> first = new AtomicReference<>();

    /**
     * Creates an empty record.
     */
    ListenerFailures() {
    }

    /**
     * Makes a channel opened as one of the subclasses below record into this record.
     *
     * <p>Called on the end's event loop before the protocol is installed into it, so a failure of the
     * very first packet is recorded too.
     *
     * @param channel the end
     */
    void watch(final @NotNull Channel channel) {
        channel.attr(RECORD).set(this);
    }

    /**
     * Records a throwable if it is the first failure of the code under test.
     *
     * @param failure what reached the pipeline or the relay
     */
    void record(final @NotNull Throwable failure) {
        if (failure instanceof ProtocolViolationException || failure instanceof IOException) {
            return;
        }
        this.first.compareAndSet(null, failure);
    }

    /**
     * Returns the first recorded failure and forgets it, so it is raised once.
     *
     * @return the first failure since the last call, or {@code null} if there was none
     */
    @Nullable Throwable take() {
        return this.first.getAndSet(null);
    }

    /**
     * Raises the first recorded failure, if there was one.
     *
     * <p>An unchecked exception or an error is raised as itself, so an assertion that failed inside a
     * listener reaches the test report as the assertion it was, with its expected and actual values.
     * A checked exception, which a listener can only throw by cheating the compiler, is wrapped.
     *
     * @param alreadyRaised a throwable that is already on its way out of the caller, which is not
     *                      raised a second time, or {@code null}
     * @throws RuntimeException the recorded failure, if it is unchecked
     * @throws Error            the recorded failure, if it is an error
     * @throws AssertionError   wrapping the recorded failure, if it is checked
     */
    void raise(final @Nullable Throwable alreadyRaised) {
        final Throwable failure = take();
        if (failure == null || failure == alreadyRaised) {
            return;
        }
        if (failure instanceof final RuntimeException unchecked) {
            throw unchecked;
        }
        if (failure instanceof final Error error) {
            throw error;
        }
        throw new AssertionError("A listener of this test failed.", failure);
    }

    /**
     * Raises the first recorded failure while another throwable is already leaving the caller, by
     * adding it to that throwable as suppressed.
     *
     * @param leaving what the caller is already throwing
     */
    void attachTo(final @NotNull Throwable leaving) {
        final Throwable failure = take();
        if (failure != null && failure != leaving) {
            leaving.addSuppressed(failure);
        }
    }

    /**
     * Returns a pipeline that records what reaches its tail into the record of its channel, then
     * handles it as every pipeline does.
     *
     * @param channel the channel the pipeline belongs to
     * @return the pipeline
     */
    private static @NotNull DefaultChannelPipeline recordingPipeline(final @NotNull Channel channel) {
        return new DefaultChannelPipeline(channel) {
            @Override
            protected void onUnhandledInboundException(final @NotNull Throwable cause) {
                final ListenerFailures record = channel().attr(RECORD).get();
                if (record != null) {
                    record.record(cause);
                }
                super.onUnhandledInboundException(cause);
            }
        };
    }

    /**
     * The in-memory channel of the local tier, with a recording pipeline.
     */
    static final class RecordingLocalChannel extends LocalChannel {

        /**
         * Creates the initiating end.
         */
        RecordingLocalChannel() {
        }

        /**
         * Creates the accepting end for a connection the server channel accepted.
         *
         * @param parent the server channel
         * @param peer   the initiating end
         */
        private RecordingLocalChannel(final @NotNull LocalServerChannel parent, final @NotNull LocalChannel peer) {
            super(parent, peer);
        }

        @Override
        protected @NotNull DefaultChannelPipeline newChannelPipeline() {
            return recordingPipeline(this);
        }
    }

    /**
     * The in-memory server channel of the local tier, which accepts as {@link RecordingLocalChannel}.
     */
    static final class RecordingLocalServerChannel extends LocalServerChannel {

        @Override
        protected @NotNull LocalChannel newLocalChannel(final @NotNull LocalChannel peer) {
            return new RecordingLocalChannel(this, peer);
        }
    }

    /**
     * The socket of the socket tier, with a recording pipeline.
     */
    static final class RecordingNioSocketChannel extends NioSocketChannel {

        /**
         * Creates the initiating end.
         */
        RecordingNioSocketChannel() {
        }

        /**
         * Creates the accepting end for a socket the server channel accepted.
         *
         * @param parent the server channel
         * @param socket the accepted socket
         */
        private RecordingNioSocketChannel(final @NotNull Channel parent, final @NotNull SocketChannel socket) {
            super(parent, socket);
        }

        @Override
        protected @NotNull DefaultChannelPipeline newChannelPipeline() {
            return recordingPipeline(this);
        }
    }

    /**
     * The listening socket of the socket tier, which accepts as {@link RecordingNioSocketChannel}.
     *
     * <p>It accepts the way {@link NioServerSocketChannel} does - one connection per call, none when
     * nothing is waiting - and wraps the accepted socket in the recording subclass. An accepted
     * socket that cannot be wrapped is closed rather than left open.
     */
    static final class RecordingNioServerSocketChannel extends NioServerSocketChannel {

        @Override
        protected int doReadMessages(final @NotNull List<Object> accepted) throws Exception {
            final SocketChannel socket = javaChannel().accept();
            if (socket == null) {
                return 0;
            }
            try {
                accepted.add(new RecordingNioSocketChannel(this, socket));
                return 1;
            } catch (final Throwable failure) {
                socket.close();
                throw failure;
            }
        }
    }
}
