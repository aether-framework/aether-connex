package de.splatgames.aether.connex.api.packet;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import org.jetbrains.annotations.NotNull;

/**
 * A message that dispatches itself to its listener, and carries a write side of its own besides.
 *
 * <p>Two methods, and a protocol is written in terms of them. {@link #handle(PacketListener)} calls
 * the one method on the listener that this packet is the argument of, and it is the method the
 * engine actually calls. {@link Writable#write(PacketBuffer) write}, inherited from
 * {@link Writable}, is this class's own way of putting its fields on the wire, and it is available
 * to whatever a registration names as this packet's
 * {@link de.splatgames.aether.connex.api.codec.Codec} - a codec whose {@code encode} simply calls
 * it, which is the usual case - but the engine writes an outgoing packet through the registered
 * codec's {@code encode} and never by calling {@code write} on it directly. {@code encode} and
 * {@link de.splatgames.aether.connex.api.codec.Codec#decode decode} are the one pair this framework
 * requires to round-trip with each other; {@code write} has no such tie to whichever codec a
 * registration happens to name. Everything else about a packet - which id it carries, which phase
 * and direction it belongs to, how it is decoded - is decided where it is registered, not on the
 * packet itself, so the same class can be registered in more than one place whose dispatch target is
 * {@code L} or a subtype of it, and none of it has to be repeated in every implementation. What is
 * not legal is registering the same class under two ids in one phase and direction: the engine finds
 * a packet's id from the class of the instance it is handed, and two ids for one class leave it with
 * no rule for choosing between them, which is refused when the protocol is built.
 *
 * <h2>Double dispatch, and why the listener type sits on the interface</h2>
 *
 * <p>The type parameter is on {@code Packet<L extends PacketListener>}, the way it is on
 * {@link java.lang.Comparable}, and not on {@code handle}. A concrete packet binds it to the one
 * listener interface it belongs to - {@code class LoginRequest implements Packet<LoginListener>} -
 * and its override of {@code handle} may then narrow the parameter to {@code LoginListener} and
 * call a method that exists only there.
 *
 * <p>Written the other way round, as a method-scoped {@code <L extends PacketListener> void
 * handle(L listener)}, any caller could pass any listener whatsoever, and the body could not reach
 * a packet-specific method without an unchecked cast. That cast would sit in the one type every
 * user of this framework implements, which is not a trade worth making for a shorter signature. It
 * compiles today and shows its cost the first time two packets dispatch to two different listener
 * interfaces.
 *
 * <p>One consequence of putting the type parameter on the interface is permanent: a single class
 * cannot implement {@code Packet<PlayListener>} and {@code Packet<ConfigListener>} at once unless
 * one of those listener interfaces extends the other - {@code implements Packet<PlayListener>,
 * Packet<ConfigListener>} does not compile otherwise, because a class cannot implement the same
 * generic interface twice with two different type arguments. A packet class may be registered in
 * more than one phase, or in either direction, wherever the dispatch target is {@code L} or a
 * subtype of {@code L} - but not twice in the same phase and direction, which
 * {@code PacketRegistry.register}'s own diagnostic {@code AC1013} refuses, for the reason given
 * above: the engine has one instance and needs one id from it. A packet that genuinely needs to
 * reach two unrelated listener interfaces needs a third interface extending both, or two separate
 * packet classes.
 *
 * <p>This does not eliminate the unchecked cast the double dispatch needs; it moves it to a single
 * place. Something has to hold a packet before it knows which listener interface it targets - an
 * engine dispatching a registered packet holds it as {@code Packet<?>} and cannot call
 * {@code handle} without narrowing it first, typically {@code ((Packet<PacketListener>)
 * packet).handle(listener)}. If a packet was registered against the wrong listener interface, that
 * cast surfaces as a raw {@link ClassCastException} thrown from a synthetic bridge method inside the
 * engine's own code - neither a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} nor a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, because it
 * happens on the dispatch path rather than at build time or from a misbehaving peer.
 * Concentrating the cast at one dispatch site, instead of leaving
 * one in every {@code handle} implementation, is the actual gain over a method-scoped type
 * variable - not its removal - and it is why the packet registry's protocol build is required to
 * verify the binding from the generic interface before that dispatch site is ever reached.
 *
 * <h2>There is no read here, and that is not an omission</h2>
 *
 * <p>Decoding is supplied when a packet type is registered, as a function from a buffer to an
 * instance, and it is deliberately not a method on this interface. A Java interface cannot require
 * a constructor or a {@code static} factory of its implementors, so "every packet is decodable"
 * has no spelling here that a compiler would enforce. The abstraction that does carry the read side
 * is {@link de.splatgames.aether.connex.api.codec.Codec}, which sits beside this package rather
 * than above or below it: a packet may not name a codec and a codec may not name a packet, because
 * neither knows the other exists until a registration pairs them. An instance {@code read} method
 * would need an already-constructed packet to read into, so it would be a second way to build one
 * that nothing ever calls. Look for the other half at registration.
 *
 * <h2>The write side is inherited from {@code Writable}</h2>
 *
 * <p>A packet is a {@link Writable}: the write half is declared one layer down, in the package the
 * buffer itself lives in, and a packet neither adds to it nor changes it. That is what lets
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder) Codec.decoding} build this packet's codec out of a
 * read half alone: a codec may not name a packet,
 * but it may name the capability every packet has, and the write it calls is this one. A packet class
 * that never registers a codec built that way is unaffected; nothing about the supertype obliges an
 * implementation to do anything it was not already doing.
 *
 * <p>What that settles is the write half and only the write half. A decoder that reads the fields
 * back in a different order, or under a different limit, than this {@code write} put them in has no
 * round trip, and nothing in the pairing can see that - so a test that calls {@code write} directly
 * still proves nothing about what the wire carries, and the four properties every codec in this
 * project is held to are what does.
 *
 * <h2>The buffer is the only way out</h2>
 *
 * <p>{@code write} accepts a {@link PacketBuffer} and this interface offers no other sink: no
 * {@code ByteBuf}, no {@code byte[]}, no stream. That is what makes the buffer's limits
 * unavoidable rather than merely available. A string or a byte array written through the buffer is
 * length-prefixed by a variable-length integer that refuses anything a three-byte prefix cannot
 * name, so no single length-prefixed field can carry more than that prefix can name - that refusal
 * happens at the write. It bounds one field at a time, not the packet as a whole: nothing here stops
 * an implementation from calling {@code writeByteArray} a hundred times, each individually within
 * the per-field limit. The size of the whole frame is a limit the framing layer applies: each end
 * is built with a largest frame length, the writing end refuses a packet whose frame would be longer,
 * and the reading end refuses such a frame from its peer with {@code AC2011}.
 *
 * <h2>Why this is not sealed</h2>
 *
 * <p>A {@code sealed} interface names its direct implementors in a {@code permits} clause, and all
 * of them must be compiled alongside it. Packets are declared by users of this framework, in
 * modules this one has never seen, so sealing would make it impossible to write a packet at all.
 * No exhaustive {@code switch} over a packet is possible anywhere in this framework, by
 * construction rather than by oversight.
 *
 * <h2>Thread safety</h2>
 *
 * <p>This interface promises nothing on behalf of an implementation. A packet is normally built,
 * written and discarded without ever being shared, and an implementation that is immutable needs
 * no further thought. {@code handle} runs wherever dispatch for its phase runs: on the connection's
 * event loop by default, or on an offloaded executor if that phase was registered with offloading
 * turned on - offloading is opt-in per phase, not per packet or per listener, and that choice is
 * made where the phase is registered, not here. {@code write} is different in kind, not just in
 * degree: it sits on the encoding path, is never dispatched to a listener, and no offload setting
 * moves it anywhere, so an implementation of {@code write} must not block regardless of how any
 * phase is configured.
 *
 * <h2>Not {@code Serializable}</h2>
 *
 * <p>Neither this interface nor {@link PacketListener} extends {@link java.io.Serializable}. A
 * packet is built fresh by the decoder supplied at registration and is never expected to survive a
 * JVM boundary as a serialized object - the wire representation {@code write} produces already is
 * that boundary. Adding the marker later is a compatible change; removing it once some
 * implementation has actually been serialized is not, so nothing here commits to it ahead of a real
 * need. {@code PacketTest} pins this reasoning with an assertion named for it, so a later addition
 * has to be a deliberate edit rather than an accident.
 *
 * {@snippet lang=java :
 * // The listener interface belongs to the protocol, not to this framework.
 * public interface LoginListener extends PacketListener {
 *     void onLoginRequest(LoginRequest packet);
 * }
 *
 * public record LoginRequest(String username, int protocolVersion)
 *         implements Packet<LoginListener> {
 *
 *     // The read side names this same bound, so a value this constructor accepts always decodes.
 *     static final int MAX_USERNAME_BYTES = 16;
 *
 *     public LoginRequest {
 *         final int encodedLength = username.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
 *         if (encodedLength > MAX_USERNAME_BYTES) {
 *             throw new IllegalArgumentException(
 *                     "username is " + encodedLength + " UTF-8 bytes, more than the "
 *                             + MAX_USERNAME_BYTES + " bytes the read side allows");
 *         }
 *     }
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(username());
 *         buffer.writeVarInt(protocolVersion());
 *     }
 *
 *     @Override
 *     public void handle(LoginListener listener) {
 *         listener.onLoginRequest(this);   // the packet knows which method it is
 *     }
 * }
 *
 * // The read side uses the same constant, so nothing this record accepted can fail here: the two
 * // sides agree on the bound instead of one of them discovering it from the other.
 * LoginRequest decode(PacketBuffer buffer) {
 *     return new LoginRequest(buffer.readString(LoginRequest.MAX_USERNAME_BYTES),
 *             buffer.readVarInt());
 * }
 * }
 *
 * @param <L> the listener interface this packet dispatches to, which a concrete packet binds to
 *            the one interface declaring a method that takes it
 * @author Erik Pförtner
 * @see PacketListener
 * @see PacketBuffer
 * @see Writable
 * @since 0.1.0
 */
public interface Packet<L extends PacketListener> extends Writable {

    /**
     * Hands this packet to the listener, by calling the one method on it that takes this packet.
     *
     * <p>An implementation is a single call - {@code listener.onLoginRequest(this)} - and nothing
     * else. It performs no work of its own, because the packet decides <em>which</em> method
     * answers it and the listener decides <em>what</em> the answer is; a body that starts doing
     * the work itself has moved the protocol's behavior into the message.
     *
     * @param listener the listener this packet is dispatched to
     */
    void handle(@NotNull L listener);
}
