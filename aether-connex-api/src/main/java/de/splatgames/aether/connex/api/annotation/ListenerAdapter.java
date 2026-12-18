package de.splatgames.aether.connex.api.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Asks for an adapter to be generated beside a listener interface.
 *
 * <p>A protocol's listener interface has one method per packet of its phase and direction. That is
 * what makes it useful: adding a packet and forgetting to handle it does not compile, and the
 * compiler says which end forgot. It is also what makes it heavy - an implementation that cares
 * about two packets out of forty still writes forty methods.
 *
 * <h2>What the adapter costs, said where the decision is made</h2>
 *
 * <p>The adapter is a class implementing the interface with an empty body for every method, so a
 * subclass overrides the ones it wants. What it gives up is the whole reason the interface has a
 * method per packet: <strong>a packet added to this phase later compiles against the adapter and
 * does not compile against the interface.</strong> A subclass silently stops handling a packet that
 * did not exist when it was written, and nothing says so - not at compile time, and not at run time
 * either, because a listener that does nothing is indistinguishable from one that decided to.
 *
 * <p>So this is a choice with a consequence rather than a convenience. Extend the adapter where an
 * implementation genuinely handles a few packets out of many and can live with a later one going
 * unhandled - a metrics listener, a test double, a bridge that forwards two packets and ignores the
 * rest. Implement the interface anywhere the compiler noticing a new packet is worth more than the
 * empty methods cost, which is most application code.
 *
 * <h2>Why this is an annotation rather than a default method</h2>
 *
 * <p>The softening could have been put on the interface itself, as a default body per method. That
 * would take the choice away: every implementation would then silently accept a new packet, and the
 * strictness would be gone for everybody rather than for whoever asked. The interface keeps no
 * default methods, and an adapter is generated beside it for callers who want one.
 *
 * <h2>What is generated</h2>
 *
 * <p>One class per annotated interface, named after it with {@code Adapter} appended, in the same
 * package, implementing the interface with an empty body for every method it declares. It is not
 * abstract: an adapter that could not be instantiated would be useless as a test double, which is
 * one of the shapes it exists for.
 *
 * <p>Only the methods the interface declares itself are given bodies. A method inherited from a
 * supertype the interface extends belongs to that supertype's own adapter.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.SOURCE)
public @interface ListenerAdapter {
}
