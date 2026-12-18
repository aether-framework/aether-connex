package de.splatgames.aether.connex.core.internal.jfr;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Throttle;

/**
 * Records that a packet arrived under an id the connection's current phase and direction register
 * nothing under, and was therefore not delivered.
 *
 * <p>This is the question an operator asks about a connection that closed for no visible reason and
 * about one that is quietly dropping traffic: which id arrived, in which phase, reading which way.
 * It is committed on the one path that refuses a packet for its id, before that path takes the
 * phase's policy, so every rejection is recorded whether the policy closed the connection, dropped
 * the frame or called back into application code. A frame refused for any other reason - a codec
 * that would not take the bytes, a body with trailing bytes after it, a listener that threw - is
 * not this event: those are failures of a packet the phase does register, and they arrive as
 * exceptions carrying their own diagnostic codes.
 *
 * <h2>Why the fields are strings and an int</h2>
 *
 * <p>{@link jdk.jfr.Event} records the Java primitives plus {@code String}, {@code Thread} and
 * {@code Class}, and silently drops a field of any other type: no compiler error, no runtime
 * failure, just a field that is absent from every recording. A
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId} field and a
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} field would both be dropped
 * exactly that way, so each is carried as its {@code name()}. The packet id is already an
 * {@code int} and is recorded as one.
 *
 * <h2>No stack trace</h2>
 *
 * <p>Unlike {@link PhaseChangedEvent}, this event is recorded without one. The stack at a rejection
 * is always the same dispatcher reading a frame off the same handler and names nothing the fields
 * below do not, while the event is triggered by whatever a peer chose to send - a phase that
 * answers an unexpected packet by dropping it can be made to emit this event as fast as the peer
 * can write frames, and a stack walk apiece is a cost a peer would be choosing.
 *
 * <h2>Disabled by default, and throttled even when named</h2>
 *
 * <p>This is the one trace a {@code Drop} policy leaves at all: it raises no exception, reports no
 * diagnostic code and never closes the connection, so a recording of this event is the only record
 * that a rejection happened. That is exactly why it must not be left at the platform's own default.
 * A drop policy paired with any recording an operator starts for an unrelated reason - {@code jcmd
 * JFR.start} or {@code -XX:StartFlightRecording} with no arguments both leave a JFR event enabled
 * unless it says otherwise - turns a peer that writes unregistered packet ids as fast as the socket
 * allows into an unbounded generator of committed events, growing the repository without limit or,
 * where a size limit is set, evicting the JVM's own GC and allocation events out of the retained
 * window at the peer's convenience. {@link Enabled @Enabled(false)} keeps this event off unless an
 * operator asks for it by name, and {@link Throttle @Throttle("100/s")} bounds it even then, so the
 * one diagnostic this policy leaves costs an operator nothing until they have asked for it, and
 * costs the connection nothing unbounded once they have.
 *
 * <h2>What it costs when nothing is recording</h2>
 *
 * <p>Nothing, and not by the grace of the compiler. {@link #isRecording()} answers off a shared
 * instance that is allocated once when this class is initialized and never committed, so the
 * refusal path allocates nothing at all while the event is disabled - rather than allocating an
 * event object and hoping escape analysis removes it, which is what the shape the JDK documents
 * does. {@code JfrEmissionCostTest} in this module measures both emission sites at zero bytes with
 * the events disabled.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance belongs to the call that made it and is committed on the thread that made it,
 * which is the connection's own event loop. The shared instance behind {@link #isRecording()} is
 * read-only and carries no connection's data.
 *
 * {@snippet lang=java :
 * try (Recording recording = new Recording()) {
 *     recording.enable("de.splatgames.aether.connex.PacketRejected");
 *     recording.start();
 *
 *     // Run the connections whose refusals are the question.
 *
 *     recording.stop();
 *     recording.dump(Path.of("connex.jfr"));
 * }
 * }
 *
 * @author Erik Pförtner
 * @see PhaseChangedEvent
 * @since 0.1.0
 */
@Name("de.splatgames.aether.connex.PacketRejected")
@Label("Packet Rejected")
@Category({"Aether Connex", "Connection"})
@Description("A packet arrived under an id its phase and direction register nothing under.")
@StackTrace(false)
@Enabled(false)
@Throttle("100/s")
public final class PacketRejectedEvent extends Event {

    /**
     * The one instance {@link #isRecording()} asks, never committed and never carrying a
     * connection's data.
     *
     * <p>{@code shouldCommit()} reads the event type's own configuration - enabled, threshold,
     * throttle - rather than anything written on the instance, so one instance answers for every
     * call site and no call site has to allocate an event to find out that nothing would record it.
     */
    private static final PacketRejectedEvent PROBE = new PacketRejectedEvent();

    /**
     * The connection the packet arrived on, as its channel's globally unique identity.
     *
     * <p>The same value is written into {@link PhaseChangedEvent#connection}, so the two events for
     * one connection can be read together - which is what turns a run of refusals into the phase
     * change that preceded them.
     */
    @Label("Connection")
    @Description("The globally unique identity of the channel this connection speaks over.")
    public String connection;

    /**
     * The name of the phase this frame's dispatch was resolved against, which is the phase the
     * frame arrived in rather than whatever the connection has since moved into.
     */
    @Label("Phase")
    @Description("The name of the phase the packet arrived in.")
    public String phase;

    /**
     * The name of the direction this connection reads, which is fixed for the connection's life and
     * is half of what decides whether an id is registered.
     */
    @Label("Direction")
    @Description("The name of the direction this connection reads.")
    public String direction;

    /**
     * The id the peer sent, which is whatever it chose to send and is not registered in the phase
     * and direction above.
     */
    @Label("Packet Id")
    @Description("The packet id the peer sent.")
    public int packetId;

    /**
     * Creates an event whose fields are yet to be written.
     *
     * <p>Public for symmetry with {@link PhaseChangedEvent}, whose caller sits in another package;
     * nothing outside this framework has a reason to construct one.
     */
    public PacketRejectedEvent() {
    }

    /**
     * Returns whether a recording is running with this event enabled.
     *
     * <p>Asked before the refusal path reads anything it would put on the event, because reading a
     * channel's identity into a field nobody will record is work with no reader on a path a peer
     * can drive. Gated on {@link #shouldCommit()} rather than {@link #isEnabled()}: the latter
     * ignores a threshold, so with one set it answers {@code true} while every commit is filtered
     * out afterward, which would still pay for the read this method exists to skip. Both are plain
     * field reads with no allocation, so switching does not change what this method costs.
     *
     * @return {@code true} if committing an event would record it, {@code false} otherwise
     */
    public static boolean isRecording() {
        return PROBE.shouldCommit();
    }
}
