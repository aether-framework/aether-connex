package de.splatgames.aether.connex.apt.model;

import org.jetbrains.annotations.NotNull;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
     * Returns a signature for every abstract method an adapter of this interface has to implement,
     * whether the interface declares it or inherits it.
     *
     * <p>An adapter is a concrete class, so it has to give a body to every abstract method of the
     * interface it implements, including those the interface inherits: without them the generated
     * class does not compile. A method the interface inherits and overrides with a {@code default}
     * body is not abstract any more and is left out, and so is an abstract redeclaration of a public
     * method of {@link Object}, which every class already implements.
     *
     * <p>Each parameter is spelled as a member of the annotated interface, so a method inherited
     * from {@code Base<String>} takes a {@code String} and not the type variable of {@code Base}. Two
     * superinterfaces that declare the same method give one body, not two.
     *
     * <p>Whether a method returns a value is not checked here: an adapter cannot implement one, and
     * {@link #valueReturningMethodsOf(TypeElement, ProcessingEnvironment)} is what finds them so the
     * processor can refuse the interface before anything is rendered.
     *
     * @param type        the annotated interface
     * @param environment the environment of this compilation, used to find the inherited methods and
     *                    to read each method as a member of the interface
     * @param types       the type questions of this compilation, used to spell each parameter
     * @return one signature per method needing a body, the interface's own methods first in
     *         declaration order, without a return type or a body
     * @throws NullPointerException if any argument is {@code null}
     * @since 0.1.1
     */
    public static @NotNull List<String> signaturesOf(final @NotNull TypeElement type,
                                                     final @NotNull ProcessingEnvironment environment,
                                                     final @NotNull DeclaredTypes types) {
        final Set<String> signatures = new LinkedHashSet<>();
        for (final ExecutableElement method : abstractMethodsOf(type, environment)) {
            final ExecutableType asMember = asMemberOf(type, method, environment.getTypeUtils());
            signatures.add(signatureOf(method.getSimpleName().toString(),
                    asMember.getParameterTypes(), types));
        }
        return List.copyOf(signatures);
    }

    /**
     * Returns every abstract method of this interface, declared or inherited, that returns a value.
     *
     * <p>An adapter gives each abstract method a body that does nothing, and for a method that
     * returns a value there is no value it could return that suits every caller. The processor
     * refuses such an interface with {@code AC5028} instead of generating a class that does not
     * compile.
     *
     * @param type        the annotated interface
     * @param environment the environment of this compilation
     * @return the methods that return a value, each with its return type as seen from the interface,
     *         empty if every abstract method returns {@code void}
     * @throws NullPointerException if either argument is {@code null}
     * @since 0.1.1
     */
    public static @NotNull List<Returning> valueReturningMethodsOf(
            final @NotNull TypeElement type, final @NotNull ProcessingEnvironment environment) {
        final List<Returning> returning = new ArrayList<>();
        for (final ExecutableElement method : abstractMethodsOf(type, environment)) {
            final TypeMirror returnType =
                    asMemberOf(type, method, environment.getTypeUtils()).getReturnType();
            if (returnType.getKind() != TypeKind.VOID) {
                returning.add(new Returning(method, returnType));
            }
        }
        return List.copyOf(returning);
    }

    /**
     * One abstract method that returns a value, with the return type it has as a member of the
     * annotated interface.
     *
     * @param method     the method, declared by the annotated interface or by one of its
     *                   superinterfaces
     * @param returnType what it returns, as seen from the annotated interface
     * @since 0.1.1
     */
    public record Returning(@NotNull ExecutableElement method, @NotNull TypeMirror returnType) {
    }

    /**
     * Returns a signature for every method this interface declares itself that an adapter has to
     * implement.
     *
     * <p>Three kinds of method are left out because an adapter has nothing to add to them. A default
     * method already has a body, a static method is not inherited by an implementation, and a private
     * one is not visible to it. What remains is exactly the set an implementation is otherwise forced
     * to write out by hand.
     *
     * <p>Only the methods the interface declares itself are read, so for an interface that inherits
     * an abstract method the result is not enough for a class that compiles. The processor uses
     * {@link #signaturesOf(TypeElement, ProcessingEnvironment, DeclaredTypes)} instead, and this
     * method stays only because it was published with 0.1.0.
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
            signatures.add(signatureOf(method.getSimpleName().toString(),
                    method.getParameters().stream().map(VariableElement::asType).toList(), types));
        }
        return signatures;
    }

    /**
     * Returns every abstract method of the interface, its own first in declaration order and then the
     * inherited ones in the order the compiler lists them.
     *
     * <p>{@link Elements#getAllMembers(TypeElement)} already leaves out a method that a closer type
     * overrides, so a method the interface turns into a {@code default} one is not among them. What
     * it keeps is an abstract redeclaration of a public method of {@link Object}, which every class
     * implements and an adapter must not implement a second time.
     */
    private static @NotNull List<ExecutableElement> abstractMethodsOf(
            final @NotNull TypeElement type, final @NotNull ProcessingEnvironment environment) {
        final Elements elements = environment.getElementUtils();
        final Types types = environment.getTypeUtils();
        final TypeElement object = elements.getTypeElement(Object.class.getName());
        final Set<ExecutableElement> ordered = new LinkedHashSet<>();
        for (final Element member : type.getEnclosedElements()) {
            if (member instanceof final ExecutableElement method) {
                ordered.add(method);
            }
        }
        for (final Element member : elements.getAllMembers(type)) {
            if (member instanceof final ExecutableElement method) {
                ordered.add(method);
            }
        }
        final List<ExecutableElement> abstractMethods = new ArrayList<>();
        for (final ExecutableElement method : ordered) {
            if (method.getKind() == ElementKind.METHOD
                    && method.getModifiers().contains(Modifier.ABSTRACT)
                    && !implementedByObject(method, object, types)) {
                abstractMethods.add(method);
            }
        }
        return abstractMethods;
    }

    /**
     * Returns whether {@link Object} has a public method with the same name and parameter types.
     */
    private static boolean implementedByObject(final @NotNull ExecutableElement method,
                                               final TypeElement object,
                                               final @NotNull Types types) {
        if (object == null) {
            return false;
        }
        for (final Element member : object.getEnclosedElements()) {
            if (!(member instanceof final ExecutableElement candidate)
                    || candidate.getKind() != ElementKind.METHOD
                    || !candidate.getModifiers().contains(Modifier.PUBLIC)
                    || !candidate.getSimpleName().contentEquals(method.getSimpleName())
                    || candidate.getParameters().size() != method.getParameters().size()) {
                continue;
            }
            boolean same = true;
            for (int index = 0; index < method.getParameters().size(); index++) {
                if (!types.isSameType(types.erasure(candidate.getParameters().get(index).asType()),
                        types.erasure(method.getParameters().get(index).asType()))) {
                    same = false;
                    break;
                }
            }
            if (same) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads a method as a member of the annotated interface, so the type arguments the interface
     * gives its superinterfaces are filled in.
     */
    private static @NotNull ExecutableType asMemberOf(final @NotNull TypeElement type,
                                                      final @NotNull ExecutableElement method,
                                                      final @NotNull Types types) {
        return (ExecutableType) types.asMemberOf((DeclaredType) type.asType(), method);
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
    private static @NotNull String signatureOf(final @NotNull String name,
                                               final @NotNull List<? extends TypeMirror> parameters,
                                               final @NotNull DeclaredTypes types) {
        final StringBuilder signature = new StringBuilder(name).append('(');
        for (int index = 0; index < parameters.size(); index++) {
            if (index > 0) {
                signature.append(", ");
            }
            signature.append("final ").append(types.renderedNameOf(parameters.get(index)))
                    .append(" p").append(index);
        }
        return signature.append(')').toString();
    }
}
