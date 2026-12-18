/**
 * The hello and welcome example: one phase, two packets, one listener on each end, laid out the way
 * a real protocol is.
 *
 * <p>This package holds only what a reader touches first: {@link
 * de.splatgames.aether.connex.examples.hello.HelloProtocol}, the definition both ends speak, and
 * {@link de.splatgames.aether.connex.examples.hello.HelloExample}, the runnable entry point that
 * drives it over a real socket. It mirrors {@code de.splatgames.aether.connex.core}'s own root
 * package, which likewise holds only {@code Connex} and {@code ConnexChannel} and pushes everything
 * else into a package named for what it is.
 *
 * <p>Everything a packet, a codec or a listener implementation needs is one package down:
 * {@link de.splatgames.aether.connex.examples.hello.packet}, {@link
 * de.splatgames.aether.connex.examples.hello.codec} and {@link
 * de.splatgames.aether.connex.examples.hello.listener}. Each of those three depends on this one for
 * nothing - the dependency runs the other way, from here down into them - and none of the three
 * depends on either of the other two back, which is what keeps the whole example acyclic. A reader
 * copying this example is meant to copy that shape along with it: one top-level type to a file, and
 * one package per concern rather than one flat package everything answers to.
 *
 * <p>Nothing here is a framework type and nothing else depends on it. What it demonstrates is the
 * published API used the way an application uses it: a protocol built once and read by both ends, a
 * listener per direction, a codec per packet, a frame limit named at every call that installs it, and
 * {@link de.splatgames.aether.connex.Connex} to open the sockets.
 */
package de.splatgames.aether.connex.examples.hello;
