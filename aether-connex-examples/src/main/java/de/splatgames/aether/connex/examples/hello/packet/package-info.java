/**
 * The two packets this example exchanges, and the listener interface each one is dispatched to.
 *
 * <p>{@link de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket} travels to the accepting end
 * and is dispatched to a {@link de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloListener};
 * {@link de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket} travels to the initiating end
 * and is dispatched to a
 * {@link de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingListener}. This mirrors
 * {@code de.splatgames.aether.connex.api.packet}, which likewise holds {@code Packet} and
 * {@code PacketListener} together rather than in two packages: a packet and the interface it is
 * handed to are one concern, not two.
 *
 * <p>This package depends on nothing else in this example. A packet names no codec and no protocol
 * definition, because how it is decoded and where it is registered are settled elsewhere, and a
 * listener interface names only the packet it receives.
 */
package de.splatgames.aether.connex.examples.hello.packet;
