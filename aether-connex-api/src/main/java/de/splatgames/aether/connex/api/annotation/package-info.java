/**
 * The declarative half of a protocol: a packet declared where it is written, rather than registered
 * somewhere else.
 *
 * <p>{@link de.splatgames.aether.connex.api.annotation.PacketType} names the phase and the direction
 * a packet type belongs to. {@link de.splatgames.aether.connex.api.annotation.Wire}, together with
 * {@link de.splatgames.aether.connex.api.annotation.Wire.Text} and
 * {@link de.splatgames.aether.connex.api.annotation.Wire.Bytes}, says how each field holding one
 * value goes on the wire and, for the two shapes that take a length off it, the maximum that length
 * is checked against. {@link de.splatgames.aether.connex.api.annotation.Element}, together with
 * {@link de.splatgames.aether.connex.api.annotation.Element.Texts} and
 * {@link de.splatgames.aether.connex.api.annotation.Element.ByteArrays}, says the same for a field
 * holding many of them, and requires a maximum at each of its two levels. Nothing here is read at
 * runtime: every type in this package is retained in source only, so it is a statement a
 * compilation round reads and a compiled packet carries no trace of.
 *
 * <h2>Who reads it</h2>
 *
 * <p>The annotation processor in {@code aether-connex-apt} reads every annotation here. Put it on the
 * processor path of the compilation (for Maven, under {@code annotationProcessorPaths} of the
 * {@code maven-compiler-plugin}). For each packet it generates the read half of the codec, and for
 * each {@link de.splatgames.aether.connex.api.annotation.ListenerAdapter} an adapter class; it
 * refuses what these annotations cannot say by themselves - a maximum out of range, a read that
 * cannot produce the field's type, a packet the generated class cannot see - with an {@code AC5xxx}
 * number at the declaration. The packet's own {@code write} and its line in the
 * {@code PacketRegistry} stay handwritten, and nothing compares that {@code write} with the
 * annotations: a round-trip test is what catches two fields written in the wrong order.
 *
 * <h2>The maximum is what this package is for</h2>
 *
 * <p>Every element bounding a variable-length read is mandatory and has no default, so a field that
 * omits one is refused by {@code javac} at the declaration, with no processor involved. That is the
 * same rule the hand-written buffer holds to - there is no read without a maximum, and none is to
 * be added as a convenience - carried into the generated form of the same code. A default meaning
 * "unlimited" would compile, and would be exactly the unbounded allocation the rule exists to
 * prevent.
 *
 * <p>The consequence is that this package covers only the field shapes it can bound completely: the
 * fixed-width numbers, the variable-length integers, the boolean, the enum ordinal, the string, the
 * byte array, and one level of repetition over any of those. A repeated field needs one maximum per
 * level and no level's can be derived from another, which is why
 * {@code @Element.Texts(maxElements = 8, maxBytes = 16)} states two numbers rather than one:
 * {@code @Wire.Text(maxBytes = 16) List<String>} bounds each string and leaves the list's own
 * element count unstated, and half a bound stated declaratively would read as a bound and would not
 * be one. Nothing here refuses that declaration, so which annotation a field carries is a
 * convention this documentation states rather than something enforced by any type in the
 * package.
 *
 * <p>A shape past one level of repetition - a list of lists, a map, an optional, a nested record -
 * <strong>must not</strong> carry an annotation here today, and its codec is written by hand
 * instead. Only part of that is a language limit: Java forbids a cyclic annotation type - one whose
 * element returns its own type, or the type of a second annotation that leads back to it - so no
 * family built from these types can ever reach a self-referential composition or
 * {@code de.splatgames.aether.connex.codec.CodecCombinators}'s depth of 64, both of which require a
 * type to name itself somewhere along the chain. Stopping at one level of repetition is not that
 * limit; it is this package's own choice, and reaching a further level means declaring another
 * annotation type rather than working around anything Java refuses.
 * {@link de.splatgames.aether.connex.api.annotation.Element} carries the full statement of it,
 * where a field of such a shape brings a reader looking.
 *
 * <h2>Where this package sits</h2>
 *
 * <p>It names {@code de.splatgames.aether.connex.api.protocol} and nothing else in this module,
 * because a direction is the one value here that is a type rather than a name. It is named by
 * nothing: an annotation is read by a compiler-time tool, so no runtime type in this module has a
 * reason to reach it, and that is what keeps it a leaf rather than a second path between the
 * packages that already depend on each other.
 */
package de.splatgames.aether.connex.api.annotation;
