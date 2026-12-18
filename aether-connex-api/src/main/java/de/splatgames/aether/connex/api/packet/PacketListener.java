package de.splatgames.aether.connex.api.packet;

/**
 * The common root of every listener a protocol declares, and deliberately without a single method.
 *
 * <p>A protocol does not listen for "a packet". It listens for a login request, for a keep-alive,
 * for one chunk of state - each with its own fields and its own answer - and the interface that
 * receives them is written by whoever defines the protocol. This type exists so {@link Packet} has
 * a bound to name in {@code Packet<L extends PacketListener>}, and so the framework has one word
 * for "something a packet can be handed to". It has nothing else to do. The emptiness below is the
 * design and not an unfinished part of it, which is why it is worth this many words.
 *
 * <h2>Why there is no method here</h2>
 *
 * <p>The property worth having in this model is that adding a packet to a phase is a compile error
 * in every listener that has not handled it, rather than a packet that silently arrives nowhere.
 * That property comes from exactly one place: a listener interface whose every method is abstract.
 * Add {@code void onLogout(Logout packet)} to such an interface and every class implementing it
 * stops compiling until it says what a logout does.
 *
 * <p>This type cannot carry that property, and it must not look as though it does. It cannot know
 * one packet-specific method, because at this level no packet exists yet: packets are declared by
 * a user, in a module this one has never seen and cannot name. What is built here is the shape
 * that <em>permits</em> the guarantee. The guarantee itself is delivered by the per-protocol
 * listener interface, one level up, and by nothing else.
 *
 * <h2>The rule that follows for a listener you write</h2>
 *
 * <p><strong>Declare no default method on a listener interface.</strong> A default is precisely
 * the thing that turns the compile error back into silence: a listener that inherits
 * {@code default void onLogout(Logout packet) {}} keeps compiling when the packet is added, and
 * the first sign that nobody handles a logout is a peer waiting for an answer that is never sent.
 * The convenience is real and it costs the only guarantee this model has, so it is not offered
 * here either - a default method on this type would be inherited by every listener in every
 * protocol at once, which is the same mistake with a wider blast radius.
 *
 * <p>The same reasoning rules out a "catch-all" method here, whatever it were called. A method
 * taking {@code Packet<?>} could accept any packet, so a listener that implemented it would
 * compile forever, and the packet it received could not be dispatched to anything specific
 * without a cast. That is the design this interface exists to make unnecessary.
 *
 * {@snippet lang=java :
 * // Written by whoever defines the protocol: one abstract method per packet in one
 * // phase and one direction, no defaults, no catch-all.
 * public interface LoginListener extends PacketListener {
 *
 *     void onLoginRequest(LoginRequest packet);
 *
 *     void onLoginSuccess(LoginSuccess packet);
 * }
 *
 * // Adding a packet to that phase adds one abstract method above, and this class stops
 * // compiling until it answers for it. That is where the guarantee actually lives.
 * public final class LoginHandler implements LoginListener {
 *
 *     @Override
 *     public void onLoginRequest(LoginRequest packet) {
 *         // ... answer the request
 *     }
 *
 *     @Override
 *     public void onLoginSuccess(LoginSuccess packet) {
 *         // ... move the connection on
 *     }
 * }
 * }
 *
 * <h2>Why this is not sealed</h2>
 *
 * <p>A {@code sealed} interface names its direct implementors in a {@code permits} clause, and all
 * of them must be compiled alongside it. Every listener that will ever exist is declared by a user
 * of this framework, in a module this one does not know about, so there is no clause to write. No
 * exhaustive {@code switch} over a listener is possible anywhere, by construction rather than by
 * oversight, and nothing in this framework needs one.
 *
 * @author Erik Pförtner
 * @see Packet
 * @since 0.1.0
 */
public interface PacketListener {
}
