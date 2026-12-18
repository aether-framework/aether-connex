package de.splatgames.aether.connex.apt.model;

import org.jetbrains.annotations.NotNull;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the methods a listener interface needs an adapter to implement, already spelled as
 * signatures.
 *
 * <p>What {@link de.splatgames.aether.connex.apt.render.AdapterRenderer} wants is a list of strings
 * it can put a body behind. Producing those is the only part of generating an adapter that needs the
 * compiler's model at all, so it is the part that lives here and the renderer stays a function of
 * plain text.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state.
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.annotation.ListenerAdapter
 * @since 0.1.0
 */
public final class ListenerMethods {

    /**
     * Never instantiated: every answer here is a function of its arguments.
     */
    private ListenerMethods() {
    }

    /**
     * Returns a signature for every method of this interface that an adapter has to implement.
     *
     * <p>Three kinds of method are left out because an adapter has nothing to add to them. A default
     * method already has a body, a static method is not inherited by an implementation, and a private
     * one is not visible to it. What remains is exactly the set an implementation is otherwise forced
     * to write out by hand.
     *
     * <p>Only the methods the interface declares itself are read. A method inherited from a supertype
     * belongs to that supertype's own adapter, which is what keeps two adapters in one hierarchy from
     * both implementing it.
     *
     * @param type  the annotated interface
     * @param types the type questions of this compilation, used to spell each parameter
     * @return one signature per method needing a body, in declaration order, without a return type or
     *         a body
     * @throws NullPointerException if either argument is {@code null}
     */
    public static @NotNull List<String> signaturesOf(final @NotNull TypeElement type,
                                                     final @NotNull DeclaredTypes types) {
        final List<String> signatures = new ArrayList<>();
        for (final Element member : type.getEnclosedElements()) {
            if (!(member instanceof final ExecutableElement method)) {
                continue;
            }
            if (method.isDefault() || method.getModifiers().contains(Modifier.STATIC)
                    || method.getModifiers().contains(Modifier.PRIVATE)) {
                continue;
            }
            signatures.add(signatureOf(method, types));
        }
        return signatures;
    }

    /**
     * Spells one method as the adapter will declare it.
     *
     * <p>Parameters are named {@code p0}, {@code p1} rather than by the interface's own names on
     * purpose: a parameter name is not reliably available to a processor, and a body that is empty has
     * no use for one.
     *
     * <p>The erased type is what is written, for the reason
     * {@link DeclaredTypes#renderedNameOf(javax.lang.model.type.TypeMirror)} exists - a type
     * annotation is part of how a parameter was spelled and not part of what it denotes, and one the
     * interface keeps private renders into a file that cannot see it.
     */
    private static @NotNull String signatureOf(final @NotNull ExecutableElement method,
                                               final @NotNull DeclaredTypes types) {
        final StringBuilder signature =
                new StringBuilder(method.getSimpleName().toString()).append('(');
        final List<? extends VariableElement> parameters = method.getParameters();
        for (int index = 0; index < parameters.size(); index++) {
            if (index > 0) {
                signature.append(", ");
            }
            signature.append("final ").append(types.renderedNameOf(parameters.get(index).asType()))
                    .append(" p").append(index);
        }
        return signature.append(')').toString();
    }
}
