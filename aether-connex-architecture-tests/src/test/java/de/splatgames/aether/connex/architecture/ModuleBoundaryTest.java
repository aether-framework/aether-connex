package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.Source;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.net.URI;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Boundary rules that hold across every module at once.
 *
 * <p>This project publishes no module descriptors, so the platform enforces none of this and the
 * enforcer only ever sees coordinates. These rules are the only thing that sees a violation expressed
 * in source, which makes them load-bearing rather than a second opinion - and makes a rule here that
 * checks nothing worse than no rule at all. Keep them few: a rule nobody can explain gets suppressed
 * the first time it is inconvenient.
 *
 * <p>{@code @AnalyzeClasses} must not exclude jars. Every sibling module arrives here packaged rather
 * than as source, so {@code DoNotIncludeJars} would import nothing and every rule below would pass
 * against zero classes. {@link RepositoryConventionTest} guards that, and
 * {@link ModuleBoundaryFixtureTest} guards that each rule can still detect the shape it was written
 * for.
 */
@AnalyzeClasses(
        packages = "de.splatgames.aether.connex",
        importOptions = ImportOption.DoNotIncludeTests.class)
// ArchUnit rules are declared as static final fields, and the library's own convention names them
// in lower camel case so the declaration reads as the sentence it is. That collides with the
// constant naming rule, and renaming these to SCREAMING_SNAKE would make every rule harder to read
// in exchange for consistency with constants they have nothing in common with.
@SuppressWarnings("checkstyle:ConstantName")
class ModuleBoundaryTest {

    /**
     * The allowlist is buffers only: a user defining packet types must not end up compiling against
     * an event loop, an executor or any other engine concern {@code io.netty.util..} carries.
     */
    @ArchTest
    static final ArchRule apiUsesNoNettyBeyondBuffers = noClasses()
            .that().resideInAPackage("de.splatgames.aether.connex.api..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "io.netty.channel..",
                    "io.netty.bootstrap..",
                    "io.netty.handler..",
                    "io.netty.resolver..",
                    "io.netty.util..")
            .because("aether-connex-api is limited to netty-buffer; the engine lives in core");

    /**
     * Migration is a library a user calls where they need it, never a mechanism the dispatcher runs
     * per packet. A per-packet mechanism on the dispatch path costs what nobody sees in advance:
     * offloaded delivery established that the expensive way, needing four attempts and
     * finding a denial of service on the way, because handing work off per connection turned out to
     * need a bound, an ordering promise and a way back out that none of its first three shapes had.
     * Migration on that path would be that discovery again.
     *
     * <p>This is the source half of the boundary. The coordinate half is the
     * {@code enforce-core-migration-ban} {@code bannedDependencies} execution in
     * {@code aether-connex-core/pom.xml}, which catches what this rule cannot see: a dependency
     * declared and never imported leaves no trace in any class file. Both halves are written because
     * either one alone answers only half of "was this edge added".
     */
    @ArchTest
    static final ArchRule coreReachesNothingInMigration = noClasses()
            .that().resideInAPackage("de.splatgames.aether.connex..")
            .and().resideOutsideOfPackages(
                    "de.splatgames.aether.connex.migration..",
                    "de.splatgames.aether.connex.architecture..")
            .should().dependOnClassesThat().resideInAPackage("de.splatgames.aether.connex.migration..")
            .because("migration reads and rewrites what the engine carries, and it runs where a user "
                    + "calls it rather than on the path every packet takes; an engine that migrated "
                    + "per packet would pay for it on every connection whether or not anything "
                    + "needed migrating");

