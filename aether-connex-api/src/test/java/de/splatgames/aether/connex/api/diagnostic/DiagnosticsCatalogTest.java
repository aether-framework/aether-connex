package de.splatgames.aether.connex.api.diagnostic;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No two entries in the catalog spend the same number.
 *
 * <p>The same check runs over the real catalog and over two fixtures, one of which deliberately
 * declares a number twice. Asserting only that today's catalog is clean would pass just as well
 * if the check found nothing at all, which is exactly the failure it is meant to prevent later.
 */
class DiagnosticsCatalogTest {

    @Test
    void theCatalogDeclaresNoTwoCodesWithTheSameNumber() {
        assertThat(duplicatesIn(Diagnostics.class)).isEmpty();
    }

    @Test
    void theCatalogLeavesTheBandOfTheApplicationsFree() {
        assertThat(codesDeclaredBy(Diagnostics.class))
                .isNotEmpty()
                .allSatisfy(code -> assertThat(code.number()).isLessThan(9000));
    }

    @Test
    void theCheckReportsACatalogThatSpendsOneNumberTwice() {
        assertThat(duplicatesIn(CatalogWithADuplicate.class))
                .singleElement()
                .asString()
                .contains("AC4242")
                .contains("FIRST_SPENDING")
                .contains("SECOND_SPENDING");
    }

    @Test
    void theCheckPassesACatalogWhoseNumbersAreAllDistinct() {
        assertThat(duplicatesIn(CatalogWithoutADuplicate.class)).isEmpty();
    }

    @Test
    void theCheckReadsEveryPublicStaticFinalCodeDeclaredOnACatalog() {
        assertThat(codesDeclaredBy(CatalogWithoutADuplicate.class))
                .containsExactlyInAnyOrder(new DiagnosticCode(4242), new DiagnosticCode(4243));
    }

    @Test
    void theCheckIgnoresFieldsThatAreNotCatalogEntries() {
        assertThat(codesDeclaredBy(CatalogWithNonEntries.class))
                .containsExactly(new DiagnosticCode(4242));
    }

    @Test
    void theCheckFindsADuplicateSplitBetweenATopLevelConstantAndANestedHolderClass() {
        assertThat(duplicatesIn(CatalogWithADuplicateInANestedHolder.class))
                .singleElement()
                .asString()
                .contains("AC4242")
                .contains("TOP_LEVEL")
                .contains("NESTED");
    }

    @Test
    void theCheckReadsEntriesDeclaredOnANestedHolderClassEvenWithoutADuplicate() {
        assertThat(codesDeclaredBy(CatalogWithANestedHolder.class))
                .containsExactlyInAnyOrder(new DiagnosticCode(4242), new DiagnosticCode(4243));
    }

    private static List<String> duplicatesIn(final Class<?> catalog) {
        final Map<DiagnosticCode, List<String>> declarations = new LinkedHashMap<>();
        collectDeclarations(catalog, declarations);

        final List<String> duplicates = new ArrayList<>();
        declarations.forEach((code, names) -> {
            if (names.size() > 1) {
                duplicates.add(code + " is declared by " + names);
            }
        });
        return duplicates;
    }

    private static List<DiagnosticCode> codesDeclaredBy(final Class<?> catalog) {
        final Map<DiagnosticCode, List<String>> declarations = new LinkedHashMap<>();
        collectDeclarations(catalog, declarations);
        return new ArrayList<>(declarations.keySet());
    }

    /**
     * Recurses into nested classes, so that grouping a band of codes into a holder class cannot hide a
     * duplicate from this check.
     */
    private static void collectDeclarations(final Class<?> catalog,
                                            final Map<DiagnosticCode, List<String>> declarations) {
        for (final Field field : catalog.getDeclaredFields()) {
            if (isCatalogEntry(field)) {
                declarations.computeIfAbsent(valueOf(field), code -> new ArrayList<>()).add(field.getName());
            }
        }
        for (final Class<?> nested : catalog.getDeclaredClasses()) {
            collectDeclarations(nested, declarations);
        }
    }

    private static boolean isCatalogEntry(final Field field) {
        final int modifiers = field.getModifiers();
        return field.getType() == DiagnosticCode.class
                && Modifier.isPublic(modifiers)
                && Modifier.isStatic(modifiers)
                && Modifier.isFinal(modifiers);
    }

    private static DiagnosticCode valueOf(final Field field) {
        try {
            return (DiagnosticCode) field.get(null);
        } catch (final IllegalAccessException cause) {
            throw new AssertionError("A catalog entry has to be readable: " + field, cause);
        }
    }

    /**
     * What the catalog must never look like. Both constants spend {@code AC4242}.
     */
    static final class CatalogWithADuplicate {

        public static final DiagnosticCode FIRST_SPENDING = new DiagnosticCode(4242);

        public static final DiagnosticCode SECOND_SPENDING = new DiagnosticCode(4242);

        private CatalogWithADuplicate() {
        }
    }

    /**
     * What the catalog must look like.
     */
    static final class CatalogWithoutADuplicate {

        public static final DiagnosticCode FIRST = new DiagnosticCode(4242);

        public static final DiagnosticCode SECOND = new DiagnosticCode(4243);

        private CatalogWithoutADuplicate() {
        }
    }

    /**
     * Fields that are not catalog entries, so the check cannot pass by reading everything.
     */
    static final class CatalogWithNonEntries {

        public static final DiagnosticCode ENTRY = new DiagnosticCode(4242);

        public static final int NOT_A_CODE = 4242;

        static final DiagnosticCode NOT_PUBLIC = new DiagnosticCode(4242);

        public final DiagnosticCode notStatic = new DiagnosticCode(4242);

        private CatalogWithNonEntries() {
        }
    }

    /**
     * What a catalog must never look like once a band is grouped into a nested holder class: the
     * top-level constant and the constant nested one level down spend the same number.
     */
    static final class CatalogWithADuplicateInANestedHolder {

        public static final DiagnosticCode TOP_LEVEL = new DiagnosticCode(4242);

        private CatalogWithADuplicateInANestedHolder() {
        }

        static final class GroupedBand {

            public static final DiagnosticCode NESTED = new DiagnosticCode(4242);

            private GroupedBand() {
            }
        }
    }

    /**
     * A catalog whose entries are split between the top level and a nested holder class, with no
     * duplicate between them.
     */
    static final class CatalogWithANestedHolder {

        public static final DiagnosticCode TOP_LEVEL = new DiagnosticCode(4242);

        private CatalogWithANestedHolder() {
        }

        static final class GroupedBand {

            public static final DiagnosticCode NESTED = new DiagnosticCode(4243);

            private GroupedBand() {
            }
        }
    }
}
