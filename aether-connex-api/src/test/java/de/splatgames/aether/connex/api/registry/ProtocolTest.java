package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatMessage;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.HandWrittenLoginCodec;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProtocolTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId CONFIGURATION = PhaseId.of("configuration");

    private static final Set<String> OBJECT_METHOD_NAMES = Arrays.stream(Object.class.getMethods())
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

    @Test
    void aFrozenProtocolPublishesNoMethodBeyondTheEightThatOnlyRead() {
        final List<String> published = Arrays.stream(Protocol.class.getMethods())
                .filter(method -> !method.isSynthetic())
                .map(Method::getName)
                .filter(name -> !OBJECT_METHOD_NAMES.contains(name))
                .distinct()
                .sorted()
                .toList();

        assertThat(published)
                .as("a method added here has to be added deliberately; nothing on this list can "
                        + "change a protocol")
                .containsExactly("allowsTransition", "attributes", "describe", "initialPhase",
                        "phases", "policy", "registrations", "securityLevel");
    }

    @Test
    void aProtocolCannotBeConstructedFromOutsideTheBuildThatCheckedIt() {
        assertThat(Modifier.isFinal(Protocol.class.getModifiers()))
                .as("a subclass would be a protocol nothing checked")
                .isTrue();
        assertThat(Arrays.stream(Protocol.class.getDeclaredConstructors())
                .filter(constructor -> Modifier.isPublic(constructor.getModifiers()))
                .toList())
                .as("PacketRegistry.build() is the only way a protocol comes into being")
                .isEmpty();
        assertThat(Protocol.class.getDeclaredConstructors())
                .extracting(Constructor::getParameterCount)
                .containsExactly(4);
    }

    @Test
    void theCollectionsAFrozenProtocolExposesRefuseEveryMutation() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();
        final Protocol.Registration registration = protocol.registrations().getFirst();

        assertThatThrownBy(() -> protocol.registrations().add(registration))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> protocol.registrations().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> protocol.phases().add(PLAY))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> protocol.phases().removeFirst())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aProtocolIsUnaffectedByAnythingTheRegistryIsToldAfterwards() {
        final PacketRegistry registry = definition(RegistryFixtures.loginCodec());
        final Protocol protocol = registry.build();

        registry.declarePhase(PLAY);
        registry.register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        assertThat(protocol.phases()).containsExactly(LOGIN);
        assertThat(protocol.registrations()).hasSize(1);
    }

    @Test
    void aPhaseDeclaredAfterABuildIsUnknownToTheProtocolThatBuildProducedAndDoesNotChangeItsHash() {
        final PacketRegistry registry = definition(RegistryFixtures.loginCodec());
        final Protocol protocol = registry.build();
        final int hashBefore = protocol.hashCode();

        registry.declarePhase(PLAY, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()));

        assertThatThrownBy(() -> protocol.policy(PLAY))
                .as("a protocol holds its own copy of the policies; sharing the registry's map "
                        + "would let a later declaration answer through an already published value")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(protocol.hashCode())
                .as("a published value whose hash moves is a value that cannot be a map key")
                .isEqualTo(hashBefore);
    }

    @Test
    void theDeclaredPhasesArePublishedInNameOrderRatherThanInDeclarationOrder() {
        final List<String> names = List.of("status", "login", "handshake", "play", "config", "ping");
        final PacketRegistry registry = new PacketRegistry();
        names.forEach(name -> registry.declarePhase(PhaseId.of(name)));
        registry.declareInitialPhase(PhaseId.of("handshake"));
        names.stream()
                .filter(name -> !name.equals("handshake"))
                .forEach(name -> registry.declareTransition(PhaseId.of("handshake"), PhaseId.of(name)));

        final Protocol protocol = registry.build();

        assertThat(protocol.phases())
                .as("name order is what the accessor documents, and an order taken from an "
                        + "immutable map varies from one run of the JVM to the next")
                .containsExactly(names.stream().sorted().map(PhaseId::of).toArray(PhaseId[]::new));
        assertThatThrownBy(() -> protocol.policy(PhaseId.of("absent")))
                .as("the same order is what a developer reads out of the rejection message")
                .hasMessageContaining("[config, handshake, login, ping, play, status]");
    }

    @Test
    void askingAProtocolAboutAPhaseItDoesNotDeclareIsARejectedArgument() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();

        assertThatThrownBy(() -> protocol.policy(PLAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no phase named \"play\"");
        assertThatThrownBy(() -> protocol.policy(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void twoIndependentBuildsOfOneDefinitionProduceTwoDistinctProtocolsThatCompareEqual() {
        final Protocol first = definition(RegistryFixtures.loginCodec()).build();
        final Protocol second = definition(RegistryFixtures.loginCodec()).build();

        assertThat(first)
                .as("two definitions written twice, with two separately built record codecs")
                .isNotSameAs(second)
                .isEqualTo(second)
                .hasSameHashCodeAs(second);
    }

    @Test
    void twoProtocolsThatDifferInAnIdAPhaseOrAPolicyAreNotEqual() {
        final Protocol reference = definition(RegistryFixtures.loginCodec()).build();

        final Protocol otherId = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();
        final Protocol otherPolicy = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();
        final Protocol otherPhase = new PacketRegistry()
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(reference).isNotEqualTo(otherId).isNotEqualTo(otherPolicy).isNotEqualTo(otherPhase);
    }

    @Test
    void twoProtocolsThatNameTheSameIdWithDifferentCodecsAreNotEqual() {
        final Protocol reference = definition(RegistryFixtures.loginCodec()).build();
        final Protocol reread = definition(new HandWrittenLoginCodec()).build();

        assertThat(reference)
                .as("two protocols that agree about every id and disagree about how one of them is "
                        + "read are not one protocol")
                .isNotEqualTo(reread);
    }

    @Test
    void equalityOfAProtocolFollowsTheCodecsOwnEqualityAsTheTypeDocumentationStates() {
        final Codec<LoginRequest> shared = new HandWrittenLoginCodec();

        assertThat(definition(shared).build())
                .as("a hand-written codec has identity equality, so two builds are equal exactly "
                        + "when they name the same instance of it")
                .isEqualTo(definition(shared).build());
        assertThat(definition(new HandWrittenLoginCodec()).build())
                .isNotEqualTo(definition(new HandWrittenLoginCodec()).build());
    }

    @Test
    void equalityOfAProtocolFollowsThePolicysOwnEqualityToo() {
        final UnexpectedPacketPolicy.Callback shared = context -> {
        };

        assertThat(withPolicy(UnexpectedPacketPolicy.custom(shared)))
                .isEqualTo(withPolicy(UnexpectedPacketPolicy.custom(shared)));
        assertThat(withPolicy(UnexpectedPacketPolicy.custom(context -> {
        })))
                .as("a callback written out at each of two call sites is two objects")
                .isNotEqualTo(withPolicy(UnexpectedPacketPolicy.custom(context -> {
                })));
    }

    @Test
    void twoDefinitionsDifferingOnlyInTheOrderTheirRegistrationsWereMadeAreOneProtocol() {
        final Protocol declaredOneWay = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();
        final Protocol declaredTheOther = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .build();

        assertThat(declaredOneWay).isEqualTo(declaredTheOther);
    }

    @Test
    void aRegistrationRefusesEveryMissingPart() {
        assertThatThrownBy(() -> new Protocol.Registration(null, PacketDirection.TO_ACCEPTOR, 0,
                LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
        assertThatThrownBy(() -> new Protocol.Registration(LOGIN, null, 0,
                LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
        assertThatThrownBy(() -> new Protocol.Registration(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                null, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("packetType");
        assertThatThrownBy(() -> new Protocol.Registration(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                LoginRequest.class, null, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("listenerType");
        assertThatThrownBy(() -> new Protocol.Registration(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                LoginRequest.class, LoginListener.class, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("codec");
    }

    @Test
    void aProtocolRendersAsWhatItHoldsRatherThanAsAnIdentityHash() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();

        assertThat(protocol)
                .hasToString("Protocol[starts in login, 1 phases, 0 transitions, 1 registrations]");
    }

    @Test
    void aProtocolDeclaringNoTransitionAllowsNoSwitchAtAllRatherThanEverySwitch() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("saying nothing about a switch is not the same as permitting it, and a "
                        + "single-phase protocol must not have to write down a self-loop to say so")
                .isFalse();
        assertThat(protocol.allowsTransition(PLAY, LOGIN)).isFalse();
        assertThat(protocol.allowsTransition(LOGIN, LOGIN)).isFalse();
    }

    @Test
    void aTransitionRunsOneWayUnlessTheReverseIsDeclaredAsWell() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.allowsTransition(PLAY, LOGIN))
                .as("that login may be followed by play says nothing about play being followed by "
                        + "login, which is how protocols actually run")
                .isFalse();
        assertThat(protocol.allowsTransition(LOGIN, PLAY)).isTrue();
    }

    @Test
    void aPhaseFollowsItselfOnlyWhereThatWasDeclared() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, PLAY)
                .build();

        assertThat(protocol.allowsTransition(LOGIN, LOGIN))
                .as("declaring a phase says which packets it carries, not that a connection may "
                        + "re-enter it")
                .isFalse();
        assertThat(protocol.allowsTransition(PLAY, PLAY)).isTrue();
    }

    @Test
    void askingWhetherAPhaseThisProtocolDoesNotDeclareMayFollowAnotherAnswersNo() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("a switch to a phase that does not exist is exactly the switch this question "
                        + "is asked in order to refuse, unlike a policy, which has no answer at all")
                .isFalse();
        assertThat(protocol.allowsTransition(PLAY, LOGIN)).isFalse();
        assertThatThrownBy(() -> protocol.allowsTransition(null, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("from");
        assertThatThrownBy(() -> protocol.allowsTransition(LOGIN, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("to");
    }

    @Test
    void aTransitionDeclaredAfterABuildDoesNotReachTheProtocolThatBuildProduced() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY);
        final Protocol protocol = registry.build();
        final int hashBefore = protocol.hashCode();

        registry.declareTransition(PLAY, LOGIN);

        assertThat(protocol.allowsTransition(PLAY, LOGIN))
                .as("a protocol holds its own copy of the transitions, at both levels; sharing the "
                        + "registry's sets would let a later declaration answer through an already "
                        + "published value")
                .isFalse();
        assertThat(protocol.hashCode()).isEqualTo(hashBefore);
        assertThat(registry.build().allowsTransition(PLAY, LOGIN)).isTrue();
    }

    @Test
    void aSecondTransitionOutOfAnAlreadyBuiltPhaseDoesNotReachTheProtocolThatBuildProduced() {
        // Unlike the test above, this declares a transition out of LOGIN before the first build, so
        // the constructor's inner Map.copyOf has an existing entry - keyed by LOGIN - to copy rather
        // than a new key to insert. A shallow copy of the outer map would still share that entry's
        // Set with the registry, and a second declaration out of the same phase would mutate the set
        // the already-published protocol reads from.
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(CONFIGURATION)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                // CONFIGURATION needs a way in of its own before the first build, or it is a phase
                // nothing can enter and the build reports AC1019 instead of producing a protocol.
                .declareTransition(PLAY, CONFIGURATION);
        final Protocol protocol = registry.build();
        final int hashBefore = protocol.hashCode();

        registry.declareTransition(LOGIN, CONFIGURATION);

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("the transition already published survives a later declaration out of the same "
                        + "phase")
                .isTrue();
        assertThat(protocol.allowsTransition(LOGIN, CONFIGURATION))
                .as("the inner set for a phase already frozen has to be copied too, or a later "
                        + "declaration out of that same phase reaches an already-published protocol")
                .isFalse();
        assertThat(protocol.hashCode()).isEqualTo(hashBefore);
        assertThat(registry.build().allowsTransition(LOGIN, CONFIGURATION))
                .as("a fresh build does see the second transition")
                .isTrue();
    }

    @Test
    void twoProtocolsDifferingOnlyInTheDirectionOfOneTransitionAreNotEqual() {
        final Protocol withTheTransition = threePhasesWith(PLAY, CONFIGURATION);
        final Protocol withTheReverse = threePhasesWith(CONFIGURATION, PLAY);

        assertThat(withTheTransition)
                .as("two protocols that agree about every phase and disagree about where a "
                        + "connection may go from one of them are not the same protocol")
                .isNotEqualTo(withTheReverse);
        assertThat(withTheTransition)
                .isEqualTo(threePhasesWith(PLAY, CONFIGURATION))
                .hasSameHashCodeAs(threePhasesWith(PLAY, CONFIGURATION));
    }

    @Test
    void aProtocolThatAllowsOneMoreTransitionDoesNotHashLikeOneThatAllowsFewer() {
        // The reversed pair above cannot carry this claim: a map entry hashes as its key exclusive
        // -or its value, which is symmetric, so swapping the two ends of one transition leaves the
        // hash where it was even though the two protocols are correctly unequal.
        final Protocol withTheExtraTransition = threePhasesWith(PLAY, CONFIGURATION);
        final Protocol withoutIt = spine().build();

        assertThat(withTheExtraTransition)
                .as("a hash that ignored the transitions would put two different protocols in one "
                        + "bucket and keep them there; the two declare the same three phases and the "
                        + "same initial phase, so the transition set is the only thing left to "
                        + "separate them")
                .doesNotHaveSameHashCodeAs(withoutIt);
    }

    @Test
    void twoProtocolsDifferingOnlyInThePhaseTheyStartInAreNotEqualAndDoNotHashAlike() {
        final Protocol startingInLogin = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, LOGIN)
                .build();
        final Protocol startingInPlay = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, LOGIN)
                .build();

        assertThat(startingInLogin)
                .isNotEqualTo(startingInPlay)
                .doesNotHaveSameHashCodeAs(startingInPlay);
    }

    @Test
    void aProtocolRendersWhereItStartsAndHowManyTransitionsItAllows() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol)
                .hasToString("Protocol[starts in login, 2 phases, 1 transitions, 0 registrations]");
    }

    @Test
    void aProtocolAnswersWhatEachPhaseWasDeclaredToRequireOfItsChannel() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.securityLevel(LOGIN)).isEqualTo(SecurityLevel.PLAINTEXT);
        assertThat(protocol.securityLevel(PLAY)).isEqualTo(SecurityLevel.ENCRYPTED);
    }

    @Test
    void askingAProtocolWhatAPhaseItDoesNotDeclareRequiresIsARejectedArgument() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();

        assertThatThrownBy(() -> protocol.securityLevel(PLAY))
                .as("a level, unlike a transition, has no meaningful answer for a phase that does "
                        + "not exist, so it is refused exactly as a policy is")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no phase named \"play\"");
        assertThatThrownBy(() -> protocol.securityLevel(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void twoProtocolsDifferingOnlyInWhatOnePhaseRequiresOfItsChannelAreNotEqual() {
        final Protocol plaintext = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();
        final Protocol encrypted = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(encrypted)
                .as("two protocols that agree about every phase, transition and registration and "
                        + "disagree about what one of those phases requires are not one protocol, "
                        + "and a cache treating them as one would serve the weaker of the two")
                .isNotEqualTo(plaintext);
        assertThat(encrypted.hashCode())
                .as("a hash that ignored the level would put both in one bucket and make the "
                        + "inequality above depend on equals alone")
                .isNotEqualTo(plaintext.hashCode());
    }

    @Test
    void aProtocolAnswersEverythingAPhaseWasDeclaredWithThroughOneValue() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.attributes(PLAY))
                .as("one lookup answers every attribute, so a reader that needs more than one does "
                        + "not ask the protocol twice and an attribute added later needs no "
                        + "accessor of its own here")
                .isEqualTo(PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        assertThat(protocol.attributes(LOGIN)).isEqualTo(PhaseAttributes.defaults());
        assertThat(protocol.policy(PLAY)).isEqualTo(protocol.attributes(PLAY).policy());
        assertThat(protocol.securityLevel(PLAY)).isEqualTo(protocol.attributes(PLAY).securityLevel());
    }

    @Test
    void askingAProtocolWhatAPhaseItDoesNotDeclareWasDeclaredWithIsARejectedArgument() {
        final Protocol protocol = definition(RegistryFixtures.loginCodec()).build();

        assertThatThrownBy(() -> protocol.attributes(PLAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no phase named \"play\"");
        assertThatThrownBy(() -> protocol.attributes(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void twoProtocolsDifferingOnlyInWhereOnePhaseHandlesItsPacketsAreNotEqual() {
        final Protocol onTheEventLoop = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();
        final Protocol offloaded = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(offloaded)
                .as("an attribute folded into the one value a phase declares is compared like the "
                        + "two that came before it, rather than dropping out of equality by being "
                        + "held somewhere equals was never told about")
                .isNotEqualTo(onTheEventLoop);
        assertThat(offloaded.hashCode()).isNotEqualTo(onTheEventLoop.hashCode());
    }

    @Test
    void aPhaseDeclaredAfterABuildDoesNotChangeWhatThatBuildAnswersAboutItsChannel() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN);
        final Protocol protocol = registry.build();

        registry.declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED));

        assertThatThrownBy(() -> protocol.securityLevel(PLAY))
                .as("a protocol holds its own copy of the levels, exactly as it holds its own copy "
                        + "of the policies")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declares no phase named \"play\"");
    }

    // Three phases rather than two, and a spine of transitions out of the initial one that every
    // caller shares: a phase no transition enters reports AC1019, so the transition under test
    // cannot also be the only way into the phase it names.
    private static Protocol threePhasesWith(final PhaseId from, final PhaseId to) {
        return spine().declareTransition(from, to).build();
    }

    private static PacketRegistry spine() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(CONFIGURATION)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(LOGIN, CONFIGURATION);
    }

    private static PacketRegistry definition(final Codec<LoginRequest> codec) {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, codec);
    }

    private static Protocol withPolicy(final UnexpectedPacketPolicy policy) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(policy))
                .declareInitialPhase(LOGIN)
                .build();
    }
}
