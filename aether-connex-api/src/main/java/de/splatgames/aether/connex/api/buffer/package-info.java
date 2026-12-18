/**
 * The protocol-shaped view of a byte buffer, where every read that could allocate is bounded.
 *
 * <p>{@link de.splatgames.aether.connex.api.buffer.PacketBuffer} is the only sink a packet is
 * written into and the only source a packet is read back out of. That is the whole reason it
 * exists: a length field on the wire is attacker-controlled input driving an allocation, and the
 * place to stop a peer from turning one into a handle on the server's heap is the single method
 * that reads it. There is no {@code readString()} without a limit and no unbounded overload kept
 * for convenience, because the one call site that forgot is the one that matters.
 *
 * <h2>The Netty allowlist</h2>
 *
 * <p>This module depends on {@code netty-buffer} and nothing else from Netty, and this is the
 * package that spends that dependency: the buffer type appears in signatures every user
 * implements, so it cannot be avoided, but the engine, the transports and TLS can be and are. The
 * {@code maven-enforcer-plugin} rejects any other Netty artifact in this module at the validate
 * phase, before anything is compiled, and an architecture rule rejects a reference to one
 * afterwards.
 *
 * <p>Adding to that allowlist is possible and sometimes correct. It is a line in the enforcer
 * configuration, which means it shows up in a diff instead of happening quietly.
 *
 * <h2>{@code Writable} lives here, and only for one reason</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.buffer.Writable} declares one method,
 * {@code write(PacketBuffer)}, and it is the capability {@code api.packet} and {@code api.codec} both
 * rest on without resting on each other: {@link de.splatgames.aether.connex.api.packet.Packet}
 * extends it, and
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder) Codec.decoding} is bound to it instead of to a
 * packet, because this package is the one layer both
 * of those already depend on and neither may depend on the other. Nothing about {@code Writable} is
 * packet-shaped - a value that is not a packet and never travels a wire may implement it too - and
 * that is what makes it belong beside {@link de.splatgames.aether.connex.api.buffer.PacketBuffer}
 * rather than inside either of the packages it lets talk past each other.
 *
 * <p>That is also the whole of what this package exists to receive from above it. A type belongs
 * here when {@code api.packet} and {@code api.codec} both need to depend on it without depending on
 * each other, not merely because one of them needs somewhere to put something the other cannot see -
 * the second reading would make this package the place anything gets hoisted to once it is
 * inconvenient to keep where it started, and nothing here holds that line but the judgment of
 * whoever writes the next one. A future addition earns its place by naming the two packages it sits
 * between, in a comment as direct as this one, rather than by fitting the compile.
 */
package de.splatgames.aether.connex.api.buffer;
