/**
 * The schema example: a packet declared in a text file, and the codec a generator writes from it.
 *
 * <p>{@code roster.connex}, in this module's main resources under this package's own path, states the
 * package a codec is written into, the packet's name, the phase and direction it travels in, and its
 * two components in order - a seat as a variable-length integer and up to four roles of at most
 * thirty-two bytes each. One thing on the wire it does not state: the packet id. A frame carries the
 * id ahead of the payload these nine lines describe, and the schema names none - that is the
 * {@code registry.register(phase, direction, 0x00, …)} line a developer writes by hand, the same way
 * {@code HelloProtocol} writes it for the two hand-written codecs beside this package.
 *
 * <p>{@link de.splatgames.aether.connex.examples.roster.RosterEntryPacket} is the half no schema
 * states: the record, the write, and the listener interface the packet is handed to. The generated
 * codec calls that record's canonical constructor, so the two agree component for component or the
 * generated file does not compile.
 *
 * <h2>Why this example is here</h2>
 *
 * <p>Beside the hand-written one, because the comparison is the point. This module already shows a
 * codec written out by hand and a codec built from a factory, both in
 * {@code de.splatgames.aether.connex.examples.hello.codec}, and both for a packet that carries one
 * string. A reader who wants to know what a schema buys can now read two declarations of a packet in
 * one place instead of reading that a third path exists. The dependency that makes it possible runs
 * one way only - the module holding the generator depends on the api and on nothing else in this
 * reactor - so nothing here bends the module graph to be where it is.
 *
 * <p>That dependency is declared at test scope in this module's own {@code pom.xml}, which is where
 * the reason for the scope is written down beside it: the generator is a build-time tool, it is
 * called from this example's test rather than from any code that ships, and test scope keeps it off
 * the runtime classpath of anything that copies this example.
 *
 * <h2>Why the generated codec is not a file in this package</h2>
 *
 * <p>Every codec this framework generates names its decode parameter {@code $buffer}, and this
 * repository's Checkstyle configuration refuses that name in any Java source it sees, test sources
 * included. So the generated text is committed as {@code RosterEntryPacketCodec.java.txt} under this
 * module's test resources, exactly as the generator's own module commits its goldens, and the test
 * that produces it compiles it in a temporary directory instead. What that costs is that the codec
 * cannot be registered in a running protocol here; what it buys is a check that fails the moment the
 * generator stops producing what this example shows, and a reader who wants the codec on their own
 * classpath runs the generator and writes the file where their build expects generated sources.
 *
 * <p>The generated codec would land in this same package rather than in a {@code codec} subpackage
 * of it. A schema states one package line and the generator writes the codec into the packet's own
 * package, so the split the hello example makes between a packet and its codec is not available on
 * this path; naming that here saves the next reader the search for where it went.
 *
 * <p>Two types is what this package holds, and that is a package: a packet and the interface it is
 * dispatched to are one concern, the same way
 * {@code de.splatgames.aether.connex.examples.hello.packet} holds both of its own.
 */
package de.splatgames.aether.connex.examples.roster;
