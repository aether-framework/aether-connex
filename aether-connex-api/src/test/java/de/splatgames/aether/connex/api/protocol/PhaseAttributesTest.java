package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhaseAttributesTest {

    private static final List<Class<?>> ATTRIBUTE_TYPES =
            List.of(UnexpectedPacketPolicy.class, SecurityLevel.class, DispatchMode.class, int.class, boolean.class);

    @Test
    void aPhaseThatNamesNothingClosesOnAnUnexpectedPacketRequiresNothingAndRunsOnTheEventLoop() {
        final PhaseAttributes defaults = PhaseAttributes.defaults();

        assertThat(defaults.policy()).isEqualTo(UnexpectedPacketPolicy.defaultPolicy());
        assertThat(defaults.securityLevel()).isEqualTo(SecurityLevel.PLAINTEXT);
        assertThat(defaults.dispatchMode()).isEqualTo(DispatchMode.EVENT_LOOP);
    }

    @Test
    void defaultsAnswersTheSameInstanceOnEveryCall() {
        assertThat(PhaseAttributes.defaults())
                .as("defaults() carries no state a caller put there, so every call answers one "
                        + "shared instance rather than a fresh construction a caller could not cache")
                .isSameAs(PhaseAttributes.defaults());
    }

    @Test
    void namingOneAttributeLeavesEveryOtherOneWhereItWas() {
        assertThat(PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .isEqualTo(PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .extracting(PhaseAttributes::securityLevel, PhaseAttributes::dispatchMode)
                .containsExactly(SecurityLevel.PLAINTEXT, DispatchMode.EVENT_LOOP);
        assertThat(PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .extracting(PhaseAttributes::policy, PhaseAttributes::dispatchMode)
                .containsExactly(UnexpectedPacketPolicy.close(), DispatchMode.EVENT_LOOP);
        assertThat(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .extracting(PhaseAttributes::policy, PhaseAttributes::securityLevel)
                .containsExactly(UnexpectedPacketPolicy.close(), SecurityLevel.PLAINTEXT);
    }

    @Test
    void everyCombinationOfTheThreeAttributesIsReachedThroughTheOneValue() {
        final List<PhaseAttributes> everyCombination = List.of(
                PhaseAttributes.defaults(),
                PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()),
                PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED),
                PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD),
                PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED),
                PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop())
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD),
                PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD),
                PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD));

        assertThat(everyCombination)
                .as("eight combinations, which is what eight methods would have cost, reached "
                        + "through three")
                .doesNotHaveDuplicates()
                .hasSize(8);
    }

    @Test
    void theOrderTheAttributesAreNamedInDoesNotChangeTheValue() {
        final PhaseAttributes oneOrder = PhaseAttributes.defaults()
                .withPolicy(UnexpectedPacketPolicy.drop())
                .withSecurityLevel(SecurityLevel.ENCRYPTED)
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD);
        final PhaseAttributes theOther = PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withSecurityLevel(SecurityLevel.ENCRYPTED)
                .withPolicy(UnexpectedPacketPolicy.drop());

        assertThat(oneOrder).isEqualTo(theOther).hasSameHashCodeAs(theOther);
    }

    @Test
    void namingAnAttributeTwiceKeepsTheSecondAnswerRatherThanRefusingIt() {
        assertThat(PhaseAttributes.defaults()
                .withSecurityLevel(SecurityLevel.ENCRYPTED)
                .withSecurityLevel(SecurityLevel.PLAINTEXT)
                .securityLevel())
                .isEqualTo(SecurityLevel.PLAINTEXT);
    }

    @Test
    void namingAnAttributeChangesNothingAboutTheValueItWasNamedOn() {
        final PhaseAttributes defaults = PhaseAttributes.defaults();

        defaults.withSecurityLevel(SecurityLevel.ENCRYPTED);

        assertThat(defaults.securityLevel())
                .as("every with method answers a new value, so a caller holding one cannot have it "
                        + "changed underneath")
                .isEqualTo(SecurityLevel.PLAINTEXT);
    }

    @Test
    void namingAnAttributeAsNullIsRefusedAndNamesTheAttributeItRefused() {
        assertThatThrownBy(() -> PhaseAttributes.defaults().withPolicy(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("policy");
        assertThatThrownBy(() -> PhaseAttributes.defaults().withSecurityLevel(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("securityLevel");
        assertThatThrownBy(() -> PhaseAttributes.defaults().withDispatchMode(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("dispatchMode");
    }

    @Test
    void twoValuesDifferingInOneAttributeAreNotEqual() {
        assertThat(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .isNotEqualTo(PhaseAttributes.defaults());
        assertThat(PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .isNotEqualTo(PhaseAttributes.defaults());
        assertThat(PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .isNotEqualTo(PhaseAttributes.defaults());
        assertThat(PhaseAttributes.defaults()).isNotEqualTo(SecurityLevel.PLAINTEXT).isNotEqualTo(null);
    }

    @Test
    void theValueNamesAllThreeAttributesWhenItIsPrinted() {
        assertThat(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD).toString())
                .contains("close", "PLAINTEXT", "ORDERED_OFFLOAD");
    }

    @Test
    void anAttributeThatDidNotExistWhenADeclarationWasWrittenCostsThatDeclarationNothing() {
        final PhaseAttributes writtenBeforeTheModeWasAnAttribute = PhaseAttributes.defaults()
                .withPolicy(UnexpectedPacketPolicy.drop())
                .withSecurityLevel(SecurityLevel.ENCRYPTED);

        assertThat(writtenBeforeTheModeWasAnAttribute.dispatchMode())
                .as("the dispatch mode is the attribute this shape was introduced to carry, and a "
                        + "declaration naming only the two that came before it still means what it "
                        + "meant - the new one arrives at its default rather than as an argument "
                        + "the call now has to supply")
                .isEqualTo(DispatchMode.EVENT_LOOP);
        assertThat(writtenBeforeTheModeWasAnAttribute.policy()).isEqualTo(UnexpectedPacketPolicy.drop());
        assertThat(writtenBeforeTheModeWasAnAttribute.securityLevel()).isEqualTo(SecurityLevel.ENCRYPTED);
    }

    @Test
    void eachAttributeIsReachedByOneMethodOfItsOwnRatherThanByACombinationOfTheOthers() {
        final List<Method> namingMethods = Arrays.stream(PhaseAttributes.class.getMethods())
                .filter(method -> method.getDeclaringClass() == PhaseAttributes.class)
                .filter(method -> method.getReturnType() == PhaseAttributes.class)
                .filter(method -> !Modifier.isStatic(method.getModifiers()))
                .toList();

        assertThat(namingMethods)
                .as("one method per attribute, so a fourth attribute costs one more here and "
                        + "leaves every call already written alone; a parameter per attribute would "
                        + "have cost a method per combination instead")
                .hasSize(ATTRIBUTE_TYPES.size());
        assertThat(namingMethods)
                .allSatisfy(method -> assertThat(method.getParameterTypes()).hasSize(1))
                .extracting(method -> method.getParameterTypes()[0])
                .containsExactlyInAnyOrderElementsOf(ATTRIBUTE_TYPES);
    }

    @Test
    void thereIsNoWayToBuildTheValueThatWouldGrowAnArgumentWhenAnAttributeIsAdded()
            throws NoSuchMethodException {
        final Constructor<?>[] constructors = PhaseAttributes.class.getDeclaredConstructors();

        assertThat(constructors)
                .as("a public constructor over the attributes - a record's canonical one included - "
                        + "is what a fourth attribute would break, so there is none")
                .allSatisfy(constructor -> assertThat(Modifier.isPrivate(constructor.getModifiers())).isTrue());
        assertThat(Arrays.stream(PhaseAttributes.class.getMethods())
                .filter(method -> Modifier.isStatic(method.getModifiers()))
                .filter(method -> method.getDeclaringClass() == PhaseAttributes.class)
                .map(Method::getName))
                .as("and one way in, which takes nothing and therefore cannot grow either")
                .containsExactly("defaults");
        assertThat(PhaseAttributes.class.getMethod("defaults").getParameterCount()).isZero();
    }

    @Test
    void aPhaseThatNamesNothingLetsOneMebibyteWaitAndSkipsWaitingPacketsOnceTheConnectionHasEnded() {
        assertThat(PhaseAttributes.defaults().offloadQueueLimit())
                .isEqualTo(PhaseAttributes.DEFAULT_OFFLOAD_QUEUE_LIMIT)
                .isEqualTo(1024 * 1024);
        assertThat(PhaseAttributes.defaults().deliversAfterClose()).isFalse();
    }

    @Test
    void theOffloadQueueLimitAndTheDeliveryAfterCloseAreNamedLikeEveryOtherAttribute() {
        final PhaseAttributes reporting = PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withOffloadQueueLimit(16_384)
                .withDeliveryAfterClose(true);

        assertThat(reporting.offloadQueueLimit()).isEqualTo(16_384);
        assertThat(reporting.deliversAfterClose()).isTrue();
        assertThat(reporting.dispatchMode()).isEqualTo(DispatchMode.ORDERED_OFFLOAD);
        assertThat(reporting.withPolicy(UnexpectedPacketPolicy.drop()).offloadQueueLimit()).isEqualTo(16_384);
        assertThat(reporting.withSecurityLevel(SecurityLevel.ENCRYPTED).deliversAfterClose()).isTrue();
        assertThat(reporting).isEqualTo(PhaseAttributes.defaults()
                .withDeliveryAfterClose(true)
                .withOffloadQueueLimit(16_384)
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        assertThat(reporting.hashCode()).isEqualTo(PhaseAttributes.defaults()
                .withDeliveryAfterClose(true)
                .withOffloadQueueLimit(16_384)
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD).hashCode());
        assertThat(PhaseAttributes.defaults().withOffloadQueueLimit(1)).isNotEqualTo(PhaseAttributes.defaults());
        assertThat(PhaseAttributes.defaults().withDeliveryAfterClose(true)).isNotEqualTo(PhaseAttributes.defaults());
    }

    @Test
    void anOffloadQueueLimitBelowOneByteIsRefused() {
        assertThatThrownBy(() -> PhaseAttributes.defaults().withOffloadQueueLimit(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one byte");
        assertThatThrownBy(() -> PhaseAttributes.defaults().withOffloadQueueLimit(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void thePrintedValueNamesTheNewAttributesOnlyWhenTheyAreNotAtTheirDefaults() {
        assertThat(PhaseAttributes.defaults().toString())
                .isEqualTo("PhaseAttributes[policy=close, securityLevel=PLAINTEXT, dispatchMode=EVENT_LOOP]");
        assertThat(PhaseAttributes.defaults().withOffloadQueueLimit(4096).withDeliveryAfterClose(true).toString())
                .isEqualTo("PhaseAttributes[policy=close, securityLevel=PLAINTEXT, dispatchMode=EVENT_LOOP, "
                        + "offloadQueueLimit=4096, deliversAfterClose=true]");
    }
}
