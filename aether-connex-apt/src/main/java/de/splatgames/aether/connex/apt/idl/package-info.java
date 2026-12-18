/**
 * The schema language: a third way to declare a packet, read from text rather than from an
 * annotated record or a hand-written codec.
 *
 * <p>{@link de.splatgames.aether.connex.apt.idl.Grammar} is the model this package builds around -
 * the tree a parser of this language produces and a generator consumes - and
 * {@link de.splatgames.aether.connex.apt.idl.Parser} is what reads a schema file into it, defining
 * the language's concrete syntax as it goes: line oriented, one declaration per line, so that a line
 * and a column mean something and a mistake costs its own line rather than the rest of the file.
 * What separates this package from
 * {@link de.splatgames.aether.connex.apt} is what each one is allowed to assume about where its
 * input comes from: {@code apt} reads a compilation round, so {@code javac} has already refused
 * every declaration that is not a well-formed Java type before a single check in that package runs.
 * Nothing here gets that backstop. A schema file is text nobody has compiled, and every property
 * {@code apt} inherits for free - a name that is a legal identifier, a maximum that was actually
 * stated, one declaration per name - is a property this package has to establish itself, in the
 * model {@link de.splatgames.aether.connex.apt.idl.Grammar} defines, because there is no earlier
 * gate that would have caught its absence.
 *
 * <p>That is why {@link de.splatgames.aether.connex.apt.idl.Grammar}'s own node types refuse what
 * they refuse rather than leaving it to whoever reads their fields: a bound outside the range a
 * read can use, a name a generator could not write as a Java declaration, two components or two
 * packets sharing a name. None of those mistakes can reach {@code apt}'s own model at all - they
 * are refused by {@code javac} itself, long before {@link de.splatgames.aether.connex.apt.PacketProcessor}
 * sees the declaration - so this package is where the same refusals have to be built rather than
 * borrowed.
 *
 * <h2>Where what is</h2>
 *
 * <p>{@link de.splatgames.aether.connex.apt.idl.Grammar} is the model and
 * {@code GrammarChecks} beside it is what the model refuses, apart because the two fail at different
 * moments. {@link de.splatgames.aether.connex.apt.idl.Parser} is the language: it holds the parse
 * itself and every diagnostic code this package spends, and nothing else in the package names one.
 *
 * <p>Four package-private collaborators carry what a parse does mechanically, each named after the
 * one thing it decides: {@code LineReader} reads a line and enforces the length maximum,
 * {@code Word} says what a word is and where it starts, {@code VersionMarker} recognizes the line
 * that says which format a file is written in, {@code QuotedText} decides how the file's own text is
 * quoted back into a sentence, and {@code PendingPacket} holds a packet that is still being read.
 * None of them reports anything.
 *
 * <p>{@link de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator} is the way out of the model,
 * and it is the only type here that reaches
 * {@link de.splatgames.aether.connex.apt.render}.
 *
 * <h2>Where this package sits</h2>
 *
 * <p>It depends on nothing beyond what {@code aether-connex-apt}'s own {@code provided}-scope
 * dependency on {@code aether-connex-api} already reaches: {@code Wire.Encoding}, {@code PhaseId},
 * {@code PacketDirection} and, for the codes a parse reports,
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} - all reused directly rather than
 * named a second time. The one thing it reaches inside this module is
 * {@link de.splatgames.aether.connex.apt.render}, which
 * {@link de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator} hands this model to: turning a
 * schema into Java is this package's to ask for and not this package's to spell, so the rendering
 * a schema produces is the rendering an annotated record produces.
 *
 * <p>A mistake found here is reported rather than thrown, on a
 * {@link de.splatgames.aether.connex.apt.idl.Parser.Problem} carrying its own line and column, and
 * {@code AC5007} through {@code AC5024} are the numbers it spends; the processor's own run had
 * already filled {@code AC5000} through {@code AC5006} by then, so a code the processor needed
 * afterwards sits above this run rather than inside it. That is a fifth carrier beside
 * the four {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} already names, and it
 * exists because none of those four can hold a position inside text: nothing compiled a schema file,
 * so there is no element for a {@code Messager} and no stack frame worth capturing. Three of the
 * numbers name a mistake {@link de.splatgames.aether.connex.apt.PacketProcessor} also refuses
 * ({@code AC5002}, {@code AC5005}, {@code AC5006}); they are separate numbers because each of those
 * three names that processor's own reporting as its sole raiser, and a code is reported from exactly
 * one place.
 */
package de.splatgames.aether.connex.apt.idl;
