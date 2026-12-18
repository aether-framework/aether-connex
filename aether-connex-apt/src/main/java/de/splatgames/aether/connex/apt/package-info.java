/**
 * The annotation processor.
 *
 * <p>It emits readable Java source into the generated-sources directory, not bytecode and not a
 * runtime hook. What it emits is the read half of one packet: a class in the packet's own package,
 * named after it and suffixed {@code Codec}, holding the phase and the direction the declaration
 * named and a {@code codec()} factory. Registering that codec stays a line the developer writes, so
 * there is one API and the processor is a typing aid rather than a second way for things to work.
 *
 * <p>The rendering is pinned rather than intended: this module's own tests compile a set of reference
 * packets through the processor and compare what it emits, byte for byte, against golden text
 * committed beside them. That holds the rendering stable across a change to the processor. It is not
 * a comparison against a hand-written codec, and it does not claim to be one.
 *
 * <h2>Where what is</h2>
 *
 * <p>{@link de.splatgames.aether.connex.apt.PacketProcessor} is the compilation round and every
 * refusal: it is the only class in this module that names a diagnostic code, which is what makes one
 * number findable in one place. {@link de.splatgames.aether.connex.apt.GeneratedSource} is where a
 * rendered file goes and what stops a rewrite that would change nothing.
 *
 * <p>Two subpackages hold what the processor would otherwise hold as private methods.
 * {@link de.splatgames.aether.connex.apt.model} answers the questions a refusal needs asked of the
 * compiler's model - what an encoding produces, whether a component repeats, what a class generated
 * beside the packet can see - and refuses nothing itself.
 * {@link de.splatgames.aether.connex.apt.render} spells Java source and knows about neither
 * annotations nor a {@code Filer}.
 *
 * <p>Reading in that order is the shortest way to the answer for any question about this module: the
 * processor says what happens, the model says how a question was decided, and the renderer says what
 * came out.
 *
 * <h2>Diagnostics are shared with the runtime</h2>
 *
 * <p>Nothing in this module declares a diagnostic code of its own, and that covers an alias as well
 * as a new number: no constant here is a {@code DiagnosticCode}, not even one whose value is read
 * off the catalog, because a second name for a number is a second place to look it up. A refusal
 * reads its number out of {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics}, the
 * framework's one catalog, at the site that reports it, so a developer who searches a number lands
 * on a single explanation. Two of the mistakes refused here
 * are mistakes {@link de.splatgames.aether.connex.api.registry.PacketRegistry} refuses as well when
 * a protocol is built, and each keeps the number that registry already reports: {@code AC1006} for a
 * type annotated as a packet that does not implement
 * {@link de.splatgames.aether.connex.api.packet.Packet}, and {@code AC1014} for a type that cannot
 * be a concrete packet class.
 *
 * <p>The {@code AC5000} band is the rest, and no runtime code reports those mistakes: the band is
 * spent inside this module. {@code AC5000} through {@code AC5006} and {@code AC5025} upward are
 * this processor's, and {@code AC5007} through {@code AC5024} belong to the schema parser in
 * {@link de.splatgames.aether.connex.apt.idl} - a second reporter in the same band and the same
 * module, reading its numbers out of the same catalog and carrying them on a value it returns
 * rather than through a {@code Messager}, because a schema file is text nothing compiles and has no
 * element to attach a diagnostic to. Three of the parser's numbers name a mistake this processor
 * also refuses ({@code AC5002}, {@code AC5005} and {@code AC5006}); they are separate numbers rather
 * than shared ones because each of those three names this processor's {@code Messager} reporting as
 * its sole raiser, and sharing a code means sharing the method that raises it.
 *
 * <p>That the band is spent inside this module is a statement about codes and not about visibility,
 * and two entries of it say as much themselves. A phase name
 * {@link de.splatgames.aether.connex.api.protocol.PhaseId#of(java.lang.String)} refuses
 * ({@code AC5006}) throws {@link java.lang.IllegalArgumentException} out of generated code the first
 * time the packet is registered, and a maximum that is not greater than zero ({@code AC5002}) is a
 * read that throws on the first packet. What the compile-time refusal buys for those two is not that
 * the mistake becomes visible at all, but that it becomes visible carrying a number, on the line the
 * developer wrote, instead of as an exception from neither of this framework's two families raised
 * inside a file they never typed.
 *
 * <p>The sharing runs the other way once. The decode this processor generates throws {@code AC2007}
 * when a peer announces more elements than the annotation allowed, which is the code
 * {@code de.splatgames.aether.connex.codec.CodecCombinators} throws for the same overrun in a
 * hand-written codec.
 */
package de.splatgames.aether.connex.apt;
