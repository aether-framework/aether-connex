/**
 * The message a protocol is written in terms of, and the interface it hands itself to.
 *
 * <p>{@link de.splatgames.aether.connex.api.packet.Packet} has two methods: one writes the packet's
 * fields into a buffer, the other calls the single method on a listener that this packet is the
 * argument of. {@link de.splatgames.aether.connex.api.packet.PacketListener} is the bound that
 * second method names, and the framework's one word for "the thing a packet is delivered to".
 * Everything else about a packet - which id it carries, which phase and direction it belongs to,
 * how it is decoded - is decided where it is registered rather than on the packet itself.
 *
 * <p>This package depends on {@code de.splatgames.aether.connex.api.buffer} and on nothing else in
 * the module. It rests on the chain {@code protocol}, {@code diagnostic}, {@code buffer}, and it
 * shares that footing with {@code de.splatgames.aether.connex.api.codec}, which rests on the same
 * buffer and is not below this package: a packet does not name a codec, because how a packet is
 * decoded is settled where it is registered. A packet names a buffer because that is the only sink
 * it is ever handed; it names no phase, no direction and no diagnostic, because none of those is a
 * packet's business to know.
 */
package de.splatgames.aether.connex.api.packet;
