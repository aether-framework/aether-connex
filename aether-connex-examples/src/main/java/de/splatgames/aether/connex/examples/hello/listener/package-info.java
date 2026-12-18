/**
 * This example's own implementation of each listener interface.
 *
 * <p>Each type is named for what it does with the packet it is handed - one answers a hello, the
 * other forwards a greeting on - and the end it serves is carried by the interface it implements,
 * which is named for that end in turn. So a reader arriving from
 * {@code HelloProtocol.acceptorListeners()} learns both without opening a file, and the two names
 * here stay apart from the two in
 * {@link de.splatgames.aether.connex.examples.hello.packet} rather than shadowing them.
 *
 * <p>That is worth the length. This package once held a {@code Greeter} and a {@code Greeted},
 * which are almost the same word and read as neither an end, an interface nor a behavior; a
 * sentence here had to tell them apart, which is the surest sign a name is doing too little.
 *
 * <p>This package depends on
 * {@link de.splatgames.aether.connex.examples.hello.packet} and nothing else in this example, the
 * same footing {@link de.splatgames.aether.connex.examples.hello.codec} rests on and is not below:
 * a listener implementation does not name a codec, because encoding and dispatch are separate
 * concerns that both happen to depend on the packet.
 *
 * <p>Both types are public here because {@link de.splatgames.aether.connex.examples.hello.HelloProtocol}
 * constructs them from a different package - a user never names them directly, but a reader
 * following {@code HelloProtocol.acceptorListeners()} or {@code initiatorListeners} to its
 * implementation finds a named, documented type rather than something built and hidden inline.
 */
package de.splatgames.aether.connex.examples.hello.listener;
