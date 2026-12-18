package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashSet;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Neither rule below finds a class in this repository that plugs itself into the JDK's provider
 * architecture or drives a raw cryptographic engine by name - the two shapes a hand-written
 * primitive most commonly takes - and using an audited implementation directly stays legal.
 *
 * <p>That is a statement about what these two rules catch, not a proof that no primitive could ever
 * be written here: a bytecode-level check sees a supertype and a named dependency, not intent, so a
 * hand-rolled transform that never registers as a provider, or an engine reached through
 * {@code Class.forName} rather than a static import, is outside what either rule can see. That is a
 * limit of what these rules are - static analysis over compiled dependencies - and not a defect in
 * either one; closing it would mean reasoning about what a method's bytecode does rather than what
 * it declares, which is a different kind of check than this class runs.
 *
 * <p>The two halves of the first sentence are why neither rule below bans a package. A package is
 * the wrong unit here and provably so: {@code javax.crypto.Cipher} and {@code javax.crypto.CipherSpi}
 * share one, as do {@code java.security.MessageDigest} and {@code java.security.MessageDigestSpi},
 * and the implementation standard names {@code MessageDigest.isEqual} as the call to make rather
 * than the constant-time comparison to write by hand. A rule banning {@code java.security} would
 * forbid the one thing that document requires.
 *
 * <p>So the line is drawn at what a class <em>is</em> and what it <em>drives</em>, rather than at
 * where a type it names happens to live. {@link #noTypeImplementsACryptographicServiceProvider}
 * reports a class that extends or implements a service provider interface, which is what supplying
 * an algorithm looks like in the JDK's own vocabulary.
 * {@link #noTypeDrivesARawCryptographicEngine} reports a class that reaches for one of the engines a
 * construction is assembled out of - a cipher, a MAC, a key agreement - which is where nonce
 * management, mode selection and padding become somebody's problem, and this project has decided
 * that somebody is a maintained library. Neither rule touches a hash, a comparison, an SSL context
 * or a trust manager, because using those is the intended path.
 *
 * <p>A third rule, {@link #theEngineNamesNoTypeFromTheCryptoModule}, is the same statement from the
 * other side: the engine cannot name the module where the placement of encryption is decided, so it
 * cannot come to depend on which implementation was chosen.
 *
 * <p>{@link CryptographyFixtureTest} proves each rule can still fire, and proves the first two stay
 * silent about the endorsed calls. A rule nothing has ever seen fail is not a rule, and a rule
 * nothing has ever seen stay quiet is a ban on the supported path.
 */
@AnalyzeClasses(
        packages = "de.splatgames.aether.connex",
        importOptions = ImportOption.DoNotIncludeTests.class)
// ArchUnit rules are declared as static final fields, and the library's own convention names them
// in lower camel case so the declaration reads as the sentence it is. That collides with the
// constant naming rule, and renaming these to SCREAMING_SNAKE would make every rule harder to read
// in exchange for consistency with constants they have nothing in common with.
@SuppressWarnings("checkstyle:ConstantName")
class CryptographyTest {

    /**
     * The types whose whole purpose is to be extended by an algorithm implementation, plus
     * {@code java.security.Provider}, which is how a set of them is published to the platform,
     * {@code java.security.Key}, which is key material given a representation of one's own, and the
     * three JSSE types a certificate or hostname check is actually written as.
     *
     * <p>{@code X509ExtendedTrustManager}, {@code X509TrustManager} and
     * {@code X509ExtendedKeyManager} are not algorithm suppliers in the sense the rest of this set
     * is, but they gate exactly the decision this project never leaves to application code: whether a certificate
     * or a hostname is accepted. A trust manager with every check left empty compiles and passes
     * every other rule here, because it drives no engine and implements no {@code Spi} - it is a
     * decision written entirely in application code, which is precisely why it belongs on this list
     * rather than on {@link #RAW_ENGINE_NAMES}.
     *
     * <p>Named individually rather than matched by a suffix. {@code Provider} and {@code Key} carry
     * no {@code Spi} in their names, and a suffix match would equally catch a type of ours that
     * happened to end in those three letters.
     */
    static final Set<String> SERVICE_PROVIDER_TYPES = Set.of(
            "java.security.Provider",
            "java.security.AlgorithmParameterGeneratorSpi",
            "java.security.AlgorithmParametersSpi",
            "java.security.Key",
            "java.security.KeyFactorySpi",
            "java.security.KeyPairGeneratorSpi",
            "java.security.KeyStoreSpi",
            "java.security.MessageDigestSpi",
            "java.security.SecureRandomSpi",
            "java.security.SignatureSpi",
            "java.security.cert.CertPathBuilderSpi",
            "java.security.cert.CertPathValidatorSpi",
            "java.security.cert.CertStoreSpi",
            "java.security.cert.CertificateFactorySpi",
            "javax.crypto.CipherSpi",
            "javax.crypto.ExemptionMechanismSpi",
            "javax.crypto.KEMSpi",
            "javax.crypto.KeyAgreementSpi",
            "javax.crypto.KeyGeneratorSpi",
            "javax.crypto.MacSpi",
            "javax.crypto.SecretKeyFactorySpi",
            "javax.net.ssl.KeyManagerFactorySpi",
            "javax.net.ssl.SSLContextSpi",
            "javax.net.ssl.TrustManagerFactorySpi",
            "javax.net.ssl.X509ExtendedKeyManager",
            "javax.net.ssl.X509ExtendedTrustManager",
            "javax.net.ssl.X509TrustManager");

    /**
     * The engines a cryptographic construction is assembled out of, matched by their exact fully
     * qualified names.
     *
     * <p>A whole-name match is what keeps each of these apart from the provider interface sitting
     * beside it in the same package: {@code javax.crypto.Cipher} is listed and
     * {@code javax.crypto.CipherSpi} is not reached by that listing, which is the distinction a
     * package-level rule cannot make at all.
     *
     * <p>{@code java.security.MessageDigest} is deliberately absent, and so is everything under
     * {@code javax.net.ssl}. A digest is not a construction, {@code MessageDigest.isEqual} is the
     * comparison this project is required to call rather than write, and an SSL context is the
     * audited path this framework is built to reach for.
     */
    static final String RAW_ENGINE_NAMES =
            "javax\\.crypto\\.(Cipher|CipherInputStream|CipherOutputStream|KEM|KeyAgreement"
                    + "|KeyGenerator|Mac|SecretKeyFactory)"
                    + "|java\\.security\\.(KeyPairGenerator|Signature)";

    /**
     * Catches the shape a hand-written primitive most commonly takes: a class that plugs itself into
     * the JDK's provider architecture, which is ordinarily how an algorithm of one's own becomes
     * reachable through {@code getInstance}.
     *
     * <p>Not the only way. A construction that never registers as a provider - a transform written
     * directly over a {@code byte[]}, or an engine obtained through {@code Class.forName} rather than
     * a static import naming it - compiles with zero violations against this rule, because neither
     * shape names a supertype this rule watches for or a dependency this rule can see. That is a
     * limit of what a bytecode-level check can prove, not something this rule was meant to close.
     */
    @ArchTest
    static final ArchRule noTypeImplementsACryptographicServiceProvider = classes()
            .that().resideInAPackage("de.splatgames.aether.connex..")
            .should(new NotExtendACryptographicServiceProvider())
            .because("this framework decides where in a connection's life encryption begins and "
                    + "never how it works; an algorithm comes from an audited, maintained "
                    + "implementation, and a class extending a service provider interface is one "
                    + "written here");

    /**
     * Catches the other shape, which needs no subclass at all: a construction assembled out of raw
     * engines, where the mode, the padding and the nonce are chosen by whoever wrote the calls.
     */
    @ArchTest
    static final ArchRule noTypeDrivesARawCryptographicEngine = noClasses()
            .that().resideInAPackage("de.splatgames.aether.connex..")
            .should().dependOnClassesThat().haveNameMatching(RAW_ENGINE_NAMES)
            .because("a cipher, a MAC or a key agreement driven by hand is a construction this "
                    + "repository would then own the nonce management and the mode selection of; "
                    + "the protocol handler an audited library publishes is the supported path");

    /**
     * The other half of "never how it works": the engine cannot name the module where placement is
     * decided, so it cannot come to depend on what a stage returns or on which stage was chosen.
     *
     * <p>Written as a rule rather than left to the module graph because the two say different
     * things. Maven says {@code aether-connex-crypto} depends on {@code aether-connex-core} and
     * therefore that the reverse edge cannot be declared; this says that no class of the engine
     * names a crypto type at all, which is what makes an implementation substitutable without the
     * engine noticing. A future row that wants the engine to install a handler at a phase boundary
     * has to give the engine a vocabulary of its own for it, and this rule is what turns "we meant
     * to" into a build failure.
     */
    @ArchTest
    static final ArchRule theEngineNamesNoTypeFromTheCryptoModule = noClasses()
            .that().resideInAPackage("de.splatgames.aether.connex")
            .or().resideInAPackage("de.splatgames.aether.connex.core..")
            .should().dependOnClassesThat().resideInAPackage("de.splatgames.aether.connex.crypto..")
            .because("the engine decides when a connection changes phase and never what protects "
                    + "the channel afterwards; a stage answers with a handler and the engine "
                    + "installs it without learning what it does");

    /**
     * Reports a class that has one of {@link #SERVICE_PROVIDER_TYPES} anywhere above it.
     *
     * <p>The whole resolved hierarchy rather than the direct supertype, so that a class reaching a
     * provider interface through an abstract class of its own is reported exactly as one that names
     * it directly.
     */
    private static final class NotExtendACryptographicServiceProvider extends ArchCondition<JavaClass> {

        private NotExtendACryptographicServiceProvider() {
            super("not extend or implement a cryptographic service provider interface");
        }

        @Override
        public void check(final JavaClass javaClass, final ConditionEvents events) {
            for (final JavaClass supertype : supertypesOf(javaClass)) {
                if (!SERVICE_PROVIDER_TYPES.contains(supertype.getName())) {
                    continue;
                }
                events.add(SimpleConditionEvent.violated(javaClass,
                        javaClass.getName() + " implements the cryptographic service provider "
                                + "interface " + supertype.getName()));
            }
        }

        private static @NotNull Set<JavaClass> supertypesOf(final @NotNull JavaClass javaClass) {
            final Set<JavaClass> supertypes = new LinkedHashSet<>(javaClass.getAllRawSuperclasses());
            supertypes.addAll(javaClass.getAllRawInterfaces());
            return supertypes;
        }
    }
}
