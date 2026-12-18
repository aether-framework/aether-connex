package de.splatgames.aether.connex.apt.model;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.apt.render.CodecRenderer;
import org.jetbrains.annotations.NotNull;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the components out of a packet declaration, and answers what a caller needs to know about
 * their names.
 *
 * <p>Three questions live here, and they are together because all three are about the components of
 * one type taken as a set rather than about any single one: which components a declaration has, which
 * of them repeat, and which names the generated decode has already taken. The last of those cannot be
 * answered from a component on its own, which is why it is not a method on
 * {@link PacketComponent}.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state. Every method is a function of its arguments, and the arguments belong
 * to one compilation.
 *
 * @author Erik Pförtner
 * @see PacketComponent
 * @since 0.1.0
 */
public final class PacketComponents {

    /**
     * Never instantiated: every answer here is a function of its arguments.
     */
    private PacketComponents() {
    }

    /**
     * Reads the components a packet declaration is made of, in declaration order.
     *
     * <p>A record is read through its record components and anything else through its non-static
     * fields. Declaration order is what the caller is being handed: this generator binds components
     * positionally to a constructor, so the order this returns is the order the wire form has.
     *
     * <h4>Why a record is not read through its fields</h4>
     *
     * <p>A record component and the field {@code javac} synthesizes from it carry the same annotation
     * mirror and are both enclosed elements. Reading the components alone is what keeps one written
     * annotation from being counted as two, which would otherwise turn every annotated record
     * component into a refusal for carrying two annotations of one family.
     *
     * @param type the annotated type
     * @return its components, in declaration order, empty if it has none
     * @throws NullPointerException if the type is {@code null}
     */
    public static @NotNull List<PacketComponent> of(final @NotNull TypeElement type) {
        final List<PacketComponent> components = new ArrayList<>();
        if (type.getKind() == ElementKind.RECORD) {
            for (final RecordComponentElement component : type.getRecordComponents()) {
                components.add(new PacketComponent(component, component.getSimpleName().toString(),
                        component.asType()));
            }
            return components;
        }
        for (final VariableElement field : ElementFilter.fieldsIn(type.getEnclosedElements())) {
            if (!field.getModifiers().contains(Modifier.STATIC)) {
                components.add(new PacketComponent(field, field.getSimpleName().toString(),
                        field.asType()));
            }
        }
        return components;
    }

    /**
     * Returns whether a component is declared as a repetition.
     *
     * <p>Asked of the annotation rather than of the type: the three annotations that name a repeated
     * read are what make a component repeated here, and a component declared as a list without one of
     * them is a component this generator does not describe.
     *
     * @param component the component to ask about
     * @return whether it carries one of the three repeated-read annotations
     * @throws NullPointerException if the component is {@code null}
     */
    public static boolean isRepeated(final @NotNull PacketComponent component) {
        return component.declaration().getAnnotation(Element.class) != null
                || component.declaration().getAnnotation(Element.Texts.class) != null
                || component.declaration().getAnnotation(Element.ByteArrays.class) != null;
    }

    /**
     * Returns whether a component name collides with a local the generated decode keeps for itself.
     *
     * <p>The generated decode keeps a local for its own buffer parameter and, for every repeated
     * component, a count and an index local derived from that component's own name. A component named
     * the same as one of those either shadows the local it collides with or is read back from itself,
     * and either way the file that results is not the file its own source implies.
     *
     * <p>How each of those locals is spelled is the renderer's to change, which is why this asks
     * {@link CodecRenderer} rather than holding a spelling of its own. The set of derived names
     * depends on which siblings repeat, which is why the whole component list is a parameter.
     *
     * @param components every component of the same packet, because the derived names depend on which
     *                   of them repeat
     * @param name       the name to ask about
     * @return whether the generated decode has already taken that name
     * @throws NullPointerException if either argument is {@code null}
     */
    public static boolean reservedByTheGenerator(final @NotNull List<PacketComponent> components,
                                                 final @NotNull String name) {
        if (CodecRenderer.reservesLocal(name)) {
            return true;
        }
        for (final PacketComponent component : components) {
            if (isRepeated(component) && CodecRenderer.derivesLocal(component.name(), name)) {
                return true;
            }
        }
        return false;
    }
}
