package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps the first failure a listener raised on either end of one tier, so that the tier can raise
 * it from its {@code closeTheTier()} instead of letting it pass unseen.
 *
 * <p>A listener that throws ends its connection: the dispatcher fires the throwable into the pipeline
 * and closes the channel. Nothing hands it to the test. At the local and the socket tier it reached
 * only Netty's last handler, which logs it, and at the embedded tier the relay caught it and dropped
 * it. A test whose listener failed an assertion was therefore green at all three tiers. This class
 * sits right behind the dispatcher of each end and keeps the first such throwable, then passes it on
 * unchanged, so what happened before still happens.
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
     * The name the recording handler is added under, right behind the dispatcher.
     *
     * <p>Not a slot of {@link PipelineSlots}: it is this testkit's own and never part of a pipeline
     * outside a test.
     */
    static final String HANDLER_NAME = "connex-testkit-listener-failures";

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
     * Adds the recording handler to an end, right behind its dispatcher.
     *
     * <p>Called on the end's event loop, right after the protocol was installed into it, which is
     * the first moment its dispatcher exists. Right behind the dispatcher rather than at the end of
     * the pipeline, so that nothing a later release adds behind the dispatcher can take a failure
     * away before it is recorded.
     *
     * @param channel the end, with the protocol already installed
     */
    void watch(final @NotNull Channel channel) {
        channel.pipeline().addAfter(PipelineSlots.PACKET_DISPATCHER, HANDLER_NAME, new Recorder());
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
     * The handler behind each dispatcher: records, then passes the throwable on unchanged.
     */
    private final class Recorder extends ChannelInboundHandlerAdapter {

        /**
         * Records the throwable and passes it on.
         *
         * @param ctx   this handler's own position in the pipeline
         * @param cause what the dispatcher fired
         */
        @Override
        public void exceptionCaught(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
            record(cause);
            ctx.fireExceptionCaught(cause);
        }
    }
}
