package de.splatgames.aether.connex.core.internal.jfr;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * Records that one connection left the phase it was in and entered the one that follows it.
 *
 * <p>A phase change is the coarsest thing that happens to a connection and the hardest to
 * reconstruct afterwards: every packet that arrives is decoded against the phase in force at that
 * position in the stream, so a connection that ended up in the wrong phase explains a run of
 * refusals that otherwise look like a codec fault. This event is committed once, by the one caller
 * that moves all three copies of a connection's phase, and only after all three have moved - so an
 * event in a recording is a change that happened rather than one that was asked for.
 *
 * <h2>Why the fields are strings</h2>
 *
 * <p>{@link jdk.jfr.Event} records the Java primitives plus {@code String}, {@code Thread} and
 * {@code Class}, and silently drops a field of any other type: no compiler error, no runtime
 * failure, just a field that is absent from every recording. A
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId} field would be dropped exactly that way,
 * so the two phases are carried as their {@code name()} and the connection as its channel's own
 * identity.
 *
 * <h2>No stack trace</h2>
 *
 * <p>{@link PacketRejectedEvent} argues that a stack walk here would be a cost a peer gets to
 * schedule, and the same argument reaches this event too: a protocol that declares a transition
 * cycle and a listener that moves the connection once per packet - exactly what this module's own
 * {@code bouncingProtocol} test fixture builds - lets a peer trigger one commit, and one stack walk
 * apiece, for every packet it sends. The stack at a phase change is always {@code
 * PhaseSwitch.enterPhase} under {@code Connection.enterPhase} under whichever listener asked for the
 * move, and names nothing the three fields above do not. A default {@code @StackTrace(true)} would
 * have to buy an operator something the fields do not already give them to be worth a walk a peer
 * can drive on the connection's own event loop, and nothing here does.
 *
 * <h2>What it costs when nothing is recording</h2>
 *
 * <p>Nothing, and not by the grace of the compiler. {@link #isRecording()} answers off a shared
 * instance that is allocated once when this class is initialized and never committed, so a call
 * site that asks before it builds anything allocates nothing at all while the event is disabled -
 * rather than allocating an event object and hoping escape analysis removes it, which is what the
 * shape the JDK documents does. {@code JfrEmissionCostTest} in this module measures both emission
 * sites at zero bytes with the events disabled.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance belongs to the call that made it and is committed on the thread that made it,
 * which is the connection's own event loop. The shared instance behind {@link #isRecording()} is
 * read-only and carries no connection's data.
 *
 * {@snippet lang=java :
 * try (Recording recording = new Recording()) {
 *     recording.enable("de.splatgames.aether.connex.PhaseChanged");
 *     recording.start();
 *
 *     // Run the connections whose phase changes are the question.
 *
 *     recording.stop();
 *     recording.dump(Path.of("connex.jfr"));
 * }
 * }
 *
 * @author Erik Pförtner
 * @see PacketRejectedEvent
 * @since 0.1.0
 */
@Name("de.splatgames.aether.connex.PhaseChanged")
@Label("Phase Changed")
@Category({"Aether Connex", "Connection"})
@Description("A connection left one protocol phase and entered another.")
@StackTrace(false)
public final class PhaseChangedEvent extends Event {

    /**
     * The one instance {@link #isRecording()} asks, never committed and never carrying a
     * connection's data.
     *
     * <p>{@code shouldCommit()} reads the event type's own configuration - enabled and threshold -
     * rather than anything written on the instance, so one instance answers for every call site and
     * no call site has to allocate an event to find out that nothing would record it.
     */
    private static final PhaseChangedEvent PROBE = new PhaseChangedEvent();

    /**
     * The connection this change happened on, as its channel's globally unique identity.
     *
     * <p>The same value is written into {@link PacketRejectedEvent#connection}, so the two events
     * for one connection can be read together.
     */
    @Label("Connection")
    @Description("The globally unique identity of the channel this connection speaks over.")
    public String connection;

    /**
     * The name of the phase the connection was in, which is the phase the transition was legal
     * from.
     */
    @Label("From Phase")
    @Description("The name of the phase the connection left.")
    public String fromPhase;

    /**
     * The name of the phase the connection is in now, and the one the next frame is decoded
     * against.
     */
    @Label("To Phase")
    @Description("The name of the phase the connection entered.")
    public String toPhase;

    /**
     * Creates an event whose fields are yet to be written.
     *
     * <p>Public because the caller that commits it sits in another package; nothing outside this
     * framework has a reason to construct one.
     */
    public PhaseChangedEvent() {
    }

    /**
     * Returns whether a recording is running with this event enabled.
     *
     * <p>Asked before an emission site reads anything it would put on the event, because reading a
     * channel's identity into a field nobody will record is work with no reader. Gated on
     * {@link #shouldCommit()} rather than {@link #isEnabled()}: the latter ignores a threshold, so
     * with one set it answers {@code true} while every commit is filtered out afterward, which
     * would still pay for the read this method exists to skip. Both are plain field reads with no
     * allocation, so switching does not change what this method costs.
     *
     * @return {@code true} if committing an event would record it, {@code false} otherwise
     */
    public static boolean isRecording() {
        return PROBE.shouldCommit();
    }
}
