/**
 * The rendering: the one place a generated codec's Java source is spelled.
 *
 * <p>Two packages of this module read a packet declaration and neither writes a line of Java.
 * {@link de.splatgames.aether.connex.apt} reads an annotated record out of a compilation round and
 * {@link de.splatgames.aether.connex.apt.idl} reads a schema file into a model; both of them end by
 * handing {@link de.splatgames.aether.connex.apt.render.CodecRenderer} the reads a packet is made of
 * and taking back the source text. That is what makes the two declaration paths produce one
 * rendering: not a comparison anybody runs, but the absence of a second renderer to compare against.
 *
 * <h2>Why this is a package of its own</h2>
 *
 * <p>Both of the packages above depend on this one and this one depends on neither, which is what
 * decides where the type belongs. Put in {@code apt}, the schema language would depend on the
 * annotation processor's package to render a file no compilation round asked for; put in
 * {@code apt.idl}, the processor would depend on the schema language to render a file no schema
 * declared. Neither dependency describes anything real. What is real is that a rendering decision
 * changes for both callers at once, and this is where it changes.
 *
 * <p>Nothing here reads {@code javax.lang.model} or {@code javax.annotation.processing}: what is
 * rendered is decided by names, encodings and bounds, all of which arrive as ordinary values. That
 * is what lets a schema file, which no compiler ever sees, reach the same renderer an annotated
 * record does.
 *
 * <h2>What is not decided here</h2>
 *
 * <p>Where the rendered text is written, and whether it is written at all. The annotation path
 * writes through a {@link javax.annotation.processing.Filer} during a compilation round and skips a
 * byte-identical rewrite; the schema path hands the text back to whoever asked for it. Neither is
 * this package's decision, and no refusal is either - a mistake in a declaration is refused by the
 * front end that read it, against the file and the line that carried it, long before anything is
 * rendered.
 */
package de.splatgames.aether.connex.apt.render;
