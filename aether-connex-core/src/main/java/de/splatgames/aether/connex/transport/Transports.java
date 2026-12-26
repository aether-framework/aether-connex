package de.splatgames.aether.connex.transport;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Finds the transports on this class path and decides which one a connection runs on.
 *
 * <p>Every {@link TransportDriver} reachable through {@link java.util.ServiceLoader} is discovered
 * once, and {@link #select()} answers with the one that has the highest
 * {@linkplain TransportDriver#preference() preference} among those that can actually run here. An
 * application chooses a transport by putting its artifact on the class path; nothing has to be
 * configured for the choice to happen.
 *
 * <h2>What is chosen, and in what order</h2>
 *
 * <table class="striped">
 *   <caption>The shipped drivers, highest preference first</caption>
 *   <thead>
 *     <tr><th scope="col">Name</th><th scope="col">Artifact</th><th scope="col">Runs where</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@code io_uring}</td><td>{@code aether-connex-transport-platform}</td>
 *         <td>Linux kernels new enough for it, with the limits it needs</td></tr>
 *     <tr><td>{@code epoll}</td><td>{@code aether-connex-transport-platform}</td>
 *         <td>Linux</td></tr>
 *     <tr><td>{@code kqueue}</td><td>{@code aether-connex-transport-platform}</td>
 *         <td>BSD and macOS</td></tr>
 *     <tr><td>{@code nio}</td><td>{@code aether-connex-core}</td>
 *         <td>Everywhere</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>A selection is never made on a transport that says it cannot run. That is the whole reason
 * availability is asked at selection time rather than at build time: the same jar is deployed to a
 * kernel that has {@code io_uring} and to one that does not, and it is the second that decides.
 *
 * <h2>Pinning one, and what happens when it is not there</h2>
 *
 * <p>Setting the system property {@value #PIN_PROPERTY} to a driver's
 * {@linkplain TransportDriver#name() name} overrules the preference order. A pinned transport that
 * is missing from the class path, or that is present and cannot run, is an
 * {@link IllegalStateException} naming what was asked for and why it could not be honored -
 * <strong>never</strong> a silent fall back to something else. An operator who pinned a transport
 * did so because the alternative was not acceptable, and a framework that quietly picks the
 * alternative anyway has turned a deployment decision into a performance mystery.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method here is safe to call from any thread. Discovery happens once, on the first call,
 * and the list it produces is unmodifiable.
 *
 * {@snippet lang=java :
 * // What ran, and what did not, and why - the line to log at start-up or put behind a health check.
 * System.out.println(Transports.describe());
 *
 * // io_uring on a Linux 6.x host with aether-connex-transport-platform on the class path,
 * // nio on a machine with neither.
 * TransportDriver driver = Transports.select();
 * }
 *
 * @author Erik Pförtner
 * @see TransportDriver
 * @since 0.1.0
 */
public final class Transports {

    /**
     * The system property that pins one transport by name, overruling the preference order.
     *
     * <p>Read on every {@link #select()} rather than once, so a test or an application that sets it
     * late still gets the transport it asked for.
     */
    public static final String PIN_PROPERTY = "aether.connex.transport";

    private static final Discovery DISCOVERY = discover(
            ServiceLoader.load(TransportDriver.class, Transports.class.getClassLoader()).iterator());

    private static final List<TransportDriver> DISCOVERED = DISCOVERY.drivers();

    private Transports() {
    }

    /**
     * Every transport found on the class path, in the order they would be chosen.
     *
     * <p>Highest preference first, and by name where two drivers ask equally, so the order is the
     * same on two machines with the same class path. Availability is not consulted: this is what is
     * <em>there</em>, and {@link TransportDriver#isAvailable()} is what says what could run.
     *
     * @return the drivers, never empty as long as this artifact is intact, and unmodifiable
     */
    public static @NotNull List<TransportDriver> discovered() {
        return DISCOVERED;
    }

    /**
     * The transport a connection should run on.
     *
     * <p>The pinned one if {@value #PIN_PROPERTY} names it, and otherwise the available driver with
     * the highest preference.
     *
     * @return the driver to build an event-loop group and channels from
     * @throws IllegalStateException if a pinned transport is missing or cannot run, or - which means
     *                               this artifact is damaged, because it ships one that always can -
     *                               if no transport is available at all
     */
    public static @NotNull TransportDriver select() {
        return select(DISCOVERED, System.getProperty(PIN_PROPERTY));
    }

    /**
     * A line per transport: its name, whether it can run here, and why not where it cannot.
     *
     * <p>Written for a start-up log and for the question a deployment actually asks, which is never
     * "which transports exist" but "why am I not on the fast one".
     *
     * <p>A driver that is declared on the class path but could not be constructed is not one of the
     * {@linkplain #discovered() discovered} drivers, because it cannot be chosen; it gets a line of
     * its own after them, starting with {@code dropped:} and giving the error that dropped it.
     *
     * @return the description, one driver per line, the selected one marked, followed by one line per
     *         driver that could not be constructed
     */
    public static @NotNull String describe() {
        return describe(DISCOVERY, System.getProperty(PIN_PROPERTY));
    }

    /**
     * The description itself, over a discovery a caller supplies.
     *
     * <p>Separate from {@link #describe()} for the reason {@link #select(List, String)} is: a driver
     * that fails to load is not something the class path of a test can be relied on to contain.
     *
     * @param discovery what was found, and what was dropped while looking
     * @param pinned    the name that was pinned, or {@code null} where none was
     * @return the description
     */
    static @NotNull String describe(final @NotNull Discovery discovery, final @Nullable String pinned) {
        final StringBuilder out = new StringBuilder();
        TransportDriver selected = null;
        try {
            selected = select(discovery.drivers(), pinned);
        } catch (final IllegalStateException none) {
            out.append("No transport was selected: ").append(none.getMessage()).append('\n');
        }
        for (final TransportDriver driver : discovery.drivers()) {
            out.append(driver == selected ? "* " : "  ")
                    .append(driver.name())
                    .append(" (preference ").append(driver.preference()).append("): ");
            if (driver.isAvailable()) {
                out.append("available");
            } else {
                final Throwable cause = driver.unavailabilityCause();
                out.append("unavailable");
                if (cause != null) {
                    out.append(" - ").append(cause);
                }
            }
            out.append('\n');
        }
        for (final Throwable error : discovery.dropped()) {
            out.append("  dropped: ").append(error).append('\n');
        }
        return out.toString();
    }

    /**
     * The selection itself, over a list a caller supplies.
     *
     * <p>Separate from {@link #select()} so that the rule can be exercised against drivers that do
     * not exist on the machine running the test. What is on the class path here is one transport and
     * whatever the platform artifact adds; the order between four of them, and the refusal to
     * silently replace a pinned one, are decisions that must hold on every machine.
     *
     * @param drivers the drivers to choose from, already in discovery order
     * @param pinned  the name that was pinned, or {@code null} where none was
     * @return the chosen driver
     * @throws IllegalStateException if the pinned name matches nothing, if the pinned driver cannot
     *                               run, or if nothing available was offered at all
     */
    static @NotNull TransportDriver select(final @NotNull List<TransportDriver> drivers,
                                           final @Nullable String pinned) {
        if (pinned != null && !pinned.isBlank()) {
            return pinnedOne(drivers, pinned.trim().toLowerCase(Locale.ROOT));
        }
        for (final TransportDriver driver : drivers) {
            if (driver.isAvailable()) {
                return driver;
            }
        }
        throw new IllegalStateException("No transport on this class path can run here, and "
                + "aether-connex-core ships one that always can, so this class path is missing or "
                + "shadowing part of it. Found: " + names(drivers) + ".");
    }

    /**
     * Answers with the driver an operator pinned, or explains why it cannot be honored.
     *
     * <p>Two refusals rather than one, because "you asked for a transport this build does not have"
     * and "you asked for one this machine cannot run" send an operator to different places.
     */
    private static @NotNull TransportDriver pinnedOne(final @NotNull List<TransportDriver> drivers,
                                                      final @NotNull String pinned) {
        for (final TransportDriver driver : drivers) {
            if (!driver.name().equals(pinned)) {
                continue;
            }
            if (driver.isAvailable()) {
                return driver;
            }
            final Throwable cause = driver.unavailabilityCause();
            throw new IllegalStateException(PIN_PROPERTY + " pins the " + pinned + " transport, "
                    + "which is on this class path but cannot run here"
                    + (cause == null ? "" : ": " + cause)
                    + ". Nothing else is chosen in its place, because a pinned transport is a "
                    + "decision rather than a preference. Unset the property to take the best "
                    + "available one, which would be " + bestAvailableName(drivers) + ".", cause);
        }
        throw new IllegalStateException(PIN_PROPERTY + " pins the " + pinned + " transport, and no "
                + "driver of that name is on this class path. Found: " + names(drivers) + ". A "
                + "native transport arrives with aether-connex-transport-platform.");
    }

    /**
     * The name of what would run if nothing were pinned, for the refusal above to name.
     */
    private static @NotNull String bestAvailableName(final @NotNull List<TransportDriver> drivers) {
        for (final TransportDriver driver : drivers) {
            if (driver.isAvailable()) {
                return driver.name();
            }
        }
        return "none";
    }

    private static @NotNull String names(final @NotNull List<TransportDriver> drivers) {
        final StringBuilder out = new StringBuilder();
        for (final TransportDriver driver : drivers) {
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(driver.name());
        }
        return out.isEmpty() ? "nothing" : out.toString();
    }

    /**
     * Loads every driver once, in the order a selection walks them.
     *
     * <p>A driver whose class is on the class path but cannot be constructed is dropped rather than
     * allowed to fail the whole discovery: one broken contribution must not take the transport this
     * framework guarantees down with it. The error that dropped it is kept, so that
     * {@link #describe()} can name it. The rest are sorted by preference and then by name, so two
     * machines with the same class path walk them in the same order.
     *
     * @param providers the providers as {@link ServiceLoader} hands them out
     * @return the drivers that could be constructed, and the errors of those that could not
     */
    static @NotNull Discovery discover(final @NotNull Iterator<TransportDriver> providers) {
        final List<TransportDriver> drivers = new ArrayList<>();
        final List<Throwable> dropped = new ArrayList<>();
        while (providers.hasNext()) {
            try {
                drivers.add(providers.next());
            } catch (final ServiceConfigurationError broken) {
                // Not thrown on, and this is the one place it is right not to: the alternative is
                // that a half-installed optional transport stops an application that never asked
                // for it from starting at all. It is kept for describe() instead.
                dropped.add(broken);
            }
        }
        drivers.sort(Comparator.comparingInt(TransportDriver::preference).reversed()
                .thenComparing(TransportDriver::name));
        return new Discovery(List.copyOf(drivers), List.copyOf(dropped));
    }

    /**
     * What one discovery found.
     *
     * @param drivers the drivers that could be constructed, in the order a selection walks them
     * @param dropped the errors of the drivers that were declared but could not be constructed, in
     *                the order they were met
     */
    record Discovery(@NotNull List<TransportDriver> drivers, @NotNull List<Throwable> dropped) {
    }
}
