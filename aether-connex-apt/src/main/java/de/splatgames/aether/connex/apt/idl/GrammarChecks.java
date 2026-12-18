package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What {@link Grammar} refuses, and the sentence each refusal carries.
 *
 * <p>{@link Grammar} says what a schema means; this says what a schema may not be. The two are apart
 * because they fail at different moments and are read by different people: a record in the model is
 * a value somebody constructs, and every method here is a guard that construction runs through
 * before the value exists.
 *
 * <h2>Why these throw rather than collect</h2>
 *
 * <p>A refusal here is an {@link IllegalArgumentException} and never a
 * {@link Parser.Problem}, because reaching one means a caller built the model directly with
 * arguments that contradict each other. {@link Parser} never gets here: it checks a schema file's
 * own text and answers with problems, so that a file with six mistakes costs one parse. The two
 * paths therefore state the same rules twice, deliberately, and each states them in the form its
 * own caller can use.
 *
 * <h2>Where the rules themselves live</h2>
 *
 * <p>Nowhere here. Every question these methods ask - what a usable identifier is, which bounds a
 * read can reach, which locals the generator derives - is asked of {@link Grammar}, which publishes
 * them as predicates. What is added here is the refusal: which of them applies where, and what to
 * tell the caller. That split is what lets {@link Parser} apply the same rules without borrowing a
 * single sentence written for a different audience.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state.
 *
 * @author Erik Pförtner
 * @see Grammar
 * @since 0.1.0
 */
final class GrammarChecks {

    private GrammarChecks() {
    }

    /**
     * Refuses a maximum no read can use, so that a bound present in the model is a bound that means
     * something rather than one that was merely written down.
     *
     * @param component the name of the component the maximum was stated on
     * @param element   the name of the maximum, as a schema and the matching annotation spell it
     * @param stated    the maximum that was stated
     * @throws IllegalArgumentException if the maximum is not greater than zero, or larger than
     *                                  {@link #LARGEST_BOUND}
     */
    static void requireBound(final @NotNull String component,
                                     final @NotNull String element,
                                     final int stated) {
        if (!Grammar.isBoundInRange(stated)) {
            throw new IllegalArgumentException("Component " + component + " states " + element
                    + " = " + stated + ", which is outside the range a read can use: a maximum is "
                    + "greater than zero and no higher than " + Grammar.LARGEST_BOUND + ".");
        }
    }

    /**
     * Refuses a name a generator could not write as a Java declaration, using {@link #isIdentifier}
     * as the one rule that decides the question.
     *
     * @param name what was stated
     * @param what which kind of name it was stated as, for the message
     * @throws IllegalArgumentException if the name is not a usable Java identifier
     */
    static void requireIdentifier(final @NotNull String name, final @NotNull String what) {
        if (Grammar.isIdentifier(name)) {
            return;
        }
        if (name.isEmpty()) {
            throw new IllegalArgumentException(Article.of(what) + " must not be empty.");
        }
        if (SourceVersion.isKeyword(name)) {
            throw new IllegalArgumentException(Article.of(what) + " is written as a Java identifier, but "
                    + "\"" + name + "\" is a Java keyword or literal and cannot be used as one.");
        }
        for (int index = 0; index < name.length(); ) {
            final int codePoint = name.codePointAt(index);
            final boolean acceptable = (index == 0
                    ? Character.isJavaIdentifierStart(codePoint)
                    : Character.isJavaIdentifierPart(codePoint))
                    && !Character.isIdentifierIgnorable(codePoint);
            if (!acceptable) {
                throw new IllegalArgumentException(Article.of(what) + " is written as a Java identifier, "
                        + "but \"" + name + "\" has a character that cannot appear in one at index "
                        + index + ".");
            }
            index += Character.charCount(codePoint);
        }
        throw new IllegalArgumentException(Article.of(what) + " is not a usable Java identifier: \""
                + name + "\".");
    }

    /**
     * Refuses a component name that is not a usable identifier, or that is exactly the name the
     * generated {@code decode} method reserves for its own buffer parameter.
     *
     * @param name the component name that was stated
     * @throws IllegalArgumentException if {@link #isUsableComponentName(String)} refuses the name
     */
    static void requireComponentName(final @NotNull String name) {
        if (Grammar.isUsableComponentName(name)) {
            return;
        }
        requireIdentifier(name, "component name");
        throw new IllegalArgumentException("Component name \"" + name + "\" is the name the "
                + "generated decode method reserves for its own buffer parameter.");
    }

    /**
     * Refuses a packet name that is not a usable identifier, or that names one of the identifiers
     * Java reserves only at a type declaration.
     *
     * @param name the packet name that was stated
     * @param what which kind of name it was stated as, for the message
     * @throws IllegalArgumentException if {@link #isUsableTypeName(String)} refuses the name
     */
    static void requireTypeName(final @NotNull String name, final @NotNull String what) {
        if (Grammar.isUsableTypeName(name)) {
            return;
        }
        requireIdentifier(name, what);
        throw new IllegalArgumentException(Article.of(what) + " cannot be \"" + name + "\": Java "
                + "reserves that word at a type declaration even though it is a usable identifier "
                + "everywhere else.");
    }

