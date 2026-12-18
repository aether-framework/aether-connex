/**
 * What the compiler's model says about a packet declaration, asked once and named.
 *
 * <p>{@link de.splatgames.aether.connex.apt.PacketProcessor} reads an annotated record out of a
 * compilation round, decides what to refuse and writes the file. Between those two there is a third
 * job: turning {@link javax.lang.model.type.TypeMirror} and
 * {@link javax.lang.model.element.TypeElement} into the plain answers a refusal or a rendering needs
 * - is this component a repetition, what does this encoding produce, can a class generated beside
 * the packet see this type. Each of those is a question with a subtle answer and no diagnostics of
 * its own, and each was a private method on the processor before it was a named one here.
 *
 * <h2>Why this is a package of its own</h2>
 *
 * <p>Because the questions and the refusals fail differently and are read by different people. A
 * question here is answered against {@code javax.lang.model} and is right or wrong about the Java
 * language; a refusal names a diagnostic code, a sentence and an action, and is right or wrong about
 * what a developer should do next. Mixing them is what made one class hold forty methods, where the
 * only way to find the two that decide whether a type is a packet was to read all forty.
 *
 * <p>Nothing here reports anything. No type in this package reads
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics}, holds a
 * {@link javax.annotation.processing.Messager} or knows that a refusal exists; every answer is a
 * value the caller decides what to do with. That is the line the split is drawn on, and it is why
 * the processor is still the one place a diagnostic code is spelled.
 *
 * <h2>What is not here</h2>
 *
 * <p>The schema language in {@link de.splatgames.aether.connex.apt.idl} asks none of these
 * questions. It reads text no compiler ever sees, so it has no {@code TypeMirror} to ask about and
 * states in the declaration itself what this package has to derive. The two front ends meet further
 * down, at {@link de.splatgames.aether.connex.apt.render.CodecRenderer}, and not here.
 */
package de.splatgames.aether.connex.apt.model;
