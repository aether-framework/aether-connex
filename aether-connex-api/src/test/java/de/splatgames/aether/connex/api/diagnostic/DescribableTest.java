package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connex.api.diagnostic.Describable.Description;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DescribableTest {

    @Test
    void aDescriptionWithNothingUnderItIsItsHeadlineAlone() {
        assertThat(Description.of("Gate[open]").render()).isEqualTo("Gate[open]");
    }

    @Test
    void anEntryIsIndentedTwoSpacesAndADetailFour() {
        final String text = Description.of("Gate[open, 2 checks]")
                .entry("checks, in the order they run:")
                .detail("the peer offered a certificate")
                .detail("the certificate names this host")
                .render();

        assertThat(text).isEqualTo("""
                Gate[open, 2 checks]
                  checks, in the order they run:
                    the peer offered a certificate
                    the certificate names this host""");
    }

    @Test
    void aDescriptionSeparatesItsLinesWithANewlineRatherThanWithThePlatformsOwnSeparator() {
        final String text = Description.of("Gate[open]").entry("one").detail("two").render();

        assertThat(text)
                .as("a description that changed shape with the operating system could not be "
                        + "asserted against")
                .doesNotContain("\r")
                .isEqualTo("Gate[open]\n  one\n    two");
    }

    @Test
    void aDescriptionEndsWithItsLastLineRatherThanWithASeparatorAfterIt() {
        assertThat(Description.of("Gate[open]").entry("one").render()).doesNotEndWith("\n");
    }

    @Test
    void aDetailAddedBeforeAnyEntryIsRefusedBecauseThereIsNothingForItToBelongTo() {
        final Description description = Description.of("Gate[open]");

        assertThatThrownBy(() -> description.detail("the peer offered a certificate"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("A detail belongs to the entry above it")
                .hasMessageContaining("has no entry yet");
    }

    @Test
    void aHeadlineThatSaysNothingIsRefusedBecauseADescriptionNamesWhatItDescribes() {
        assertThatThrownBy(() -> Description.of("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headline")
                .hasMessageContaining("must not be blank");
    }

    @Test
    void anEntryOrADetailThatSaysNothingIsRefused() {
        final Description description = Description.of("Gate[open]");

        assertThatThrownBy(() -> description.entry(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A description entry must not be blank.");
        assertThatThrownBy(() -> description.entry("one").detail("\t"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A description detail must not be blank.");
    }

    @Test
    void aHeadlineMadeEntirelyOfInvisiblePaddingIsRefusedEvenThoughItIsNotBlankByJdksOwnCheck() {
        // U+00A0 (no-break space), U+2007 (figure space) and U+202F (narrow no-break space) all
        // pass Character.isWhitespace as false, so String.isBlank() alone would wave these through.
        assertThatThrownBy(() -> Description.of("\u00A0\u2007\u202F"))
                .as("invisible padding a developer reading a diagnostic cannot tell apart from an "
                        + "ordinary space")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headline")
                .hasMessageContaining("must not be blank");
    }

    @Test
    void aHeadlineMadeEntirelyOfFormatCharactersIsRefusedBecauseTheyPrintAsNothingAtAll() {
        // U+200B (zero-width space) and U+FEFF (byte order mark) are Unicode category Cf and print
        // as nothing at all, which String.isBlank() also does not catch.
        assertThatThrownBy(() -> Description.of("\u200B\uFEFF"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headline")
                .hasMessageContaining("must not be blank");
    }

    @Test
    void anEntryOrADetailMadeEntirelyOfInvisiblePaddingIsRefused() {
        final Description description = Description.of("Gate[open]");

        assertThatThrownBy(() -> description.entry("\u00A0\u2007"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A description entry must not be blank.");
        assertThatThrownBy(() -> description.entry("one").detail("\u200B\uFEFF"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A description detail must not be blank.");
    }

    @Test
    void aHeadlineCarryingALineTerminatorIsRefusedBecauseItWouldRenderAsASecondHeadline() {
        assertThatThrownBy(() -> Description.of("Gate[open]\nGate[closed]"))
                .as("a part carrying \\n puts what follows it at column zero, which is headline "
                        + "level, and this layout has exactly one headline")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line separator");
    }

    @Test
    void anEntryCarryingALineTerminatorIsRefusedBecauseItWouldRenderAsASecondHeadline() {
        final Description description = Description.of("Gate[open]");

        assertThatThrownBy(() -> description.entry("one\ntwo"))
                .as("\"two\" would land at column zero rather than at this entry's own indentation")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line separator");
    }

    @Test
    void aDetailCarryingALineTerminatorIsRefused() {
        final Description description = Description.of("Gate[open]").entry("one");

        assertThatThrownBy(() -> description.detail("two\nthree"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line separator");
    }

    @Test
    void anEntryEndingWithALineTerminatorIsRefusedBecauseRenderWouldEndWithASeparator() {
        final Description description = Description.of("Gate[open]");

        assertThatThrownBy(() -> description.entry("one\n"))
                .as("render()'s own @return promises no trailing separator")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line separator");
    }

    @Test
    void anEntryThatCarriesItsOwnIndentationRendersByteIdenticalToADetailOneLevelDownAndThatIsDocumented() {
        // Description decides where a line goes and never what is in it, so a part that pastes
        // its own leading spaces in is not, and is not made to be, told apart from the level below.
        // This is the documented limit of that choice rather than a claim that it ought to differ.
        final String asAnEntry = Description.of("Gate[open]").entry("  x").render();
        final String asADetailUnderSomeEntry = Description.of("Gate[open]").entry("placeholder")
                .detail("x").render();

        assertThat(asAnEntry.substring(asAnEntry.indexOf('\n')))
                .isEqualTo(asADetailUnderSomeEntry.substring(asADetailUnderSomeEntry.lastIndexOf('\n')));
    }

    @Test
    void everyPartOfADescriptionIsRequiredRatherThanSkippedWhenItIsNull() {
        assertThatThrownBy(() -> Description.of(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("headline");
        assertThatThrownBy(() -> Description.of("Gate[open]").entry(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("entry");
        assertThatThrownBy(() -> Description.of("Gate[open]").entry("one").detail(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("detail");
    }

    @Test
    void renderingADescriptionLeavesItAloneSoThatASecondReadAnswersTheSameText() {
        final Description description = Description.of("Gate[open]").entry("one");

        final String first = description.render();

        assertThat(description.render()).isEqualTo(first);
        assertThat(description.detail("two").render()).isEqualTo(first + "\n    two");
    }

    @Test
    void anImplementationDescribesItselfThroughTheOneLayoutRatherThanThroughSeparatorsOfItsOwn() {
        final Describable gate = () -> Description.of("Gate[open, 1 check]")
                .entry("checks, in the order they run:")
                .detail("the peer offered a certificate")
                .render();

        assertThat(gate.describe()).isEqualTo("""
                Gate[open, 1 check]
                  checks, in the order they run:
                    the peer offered a certificate""");
    }
}
