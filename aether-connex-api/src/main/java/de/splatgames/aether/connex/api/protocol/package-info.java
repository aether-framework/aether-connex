/**
 * The coordinates a packet registration is filed under, the value that names one packet by them,
 * and everything a phase declares about itself.
 *
 * <p>{@link de.splatgames.aether.connex.api.protocol.PhaseId} names a phase, and a connection sits
 * in exactly one of them at a time.
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} says whether a packet is sent
 * towards the peer that opened the connection or towards the one that accepted it. Together they
 * are the key a packet id is unique within, which is why a definition can reuse id {@code 0x00} in
 * every phase and in both directions without collision.
 * {@link de.splatgames.aether.connex.api.protocol.PacketContext} is the three of them as one value,
 * because none of them identifies a packet on its own.
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} is the answer to an id
 * that is registered in no phase this connection is in: close, drop, or hand the context to a
 * callback, and closing when nobody said.
 * {@link de.splatgames.aether.connex.api.protocol.SecurityLevel} is the other thing a phase
 * declares beside that policy: what it requires of the channel underneath it, which is a
 * requirement a definition can be checked against long before any connection exists.
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode} is a third: where the packets of a
 * phase are handled, on the connection's event loop or on one thread that connection keeps to
 * itself, and there is no value for handling them out of order. A phase declares one and it is
 * readable off the built protocol, through {@code Protocol.attributes(phase).dispatchMode()};
 * whether a connection itself can report it is a later release's work. No delivery moves a packet
 * off the event loop yet, so a listener must not block whatever its phase declared.
 *
 * <p>{@link de.splatgames.aether.connex.api.protocol.PhaseAttributes} is those three as one value,
 * and it is what a phase declaration takes. Each of the three is optional and independent of the
 * others, so a declaration naming them a parameter at a time would need a form for every
 * combination of them - eight forms for three attributes, sixteen for four - and every one of those
 * forms would have to be written, read and documented before anybody had declared a phase with it.
 * Carried together they cost a later attribute one method on this value and no argument on any call
 * already written. That is not the reason
 * {@link de.splatgames.aether.connex.api.protocol.PacketContext} is one value: a context holds three
 * things none of which identifies a packet on its own, and this holds three a phase names in any
 * combination or leaves alone entirely.
 *
 * <p>Nothing here reads a byte, allocates a buffer or reports a problem. That is what makes this
 * the one package in the module that depends on none of the others: a phase and a direction are
 * named before anything is encoded, and every other package here is free to name them in a
 * signature. It is also what decides where the context and the policy live. A policy callback is
 * told which packet was refused, so it has to name the context; a package that reaches nothing can
 * only name a type declared in it, and the same reach is what lets the diagnostic package name the
 * context from the other side.
 */
package de.splatgames.aether.connex.api.protocol;