    /**
     * Aether Datafixers is one dialect of the migration SPI and not the SPI's vocabulary, so it stays
     * inside the one module that adapts it.
     *
     * <p>The SPI describes a packet's neutral form and says nothing about which library rewrites it;
     * an application that migrates nothing must be able to depend on the SPI without the dialect's
     * jar arriving with it. This condition asks where a class was actually loaded from rather than
     * what its package is named, reusing the same question
     * {@link NoReachIntoInternalsExceptFromTheOwnModulesRootPackage#moduleOf(JavaClass)} already
     * answers for the internals rule below: a package name is a promise a class makes about itself,
     * and nothing stops a class outside the dialect module from being compiled into a package that
     * merely spells the dialect's package name the same way. Scoping by package alone let exactly that
     * through - a class in {@code de.splatgames.aether.connex.migration.datafixers} compiled into a
     * different module's own output was still "inside" the package as far as {@code resideOutsideOf}
     * could tell, and never reported.
     *
     * <p>This is the source half of the boundary. The coordinate half is the
     * {@code enforce-datafixers-dialect-confinement} {@code bannedDependencies} execution in the root
     * {@code pom.xml}, inherited by every module so a declaration in any of them is caught rather than
     * only in the one this rule happened to already cover - the dialect module and the architecture
     * tests module override it back to {@code <phase>none</phase>} in their own poms, for the reasons
     * each of those poms states. This catches what this source rule cannot see: a dependency declared
     * and never imported leaves no trace in any class file.
     */
    @ArchTest
    static final ArchRule theDatafixersLibraryStaysInsideItsOwnDialectModule = classes()
            .should(new NoClassOutsideTheDialectModuleReachesTheDatafixersLibrary())
            .because("Aether Datafixers is one dialect of the migration SPI rather than part of it, "
                    + "and an application that migrates nothing may not end up carrying it - judged by "
                    + "where a class was actually loaded from, not by its package name alone");

    /**
     * Reports a dependency on {@code de.splatgames.aether.datafixers..} from a class that was not
     * itself loaded from the dialect module's own output directory or jar.
     *
     * <p>Unlike {@code resideOutsideOfPackage}, which only ever reads a class's own fully qualified
     * name, this reuses {@link NoReachIntoInternalsExceptFromTheOwnModulesRootPackage#moduleOf(JavaClass)}
     * to read where the class file actually came from - the one thing that tells two modules putting
     * classes in the same package apart.
     */
    private static final class NoClassOutsideTheDialectModuleReachesTheDatafixersLibrary
            extends ArchCondition<JavaClass> {

        /**
         * The path segment every class loaded from the dialect module's own jar or output directory
         * has, whether the reactor build or an installed jar is what actually got imported.
         */
        private static final String DIALECT_MODULE_SEGMENT = "aether-connex-migration-datafixers";

        /**
         * The package the library itself lives in, matched by exact segment rather than by a suffix
         * that another package could merely happen to share.
         */
        private static final String LIBRARY_PACKAGE = "de.splatgames.aether.datafixers";

        private NoClassOutsideTheDialectModuleReachesTheDatafixersLibrary() {
            super("not depend on classes in " + LIBRARY_PACKAGE
                    + " unless loaded from the " + DIALECT_MODULE_SEGMENT + " module itself");
        }

        @Override
        public void check(final JavaClass javaClass, final ConditionEvents events) {
            if (loadedFromTheDialectModule(javaClass)) {
                return;
            }
            for (final Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                if (!isDatafixersLibraryClass(dependency.getTargetClass())) {
                    continue;
                }
                events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
            }
        }

        private static boolean loadedFromTheDialectModule(final JavaClass javaClass) {
            final String module = NoReachIntoInternalsExceptFromTheOwnModulesRootPackage.moduleOf(javaClass);
            return module != null && module.contains(DIALECT_MODULE_SEGMENT);
        }

        private static boolean isDatafixersLibraryClass(final JavaClass targetClass) {
            final String packageName = targetClass.getPackageName();
            return packageName.equals(LIBRARY_PACKAGE) || packageName.startsWith(LIBRARY_PACKAGE + ".");
        }
    }

    /**
     * Catches the two shapes a boundary erodes in, both of which compile cleanly: another module
     * importing an internal type, and a sibling package inside this one reaching into internals. No
     * module is named, because a {@code crypto.internal} that does not exist yet will need this guard
     * exactly as much as {@code core.internal} does.
     *
     * <p>A module's own root package is neither of those two shapes, and used to be reported as
     * both. It is not another module and it is not a sibling: it is the ancestor of the internals it
     * reaches, and it is where a module's front door goes - {@code de.splatgames.aether.connex} holds
     * {@code ConnexChannel}, whose whole job is to assemble the engine that lives one package below
     * it. Nothing outside {@code core.internal} exposes that engine, so the rule as first written
     * made the module's public surface unbuildable rather than making it careful.
     *
     * <p>The exemption is exactly that and no wider. A class earns it only when it sits in the root
     * package <em>of the module that holds the internals it reaches</em>, so a front door in one
     * module reaching another module's internals is still reported - which is the hole a version that
     * merely spelled out {@code de.splatgames.aether.connex} would have opened, since more than one
     * module may put a class in one package and nothing in a package name says which jar it came out
     * of. Modules are told apart by where a class was actually loaded from, and a module's root
     * package is the longest package every one of its classes sits in or under.
     */
    @ArchTest
    static final ArchRule internalsAreNotReachedFromOutside = classes()
            .should(new NoReachIntoInternalsExceptFromTheOwnModulesRootPackage())
            .because("internal packages carry no compatibility promise, whichever module holds them, "
                    + "except to the root package of the module that holds them");

