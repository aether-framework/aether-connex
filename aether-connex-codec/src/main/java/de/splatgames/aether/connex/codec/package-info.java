/**
 * The ready-made codecs: one for each value a packet buffer can already carry, and the combinators
 * that build a larger codec out of smaller ones.
 *
 * <p>Two types live here.
 * {@link de.splatgames.aether.connex.codec.Codecs} holds one codec for each thing
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} reads and writes: the fixed-width
 * primitives, the four variable-length integer encodings, strings, byte arrays and enum constants.
 * {@link de.splatgames.aether.connex.codec.CodecCombinators} composes those into a list, a map, an
 * optional, a tagged union or a record.
 *
 * <p>The abstraction itself is not here. {@link de.splatgames.aether.connex.api.codec.Codec} lives
 * in {@code aether-connex-api}, because a user implements it: a packet registration names a codec
 * for every packet type it files, so the interface has to be reachable from the module that holds
 * the registration. What this module adds is the implementations, and an application that writes
 * its codecs by hand never needs it. The buffer is not here for the same reason - a user writes
 * against it directly when defining a packet, and everything in the public vocabulary belongs in
 * that module.
 *
 * <h2>Every length-bearing read carries a limit, and the codec is where it lives</h2>
 *
 * <p>There is no codec for a string or an array that can be built without a maximum, and no decode
 * that takes one at the call site. The limit belongs to the codec because that is what makes the
 * cost of a composed codec knowable before it runs: if every part carries its own bound, the whole
 * has a bound too, and it is settled when the packet is defined rather than when the first bad byte
 * arrives.
 *
 * <p>This is not a convenience that was forgotten. A length field is attacker-controlled input
 * driving an allocation, and an unbounded read is a remote handle on the server's heap. This
 * design's ancestor makes the convenient overload the unsafe one; here there is no unsafe overload
 * to be convenient with.
 */
package de.splatgames.aether.connex.codec;
