package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.io.Serializable;
import java.util.Locale;

/**
 * The number of a diagnostic, rendered as {@code AC####}.
 *
 * <p>A code names one mistake, so that a developer who reads {@code AC1001} in a build failure and
 * searches for it finds exactly one explanation. Codes are allocated in {@link Diagnostics}, which
 * is the framework's only catalog, and a published code is never reused for a different mistake:
 * reuse turns a search result into a wrong answer.
 *
 * <p>This type is deliberately a value over the number rather than a closed enumeration. A test, a
 * fixture or an experiment can invent a code without spending a real one out of the catalog, and
 * the catalog stays the record of what the framework itself reports.
 *
 * <h2>Range</h2>
 *
 * <p>The number is between {@code 0} and {@code 9999}, which is what four digits render. Anything
 * else is refused with an {@link IllegalArgumentException}, because a code outside the range is a
 * mistake by whoever declared it rather than anything a peer did.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * DiagnosticCode code = new DiagnosticCode(1001);
 *
 * code.number();   // 1001
 * code.id();       // "AC1001"
 * code.toString(); // "AC1001"
 * }
 *
 * @param number the four-digit number the code renders, between {@code 0} and {@code 9999}
 * @author Erik Pförtner
 * @see Diagnostics
 * @since 0.1.0
 */
public record DiagnosticCode(int number) implements Serializable {

    /**
     * The smallest number four digits render.
     */
    private static final int LOWEST_NUMBER = 0;

    /**
     * The largest number four digits render.
     */
    private static final int HIGHEST_NUMBER = 9999;

    /**
     * Creates a code over the given number.
     *
     * @param number the four-digit number the code renders, between {@code 0} and {@code 9999}
     * @throws IllegalArgumentException if the number is outside the range four digits render
     */
    public DiagnosticCode {
        if (number < LOWEST_NUMBER || number > HIGHEST_NUMBER) {
            throw new IllegalArgumentException(
                    "A diagnostic code is a four-digit number between " + LOWEST_NUMBER + " and "
                            + HIGHEST_NUMBER + ", but was " + number + ".");
        }
    }

    /**
     * Returns the code as it is written and searched for, such as {@code AC1001}.
     *
     * @return the code rendered with its {@code AC} prefix and padded to four digits
     */
    public @NotNull String id() {
        return String.format(Locale.ROOT, "AC%04d", this.number);
    }

    /**
     * Returns the same text as {@link #id()}, so that a code interpolated into a message reads as
     * the code a developer searches for rather than as the record's component list.
     *
     * @return the code rendered with its {@code AC} prefix and padded to four digits
     */
    @Override
    public @NotNull String toString() {
        return this.id();
    }
}