    /**
     * The facade's whole package is an ordinary client of its own module's front door, and the rule
     * above cannot say so any more.
     *
     * <p>{@code internalsAreNotReachedFromOutside} exempts a package rather than a class, so
     * everything in {@code de.splatgames.aether.connex} earns what was narrowed for
     * {@code ConnexChannel} - not only {@code Connex}, but any helper anyone ever drops beside it in
     * that same bare root package. That is right for the one type whose whole job is to assemble the
     * engine and wrong for everything else there: a call of its own into {@code core.internal} would
     * be a shortcut past the only class allowed to make it, duplicating work that is already written
     * and already tested. Anything the facade needs and cannot reach through published API is a gap
     * in the core rather than a license to reach around it.
     *
     * <p>An earlier version of this rule matched only classes named {@code Connex}, which a
     * package-private helper beside it - {@code Bootstraps.decoder(max)}, say, returning
     * {@code new FrameDecoder(max)} directly - left this rule green on a technicality: the helper's
     * name simply did not match. Scoping by package instead of by name closes that hole without
     * reopening the one {@code internalsAreNotReachedFromOutside} was narrowed to fix.
     *
     * <p>Two names are excluded, by name rather than by role, because they are this module's only
     * other designated seams into its own internals: {@code ConnexChannel}, which assembles the
     * engine, and {@code PhaseSwitch}, which is the one caller of {@code PacketDispatcher} and
     * {@code PacketEncoder}'s own phase-changing methods and is documented as exactly that in its own
     * class - both audited elsewhere, and neither the facade this rule exists to hold to published
     * API alone. Everything else in the package, {@code Connex} included, has no such license.
     *
     * <p>The pattern covers every other class in the package and everything nested inside any of
     * them, anonymous classes included, because the {@code ChannelInitializer} a bootstrap hands its
     * channels is an anonymous class and a dependency taken inside one is recorded against
     * {@code Connex$1} rather than against {@code Connex}.
     */
    @ArchTest
    static final ArchRule theFacadeReachesNothingInternal = noClasses()
            .that().resideInAPackage("de.splatgames.aether.connex")
            .and().haveNameNotMatching(".*\\.(ConnexChannel|PhaseSwitch)(\\$.+)?")
            .should().dependOnClassesThat().resideInAPackage("..internal..")
            .because("everything in this package other than ConnexChannel and PhaseSwitch is an "
                    + "ordinary client of the published API and of those two seams, and can do "
                    + "nothing a user could not do by hand");

    /**
     * The one exception is the exception hierarchy itself: {@link Throwable} is {@link Serializable}
     * and this project's own exceptions read a stream back to re-validate what a constructor would
     * otherwise have enforced, which needs the three hook methods the JDK recognizes by signature.
     *
     * <p>The exemption is granted per dependency rather than per class, so a method that merely shares
     * a hook's name without its exact signature - {@code public static Object readObject(byte[])}
     * opening a stream on attacker bytes - is still reported, and {@link java.io.Externalizable} is
     * never exempt, because implementing it is itself the hazard.
     */
    @ArchTest
    static final ArchRule noJavaSerialization = classes()
            .should(new NoJavaSerializationExceptThroughDeclaredHooks())
            .because("attacker-controlled input is decoded by bounded readers, never by the JDK "
                    + "object stream, except the hook methods the JDK itself calls on a "
                    + "Serializable exception type");

    /**
     * {@code Throwable#printStackTrace} writes from inside the JDK, so no field access is visible in
     * the calling class for it; it is caught explicitly rather than only through the field access
     * below, because it is the single most common way a library ends up printing.
     */
    @ArchTest
    static final ArchRule noPrintingToStandardStreams = noClasses()
            .that().resideOutsideOfPackage("de.splatgames.aether.connex.examples..")
            .should().accessField(System.class, "out")
            .orShould().accessField(System.class, "err")
            .orShould().callMethodWhere(target(name("printStackTrace")))
            .because("a library logs through the facade and leaves the destination to the operator");

