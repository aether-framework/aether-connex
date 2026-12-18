/**
 * The three families of things that can be wrong, the codes they carry, the collector that reports
 * a whole build's worth of mistakes at once, and the layout a type writes itself out in when a
 * person is going to read it.
 *
 * <h2>Three families, told apart by type</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} means the
 * developer built the protocol wrong, and it surfaces when the protocol is built rather than when
 * the first bad byte arrives.
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} means the peer
 * misbehaved, which is a normal operating condition on a public port.
 * {@link de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException} is the third:
 * neither the developer nor the peer did anything wrong, but a live connection was asked to take a
 * move at a phase boundary it is not, right now, in a position to take. None of the three shares a
 * supertype below {@code RuntimeException} with either of the others on purpose: a caller that has
 * to read a message to tell a bug from a bad packet, or either from a connection that simply is not
 * ready yet, is looking at a defect.
 *
 * <h2>Codes, and the catalog they are allocated from</h2>
 *
 * <p>Every diagnostic carries a {@link de.splatgames.aether.connex.api.diagnostic.DiagnosticCode},
 * rendered as {@code AC####}, so that a search for the number a log line printed finds exactly one
 * explanation. {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} is the one catalog
 * those numbers are allocated in, and a code is never reused once published.
 *
 * <h2>Collected, not reported one at a time</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.diagnostic.CollectedProblems} gathers every mistake
 * found while a protocol is defined, each one a
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostic} carrying what is wrong, what to do
 * instead and the caller's own source location, and raises them together. Failing on the first of
 * six mistakes means six builds.
 *
 * <h2>Saying what something is, rather than what went wrong</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.diagnostic.Describable} is the one thing here that
 * reports no mistake. It is the shape a type takes when it writes out everything it holds - a
 * headline, its parts under it, their details under those - for a reader who has more room than a
 * log line gives. It sits in this package because a description is diagnostic output and because
 * this package reaches only {@code de.splatgames.aether.connex.api.protocol}, which is what lets a
 * type in any other package implement it: a protocol does, and so may a type in another module, so
 * that two descriptions are one shape rather than two that happen to agree today.
 *
 * <h2>Why the packet context does not live here</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.protocol.PacketContext} says which phase, which
 * direction and which packet id a violation was raised about, and it sits one package below rather
 * than beside the exception that carries it. The same three values answer a second question -
 * which packet no phase expected, which
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} hands to a callback - and
 * that package reaches none of the others, so a value declared there can be named from anywhere in
 * the module while a value declared here could not be named from a policy callback at all. This
 * package depending on {@code de.splatgames.aether.connex.api.protocol} is the direction that keeps
 * the four acyclic, and naming the context through it costs nothing that was not already spent.
 */
package de.splatgames.aether.connex.api.diagnostic;
