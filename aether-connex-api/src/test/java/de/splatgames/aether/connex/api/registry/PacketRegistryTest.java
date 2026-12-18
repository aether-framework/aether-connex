package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostic;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.AdminLoginListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatMessage;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.DeliveredEnvelope;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.Greeting;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.InheritedGreeting;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.Job;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginRequest;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.OpenEnvelope;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.RawPacket;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.StringJobHandler;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.StringTask;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class PacketRegistryTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    // Spelled out rather than read off PacketBuffer, exactly as PacketRegistry spells it out; the
    // test that pins the two together is what makes writing it twice safe.
    private static final int LARGEST_PLAIN_VAR_INT = 2_097_151;

    // The highest id a registration may take. One below what a plain VarInt can carry, because that
    // one is reserved for a packet of this framework's own - see PacketRegistry.RESERVED_PACKET_ID
    // for why the reservation is at the top of the range rather than at the bottom.
    private static final int LARGEST_REGISTRABLE_ID = LARGEST_PLAIN_VAR_INT - 1;

    @Test
    void aDefinitionWithoutMistakesBuildsAProtocolHoldingWhatItRegistered() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.phases()).containsExactly(LOGIN);
        assertThat(protocol.policy(LOGIN)).isEqualTo(UnexpectedPacketPolicy.close());
        assertThat(protocol.registrations()).singleElement().satisfies(registration -> {
            assertThat(registration.phase()).isEqualTo(LOGIN);
            assertThat(registration.direction()).isEqualTo(PacketDirection.TO_ACCEPTOR);
            assertThat(registration.packetId()).isZero();
            assertThat(registration.packetType()).isEqualTo(LoginRequest.class);
            assertThat(registration.listenerType()).isEqualTo(LoginListener.class);
        });
    }

    @Test
    void aDuplicatePacketIdInOnePhaseAndDirectionFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.DUPLICATE_PACKET_ID);
                    assertThat(problem.description()).contains("7", "login", "LoginRequest");
                    assertThat(problem.action()).contains("different id");
                });
    }

    @Test
    void oneIdMayBeReusedInAnotherPhaseAndInTheOtherDirection() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x00,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .build();

        assertThat(protocol.registrations()).hasSize(3);
    }

    @Test
    void aRegistrationWithNoCodecFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03,
                        LoginRequest.class, LoginListener.class, null);

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_CODEC_MISSING);
                    assertThat(problem.description()).contains("LoginRequest", "no codec");
                    assertThat(problem.action()).contains("codec that reads this packet back");
                });
    }

    @Test
    void aPacketFiledUnderAPhaseThatWasNeverDeclaredFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NOT_DECLARED);
                    assertThat(problem.description()).contains("LoginRequest", "login", "not declared");
                    assertThat(problem.action()).contains("declarePhase");
                });
    }

    @Test
    void theDuplicateIdTheMissingCodecAndTheUndeclaredPhaseCarryThreeDistinctCodesEachWithAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        LoginRequest.class, LoginListener.class, null)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.problems()).extracting(Diagnostic::code)
                .containsExactly(Diagnostics.PHASE_NOT_DECLARED,
                        Diagnostics.PACKET_CODEC_MISSING,
                        Diagnostics.DUPLICATE_PACKET_ID)
                .doesNotHaveDuplicates();
        assertThat(failure.problems()).allSatisfy(
                problem -> assertThat(problem.action()).isNotBlank());
    }

    @Test
    void aPhaseDeclaredTwiceFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.close()))
                .declareInitialPhase(LOGIN);

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_DECLARED_TWICE);
                    assertThat(problem.description()).contains("login", "twice");
                    assertThat(problem.action()).contains("Remove one");
                });
    }

    @Test
    void aPhaseDeclaredTwiceCountsAsDeclaredSoAPacketFiledUnderItIsNotAlsoReportedAsUndeclared() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.close()))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry).code())
                .as("the repeated declaration is one mistake, and a packet filed under the phase "
                        + "it repeated must not be turned into a second one")
                .isEqualTo(Diagnostics.PHASE_DECLARED_TWICE);
    }

    @Test
    void theFirstRegistrationUnderAKeyIsTheOneKeptSoEveryLaterDuplicateNamesIt() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        DeliveredEnvelope.class, ChatListener.class, RegistryFixtures.envelopeCodec());

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.problems()).extracting(Diagnostic::description)
                .as("the third registration collides with the first, not with the second; a "
                        + "registry that let the last one win would name ChatMessage here")
                .allSatisfy(description -> assertThat(description)
                        .contains(LoginRequest.class.getName())
                        .doesNotContain(ChatMessage.class.getName()));
    }

    @Test
    void aPhaseDeclaredAfterAPacketWasFiledInItReportsTheRegistrationRatherThanTheDeclaration() {
        final PacketRegistry registry = new PacketRegistry()
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .declarePhase(LOGIN);

        assertThat(soleProblemOf(registry).code())
                .as("declaring a phase late is one mistake at the registration that got there "
                        + "first, not a repeated declaration")
                .isEqualTo(Diagnostics.PHASE_NOT_DECLARED);
    }

    @Test
    void aTransitionIntoAPhaseThatWasNeverDeclaredFailsTheBuildAndNamesBothPhases() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY);

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code())
                            .isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED);
                    assertThat(problem.description()).contains("login", "play", "not a phase");
                    assertThat(problem.action()).contains("declarePhase");
                });
    }

    @Test
    void aTransitionOutOfAPhaseThatWasNeverDeclaredFailsTheBuildToo() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .declareTransition(LOGIN, PLAY);

        assertThat(soleProblemOf(registry))
                .as("a transition has two ends and either of them can be the undeclared one")
                .satisfies(problem -> {
                    assertThat(problem.code())
                            .isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED);
                    assertThat(problem.description()).contains("\"login\" is not");
                });
    }

    @Test
    void aTransitionWhoseTwoEndsAreBothUndeclaredIsOneProblemRatherThanTwo() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(PhaseId.of("config"))
                .declareInitialPhase(PhaseId.of("config"))
                .declareTransition(LOGIN, PLAY);

        assertThat(soleProblemOf(registry).description())
                .as("one line made the mistake, so one line is reported")
                .contains("neither \"login\" nor \"play\"");
    }

    @Test
    void aPhaseDeclaredAfterTheTransitionThatNamedItIsReportedAtTheTransition() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declarePhase(PLAY);

        assertThat(soleProblemOf(registry).code())
                .as("the transition is checked where it is written, which is the line that has to "
                        + "move, exactly as a registration in a phase is")
                .isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED);
    }

    @Test
    void theSameTransitionDeclaredTwiceIsNotAMistake() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("a transition is the whole of what it says, so a repeat can only agree with "
                        + "the first and a definition that says it twice still builds")
                .isTrue();
    }

    @Test
    void repeatingATransitionThatNamesAnUndeclaredPhaseReportsTheMistakeEachTime() {
        // Unlike theSameTransitionDeclaredTwiceIsNotAMistake, PLAY is never declared here, so the
        // repeat is not the "declaring the same legal transition twice" case declareTransition's own
        // javadoc says reports nothing - the undeclared-phase check runs on every call regardless.
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(LOGIN, PLAY);

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).as("the definition must have failed to build").isNotNull();
        assertThat(failure.problems())
                .as("each of the two lines named an undeclared phase, so each is its own problem "
                        + "rather than one mistake reported for a pair that agrees with itself")
                .hasSize(2)
                .allSatisfy(problem -> assertThat(problem.code())
                        .isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED));
    }

    @Test
    void aTransitionIntoAPhaseRequiringLessThanTheOneItLeavesIsRefusedWithAnActionLine() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.PLAINTEXT))
                .declareInitialPhase(LOGIN);

        registry.declareTransition(LOGIN, PLAY);

        final Diagnostic problem = soleProblemOf(registry);
        assertThat(problem.code())
                .as("a step down in what a phase requires of its channel is decidable from the "
                        + "declarations alone and needs no stage present to detect")
                .isEqualTo(Diagnostics.TRANSITION_LOWERS_SECURITY_LEVEL);
        assertThat(problem.code().id()).isEqualTo("AC1018");
        assertThat(problem.description())
                .as("both phases and both levels, because either end may be the one that is wrong")
                .contains("\"login\"", "\"play\"", "ENCRYPTED", "PLAINTEXT");
        assertThat(problem.action())
                .as("an action line says what to do instead rather than repeating what is wrong")
                .contains("Declare \"play\" with at least ENCRYPTED")
                .contains("remove the transition");
    }

    @Test
    void aTransitionWrittenBeforeItsPhasesReportsOnlyTheUndeclaredPhaseUntilTheOrderIsFixed() {
        // Unlike declareInitialPhase, which is checked at build() specifically so the order of two
        // declarations means nothing (see reportInitialPhase's own javadoc), AC1018 is checked at
        // declareTransition itself: a transition written ahead of the phase declarations that carry
        // its levels sees only AC1015 here, because neither phase has a level yet.
        final PacketRegistry writtenFirst = new PacketRegistry();
        writtenFirst.declareTransition(LOGIN, PLAY);
        writtenFirst.declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED));
        writtenFirst.declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.PLAINTEXT));
        writtenFirst.declareInitialPhase(LOGIN);

        assertThat(soleProblemOf(writtenFirst).code().id())
                .as("the downgrade is real, but neither phase had a level recorded yet when the "
                        + "transition ran, so this build can only report the undeclared phase")
                .isEqualTo("AC1015");

        // Moving the same transition below its phase declarations - the fix a developer makes for
        // AC1015 - is what makes the downgrade visible at all, on the very next build.
        final PacketRegistry writtenAfter = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.PLAINTEXT))
                .declareInitialPhase(LOGIN);
        writtenAfter.declareTransition(LOGIN, PLAY);

        assertThat(soleProblemOf(writtenAfter).code().id())
                .as("with both phases already declared, the same transition reports the downgrade "
                        + "on this build instead - the second round the order dependence costs")
                .isEqualTo("AC1018");
    }

    @Test
    void aTransitionIntoAPhaseRequiringMoreThanTheOneItLeavesIsOrdinary() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("beginning in the clear and encrypting later is the whole point of declaring "
                        + "a level per phase")
                .isTrue();
    }

    @Test
    void aPhaseNoTransitionEntersAndThatIsNotTheOneAConnectionStartsInFailsTheBuildWithAnActionLine() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN);

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NEVER_ENTERED);
                    assertThat(problem.code().id()).isEqualTo("AC1019");
                    assertThat(problem.description())
                            .contains("play", "no connection can ever be in it");
                    assertThat(problem.action())
                            .contains("declareTransition", "declareInitialPhase", "remove it");
                });
    }

    @Test
    void aPhaseWhoseOnlyTransitionLeavesItAndReturnsToItIsStillAPhaseNothingCanEnter() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(PLAY, PLAY);

        assertThat(soleProblemOf(registry))
                .as("taking a transition out of a phase and back into it presupposes already being "
                        + "there, so it is not a way in - and the report says which of the two cases "
                        + "it found rather than claiming there is no transition at all")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NEVER_ENTERED);
                    assertThat(problem.description()).contains("leaves it and returns to it");
                });
    }

    @Test
    void aPhaseWithASelfLoopAndAnotherOutgoingTransitionIsNotToldTheSelfLoopIsItsOnlyWayOut() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(PhaseId.of("chat"))
                .declareInitialPhase(LOGIN)
                .declareTransition(PLAY, PLAY)
                .declareTransition(PLAY, PhaseId.of("chat"));

        assertThat(soleProblemOf(registry))
                .as("play also leaves for chat, so the self-loop is not the only transition it "
                        + "takes part in and the sentence claiming so would be false of this "
                        + "definition's own declarations")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NEVER_ENTERED);
                    assertThat(problem.description())
                            .contains("play")
                            .doesNotContain("leaves it and returns to it");
                });
    }

    @Test
    void aTransitionWhoseFromNamesAnUndeclaredPhaseDoesNotCountAsAWayIntoItsTarget() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PhaseId.of("dead"))
                .declareInitialPhase(LOGIN)
                .declareTransition(PhaseId.of("typo"), PhaseId.of("dead"));

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).as("the definition must have failed to build").isNotNull();
        assertThat(failure.problems())
                .as("the typo'd edge is stored even while AC1015 is reported against its own line, "
                        + "so a typo in the phase being left must not be able to hide a phase "
                        + "nothing can ever enter behind that other code - both are reported")
                .filteredOn(problem -> problem.code().equals(Diagnostics.PHASE_NEVER_ENTERED))
                .singleElement()
                .satisfies(problem -> assertThat(problem.description()).contains("dead"));
    }

    @Test
    void aPhaseGivenOneWayInFromAnotherPhaseBuildsWhicheverDirectionTheOtherTransitionsRun() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, PLAY)
                .build();

        assertThat(protocol.allowsTransition(LOGIN, PLAY))
                .as("one transition out of another phase is the whole of what AC1019 asks for")
                .isTrue();
    }

    @Test
    void thePhaseAConnectionStartsInIsNeverReportedAsOneNothingCanEnter() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.initialPhase())
                .as("a connection is in the initial phase before it has taken any transition, so "
                        + "the single-phase definition that declares none is the ordinary case")
                .isEqualTo(LOGIN);
    }

    @Test
    void everyPhaseNothingCanEnterIsReportedRatherThanOnlyTheFirstOneFound() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declarePhase(PhaseId.of("configuration"))
                .declareInitialPhase(LOGIN);

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).as("the definition must have failed to build").isNotNull();
        assertThat(failure.problems())
                .as("six mistakes cost one build rather than six, and a dead phase is no exception")
                .hasSize(2)
                .allSatisfy(problem -> assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NEVER_ENTERED))
                .extracting(problem -> problem.description().contains("\"play\""))
                .containsExactlyInAnyOrder(true, false);
    }

    @Test
    void aDefinitionNamingAStartItNeverDeclaredIsNotAlsoToldEveryPhaseItHasIsDead() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareTransition(LOGIN, PLAY)
                .declareInitialPhase(PhaseId.of("configuration"));

        assertThat(soleProblemOf(registry).code())
                .as("without a starting phase this definition has, every phase is one a connection "
                        + "does not start in, so the phase that was meant to be the start would be "
                        + "reported as dead alongside the rest for a mistake that is one line")
                .isEqualTo(Diagnostics.INITIAL_PHASE_NOT_DECLARED);
    }

    @Test
    void aTransitionBetweenTwoPhasesAtOneLevelIsNotADowngradeInEitherDirection() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, LOGIN)
                .declareTransition(PLAY, PLAY)
                .build();

        assertThat(protocol.allowsTransition(PLAY, LOGIN))
                .as("the relation is reflexive, so moving between equals and re-entering a phase "
                        + "are both silent")
                .isTrue();
    }

    @Test
    void aTransitionNamingAPhaseThisDefinitionDoesNotDeclareIsOneProblemAndNotAlsoADowngrade() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY);

        assertThat(soleProblemOf(registry).code())
                .as("an undeclared phase has no level to compare, and two complaints about one "
                        + "line read as two mistakes")
                .isEqualTo(Diagnostics.TRANSITION_PHASE_NOT_DECLARED);
    }

    @Test
    void aPhaseWhoseDeclarationNamesNoLevelRequiresNothingOfTheChannel() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.securityLevel(LOGIN)).isEqualTo(SecurityLevel.PLAINTEXT);
        assertThat(protocol.securityLevel(PLAY))
                .as("naming a policy and naming a level are separate decisions, and naming one "
                        + "must not change the default of the other")
                .isEqualTo(SecurityLevel.PLAINTEXT);
    }

    @Test
    void aPhaseCanNameBothItsPolicyAndWhatItRequiresOfTheChannel() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.policy(LOGIN)).isEqualTo(UnexpectedPacketPolicy.drop());
        assertThat(protocol.securityLevel(LOGIN)).isEqualTo(SecurityLevel.ENCRYPTED);
    }

    @Test
    void aPhaseCanNameEveryOneOfItsAttributesThroughTheOneValueTheDeclarationTakes() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.attributes(LOGIN))
                .as("three attributes named at one declaration, through one value rather than "
                        + "through the eight methods a parameter each would have cost")
                .isEqualTo(PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
    }

    @Test
    void aPhaseNamingOneAttributeLeavesEveryOtherOneAtItsDefault() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(PLAY, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(protocol.attributes(LOGIN).policy()).isEqualTo(UnexpectedPacketPolicy.close());
        assertThat(protocol.attributes(LOGIN).securityLevel()).isEqualTo(SecurityLevel.PLAINTEXT);
        assertThat(protocol.attributes(PLAY).dispatchMode())
                .as("naming one attribute is a decision about that attribute alone, and must not "
                        + "move the default of another")
                .isEqualTo(DispatchMode.EVENT_LOOP);
    }

    @Test
    void aPhaseThatNamesNoneOfItsAttributesGetsEveryDefault() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.attributes(LOGIN)).isEqualTo(PhaseAttributes.defaults());
    }

    @Test
    void declaringAPhaseWithoutSayingWhatItDeclaresIsRefused() {
        final PacketRegistry registry = new PacketRegistry();

        assertThatThrownBy(() -> registry.declarePhase(LOGIN, null))
                .as("one two-argument form, so a bare null needs no cast to say which was meant")
                .isInstanceOf(NullPointerException.class)
                .hasMessage("attributes");
        assertThatThrownBy(() -> PhaseAttributes.defaults().withSecurityLevel(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("securityLevel");
    }

    @Test
    void thereIsOneDeclarePhaseFormPerArityAndNeitherOfThemNamesAnAttributeType() {
        final List<Method> declarePhase = Arrays.stream(PacketRegistry.class.getMethods())
                .filter(method -> "declarePhase".equals(method.getName()))
                .toList();

        assertThat(declarePhase)
                .as("an attribute added to PhaseAttributes must cost a method there and no method "
                        + "here; a fourth attribute arriving as an overload would double these")
                .hasSize(2);
        assertThat(declarePhase.stream().map(Method::getParameterCount).toList())
                .as("one form for a phase named alone and one for a phase naming its attributes - "
                        + "two forms sharing an arity would still pass a bare hasSize(2), so the "
                        + "arities themselves are what is asserted here")
                .containsExactlyInAnyOrder(1, 2);
        assertThat(declarePhase)
                .allSatisfy(method -> assertThat(method.getParameterTypes())
                        .containsAnyOf(PhaseId.class, PhaseAttributes.class)
                        .doesNotContain(UnexpectedPacketPolicy.class, SecurityLevel.class,
                                DispatchMode.class));
    }

    @Test
    void aDefinitionThatNamesNoPhaseForAConnectionToStartInIsRefusedWhenItIsBuilt() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code())
                            .isEqualTo(Diagnostics.INITIAL_PHASE_NOT_DECLARED);
                    assertThat(problem.description()).contains("which phase a connection starts in");
                    assertThat(problem.action()).contains("declareInitialPhase");
                });
    }

    @Test
    void aConnectionStartingInAPhaseTheDefinitionNeverDeclaredIsRefusedTheSameWay() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(PLAY);

        assertThat(soleProblemOf(registry))
                .as("a name with a typo in it says no more about where a connection starts than "
                        + "saying nothing does")
                .satisfies(problem -> {
                    assertThat(problem.code())
                            .isEqualTo(Diagnostics.INITIAL_PHASE_NOT_DECLARED);
                    assertThat(problem.description()).contains("play", "has not declared");
                });
    }

    @Test
    void thePhaseAConnectionStartsInMayBeNamedBeforeThePhaseItselfIsDeclared() {
        final Protocol protocol = new PacketRegistry()
                .declareInitialPhase(LOGIN)
                .declarePhase(LOGIN)
                .build();

        assertThat(protocol.initialPhase())
                .as("the check runs at the build, so neither order of these two lines is wrong")
                .isEqualTo(LOGIN);
    }

    @Test
    void thePhaseAConnectionStartsInDeclaredTwiceFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareTransition(LOGIN, PLAY)
                .declareInitialPhase(LOGIN)
                .declareInitialPhase(PLAY);

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code())
                            .isEqualTo(Diagnostics.INITIAL_PHASE_DECLARED_TWICE);
                    assertThat(problem.description()).contains("twice", "login", "play");
                    assertThat(problem.action()).contains("Remove one");
                });
    }

    @Test
    void declaringTheSameInitialPhaseTwiceIsStillRefusedAndReadsAsARepeatRatherThanAContradiction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareInitialPhase(LOGIN);

        assertThat(soleProblemOf(registry))
                .as("a repeat is redundant rather than a contradiction, but nothing here can tell "
                        + "that the second line was meant to do nothing, so it is refused the same "
                        + "way declarePhase's AC1005 refuses a repeated phase declaration - and the "
                        + "message must not read as though two different phases had been named")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.INITIAL_PHASE_DECLARED_TWICE);
                    assertThat(problem.description()).contains("twice", "login", "both times");
                    assertThat(problem.action()).contains("Remove one");
                });
    }

    @Test
    void reassertingTheSameInitialPhaseAfterASuccessfulBuildPermanentlyRefusesLaterBuilds() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN);
        final Protocol firstBuild = registry.build();
        assertThat(firstBuild.initialPhase()).isEqualTo(LOGIN);

        registry.declareInitialPhase(LOGIN);

        assertThat(soleProblemOf(registry).code())
                .as("re-asserting the same initial phase is a second declaration like any other, so "
                        + "it reports AC1017 exactly as a contradiction would - a registry that "
                        + "already built successfully once does not get to build again after that")
                .isEqualTo(Diagnostics.INITIAL_PHASE_DECLARED_TWICE);
    }

    @Test
    void aNullPhaseInATransitionOrAnInitialPhaseIsARejectedArgumentRatherThanADiagnostic() {
        final PacketRegistry registry = new PacketRegistry().declarePhase(LOGIN);

        assertThatThrownBy(() -> registry.declareTransition(null, LOGIN))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("from");
        assertThatThrownBy(() -> registry.declareTransition(LOGIN, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("to");
        assertThatThrownBy(() -> registry.declareInitialPhase(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void sixMistakesInOneDefinitionAreReportedByASingleBuildAsSixProblems() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        LoginRequest.class, LoginListener.class, null)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03,
                        wrongListenerFor(Job.class), ChatListener.class,
                        codecFor(RegistryFixtures.jobCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x04,
                        wrongListenerFor(OpenEnvelope.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.problems())
                .as("one build reports every mistake in the definition, not the first of them")
                .hasSize(6);
        assertThat(failure.problems().stream().map(Diagnostic::code).toList())
                .containsExactly(Diagnostics.PHASE_DECLARED_TWICE,
                        Diagnostics.PHASE_NOT_DECLARED,
                        Diagnostics.PACKET_CODEC_MISSING,
                        Diagnostics.DUPLICATE_PACKET_ID,
                        Diagnostics.PACKET_LISTENER_MISMATCH,
                        Diagnostics.PACKET_LISTENER_NOT_BOUND);
        assertThat(failure.getMessage()).contains("The protocol definition has 6 problems.");
    }

    @Test
    void onePacketClassUnderTwoIdsInOnePhaseAndDirectionIsRefusedWhenTheDefinitionIsBuilt() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        final Diagnostic problem = soleProblemOf(registry);

        assertThat(problem.code()).isEqualTo(Diagnostics.DUPLICATE_PACKET_TYPE);
        assertThat(problem.description())
                .as("the report names the id that was already taken and the one that collided with "
                        + "it, because either of the two lines is the one that could be edited")
                .contains(LoginRequest.class.getName())
                .contains("login")
                .contains("TO_ACCEPTOR")
                .contains("id 2")
                .contains("id 7");
        assertThat(problem.action()).isNotBlank();
    }

    @Test
    void theSameClassFiledTwiceUnderTheSameIdReportsOnlyTheDuplicateIdAndNotAlsoADuplicateClass() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry).code())
                .as("one id colliding with itself is one mistake and not two: the second "
                        + "registration is refused as a duplicate id before this class ever asks "
                        + "whether it is also a duplicate class")
                .isEqualTo(Diagnostics.DUPLICATE_PACKET_ID);
    }

    @Test
    void onePacketClassInTwoPhasesOrInBothDirectionsOfOneIsNotADuplicateAtAll() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x01,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.registrations())
                .as("a class carries one id per row, and a row is a phase and a direction; three "
                        + "rows are three answers rather than three-way ambiguity")
                .hasSize(3);
    }

    @Test
    void aSecondRegistrationWhoseIdIsOutsideTheRangeIsReportedForThatAndNotAlsoAsADuplicateClass() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, -1,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry).code())
                .as("an id that is not a position on the wire has already been refused, and a "
                        + "second complaint about the same line would be one mistake reported twice")
                .isEqualTo(Diagnostics.PACKET_ID_NEGATIVE);
    }

    @Test
    void aDroppedRegistrationDoesNotMakeTheNextOneOfItsClassADuplicate() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, null)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry).code())
                .as("a registration with no codec reaches no protocol and occupies no id, so it "
                        + "cannot be the first of two ids a class carries either")
                .isEqualTo(Diagnostics.PACKET_CODEC_MISSING);
    }

    @Test
    void aPacketRegisteredAgainstAListenerItDoesNotDeclareFailsTheBuildInsteadOfDispatchingLater() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(LoginRequest.class), ChatListener.class,
                        codecFor(RegistryFixtures.loginCodec()));

        assertThatThrownBy(registry::build)
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("dispatches to")
                .hasMessageContaining(LoginListener.class.getName())
                .hasMessageContaining(ChatListener.class.getName());
        assertThat(soleProblemOf(registry).code()).isEqualTo(Diagnostics.PACKET_LISTENER_MISMATCH);
        assertThat(soleProblemOf(registry).action()).contains("ClassCastException");
    }

    @Test
    void aStillGenericPacketClassAndAWrongListenerFailWithTwoDistinctCodes() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(LoginRequest.class), ChatListener.class,
                        codecFor(RegistryFixtures.loginCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        wrongListenerFor(OpenEnvelope.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);

        assertThat(failure).isNotNull();
        assertThat(failure.problems().stream().map(Diagnostic::code).toList())
                .as("binding the wrong listener and binding no listener at all are two mistakes "
                        + "with two fixes, so they are two codes")
                .containsExactly(Diagnostics.PACKET_LISTENER_MISMATCH,
                        Diagnostics.PACKET_LISTENER_NOT_BOUND)
                .doesNotHaveDuplicates();
        assertThat(failure.problems().get(1).description()).contains("binds no listener interface");
        assertThat(failure.problems().get(1).action()).contains("binds the type argument");
    }

    @Test
    void aPacketWhoseListenerIsBoundThroughAnAbstractSuperclassIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        DeliveredEnvelope.class, ChatListener.class, RegistryFixtures.envelopeCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .extracting(Protocol.Registration::packetType)
                .isEqualTo(DeliveredEnvelope.class);
    }

    @Test
    void aPacketWhoseListenerIsAParameterizedTypeIsAcceptedBecauseErasureIsWhatDispatchNarrowsTo() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Job.class, StringJobHandler.class, RegistryFixtures.jobCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .extracting(Protocol.Registration::packetType)
                .isEqualTo(Job.class);
    }

    @Test
    void aPacketWhoseParameterizedListenerIsBoundThroughAnAbstractSuperclassIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        StringTask.class, StringJobHandler.class, RegistryFixtures.taskCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .extracting(Protocol.Registration::packetType)
                .isEqualTo(StringTask.class);
    }

    @Test
    void aPacketWhoseListenerIsBoundByASuperclassThatIsNotGenericAtAllIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        InheritedGreeting.class, ChatListener.class, RegistryFixtures.inheritedCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .extracting(Protocol.Registration::packetType)
                .isEqualTo(InheritedGreeting.class);
    }

    @Test
    void aPacketThatImplementsTheRawPacketInterfaceBindsNoListener() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(RawPacket.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        assertThat(soleProblemOf(registry).code())
                .as("a raw implementation records no type argument, so there is no interface to "
                        + "dispatch to and nothing to compare the registration against")
                .isEqualTo(Diagnostics.PACKET_LISTENER_NOT_BOUND);
    }

    @Test
    void aPacketRegisteredAgainstASubtypeOfTheListenerItDeclaresIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, AdminLoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .extracting(Protocol.Registration::listenerType)
                .isEqualTo(AdminLoginListener.class);
    }

    @Test
    void aPacketRegisteredAgainstASupertypeOfTheListenerItDeclaresIsRefused() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(LoginRequest.class), PacketListener.class,
                        codecFor(RegistryFixtures.loginCodec()));

        assertThat(soleProblemOf(registry).code())
                .as("an instance of a supertype of the listener the packet declares need not "
                        + "implement what dispatch narrows to")
                .isEqualTo(Diagnostics.PACKET_LISTENER_MISMATCH);
    }

    @Test
    void aClassThatIsNotAPacketAtAllIsRefusedAsSuchRatherThanAsBindingNoListener() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(String.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        assertThat(soleProblemOf(registry))
                .as("telling a class that is not a packet that it is generic over the type "
                        + "argument of Packet sends the developer to look for something that "
                        + "cannot be there")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.NOT_A_PACKET_CLASS);
                    assertThat(problem.description())
                            .contains("java.lang.String", "does not implement")
                            .doesNotContain("still generic");
                    assertThat(problem.action()).contains("implements Packet");
                });
    }

    @Test
    void anAbstractPacketClassIsRefusedBecauseNoInstanceOfItCanEverCarryItsId() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        RegistryFixtures.AbstractChatEnvelope.class, ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        assertThat(soleProblemOf(registry))
                .as("this class binds a concrete listener and would otherwise pass every other "
                        + "check; abstractness is the only thing wrong with it")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_TYPE_NOT_CONCRETE);
                    assertThat(problem.description())
                            .contains(RegistryFixtures.AbstractChatEnvelope.class.getName())
                            .contains("login")
                            .contains("TO_ACCEPTOR");
                    assertThat(problem.action()).contains("concrete class");
                });
    }

    @Test
    void anInterfacePacketTypeIsRefusedForTheSameReasonAnAbstractClassIs() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        RegistryFixtures.ChatEnvelopePacket.class, ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()));

        assertThat(soleProblemOf(registry).code()).isEqualTo(Diagnostics.PACKET_TYPE_NOT_CONCRETE);
    }

    @Test
    void aPacketWhoseSignatureNamesAListenerThisJvmCannotLoadIsCollectedRatherThanThrown() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        wrongListenerFor(RegistryFixtures.packetWhoseListenerCannotBeLoaded()),
                        ChatListener.class, codecFor(RegistryFixtures.anyCodec()));

        assertThat(soleProblemOf(registry))
                .as("a TypeNotPresentException out of register is neither of the two error "
                        + "families and ends the build at the first unresolvable class")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_SIGNATURE_UNREADABLE);
                    assertThat(problem.description())
                            .contains(RegistryFixtures.VanishingListener.class.getName())
                            .contains("not present at runtime");
                    assertThat(problem.action())
                            .contains(RegistryFixtures.VanishingListener.class.getName());
                });
    }

    @Test
    void aCodecThatDecodesAnotherPacketFailsTheBuildInsteadOfDispatchingTheWrongValueLater() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class,
                        codecFor(RegistryFixtures.chatCodec()));

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.CODEC_DECODES_ANOTHER_TYPE);
                    assertThat(problem.description())
                            .contains(LoginRequest.class.getName(), ChatMessage.class.getName());
                    assertThat(problem.action()).contains("Register the codec that reads");
                });
    }

    @Test
    void aFactoryBuiltCodecThatDecodesAnotherPacketFailsTheBuildTheSameWayAHandWrittenOneDoes() {
        // Codec.decoding compiles into one class file shared by every call, generic over whichever
        // type each call bound it to - the same shape that used to make this check answer null for
        // every factory-built codec regardless of whether it matched. This registers one built for
        // ChatMessage against LoginRequest, the same mismatch aCodecThatDecodesAnotherPacketFailsThe
        // BuildInsteadOfDispatchingTheWrongValueLater proves for a hand-written codec above.
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class,
                        codecFor(Codec.decoding(ChatMessage.class,
                                buffer -> new ChatMessage(buffer.readString(64)))));

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.CODEC_DECODES_ANOTHER_TYPE);
                    assertThat(problem.description())
                            .contains(LoginRequest.class.getName(), ChatMessage.class.getName());
                    assertThat(problem.action()).contains("Register the codec that reads");
                });
    }

    @Test
    void aCodecThatDecodesASubtypeOfTheRegisteredPacketIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Greeting.class, ChatListener.class,
                        codecFor(RegistryFixtures.inheritedCodec()))
                .build();

        assertThat(protocol.registrations())
                .as("everything the codec decodes is a Greeting, which is all dispatch needs")
                .hasSize(1);
    }

    @Test
    void aCodecThatDoesNotSayWhatItDecodesIsNotRefused() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class,
                        codecFor(RegistryFixtures.anyCodec()))
                .build();

        assertThat(protocol.registrations())
                .as("a codec whose own class is generic declines to say what it decodes, and "
                        + "declining is not the same as contradicting")
                .hasSize(1);
    }

    @Test
    void aNegativePacketIdFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, -1,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_ID_NEGATIVE);
                    assertThat(problem.description()).contains("LoginRequest", "-1");
                    assertThat(problem.action()).contains("zero or more");
                });
    }

    @Test
    void anIdAtTheTopOfWhatARegistrationMayTakeIsAccepted() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LARGEST_REGISTRABLE_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.registrations()).singleElement()
                .as("the range is refused at its edge and not before it; how densely a definition "
                        + "uses the range is its own business. The edge is one below what a plain "
                        + "VarInt can carry, because the top id is reserved")
                .extracting(Protocol.Registration::packetId)
                .isEqualTo(LARGEST_REGISTRABLE_ID);
    }

    @Test
    void anIdPastWhatAPlainVarIntCanCarryFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LARGEST_PLAIN_VAR_INT + 1,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_ID_TOO_LARGE);
                    assertThat(problem.description())
                            .contains("LoginRequest", "2097152", "no plain VarInt encoding");
                    assertThat(problem.action()).contains("between 0 and 2097150");
                });
    }

    @Test
    void theOneIdThisFrameworkKeepsForItselfIsRefusedWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PacketRegistry.RESERVED_PACKET_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .as("neither too large nor a collision: the id is spellable on the wire and nothing "
                        + "is registered under it, so both of those checks let it through. Refused "
                        + "when the protocol is built rather than when the two packets meet, which "
                        + "is the whole point of reserving it - a collision found at run time is "
                        + "found by a peer")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PACKET_ID_RESERVED);
                    assertThat(problem.description()).contains("LoginRequest", "2097151");
                    assertThat(problem.action()).contains("between 0 and 2097150");
                });
    }

    @Test
    void theReservedIdIsTheTopOfWhatAPlainVarIntCanCarryRatherThanANumberChosenHere() {
        assertThat(PacketRegistry.RESERVED_PACKET_ID)
                .as("ids are assigned by hand from zero upward, so the far end of the range is the "
                        + "one a protocol is least likely to have reached; taking a low id would "
                        + "have broken the protocols most likely to exist")
                .isEqualTo(LARGEST_PLAIN_VAR_INT);
    }

    @Test
    void anIdNearTheTopOfTheIntRangeIsRefusedHereRatherThanBuiltIntoATableThatCannotHoldIt() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, Integer.MAX_VALUE,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry))
                .as("a definition carrying this id used to build, and the array sized to it was a "
                        + "NegativeArraySizeException or an OutOfMemoryError at startup - neither "
                        + "of them one of this framework's two error families")
                .extracting(Diagnostic::code)
                .isEqualTo(Diagnostics.PACKET_ID_TOO_LARGE);
    }

    @Test
    void oneRowAtTheTopOfTheIdRangeSpendsTheWholeTableBudgetAndStillBuilds() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LARGEST_REGISTRABLE_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.registrations())
                .as("the ceiling on the whole table is the id range spent once, so a definition "
                        + "that spends all of it in a single row is at the edge and not past it")
                .hasSize(1);
    }

    @Test
    void aSecondRowBesideAFullOneFailsTheBuildWithItsOwnCodeAndAnAction() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LARGEST_REGISTRABLE_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x00,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        assertThat(soleProblemOf(registry))
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PROTOCOL_TABLE_TOO_LARGE);
                    assertThat(problem.description())
                            .contains("2097152", "2097151", "login", "TO_ACCEPTOR");
                    assertThat(problem.action()).contains("closer together");
                });
    }

    @Test
    void sixteenLegalRegistrationsThatWouldCostAQuarterOfAGigabyteAreRefusedRatherThanAllocated() {
        final PacketRegistry registry = new PacketRegistry();
        for (int phase = 0; phase < 8; phase++) {
            final PhaseId declared = PhaseId.of("phase" + phase);
            registry.declarePhase(declared);
            if (phase == 0) {
                registry.declareInitialPhase(declared);
            } else {
                registry.declareTransition(PhaseId.of("phase0"), declared);
            }
            for (final PacketDirection direction : PacketDirection.values()) {
                registry.register(declared, direction, LARGEST_REGISTRABLE_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());
            }
        }

        assertThat(soleProblemOf(registry))
                .as("every one of these ids passes AC1010, and the table they add up to was an "
                        + "OutOfMemoryError at startup before this code existed")
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PROTOCOL_TABLE_TOO_LARGE);
                    assertThat(problem.description()).contains("33554416");
                });
    }

    @Test
    void anIdTooLargeToBeRegisteredIsNotAlsoCountedAgainstTheTableBudget() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, Integer.MAX_VALUE,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        assertThat(soleProblemOf(registry).code())
                .as("one mistake is one problem; a row sized to an id the definition was already "
                        + "refused for would report a second code for the same line")
                .isEqualTo(Diagnostics.PACKET_ID_TOO_LARGE);
    }

    @Test
    void aDefinitionNumberedFromZeroNeverApproachesTheTableBudget() {
        // Seven fixture classes at ids 0 through 5 and 255: one class per id, because an id and a
        // class are unique within the same row, and the gap between 5 and 255 is what actually
        // costs something - a row is as long as its highest id, so each row reserves 256 slots on
        // seven registrations rather than on two hundred and fifty-six of them.
        final PacketRegistry registry = new PacketRegistry();
        for (int phase = 0; phase < 8; phase++) {
            final PhaseId declared = PhaseId.of("phase" + phase);
            registry.declarePhase(declared);
            if (phase == 0) {
                registry.declareInitialPhase(declared);
            } else {
                registry.declareTransition(PhaseId.of("phase0"), declared);
            }
            for (final PacketDirection direction : PacketDirection.values()) {
                registerOnePacketPerFixtureClass(registry, declared, direction);
            }
        }
        final Protocol protocol = registry.build();

        assertThat(protocol.registrations())
                .as("seven fixture classes across eight phases and both directions")
                .hasSize(7 * 8 * 2);
        assertThat(idSlotsReservedBy(protocol))
                .as("sixteen rows of two hundred fifty-six slots each is a fraction of the table's "
                        + "own budget of 2097152; this is the arithmetic between a definition and "
                        + "what it reserves, and a registration count on its own says nothing about "
                        + "it - a count of 112 passed just as well when every row was only eleven "
                        + "slots long")
                .isEqualTo(16 * 256);
    }

    /**
     * Returns the number of id slots the table {@code ProtocolTables} would freeze this protocol
     * into would index, summed over every phase and both directions.
     *
     * <p>Written out rather than read off {@code aether-connex-core}, which this module does not
     * depend on: a row's cost is the highest id registered in it plus one, exactly the arithmetic
     * {@code PacketRegistry} itself already does to report {@code AC1011}, spelled out again here
     * so a test can pin it against something other than a registration count.
     */
    private static long idSlotsReservedBy(final Protocol protocol) {
        final Map<PhaseId, int[]> highestIdPerRow = new TreeMap<>();
        for (final Protocol.Registration registration : protocol.registrations()) {
            final int[] row = highestIdPerRow.computeIfAbsent(registration.phase(),
                    ignored -> {
                        final int[] fresh = new int[PacketDirection.values().length];
                        Arrays.fill(fresh, -1);
                        return fresh;
                    });
            final int direction = registration.direction().ordinal();
            row[direction] = Math.max(row[direction], registration.packetId());
        }
        long slots = 0;
        for (final int[] row : highestIdPerRow.values()) {
            for (final int highestId : row) {
                slots += highestId + 1L;
            }
        }
        return slots;
    }

    @Test
    void theCeilingOnAPacketIdIsExactlyWhatThisFrameworksOwnVarIntWriterAccepts() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            buffer.writeVarInt(LARGEST_PLAIN_VAR_INT);
            assertThatThrownBy(() -> buffer.writeVarInt(LARGEST_PLAIN_VAR_INT + 1))
                    .as("the number this registry refuses above is the buffer's range and not a "
                            + "figure chosen here; the two are written out separately because "
                            + "api.registry does not depend on api.buffer, so this is what keeps "
                            + "them from drifting apart in silence")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("2097151");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aRegistrationWithoutACodecNeitherReachesTheProtocolNorOccupiesItsId() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x05,
                        LoginRequest.class, LoginListener.class, null)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x05,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        assertThat(soleProblemOf(registry).code())
                .as("the dropped registration must not turn the second one into a duplicate")
                .isEqualTo(Diagnostics.PACKET_CODEC_MISSING);
    }

    @Test
    void everyCodeActuallyRaisedByABuildIsExactlyTheSetOfConstantsThisClasssOwnSourceNames() {
        // "Declared in the AC1000 band" is a claim this module cannot check on its own -
        // PIPELINE_SLOT_RESERVED is band AC1000 too and belongs to PipelineSlots in
        // aether-connex-core, which nothing on this module's classpath can see. What this class can
        // check about itself, with no exemption and no knowledge of any other module, is narrower and
        // still real: the Diagnostics constants its own source names are exactly the codes a build
        // that makes every kind of mistake actually raises. The broader claim - that a DiagnosticCode
        // nowhere in the reactor reads is a code nobody can search for - is
        // DiagnosticsCatalogUsageTest's job, in aether-connex-architecture-tests, which is the one
        // module that can see every module at once.
        final Set<String> namedInSource = codesThisRegistryReports().values().stream()
                .map(DiagnosticCode::id)
                .collect(Collectors.toCollection(TreeSet::new));

        final List<Diagnostic> raised = new ArrayList<>(everyMistakeInOneDefinition());
        raised.addAll(theMistakeNoDefinitionCanMakeWhileAlsoMisnamingWhereItStarts());
        final Set<String> reported = raised.stream()
                .map(problem -> problem.code().id())
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(reported)
                .as("a code this class's own source names and never reports, or one it reports and "
                        + "never names in its own source, is a code whose text and behavior have "
                        + "drifted apart")
                .containsExactlyInAnyOrderElementsOf(namedInSource);
    }

    @Test
    void everyCodeThisRegistryReportsIsNamedAtExactlyOneReportSite() {
        final String source = sourceOfPacketRegistry();

        final Map<String, Long> sites = new TreeMap<>();
        codesThisRegistryReports().keySet().forEach(constant -> sites.put(constant,
                Pattern.compile("Diagnostics\\." + constant + "\\b").matcher(source).results().count()));

        assertThat(sites)
                .as("a code reported from two places is a code whose two messages drift apart; if "
                        + "two paths need one code they share the method that raises it")
                .allSatisfy((constant, count) -> assertThat(count).isEqualTo(1L));
    }

    @Test
    void oneBuildReportsEveryKindOfMistakeThatCanBeMadeAlongsideTheOthers() {
        assertThat(everyMistakeInOneDefinition())
                .as("one build, every kind of mistake it can hold at once, one exception")
                .hasSize(codesThisRegistryReports().size() - MUTUALLY_EXCLUSIVE_WITH_A_MISNAMED_START.size())
                .allSatisfy(problem -> assertThat(problem.action()).isNotBlank());
    }

    @Test
    void theOneCodeAnAllMistakesDefinitionCannotHoldIsRaisedByADefinitionOfItsOwnWithAnActionLine() {
        assertThat(theMistakeNoDefinitionCanMakeWhileAlsoMisnamingWhereItStarts())
                .singleElement()
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.PHASE_NEVER_ENTERED);
                    assertThat(problem.action()).isNotBlank();
                });
    }

    @Test
    void aNullPhaseDirectionPacketClassOrListenerClassIsARejectedArgumentRatherThanADiagnostic() {
        final PacketRegistry registry = new PacketRegistry().declarePhase(LOGIN);

        assertThatThrownBy(() -> registry.register(null, PacketDirection.TO_ACCEPTOR, 0,
                LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
        assertThatThrownBy(() -> registry.register(LOGIN, null, 0,
                LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
        assertThatThrownBy(() -> registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                null, LoginListener.class, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("packetType");
        assertThatThrownBy(() -> registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                LoginRequest.class, null, RegistryFixtures.loginCodec()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("listenerType");
        assertThatThrownBy(() -> registry.declarePhase(PLAY, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("attributes");
        assertThatThrownBy(() -> PhaseAttributes.defaults().withPolicy(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("policy");
    }

    @Test
    void buildingTheSameRegistryTwiceProducesTwoDistinctProtocolsThatCompareEqual() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        final Protocol first = registry.build();
        final Protocol second = registry.build();

        assertThat(first).isNotSameAs(second).isEqualTo(second);
    }

    @Test
    void registeringAfterABuildDoesNotChangeTheProtocolThatBuildProduced() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());
        final Protocol protocol = registry.build();

        registry.register(LOGIN, PacketDirection.TO_INITIATOR, 0x00,
                ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec());

        assertThat(protocol.registrations()).hasSize(1);
        assertThat(registry.build().registrations()).hasSize(2);
    }

    @Test
    void theRegistrationsAProtocolPublishesAreInPhaseDirectionAndIdOrderRatherThanDeclarationOrder() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(PLAY)
                .declarePhase(LOGIN)
                .declareInitialPhase(PLAY)
                .declareTransition(PLAY, LOGIN)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x00,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x09,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.registrations())
                .extracting(registration -> registration.phase().name() + " "
                        + registration.direction() + " " + registration.packetId())
                .containsExactly("login TO_ACCEPTOR 2", "login TO_ACCEPTOR 9",
                        "login TO_INITIATOR 0", "play TO_ACCEPTOR 1");
    }

    // Derived from PacketRegistry's own source rather than from the whole AC1000 band on
    // Diagnostics, so that this class needs no exemption list and no knowledge of what any other
    // module reports: a constant this source never names is not this class's concern, and a
    // constant it does name is resolved straight off Diagnostics to catch a typo in the constant
    // name itself.
    private static Map<String, DiagnosticCode> codesThisRegistryReports() {
        final Map<String, DiagnosticCode> codes = new TreeMap<>();
        final Matcher constants = Pattern.compile("Diagnostics\\.([A-Z][A-Z0-9_]*)\\b")
                .matcher(sourceOfPacketRegistry());
        while (constants.find()) {
            codes.put(constants.group(1), diagnosticCodeNamed(constants.group(1)));
        }
        assertThat(codes)
                .as("PacketRegistry's own source must name at least one Diagnostics constant, or "
                        + "this class reports no mistake at all")
                .isNotEmpty();
        return codes;
    }

    private static DiagnosticCode diagnosticCodeNamed(final String constant) {
        try {
            return (DiagnosticCode) Diagnostics.class.getField(constant).get(null);
        } catch (final NoSuchFieldException | IllegalAccessException cause) {
            throw new IllegalStateException(
                    "Diagnostics must declare every constant PacketRegistry's own source names: " + constant,
                    cause);
        }
    }

    // AC1019 is silent whenever AC1016 is raised, because a definition that does not name a phase
    // it declares as the one a connection starts in has no starting point for "which phases can
    // never be entered" to be measured against - reporting there would tell a developer who mistyped
    // one name that every phase they declared is dead. The all-mistakes definition below has to hold
    // AC1016, so it can never hold AC1019, and this is the wall this class's own comment on AC1016
    // predicted for the next unit that needed two mutually exclusive codes.
    private static final Set<String> MUTUALLY_EXCLUSIVE_WITH_A_MISNAMED_START = Set.of("PHASE_NEVER_ENTERED");

    private static List<Diagnostic> theMistakeNoDefinitionCanMakeWhileAlsoMisnamingWhereItStarts() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN);

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).as("the definition must have failed to build").isNotNull();
        return failure.problems();
    }

    private static List<Diagnostic> everyMistakeInOneDefinition() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(LOGIN)
                // PLAY is never declared, so the phase this definition says a connection starts in
                // is not one it has: that is the one AC1016 here, and the second declaration below
                // is the one AC1017. Naming a declared phase in either of them would silence AC1016
                // and naming only one would silence AC1017, which is why both are written this way.
                // AC1016 itself covers two mutually exclusive conditions - no initial phase named at
                // all, or one named that this definition does not declare - and that one code covers
                // both is forced by this test harness rather than chosen by the catalog: this one
                // chained definition has to raise every code PacketRegistry reports so that the two
                // tests below can compare "every code this class's own source names" against "every
                // code one build actually raises", and a single build can only ever be in one of
                // AC1016's two conditions at a time. Two mutually exclusive conditions cannot both be
                // raised from one all-mistakes definition, so they cannot be given separate codes
                // either, or this harness could never exercise both from the one build it is allowed.
                // The next unit that needs two mutually exclusive codes runs into the same wall.
                .declareInitialPhase(PLAY)
                .declareInitialPhase(PhaseId.of("config"))
                .declareTransition(LOGIN, PLAY)
                // Two phases of their own for the one AC1018: a transition between them steps down
                // in what the channel has to be. Neither LOGIN nor PLAY can carry it - LOGIN is the
                // twice-declared phase above and PLAY is deliberately never declared at all, and an
                // undeclared phase reports AC1015 instead of AC1018 rather than as well as it.
                .declarePhase(PhaseId.of("secured"),
                        PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(PhaseId.of("cleartext"),
                        PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.PLAINTEXT))
                .declareTransition(PhaseId.of("secured"), PhaseId.of("cleartext"))
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        LoginRequest.class, LoginListener.class, null)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x02,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                // Also the class already filed at 0x02, which is the one AC1013 in this
                // definition: a build reports every kind of mistake once, so no other registration
                // below may repeat a class in this phase and direction.
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03,
                        wrongListenerFor(LoginRequest.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x04,
                        wrongListenerFor(OpenEnvelope.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x05,
                        wrongListenerFor(String.class), ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x06,
                        wrongListenerFor(RegistryFixtures.packetWhoseListenerCannotBeLoaded()),
                        ChatListener.class, codecFor(RegistryFixtures.anyCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x07,
                        ChatMessage.class, ChatListener.class,
                        codecFor(RegistryFixtures.loginCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x08,
                        RegistryFixtures.AbstractChatEnvelope.class, ChatListener.class,
                        codecFor(RegistryFixtures.anyCodec()))
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, -1,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, LARGEST_PLAIN_VAR_INT + 1,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                // Spellable on the wire and unregistered, so neither the too-large check nor
                // the collision check sees it; it is the reservation that does.
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PacketRegistry.RESERVED_PACKET_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                // Legal on its own: it is the eight slots already reserved above, in the other
                // direction, that push the table past what one protocol may reserve.
                .register(LOGIN, PacketDirection.TO_INITIATOR, LARGEST_REGISTRABLE_ID,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec());

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).as("the definition must have failed to build").isNotNull();
        return failure.problems();
    }

    // Located from the compiled class rather than from the working directory, which a test has no
    // promise about; the reactor puts this module's classes under its own target directory.
    private static String sourceOfPacketRegistry() {
        final CodeSource codeSource = PacketRegistry.class.getProtectionDomain().getCodeSource();
        assertThat(codeSource).as("the registry must have been loaded from a location on disk")
                .isNotNull();
        try {
            final Path classes = Path.of(codeSource.getLocation().toURI());
            final Path file = classes.resolveSibling("../src/main/java/de/splatgames/aether/connex/"
                    + "api/registry/PacketRegistry.java").normalize();
            assertThat(file).as("the registry's own source must be where the module keeps it")
                    .isRegularFile();
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final URISyntaxException | IOException e) {
            throw new IllegalStateException("Failed to read the registry's own source.", e);
        }
    }

    private static Diagnostic soleProblemOf(final PacketRegistry registry) {
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, registry::build);
        assertThat(failure).as("the definition must have failed to build").isNotNull();
        assertThat(failure.problems()).hasSize(1);
        return failure.problems().getFirst();
    }

    // The compiler refuses a mismatched pair at a statically typed call site, which is the point of
    // the linked type variables in register's signature; a still-generic packet class it only warns
    // about, and a class that is not a packet at all it does refuse. These two launder a class token
    // through a cast so that any of them can arrive the way one from a scanner, an annotation
    // processor or a raw call does: with nothing checked.
    @SuppressWarnings("unchecked")
    private static <P extends Packet<?>> Class<P> wrongListenerFor(final Class<?> packetType) {
        return (Class<P>) packetType;
    }

    @SuppressWarnings("unchecked")
    private static <P extends Packet<?>> Codec<P> codecFor(final Codec<?> codec) {
        return (Codec<P>) codec;
    }

    private static void registerOnePacketPerFixtureClass(final PacketRegistry registry,
                                                         final PhaseId phase,
                                                         final PacketDirection direction) {
        registry.register(phase, direction, 0,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(phase, direction, 1,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(phase, direction, 2,
                        DeliveredEnvelope.class, ChatListener.class, RegistryFixtures.envelopeCodec())
                .register(phase, direction, 3,
                        Job.class, StringJobHandler.class, RegistryFixtures.jobCodec())
                .register(phase, direction, 4,
                        StringTask.class, StringJobHandler.class, RegistryFixtures.taskCodec())
                .register(phase, direction, 5,
                        InheritedGreeting.class, ChatListener.class, RegistryFixtures.inheritedCodec())
                // 255 rather than 6: this is the id that costs something. A row is as long as its
                // highest id plus one, so this single registration is what reserves the row's whole
                // two hundred and fifty-six slots; the six below it are free once this one is paid.
                .register(phase, direction, 255,
                        Greeting.class, ChatListener.class, RegistryFixtures.anyCodec());
    }
}
