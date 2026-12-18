/**
 * Custom {@code jdk.jfr} events for the connection lifecycle.
 *
 * <p>Each event here is committed from the one production path it documents itself against - a
 * phase change, or a packet a phase does not register - never from a test constructing one directly.
 * A caller asks {@code isRecording()} before doing any work the event would need, so nothing in this
 * package costs a per-packet path anything while no recording is listening for it.
 *
 * <p>Flight recorder enablement is a property of the JVM, not of a {@link jdk.jfr.Recording}
 * instance: {@code Recording.enable(Class)} changes what the event type itself will commit for
 * every recording running in this process, including one started by an unrelated test. This module's
 * own tests hold to that by filtering the events they read back to the one connection they drove,
 * and by disabling both custom events explicitly in every recording that measures allocation rather
 * than the events themselves - see {@code CostRecordingSupport} in this module's test sources. Surefire
 * runs this module's tests without parallelism, which is what keeps two of these tests from racing to
 * enable and disable the same event types at once; a unit that turns that on later has to account for
 * this package specifically.
 */
package de.splatgames.aether.connex.core.internal.jfr;
