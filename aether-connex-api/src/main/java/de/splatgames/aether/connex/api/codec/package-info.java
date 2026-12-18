/**
 * The rule for turning one value into bytes and those bytes back into the value.
 *
 * <p>{@link de.splatgames.aether.connex.api.codec.Codec} is what this package is about, and it is
 * the smallest unit of composition this framework has: two methods, one buffer, no context. A codec
 * for a packet is assembled from codecs for its fields, and a packet registration names one for each
 * packet type it files, which is why the abstraction sits in the module a user compiles against
 * rather than in the module that implements it.
 *
 * <p>{@link de.splatgames.aether.connex.api.codec.Decoder} is the second and last type here, and it
 * is one half of the first: a value that declares a
 * {@link de.splatgames.aether.connex.api.buffer.Writable#write(de.splatgames.aether.connex.api.buffer.PacketBuffer)
 * write} of its own has already said everything a codec's {@code encode} could say, so
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder)} asks for the read half alone and returns an
 * ordinary codec pairing the two.
 *
 * <h2>The implementations are not here, and that is the split</h2>
 *
 * <p>A reader who finds {@code Codec} without {@code Codecs} beside it has found the boundary doing
 * its job. {@code de.splatgames.aether.connex.codec.Codecs} and
 * {@code de.splatgames.aether.connex.codec.CodecCombinators} live in {@code aether-connex-codec},
 * downstream of this module. A user implements the interface in this package and calls the
 * ready-made codecs in that one; only the first of those has to be on the compile path of an
 * application that merely defines packet types, and keeping it that way is what makes the boxing,
 * the length limits and the composition budget those implementations carry someone else's
 * dependency rather than everyone's.
 *
 * <p>The consequence, stated rather than left to be discovered: an application that wants a codec
 * for a string, a list or a record adds {@code aether-connex-codec} for itself. Writing one by hand
 * needs nothing but this package and {@code de.splatgames.aether.connex.api.buffer}.
 *
 * <h2>Where this package sits</h2>
 *
 * <p>A codec names {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} and nothing else in
 * this module, so it rests on {@code de.splatgames.aether.connex.api.buffer} alone - the same single
 * layer {@code de.splatgames.aether.connex.api.packet} rests on, which puts the two beside each
 * other rather than one on top of the other. Neither may name the other: a packet does not know how
 * it is decoded, and a codec does not know which packet it ended up in. What names both is the
 * registration that pairs them, and that sits above both.
 */
package de.splatgames.aether.connex.api.codec;
