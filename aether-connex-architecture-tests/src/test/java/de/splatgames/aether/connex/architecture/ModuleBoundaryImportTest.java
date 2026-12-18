package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that {@link ModuleBoundaryTest}'s own importer actually imports something.
 *
 * <p>{@code @AnalyzeClasses(packages = "de.splatgames.aether.connex")} silently imports zero
 * classes if every sibling module is filtered out of the import, which is exactly what happened for
 * as long as {@code ImportOption.DoNotIncludeJars} was part of that annotation: every sibling module
 * is handed to this one as a packaged jar rather than as source, so excluding jars from the import
 * excluded every production class this module exists to check. Every {@link ModuleBoundaryTest} rule
 * passed the whole time, for the same reason an empty test suite never fails.
 *
 * <p>This is asserted independently of any single rule passing, using the same
 * {@code de.splatgames.aether.connex} package and {@code DoNotIncludeTests} import option
 * {@link ModuleBoundaryTest} itself declares, so a regression in the importer configuration is
 * caught here even if it happens not to also break a should() clause that day.
 *
 * <p>A non-empty import is not by itself proof that every sibling module actually arrived: dropping
 * one module's dependency from this module's own {@code pom.xml} would still leave every other
 * module's classes in the count, and {@code imported.size() > 0} would stay green. So this also
 * names two classes from two different modules this repository ships -
 * {@code de.splatgames.aether.connex.ConnexChannel} from {@code aether-connex-core} and
 * {@code de.splatgames.aether.connex.core.internal.FrameDecoder} from the same module's internals -
 * and asserts both are actually present in the import, which a reactor coordinate silently dropped
 * from this module's test dependencies would fail rather than merely shrink a count nobody reads.
 */
class ModuleBoundaryImportTest {

    private static final String CONNEX_CHANNEL = "de.splatgames.aether.connex.ConnexChannel";

    private static final String FRAME_DECODER = "de.splatgames.aether.connex.core.internal.FrameDecoder";

    @Test
    void theArchitectureImporterSeesAtLeastOneProductionClass() {
        final JavaClasses imported = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex");

        assertThat(imported.size())
                .as("the architecture tests importer must not evaluate every rule against zero "
                        + "classes")
                .isGreaterThan(0);
    }

    @Test
    void theArchitectureImporterSeesTheClassesTheModuleBoundaryRulesAreWrittenAbout() {
        final JavaClasses imported = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.splatgames.aether.connex");

        assertThat(imported.contain(CONNEX_CHANNEL))
                .as("a non-empty import is not proof that aether-connex-core's own classes are in it: "
                        + "dropping this module from the architecture-tests reactor dependency would "
                        + "leave every other module's classes in the count and still pass a "
                        + "greater-than-zero assertion")
                .isTrue();
        assertThat(imported.contain(FRAME_DECODER))
                .as("the same is true of core.internal specifically, which is what "
                        + "internalsAreNotReachedFromOutside is actually written about")
                .isTrue();
    }
}
