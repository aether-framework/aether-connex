package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Answers the question this framework is asked most often - why a packet did not arrive - in one
 * line per rejection.
 *
 * <p>A packet whose id the phase it arrived in registers nothing under is refused by
 * {@link PacketDispatcher}, and under
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#drop()} that refusal
 * raises no exception, reports no diagnostic code and closes no connection. This class turns that
 * silence into a sentence: the id, the phase the frame arrived in, the direction the connection
 * reads, the policy that applied, and every phase and direction the protocol does register that id
 * in. The last of those is the part that turns a mystery into an obvious mistake, because a client
 * and a server built against tables that drifted apart show up as the same id sitting in the phase
 * next door, or in the same phase under the other direction.
 *
 * <h2>Off unless an operator turns it on</h2>
 *
 * <p>The line goes to a logger named after this class, at {@code TRACE}, which is the one level no
 * mainstream binding enables from its own default configuration. That is a decision rather than
 * caution: the rejection path is driven by the peer, so anything on it that is on by default is
 * something a peer can make a deployment do. An operator diagnosing a packet that never arrived
 * turns this one logger up and gets the answer on the connection's next attempt.
 *
 * <h2>What bounds it</h2>
 *
 * <p>A peer can send ids nothing registers as fast as the socket allows, and under the dropping
 * policy the connection is never closed, so a line per rejection would be a peer's way of filling a
 * disk. Two bounds apply together, not one. {@link #REPORTS_PER_CONNECTION} lines is the whole
 * budget one {@link PacketDispatcher} ever hands to the facade: the last of them says so, and every
 * rejection after it is silent however many arrive. That count is held on the dispatcher, and a
 * dispatcher is built once per connection - so it bounds one connection's lifetime and nothing
 * longer. A peer that reconnects gets a fresh dispatcher and a fresh count, which is exactly why a
 * second, process-wide budget exists: {@link #acquireProcessWideBudget()} refills
 * {@value #LINES_PER_SECOND} tokens every second, shared by every connection in this JVM, the same
 * shape {@code PacketRejectedEvent}'s own {@code @Throttle("100/s")} gives the JFR event on this
 * same path. A reconnect resets the first bound and cannot touch the second.
 *
 * <p>The budget is spent by every line handed to the facade, not by every line an operator actually
 * sees: {@link Logger#isTraceEnabled()} answers only what this JVM's binding was configured with,
 * and says nothing about a filter or a queue policy attached further down the chain. A line the
 * level admits but an appender's own threshold or a full asynchronous queue then discards still
 * spent both budgets, and neither budget is restored by turning the level off and back on - once
 * {@link #REPORTS_PER_CONNECTION} or {@value #LINES_PER_SECOND} lines have been handed over, an
 * operator who was not listening at the time cannot tell "this connection refused nothing more" from
 * "this connection's allowance is gone".
 *
 * <h2>Performance</h2>
 *
 * <p>Nothing is read, scanned, formatted or allocated unless {@link #isReporting()} has answered
 * true. The caller asks first and this class works second, because the facade's placeholder form
 * evaluates its arguments, boxes the primitives among them and gathers the lot into an array before
 * the level is looked at inside the call - so a level nobody enabled would still cost an array and
 * a boxed id per rejected packet. {@link #report} asks again itself before it reads anything, so a
 * caller that skips its own guard costs one field read rather than a scan and a string.
 * {@code RejectionLoggingCostTest} in this module measures both halves of that rather than arguing
 * them.
 *
 * <p>A line that is written costs one scan of
 * {@link de.splatgames.aether.connex.api.registry.Protocol#registrations()} and the text built out
 * of what it found. That is real work on the per-packet rejection path, which is why the
 * per-connection budget above is a fixed count rather than a rate: a count a connection cannot
 * outlive bounds the total, where a rate only bounds the slope - and it is also why the process-wide
 * budget exists on top of it, because a count reset by every reconnect is not a bound on a peer that
 * reconnects.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Everything a line says is a function of the
 * {@link de.splatgames.aether.connex.api.registry.Protocol} handed in, so there is nothing per
 * connection to copy and nothing to publish - which is also why no per-connection instance of this
 * exists to be built. How many lines one connection has left is the caller's own field, written on
 * the caller's own event loop. The process-wide budget is the one piece of state this class does
 * hold, shared and updated lock-free by every connection's thread through
 * {@link #acquireProcessWideBudget()}.
 *
 * {@snippet lang=java :
 * // Asked first, so that a level nobody turned on costs one branch and nothing else.
 * if (RejectionReporter.isReporting()) {
 *     RejectionReporter.report(protocol, 0x2A, PhaseId.of("login"), PacketDirection.TO_ACCEPTOR,
 *             UnexpectedPacketPolicy.drop(), false);
 * }
 *
 * // Packet id 42 arrived in phase "login" reading TO_ACCEPTOR, which registers nothing under that
 * // id, and that phase answers an unexpected packet with drop. That id is registered in phase
 * // "play" reading TO_ACCEPTOR.
 * }
 *
 * @author Erik Pförtner
 * @see PacketDispatcher
 * @since 0.1.0
 */
public final class RejectionReporter {

    /**
     * How many lines one connection is ever worth, however many packets it refuses.
     *
     * <p>Eight is enough to show a pattern - one id over and over, or a handful of ids belonging to
     * the phase next door - and small enough that a peer sending nothing but unregistered ids for
     * an hour costs eight lines rather than a partition.
     */
    public static final int REPORTS_PER_CONNECTION = 8;

    /**
     * The logger an operator turns up to {@code TRACE} to get these lines, named after this class so
     * that the one path worth enabling can be enabled without enabling the framework.
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(RejectionReporter.class);

    /**
     * Roughly what a line comes to once the phases are named, so that the text is built into one
     * array rather than into three.
     */
    private static final int TYPICAL_LINE = 256;

    /**
     * How many lines the process-wide budget refills every second, shared by every connection this
     * JVM is holding open, on purpose the same number {@code PacketRejectedEvent}'s own
     * {@code @Throttle("100/s")} gives the JFR event on this same path.
     */
    static final int LINES_PER_SECOND = 100;

    /**
     * The width of the window {@link #acquireProcessWideBudget()} refills, expressed against
     * {@link #clock} so a test can advance the window without a real second passing.
     */
    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(1);

    /**
     * The wall clock {@link #acquireProcessWideBudget()} reads. Package-private so a test can step it
     * by hand instead of sleeping a real second per assertion; production code never assigns it and
     * it is never {@code null} outside a test that forgot to restore it.
     */
    static LongSupplier clock = System::nanoTime;

    /**
     * The process-wide window {@link #acquireProcessWideBudget()} spends from, updated lock-free
     * because every connection's own event loop thread can reach it at once.
     */
    private static final AtomicReference<Window> PROCESS_WIDE_WINDOW =
            new AtomicReference<>(new Window(clock.getAsLong(), 0));

    private RejectionReporter() {
    }

    /**
     * Returns whether a line produced now would actually be written.
     *
     * <p>Asked by the caller, before anything is read for the line, rather than left to the facade:
     * the facade checks the level inside the call, which is after the arguments have been evaluated
     * and gathered, and this path has to cost nothing at all when nobody is listening.
     *
     * @return {@code true} if this class's own logger is enabled at {@code TRACE}
     */
    public static boolean isReporting() {
        return LOGGER.isTraceEnabled();
    }

    /**
     * Spends one token of the process-wide budget, or answers that none is left this second.
     *
     * <p>This is the bound a reconnect cannot reset. {@link #REPORTS_PER_CONNECTION} is held on a
     * {@link PacketDispatcher}, and {@code ConnexChannel.install} builds one dispatcher per
     * connection, so a peer that closes and reconnects gets a fresh count every time - a hundred
     * connections cost a dispatcher's whole per-connection allowance each, not one allowance shared
     * between them. This budget is a fixed-window counter kept once for the whole JVM: it refills
     * {@value #LINES_PER_SECOND} tokens at the start of every {@link #WINDOW_NANOS}-wide window and
     * answers {@code false} for the rest of it once that window's tokens are spent, whichever
     * connection is asking and however many dispatchers have been built since the window opened.
     *
     * <p>Called by {@link PacketDispatcher#reportTheRejection} after its own two cheaper checks -
     * the per-connection count and {@link #isReporting()} - because acquiring here is the one of the
     * three that has to coordinate across threads and is worth trying last.
     *
     * @return {@code true} if a token was taken and the caller may go on to build and log a line,
     *         {@code false} if this second's process-wide budget is already spent
     */
    static boolean acquireProcessWideBudget() {
        final long now = clock.getAsLong();
        while (true) {
            final Window current = PROCESS_WIDE_WINDOW.get();
            final Window window = now - current.startNanos() >= WINDOW_NANOS
                    ? new Window(now, 0)
                    : current;
            if (window.used() >= LINES_PER_SECOND) {
                PROCESS_WIDE_WINDOW.compareAndSet(current, window);
                return false;
            }
            final Window next = new Window(window.startNanos(), window.used() + 1);
            if (PROCESS_WIDE_WINDOW.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    /**
     * Clears the process-wide budget and, if it was replaced, the test clock behind it.
     *
     * <p>Test-only. The budget is a single window shared by the whole JVM, so without this a flood
     * driven by one test would spend tokens a later test in the same fork then finds already gone.
     */
    static void resetProcessWideBudgetForTests() {
        PROCESS_WIDE_WINDOW.set(new Window(clock.getAsLong(), 0));
    }

    /**
     * One process-wide window: when it opened, and how many of this second's tokens are already
     * spent.
     *
     * @param startNanos the {@link #clock} reading this window opened at
     * @param used        how many of this window's {@value #LINES_PER_SECOND} tokens are already
     *                    spent
     */
    private record Window(long startNanos, int used) {
    }

    /**
     * Writes the one line that says why a packet was refused.
     *
     * <p>Called only when {@link #isReporting()} has already answered true, and asks again itself:
     * a caller is expected to guard the process-wide budget and the per-connection count before
     * calling this, but a second answer to the level costs one field read, and paying it here is
     * what keeps this method's own contract true instead of resting on every caller getting its own
     * guard right.
     *
     * @param protocol      the definition the connection speaks, scanned once for every phase and
     *                      direction that registers this id
     * @param packetId      the id the peer sent, which is whatever it chose to send
     * @param arrivalPhase  the phase the frame arrived in, which is the phase that registers nothing
     *                      under that id in this direction
     * @param direction     the direction the connection that refused the frame reads
     * @param policy        the answer that phase gives to a packet it does not register, named as
     *                      {@code close}, {@code drop} or {@code custom}
     * @param lastOnThisConnection whether this is the last line this connection is allowed, so that
     *                             a reader is told the silence afterwards is a budget rather than an
     *                             absence of rejections
     * @throws NullPointerException if any reference argument is {@code null}
     */
    public static void report(final @NotNull Protocol protocol,
                              final int packetId,
                              final @NotNull PhaseId arrivalPhase,
                              final @NotNull PacketDirection direction,
                              final @NotNull UnexpectedPacketPolicy policy,
                              final boolean lastOnThisConnection) {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(arrivalPhase, "arrivalPhase");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(policy, "policy");
        if (!isReporting()) {
            return;
        }
        final StringBuilder line = new StringBuilder(TYPICAL_LINE);
        line.append("Packet id ").append(packetId)
                .append(" arrived in phase \"").append(arrivalPhase.name())
                .append("\" reading ").append(direction)
                .append(", which registers nothing under that id, and that phase answers an ")
                .append("unexpected packet with ").append(policy).append(". ");
        appendWhereTheIdIsRegistered(line, protocol, packetId);
        if (lastOnThisConnection) {
            line.append(" That is the last of the ").append(REPORTS_PER_CONNECTION)
                    .append(" unexpected packets this connection will report, however many more ")
                    .append("arrive: a peer sending ids nothing registers must not be able to write ")
                    .append("a log line per frame.");
        }
        LOGGER.trace(line.toString());
    }

    /**
     * Appends the sentence naming every phase and direction that does register the id, or the one
     * saying that nothing does.
     *
     * <p>No registration is filtered out. The lookup that failed proved only that this one phase and
     * this one direction register nothing under the id, so every registration the scan finds is
     * somewhere else by construction - including the same phase under the opposite direction, which
     * is the single likeliest real mistake and the one a scan filtering by phase name would throw
     * away.
     *
     * @param line     the line being built, appended to and never read
     * @param protocol the definition to scan, in the phase, direction and id order it holds
     * @param packetId the id to look for
     */
    private static void appendWhereTheIdIsRegistered(final @NotNull StringBuilder line,
                                                     final @NotNull Protocol protocol,
                                                     final int packetId) {
        final List<Protocol.Registration> registrations = protocol.registrations();
        int named = 0;
        for (int index = 0; index < registrations.size(); index++) {
            final Protocol.Registration registration = registrations.get(index);
            if (registration.packetId() != packetId) {
                continue;
            }
            line.append(named == 0 ? "That id is registered in phase \"" : ", phase \"")
                    .append(registration.phase().name())
                    .append("\" reading ").append(registration.direction());
            named++;
        }
        if (named == 0) {
            line.append("That id is registered in no phase of this protocol, in either direction.");
        } else {
            line.append('.');
        }
    }
}
