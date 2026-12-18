package de.splatgames.aether.connex.apt.model;

import org.jetbrains.annotations.NotNull;

import javax.lang.model.element.Element;
import javax.lang.model.type.TypeMirror;

/**
 * One component of a packet, as the three things every later decision needs from it.
 *
 * <p>A packet's components arrive as {@link javax.lang.model.element.RecordComponentElement} on a
 * record and as {@link javax.lang.model.element.VariableElement} on anything else, and every caller
 * that follows wants the same three answers out of either: what to attach a diagnostic to, what the
 * component is called, and what type it was declared as. Carrying those three rather than the
 * element itself is what lets one set of readers serve both shapes.
 *
 * <h2>Why the declaration is kept</h2>
 *
 * <p>The element is not only where the name and the type came from - it is where a refusal has to be
 * reported. A diagnostic attached to the packet rather than to the component that caused it makes
 * {@code javac} resolve the wrong line, and an IDE link the developer to a type instead of to the
 * declaration they wrote. So the element travels with the answers taken from it.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable in itself. The {@link javax.lang.model.element.Element} and
 * {@link javax.lang.model.type.TypeMirror} it holds belong to one compilation and are safe only on
 * the thread that compilation runs on, which is what
 * {@link javax.annotation.processing.Processor} requires of every implementation anyway.
 *
 * @param declaration the element the component was declared by, and the element a refusal about it
 *                    is reported against
 * @param name        the component's own simple name
 * @param type        the type the component was declared as, before any erasure
 * @author Erik Pförtner
 * @since 0.1.0
 */
public record PacketComponent(@NotNull Element declaration,
                              @NotNull String name,
                              @NotNull TypeMirror type) {
}