    /**
     * Reports a dependency on a class in an {@code internal} package unless the class taking it sits
     * in the root package of the very module that holds the internal package.
     *
     * <p>Two things have to be decided that a package name cannot answer on its own: which module a
     * class belongs to, and which package is that module's root. Both are read off where the class
     * was actually loaded from - the jar entry or the {@code target/classes} directory its
     * {@code .class} file sits in, with the class's own package path cut off the end - because two
     * modules are free to put a class in one package and a rule that could not tell them apart would
     * let a front door in one module reach another module's internals. The root package is then the
     * longest package every class loaded from that same place sits in or under, which is computed in
     * {@link #init(java.util.Collection)} over the whole import rather than guessed per class.
     *
     * <p>A class whose source is unknown - one referenced but never imported - earns no exemption.
     * That is the conservative direction: it is reported rather than quietly allowed.
     *
     * <p>{@link #rootPackageByModule} is mutable state on a condition instance held by a
     * {@code static final} field, and the single instance this rule shares is evaluated five times in
     * one JVM: once as the {@code @ArchTest} itself, and four more times by
     * {@link ModuleBoundaryFixtureTest}, which calls {@code evaluate(...)} on this same rule directly
     * against fixture classes. So {@link #init(Collection)} and {@link #check(JavaClass,
     * ConditionEvents)} run against the same instance more than once in one JVM, which is safe only
     * because nothing here runs those evaluations concurrently with each other, and because
     * {@link #init(Collection)} clears and rebuilds the map on every evaluation rather than assuming
     * it starts empty. A test runner that parallelised evaluations of one rule would need this
     * condition to stop being stateful, or to stop being shared.
     */
    private static final class NoReachIntoInternalsExceptFromTheOwnModulesRootPackage
            extends ArchCondition<JavaClass> {

        /**
         * The package name segment that makes a package internal, matching what
         * {@code resideInAPackage("..internal..")} means: a segment spelled exactly this, anywhere in
         * the package name.
         */
        private static final String INTERNAL_SEGMENT = "internal";

        /**
         * The root package of each module in the import, keyed by where that module's classes were
         * loaded from. Rebuilt on every evaluation by {@link #init(java.util.Collection)}.
         */
        private final Map<String, String> rootPackageByModule = new HashMap<>();

        private NoReachIntoInternalsExceptFromTheOwnModulesRootPackage() {
            super("not depend on classes in an internal package, unless the class sits in the root "
                    + "package of the module that holds them");
        }

        @Override
        public void init(final Collection<JavaClass> allObjectsToTest) {
            this.rootPackageByModule.clear();
            for (final JavaClass javaClass : allObjectsToTest) {
                final String module = moduleOf(javaClass);
                if (module == null) {
                    continue;
                }
                this.rootPackageByModule.merge(module, javaClass.getPackageName(),
                        NoReachIntoInternalsExceptFromTheOwnModulesRootPackage::longestCommonPackage);
            }
        }

        @Override
        public void check(final JavaClass javaClass, final ConditionEvents events) {
            if (isInternal(javaClass.getPackageName())) {
                return;
            }
            for (final Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                if (!isInternal(dependency.getTargetClass().getPackageName())) {
                    continue;
                }
                if (isOwnModulesRootPackage(javaClass, dependency.getTargetClass())) {
                    continue;
                }
                events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
            }
        }

        private boolean isOwnModulesRootPackage(final JavaClass origin, final JavaClass target) {
            final String originModule = moduleOf(origin);
            final String targetModule = moduleOf(target);
            if (originModule == null || !originModule.equals(targetModule)) {
                return false;
            }
            return origin.getPackageName().equals(this.rootPackageByModule.get(originModule));
        }

        /**
         * Returns where the class's own {@code .class} file was loaded from, with the class's package
         * path cut off the end, which is the jar or the output directory of exactly one module.
         *
         * @param javaClass the class to locate
         * @return the location every class of that module shares, or {@code null} if this class was
         *         referenced rather than imported and carries no source
         */
        private static @Nullable String moduleOf(final JavaClass javaClass) {
            final String path = javaClass.getName().replace('.', '/') + ".class";
            return javaClass.getSource()
                    .map(Source::getUri)
                    .map(URI::toString)
                    .filter(uri -> uri.endsWith(path))
                    .map(uri -> uri.substring(0, uri.length() - path.length()))
                    .orElse(null);
        }

        /**
         * Returns the longest package both arguments sit in or under, which over a whole module is
         * that module's root package.
         *
         * @param first  one package name
         * @param second another package name
         * @return the two names' common leading segments, joined with dots, possibly empty
         */
        private static @NotNull String longestCommonPackage(final @NotNull String first,
                                                            final @NotNull String second) {
            final String[] left = first.split("\\.");
            final String[] right = second.split("\\.");
            final StringBuilder common = new StringBuilder();
            for (int index = 0; index < Math.min(left.length, right.length); index++) {
                if (!left[index].equals(right[index])) {
                    break;
                }
                if (index > 0) {
                    common.append('.');
                }
                common.append(left[index]);
            }
            return common.toString();
        }

        private static boolean isInternal(final @NotNull String packageName) {
            for (final String segment : packageName.split("\\.")) {
                if (INTERNAL_SEGMENT.equals(segment)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Reports a dependency on the JDK's object-serialization hooks unless it originates from the exact
     * hook signature the JDK itself calls by reflection on a {@link Serializable} type.
     */
    private static final class NoJavaSerializationExceptThroughDeclaredHooks extends ArchCondition<JavaClass> {

        private NoJavaSerializationExceptThroughDeclaredHooks() {
            super("not depend on java.io.ObjectInputStream, java.io.ObjectOutputStream or "
                    + "java.io.Externalizable outside a declared Serializable hook method");
        }

        @Override
        public void check(final JavaClass javaClass, final ConditionEvents events) {
            for (final Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                if (!isSerializationHazard(dependency.getTargetClass())) {
                    continue;
                }
                if (isExemptHookDependency(javaClass, dependency)) {
                    continue;
                }
                events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
            }
        }

        private static boolean isSerializationHazard(final JavaClass targetClass) {
            return targetClass.isEquivalentTo(ObjectInputStream.class)
                    || targetClass.isEquivalentTo(ObjectOutputStream.class)
                    || targetClass.isEquivalentTo(java.io.Externalizable.class);
        }

        private static boolean isExemptHookDependency(final JavaClass javaClass, final Dependency dependency) {
            final JavaClass targetClass = dependency.getTargetClass();
            // Implementing Externalizable is itself the hazard; there is no hook shape that excuses it.
            if (targetClass.isEquivalentTo(java.io.Externalizable.class)) {
                return false;
            }
            if (!javaClass.isAssignableTo(Serializable.class)) {
                return false;
            }
            final java.util.Set<JavaAccess<?>> accesses = accessesBacking(dependency);
            if (!accesses.isEmpty()) {
                // A method call, field access or constructor call: the origin member is known
                // exactly, so only that member's own signature can earn the exemption.
                return accesses.stream()
                        .map(JavaAccess::getOrigin)
                        .allMatch(origin -> origin instanceof JavaMethod method
                                && isDeclaredHook(method, targetClass));
            }
            // No JavaAccess backs this dependency (a parameter, field or return type reference).
            // Nothing on the class ties the dependency to a specific member here, so the exemption
            // is granted only if every member of the class that mentions the target type is itself
            // a declared hook - a non-hook member sharing the type still fails the class.
            return javaClass.getMethods().stream()
                    .filter(method -> referencesType(method, targetClass))
                    .allMatch(method -> isDeclaredHook(method, targetClass));
        }

        @SuppressWarnings("unchecked")
        private static java.util.Set<JavaAccess<?>> accessesBacking(final Dependency dependency) {
            return (java.util.Set<JavaAccess<?>>) (java.util.Set<?>) dependency.convertTo(JavaAccess.class);
        }

        private static boolean referencesType(final JavaMethod method, final JavaClass targetClass) {
            return method.getRawParameterTypes().stream().anyMatch(parameter -> parameter.equals(targetClass))
                    || method.getRawReturnType().equals(targetClass);
        }

        private static boolean isDeclaredHook(final JavaMethod method, final JavaClass targetClass) {
            if (targetClass.isEquivalentTo(ObjectInputStream.class)) {
                return ("readObject".equals(method.getName())
                        && method.getRawParameterTypes().size() == 1
                        && method.getRawParameterTypes().get(0).isEquivalentTo(ObjectInputStream.class))
                        || ("readObjectNoData".equals(method.getName()) && method.getRawParameterTypes().isEmpty());
            }
            if (targetClass.isEquivalentTo(ObjectOutputStream.class)) {
                return "writeObject".equals(method.getName())
                        && method.getRawParameterTypes().size() == 1
                        && method.getRawParameterTypes().get(0).isEquivalentTo(ObjectOutputStream.class);
            }
            return false;
        }
    }
}
