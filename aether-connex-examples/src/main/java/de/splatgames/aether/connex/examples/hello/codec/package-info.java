/**
 * The one codec this example writes out by hand, the one it builds from a factory, and why both are
 * here.
 *
 * <p>{@link de.splatgames.aether.connex.examples.hello.codec.InitiatorBoundGreetingCodec} reads and
 * writes exactly one packet from {@link de.splatgames.aether.connex.examples.hello.packet}, which
 * this package depends on and nothing else in this example. This mirrors
 * {@code de.splatgames.aether.connex.api.codec}: a codec sits beside the other codecs, not beside
 * the packet it reads, because how a packet is decoded is a separate concern from what the packet
 * is. It is public because
 * {@link de.splatgames.aether.connex.examples.hello.HelloProtocol} constructs it from a different
 * package, so it is a named, documented type a reader can study rather than something built and
 * hidden inline.
 *
 * <h2>Two packets, two directions, two files</h2>
 *
 * <p>{@link de.splatgames.aether.connex.examples.hello.codec.AcceptorBoundHelloCodec} is the hello
 * traveling the other way, and it sits here for the same reason: a codec belongs beside the other
 * codecs regardless of how its {@code encode} came to exist. What it holds is not a written-out class
 * but a constant built by
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder)}, which takes the write half from the packet's own
 * {@link de.splatgames.aether.connex.api.buffer.Writable#write(de.splatgames.aether.connex.api.buffer.PacketBuffer)
 * write} and asks only for the read: one line, kept in a constant this package names rather than one
 * hidden inside {@code HelloProtocol}. One of each remains on purpose, so that a reader of this
 * example sees both forms rather than being told about one of them.
 *
 * <p>Which to reach for is decided by the encode half and nothing else. A packet whose wire form is
 * exactly what its own {@code write} produces - which is both packets in this example, and most
 * packets anywhere - has an encode a reader can derive, and writing it out buys a class name and two
 * overrides in exchange for nothing; a constant naming the factory's result is what this package
 * holds instead. A packet whose codec has to do something the packet itself does not - write a field
 * in a different order, put a version tag in front of it, encode one of its fields differently when
 * it travels this direction - has an encode that carries a decision, and that decision needs
 * somewhere to live and something to call it. The greeting's codec is the shape that is ready for
 * that; the hello's is the shape that is honest about not needing it.
 *
 * <p>Both are ordinary {@code Codec} values either way, and the example's own tests hand each of them
 * to the same property checks, which cannot tell which form either one was built by - every one of
 * the four properties is a statement about bytes in and bytes out, not about how the codec came to
 * exist. The registration engine is a different matter: a codec built by the factory implements
 * {@link de.splatgames.aether.connex.api.codec.Bound}, so {@code PacketRegistry}'s {@code AC1008}
 * check reads what it decodes from the instance directly, the same question it answers for
 * {@code InitiatorBoundGreetingCodec} by reading its class file instead. Both are checked; neither is
 * checked by the same mechanism.
 */
package de.splatgames.aether.connex.examples.hello.codec;