    /**
     * Refuses a dotted sequence of Java identifiers that is not a usable package name, such as the
     * package a generator writes a packet's codec into or the fully qualified name of an enum type.
     *
     * @param what  which kind of name it was stated as, for the message
     * @param value the dotted name that was stated
     * @throws IllegalArgumentException if the value is empty, or any dot-separated segment of it is
     *                                  not a usable Java identifier
     */
    static void requireQualifiedName(final @NotNull String what, final @NotNull String value) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException(Article.of(what) + " must not be empty.");
        }
        for (final String segment : value.split("\\.", -1)) {
            requireIdentifier(segment, what);
        }
    }

    /**
     * Refuses a scalar naming {@code ENUM_ORDINAL} with no enum type, and a scalar naming anything
     * else with one: the generated read is {@code readEnum(<type>.class)} only for that one
     * encoding, and only that encoding leaves the type unstated anywhere else a schema could carry
     * it.
     *
     * @param component the name of the component the encoding was stated on
     * @param encoding  the form this component takes on the wire
     * @param enumType  the enum type that was stated, or {@code null}
     * @throws IllegalArgumentException if the encoding is {@code ENUM_ORDINAL} and the enum type is
     *                                  absent or not a qualified name, or if the encoding is not
     *                                  {@code ENUM_ORDINAL} and an enum type is stated anyway
     */
    static void requireEnumType(final @NotNull String component,
                                        final @NotNull Wire.Encoding encoding,
                                        final @Nullable String enumType) {
        if (encoding == Wire.Encoding.ENUM_ORDINAL) {
            if (enumType == null) {
                throw new IllegalArgumentException("Component " + component + " states encoding "
                        + "ENUM_ORDINAL but names no enum type: the generated read is "
                        + "readEnum(<type>.class), and a scalar of this encoding cannot be built "
                        + "without that type's name.");
            }
            requireQualifiedName("enum type of component " + component, enumType);
        } else if (enumType != null) {
            throw new IllegalArgumentException("Component " + component + " states encoding "
                    + encoding + " but also names an enum type (" + enumType + "); only a scalar "
                    + "naming ENUM_ORDINAL carries one.");
        }
    }

    /**
     * Refuses two components of one packet that would collide in the generated decode: two
     * components sharing a name, or a component named exactly a local the generator derives from a
     * repeated sibling's own name.
     *
     * @param components the packet's components, already copied into an unmodifiable list
     * @throws IllegalArgumentException if two components share a name, or one collides with a
     *                                  repeated sibling's derived local
     */
    static void requireNoComponentCollisions(final @NotNull List<Grammar.Component> components) {
        final Set<String> seen = new HashSet<>();
        for (final Grammar.Component component : components) {
            if (!seen.add(component.name())) {
                throw new IllegalArgumentException("Two components of one packet are both named "
                        + component.name() + ", which the generated decode cannot declare as two "
                        + "locals of one name.");
            }
            if (isDerivedFromARepeatedSibling(components, component.name())) {
                throw new IllegalArgumentException("Component " + component.name() + " collides "
                        + "with the count or index local the generator derives for a repeated "
                        + "sibling component's own name.");
            }
        }
    }

    /**
     * Answers whether any repeated component of one packet derives a local of the given name, asking
     * {@link #derivesLocal(String, String)} rather than spelling the derivation a second time.
     *
     * @param components the packet's components
     * @param name       the component name to check against every repeated sibling's derivation
     * @return {@code true} if a repeated component of this packet derives a local of that name,
     *         {@code false} otherwise
     */
    static boolean isDerivedFromARepeatedSibling(final @NotNull List<Grammar.Component> components,
                                                         final @NotNull String name) {
        for (final Grammar.Component component : components) {
            final boolean repeated = component instanceof Grammar.Component.RepeatedScalar
                    || component instanceof Grammar.Component.RepeatedText
                    || component instanceof Grammar.Component.RepeatedByteArray;
            if (repeated && Grammar.derivesLocal(component.name(), name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refuses two packets sharing both a package and a name, which would generate two files
     * claiming one path.
     *
     * @param packets the schema's packets, already copied into an unmodifiable list
     * @throws IllegalArgumentException if two packets share both a package and a name
     */
    static void requireUniquePacketNames(final @NotNull List<Grammar.Packet> packets) {
        final Set<String> seen = new HashSet<>();
        for (final Grammar.Packet packet : packets) {
            if (!seen.add(packet.packageName() + "." + packet.name())) {
                throw new IllegalArgumentException("Two packets are both named " + packet.name()
                        + " in package " + packet.packageName() + ", which would generate two "
                        + "files claiming one path.");
            }
        }
    }
}
