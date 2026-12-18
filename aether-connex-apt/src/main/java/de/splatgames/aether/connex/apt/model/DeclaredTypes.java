package de.splatgames.aether.connex.apt.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.List;

/**
 * The questions this generator asks about a declared type, each answered against the compiler's own
 * model rather than against the text a declaration was spelled with.
 *
 * <p>Every method here has a subtle answer, and the subtlety is the reason the method exists. What a
 * type prints as is not what it denotes; what a component is declared as is not what a generated
 * sibling class can name; a repetition is a specific parameterized type and not any list-like thing.
 * Each of those cost a compilation to discover once, and each is written down on the method that
 * settles it.
 *
 * <h2>Nothing here refuses anything</h2>
 *
 * <p>Every answer is a value. A {@code null} from
 * {@link #firstTypeAGeneratedSiblingCannotSee(TypeMirror)} means "nothing is out of reach" and not
 * "no diagnostic was reported": whether an answer deserves a refusal, and which code and sentence it
 * carries, is the caller's decision and is made in one place, on
 * {@link de.splatgames.aether.connex.apt.PacketProcessor}.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance holds the utilities of one compilation and is safe only on the thread that
 * compilation runs on, which is what {@link javax.annotation.processing.Processor} requires of every
 * implementation. It carries no mutable state of its own.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class DeclaredTypes {

    /**
     * The qualified name of the interface a packet has to implement.
     *
     * <p>Published because a refusal names it in its own sentence, and a sentence naming a different
     * type than the one the check asked about sends the developer after the wrong mistake.
     */
    public static final String PACKET = "de.splatgames.aether.connex.api.packet.Packet";

    /**
     * The qualified name of {@link java.lang.String}, which several reads produce and several
     * refusals name.
     */
    public static final String STRING = "java.lang.String";

    /**
     * The qualified name of {@link java.util.List}, the one shape a repetition is declared as.
     */
    public static final String LIST = "java.util.List";

    /**
     * The type operations of this compilation: erasure, assignability, unboxing, sameness.
     */
    private final Types types;

    /**
     * The element lookups of this compilation, used to resolve the two types named above by name.
     */
    private final Elements elements;

    /**
     * Creates the questions for one compilation.
     *
     * @param environment the environment {@code javac} handed the processor
     * @throws NullPointerException if the environment is {@code null}
     */
    public DeclaredTypes(final @NotNull ProcessingEnvironment environment) {
        this.types = environment.getTypeUtils();
        this.elements = environment.getElementUtils();
    }

    /**
     * Returns whether a type implements the packet interface.
     *
     * <p>Asked on the erasure of both sides, because a packet names its listener as a type argument
     * and the question here is only whether the interface is implemented at all.
     *
     * @param type the annotated type
     * @return whether it implements {@link #PACKET}, and {@code false} if this compilation cannot
     *         resolve that interface at all
     * @throws NullPointerException if the type is {@code null}
     */
    public boolean isAPacket(final @NotNull TypeElement type) {
        final TypeElement packet = this.elements.getTypeElement(PACKET);
        if (packet == null) {
            return false;
        }
        return this.types.isAssignable(this.types.erasure(type.asType()),
                this.types.erasure(packet.asType()));
    }

    /**
     * Returns the name a generated file should declare a local of this type as.
     *
     * <p>A generated local is declared as the type a component denotes, never as the text that
     * declaration was spelled with. A {@code TYPE_USE} annotation is part of that text, and one a
     * packet keeps private to itself renders into a file that cannot see it, so {@code javac} would
     * refuse source the developer never wrote. Erasure removes the annotation and keeps the
     * boxed-versus-primitive spelling the developer chose.
     *
     * <h4>What erasure also drops, and why that is safe here</h4>
     *
     * <p>Erasure drops a type argument as well. That is safe at both call sites only because what is
     * erased is a type its own guard has already checked - the component's own type at the scalar
     * site and the element type at the repeated site, both through
     * {@link Encodings#produces(de.splatgames.aether.connex.api.annotation.Wire.Encoding, TypeMirror)}
     * - and neither can still carry a type argument by the time it reaches here. It is not safe in
     * general: a guard loosened to accept a parameterized type has to bring its own spelling with it.
     *
     * @param type the declared type
     * @return the erased type's name, as a generated file would spell it
     * @throws NullPointerException if the type is {@code null}
     */
    public @NotNull String renderedNameOf(final @NotNull TypeMirror type) {
        return this.types.erasure(type).toString();
    }

    /**
     * Returns the element type of a repetition.
     *
     * <p>A repetition is a {@link java.util.List} with exactly one type argument, and nothing else.
     * That is the shape this generator can construct, and answering {@code null} for anything else is
     * what lets the caller refuse a repetition spelled in a way it cannot write.
     *
     * @param type the component's declared type
     * @return the single type argument, or {@code null} if this is not a {@code List} of exactly one
     *         thing
     * @throws NullPointerException if the type is {@code null}
     */
    public @Nullable TypeMirror repetitionElementOf(final @NotNull TypeMirror type) {
        if (type.getKind() != TypeKind.DECLARED) {
            return null;
        }
        final DeclaredType declared = (DeclaredType) type;
        if (!(declared.asElement() instanceof TypeElement raw)
                || !LIST.contentEquals(raw.getQualifiedName())) {
            return null;
        }
        final List<? extends TypeMirror> arguments = declared.getTypeArguments();
        return arguments.size() == 1 ? arguments.get(0) : null;
    }

    /**
     * Returns whether a type is {@link java.lang.String}.
     *
     * <p>Asked as "which type does this denote" rather than "how was this spelled". A type annotation
     * is part of what a declared type prints as, so a component written as {@code @NotNull String}
     * prints {@code java.lang.@org.jetbrains.annotations.NotNull String} while denoting
     * {@code java.lang.String}. A comparison against the printed text would refuse an annotated
     * component that is perfectly readable.
     *
     * @param type the declared type
     * @return whether it denotes {@code java.lang.String}
     * @throws NullPointerException if the type is {@code null}
     */
    public boolean isString(final @NotNull TypeMirror type) {
        if (type.getKind() != TypeKind.DECLARED) {
            return false;
        }
        final TypeElement string = this.elements.getTypeElement(STRING);
        return string != null && this.types.isSameType(type, string.asType());
    }

    /**
     * Returns whether a type is {@code byte[]}.
     *
     * <p>Static because an array's component kind is on the mirror itself and needs nothing this
     * compilation holds.
     *
     * @param type the declared type
     * @return whether it is an array of {@code byte}
     * @throws NullPointerException if the type is {@code null}
     */
    public static boolean isByteArray(final @NotNull TypeMirror type) {
        return type.getKind() == TypeKind.ARRAY
                && ((ArrayType) type).getComponentType().getKind() == TypeKind.BYTE;
    }

    /**
     * Returns the first type in this type's own nesting that a class generated beside the packet
     * cannot name.
     *
     * <p>The codec is generated into the packet's own package as a separate class, so it sees exactly
     * what a sibling class sees. A type the packet declares private - or one nested inside a private
     * type - is out of reach from there even though the packet names it without difficulty, and the
     * failure would land on generated source the developer cannot edit.
     *
     * <p>The question is about accessibility and never about a shape. An enum, an annotation and an
     * ordinary nested class all fail the same way, and a list of shapes would have to grow every time
     * one of them was remembered.
     *
     * @param type the type a component names
     * @return the private type that puts it out of reach, or {@code null} if a sibling class can name
     *         it
     * @throws NullPointerException if the type is {@code null}
     */
    public @Nullable TypeElement firstTypeAGeneratedSiblingCannotSee(final @NotNull TypeMirror type) {
        final Element declared = this.types.asElement(this.types.erasure(type));
        if (!(declared instanceof TypeElement named)) {
            return null;
        }
        for (Element enclosing = named;
             enclosing instanceof TypeElement candidate;
             enclosing = candidate.getEnclosingElement()) {
            if (candidate.getModifiers().contains(Modifier.PRIVATE)) {
                return candidate;
            }
        }
        return null;
    }
}
