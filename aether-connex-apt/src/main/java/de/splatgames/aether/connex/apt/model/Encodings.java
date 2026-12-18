package de.splatgames.aether.connex.apt.model;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.ElementKind;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;

/**
 * What a wire encoding produces, and whether a component's declared type is that.
 *
 * <p>An encoding names a read, a read produces one Java type, and a component is decodable by that
 * read only if it was declared as the type the read produces. Everything here is that one question
 * asked from three sides: whether the match holds, what to call the produced type in a refusal, and
 * what extra the one encoding that needs it has to be told.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance holds the type utilities of one compilation and is safe only on the thread that
 * compilation runs on. It carries no mutable state of its own.
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.annotation.Wire.Encoding
 * @since 0.1.0
 */
public final class Encodings {

    /**
     * The type operations of this compilation, used to unbox a declared type and to erase an enum's.
     */
    private final Types types;

    /**
     * Creates the questions for one compilation.
     *
     * @param environment the environment {@code javac} handed the processor
     * @throws NullPointerException if the environment is {@code null}
     */
    public Encodings(final @NotNull ProcessingEnvironment environment) {
        this.types = environment.getTypeUtils();
    }

    /**
     * Returns whether the read this encoding names can produce a value of the declared type.
     *
     * <p>A boxed declaration is accepted where the primitive is produced, because the generated
     * constructor call boxes it and the developer's choice between {@code int} and
     * {@link java.lang.Integer} is not this generator's to overrule. An enum ordinal is the one
     * encoding whose produced type is not fixed: it produces whatever enum the component was declared
     * as, so the match is against the kind rather than against a named type.
     *
     * @param encoding the encoding an annotation named
     * @param type     the component's declared type
     * @return whether a value of that type can be read with that encoding
     * @throws NullPointerException if either argument is {@code null}
     */
    public boolean produces(final @NotNull Wire.Encoding encoding, final @NotNull TypeMirror type) {
        if (encoding == Wire.Encoding.ENUM_ORDINAL) {
            return type.getKind() == TypeKind.DECLARED
                    && ((DeclaredType) type).asElement().getKind() == ElementKind.ENUM;
        }
        final TypeKind produced = producedKind(encoding);
        if (type.getKind() == produced) {
            return true;
        }
        if (type.getKind() != TypeKind.DECLARED) {
            return false;
        }
        try {
            return this.types.unboxedType(type).getKind() == produced;
        } catch (final IllegalArgumentException notBoxed) {
            return false;
        }
    }

    /**
     * Returns the enum type a generated read has to be told about, or {@code null} where it needs
     * none.
     *
     * <p>The read a scalar renders needs the enum's own type name for one encoding and for no other.
     * The annotation path has nowhere to read that name from but the component's declared type, which
     * is the same fact a schema states in the declaration itself.
     *
     * @param encoding the encoding an annotation named
     * @param type     the component's declared type
     * @return the erased name of the enum, or {@code null} for every other encoding
     * @throws NullPointerException if either argument is {@code null}
     */
    public @Nullable String enumTypeOf(final @NotNull Wire.Encoding encoding,
                                       final @NotNull TypeMirror type) {
        return encoding == Wire.Encoding.ENUM_ORDINAL ? this.types.erasure(type).toString() : null;
    }

    /**
     * Returns what a refusal should call the type this encoding produces.
     *
     * <p>Asked of the renderer rather than spelled again here: a diagnostic naming a type the
     * generated file does not declare sends the developer after the wrong mistake. The enum ordinal
     * is described rather than named, because the type it produces is the one the developer declared.
     *
     * @param encoding the encoding an annotation named
     * @return a phrase naming what the read produces, for use inside a sentence
     * @throws NullPointerException if the encoding is {@code null}
     */
    public static @NotNull String produced(final @NotNull Wire.Encoding encoding) {
        return encoding == Wire.Encoding.ENUM_ORDINAL
                ? "an enum constant"
                : CodecRenderer.scalarType(encoding, null);
    }

    /**
     * Returns the primitive kind a read produces, which is what a declared type is matched against.
     *
     * <p>{@link TypeKind#DECLARED} for the enum ordinal is a placeholder that
     * {@link #produces(Wire.Encoding, TypeMirror)} never reaches, because that encoding is answered
     * before this is called.
     */
    private static @NotNull TypeKind producedKind(final @NotNull Wire.Encoding encoding) {
        return switch (encoding) {
            case BOOLEAN -> TypeKind.BOOLEAN;
            case BYTE -> TypeKind.BYTE;
            case SHORT -> TypeKind.SHORT;
            case INT, VAR_INT, VAR_INT_ZIG_ZAG -> TypeKind.INT;
            case LONG, VAR_LONG, VAR_LONG_ZIG_ZAG -> TypeKind.LONG;
            case FLOAT -> TypeKind.FLOAT;
            case DOUBLE -> TypeKind.DOUBLE;
            case ENUM_ORDINAL -> TypeKind.DECLARED;
        };
    }
}
