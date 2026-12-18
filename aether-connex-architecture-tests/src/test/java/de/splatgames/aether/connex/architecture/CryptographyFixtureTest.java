package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import de.splatgames.aether.connex.core.fixtures.EngineReachingCryptoFixture;
import de.splatgames.aether.connex.crypto.CryptoStage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that each rule in {@link CryptographyTest} can detect the shape it was written for, and
 * that neither reports the calls the implementation standard requires be made rather than written.
 *
 * <p>Both halves matter here in a way they do not for every rule. A rule over cryptography is one
 * widened package pattern away from banning the audited path it exists to protect, and a fixture
 * suite that only ever checked for violations would pass just as happily after that widening. So
 * every rule below is evaluated against a fixture that must be reported and against one that must
 * not, in the same import universe.
 *
 * <p>The fixtures live under {@code src/test/java}, which {@code ImportOption.DoNotIncludeTests}
 * filters out of {@link CryptographyTest}'s own import universe entirely. This class imports them
 * explicitly with its own {@link ClassFileImporter} so they never leak into that evaluation and
 * never need an exclusion carved into a rule meant to guard production code.
 */
class CryptographyFixtureTest {

    private static final String FIXTURES = "de.splatgames.aether.connex.architecture.fixtures.crypto";

    @Test
    void theServiceProviderRuleFiresOnAClassThatExtendsTheDigestProviderInterface() {
        final EvaluationResult result = CryptographyTest.noTypeImplementsACryptographicServiceProvider
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.getFailureReport().toString())
                .as("a class extending java.security.MessageDigestSpi is a digest written here, and "
                        + "the report must name both the class and the interface it plugged itself "
                        + "into")
                .contains("HandRolledDigestFixture")
                .contains("java.security.MessageDigestSpi");
    }

    @Test
    void theServiceProviderRuleFiresOnAClassThatExtendsTheTrustManagerInterface() {
        final EvaluationResult result = CryptographyTest.noTypeImplementsACryptographicServiceProvider
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.getFailureReport().toString())
                .as("a trust-all manager is the gap this list was extended for: it drives no "
                        + "engine and implements no Spi, so nothing catches it unless the trust "
                        + "manager interface it extends is on this list itself")
                .contains("TrustEverythingFixture")
                .contains("javax.net.ssl.X509ExtendedTrustManager");
    }

    @Test
    void theServiceProviderRuleIsSilentAboutAClassThatOnlyCallsADigestAndItsConstantTimeComparison() {
        final EvaluationResult result = CryptographyTest.noTypeImplementsACryptographicServiceProvider
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.getFailureReport().toString())
                .as("MessageDigest and MessageDigestSpi share one package, and the implementation "
                        + "standard names MessageDigest.isEqual as the call to make; a rule "
                        + "reporting this fixture would forbid what that document requires")
                .doesNotContain("EndorsedDigestComparisonFixture");
    }

    @Test
    void theRawEngineRuleFiresOnAClassThatObtainsACipherOfItsOwn() {
        final EvaluationResult result = CryptographyTest.noTypeDrivesARawCryptographicEngine
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.getFailureReport().toString())
                .as("Cipher.getInstance is where a mode, a padding and an initialization vector "
                        + "become this repository's to choose")
                .contains("RawCipherFixture")
                .contains("javax.crypto.Cipher");
    }

    @Test
    void theRawEngineRuleIsSilentAboutAMessageDigestWhoseProviderInterfaceSharesItsPackage() {
        final EvaluationResult result = CryptographyTest.noTypeDrivesARawCryptographicEngine
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.getFailureReport().toString())
                .as("the engine list matches whole names, so java.security.MessageDigest is not "
                        + "reached by a pattern written for the engines beside it")
                .doesNotContain("EndorsedDigestComparisonFixture");
    }

    @Test
    void theEnginePatternMatchesAnEngineWithoutAlsoMatchingTheProviderInterfaceBesideIt() {
        assertThat("javax.crypto.Cipher".matches(CryptographyTest.RAW_ENGINE_NAMES))
                .as("the engine itself must be matched, or the rule reports nothing at all")
                .isTrue();
        assertThat("javax.crypto.CipherSpi".matches(CryptographyTest.RAW_ENGINE_NAMES))
                .as("a pattern that also swallowed the Spi type beside it would collapse the two "
                        + "rules into one and would ban the package after all")
                .isFalse();
        assertThat("java.security.MessageDigest".matches(CryptographyTest.RAW_ENGINE_NAMES))
                .as("the one call the implementation standard endorses by name")
                .isFalse();
        assertThat("javax.net.ssl.SSLEngine".matches(CryptographyTest.RAW_ENGINE_NAMES))
                .as("the audited path this framework exists to reach for")
                .isFalse();
    }

    @Test
    void theProviderListNamesTheInterfaceBehindEachEngineTheOtherRuleForbidsDriving() {
        assertThat(CryptographyTest.SERVICE_PROVIDER_TYPES)
                .as("the two rules are one statement split in two: for every engine whose use is "
                        + "refused, implementing the interface behind it is refused as well, and a "
                        + "name dropped from one list while the other kept it would leave a hole "
                        + "nobody could see from either rule alone")
                .contains("javax.crypto.CipherSpi", "javax.crypto.MacSpi",
                        "javax.crypto.KeyAgreementSpi", "javax.crypto.KeyGeneratorSpi",
                        "javax.crypto.SecretKeyFactorySpi", "javax.crypto.KEMSpi",
                        "java.security.SignatureSpi", "java.security.KeyPairGeneratorSpi");
    }

    @Test
    void theEngineRuleFiresOnAClassInTheEnginesOwnPackagesThatNamesAStage() {
        final JavaClasses fixture = new ClassFileImporter()
                .importClasses(EngineReachingCryptoFixture.class, CryptoStage.class);

        final EvaluationResult result = CryptographyTest.theEngineNamesNoTypeFromTheCryptoModule
                .allowEmptyShould(true)
                .evaluate(fixture);

        assertThat(result.getFailureReport().toString())
                .as("one signature naming a crypto type is the whole shape this rule exists for, "
                        + "and it compiles perfectly well - the module graph forbids the artifact "
                        + "edge and says nothing about a class that took one anyway")
                .contains("EngineReachingCryptoFixture")
                .contains("de.splatgames.aether.connex.crypto.CryptoStage");
    }

    private static JavaClasses fixtures() {
        final JavaClasses imported = new ClassFileImporter().importPackages(FIXTURES);

        assertThat(imported)
                .as("an empty import would satisfy every doesNotContain assertion here without a "
                        + "single rule having been reached")
                .extracting(JavaClass::getName)
                .contains(FIXTURES + ".HandRolledDigestFixture",
                        FIXTURES + ".RawCipherFixture",
                        FIXTURES + ".EndorsedDigestComparisonFixture",
                        FIXTURES + ".TrustEverythingFixture");
        return imported;
    }
}
