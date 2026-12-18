package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Describable;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.ChatMessage;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.DeliveredEnvelope;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.InheritedGreeting;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginListener;
import de.splatgames.aether.connex.api.registry.RegistryFixtures.LoginRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProtocolDescriptionTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId CONFIGURATION = PhaseId.of("configuration");

    @Test
    void aProtocolDescriptionNamesEveryPhaseDirectionPacketIdAndThePolicyInForce() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.close()))
                .declarePhase(PLAY, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop())
                        .withSecurityLevel(SecurityLevel.ENCRYPTED)
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(PLAY, PacketDirection.TO_INITIATOR, 0x07,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .build();

        // The backslashes join the next line onto this one: a phase renders as one line, too
        // long for this file.
        assertThat(protocol.describe()).isEqualTo("""
                Protocol[starts in login, 2 phases, 1 transitions, 2 registrations]
                  phases, in name order:
                    phase "login" declares PhaseAttributes[policy=close, securityLevel=PLAINTEXT, \
                dispatchMode=EVENT_LOOP], and may be followed by "play"
                    phase "play" declares PhaseAttributes[policy=drop, securityLevel=ENCRYPTED, \
                dispatchMode=ORDERED_OFFLOAD], and nothing may follow it
                  registrations, in phase, direction and id order:
                    phase login, TO_ACCEPTOR, packet id 0, LoginRequest handled by LoginListener
                    phase play, TO_INITIATOR, packet id 7, ChatMessage handled by ChatListener""");
    }

    @Test
    void theFirstLineOfADescriptionIsExactlyWhatToStringReturnsRatherThanASecondSummaryBesideIt() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.describe().lines().findFirst())
                .as("one spelling of the summary, so that changing it changes both renderings")
                .contains(protocol.toString());
    }

    @Test
    void aPhaseIsDescribedByItsAttributesOwnRenderingRatherThanBySecondSpellingOfTheSameThree() {
        final PhaseAttributes declared = PhaseAttributes.defaults()
                .withSecurityLevel(SecurityLevel.ENCRYPTED);
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, declared)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.describe()).contains(declared.toString());
    }

    @Test
    void aRegistrationIsDescribedWithTheSameSpellingOfItsCoordinatesAsAViolationMessageUses() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.describe())
                .contains(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03).toString());
    }

    @Test
    void aProtocolDescribesItsPhasesInNameOrderRatherThanInTheOrderTheyWereDeclared() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(PLAY)
                .declarePhase(LOGIN)
                .declarePhase(CONFIGURATION)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(LOGIN, CONFIGURATION)
                .build();

        assertThat(describedLines(protocol, "phase \""))
                .containsExactly("configuration", "login", "play");
    }

    @Test
    void aProtocolDescribesTheRegistrationsOfEveryPhaseInPhaseDirectionAndIdOrder() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(PLAY, PacketDirection.TO_INITIATOR, 0x02,
                        InheritedGreeting.class, ChatListener.class,
                        RegistryFixtures.inheritedCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x09,
                        DeliveredEnvelope.class, ChatListener.class,
                        RegistryFixtures.envelopeCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();

        assertThat(protocol.describe().lines().filter(line -> line.startsWith("    phase login,")
                        || line.startsWith("    phase play,")).toList())
                .containsExactly(
                        "    phase login, TO_ACCEPTOR, packet id 0, LoginRequest handled by LoginListener",
                        "    phase login, TO_ACCEPTOR, packet id 1, ChatMessage handled by ChatListener",
                        "    phase play, TO_ACCEPTOR, packet id 9, DeliveredEnvelope handled by ChatListener",
                        "    phase play, TO_INITIATOR, packet id 2, InheritedGreeting handled by ChatListener");
    }

    @Test
    void aPhaseNamesThePhasesThatMayFollowItInNameOrderRatherThanInTheOrderTheyWereDeclared() {
        // Four followers, declared in exactly the reverse of their name order, rather than two:
        // a phase's followers are held in a Set.copyOf, whose iteration order is randomised per
        // JVM by ImmutableCollections.SALT, so a description that (wrongly) iterated that set
        // directly would still spell two followers in the asserted order on roughly half of all
        // JVM runs by pure chance. Four, declared backwards, cuts that chance to 1 in 24.
        final PhaseId whiskey = PhaseId.of("whiskey");
        final PhaseId xray = PhaseId.of("xray");
        final PhaseId yankee = PhaseId.of("yankee");
        final PhaseId zulu = PhaseId.of("zulu");
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(zulu)
                .declarePhase(yankee)
                .declarePhase(xray)
                .declarePhase(whiskey)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, zulu)
                .declareTransition(LOGIN, yankee)
                .declareTransition(LOGIN, xray)
                .declareTransition(LOGIN, whiskey)
                .build();

        assertThat(protocol.describe())
                .contains("and may be followed by \"whiskey\", \"xray\", \"yankee\", \"zulu\"");
    }

    @Test
    void aPhaseNothingMayFollowSaysSoRatherThanTrailingOffAfterItsAttributes() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.describe()).endsWith("], and nothing may follow it\n  no registrations");
    }

    @Test
    void aProtocolThatRegistersNothingSaysSoRatherThanHeadingAnEmptyList() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.describe())
                .contains("no registrations")
                .doesNotContain("registrations, in phase, direction and id order:");
    }

    @Test
    void twoBuildsOfOneDefinitionWrittenInDifferentOrdersDescribeIdentically() {
        final Protocol written = new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop()))
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .build();
        final Protocol rewritten = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults()
                        .withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, LoginListener.class, RegistryFixtures.loginCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x01,
                        ChatMessage.class, ChatListener.class, RegistryFixtures.chatCodec())
                .declareTransition(LOGIN, PLAY)
                .build();

        assertThat(rewritten.describe()).isEqualTo(written.describe());
    }

    @Test
    void aLambdaListenerIsNamedByTheInterfaceItImplementsRatherThanByItsOwnUnstableClassName() {
        final LoginListener lambdaListener = packet -> {
        };
        @SuppressWarnings("unchecked")
        final Class<LoginListener> listenerType = (Class<LoginListener>) lambdaListener.getClass();
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        LoginRequest.class, listenerType, RegistryFixtures.loginCodec())
                .build();

        // A lambda's own class name is manufactured by the JVM the moment it is first needed and
        // is not the same string from one run of the program to the next; the interface it was
        // written against is what stays the same, so that is what is named here.
        assertThat(protocol.describe())
                .contains("LoginRequest handled by LoginListener")
                .doesNotContain("Lambda");
    }

    @Test
    void anAnonymousPacketClassIsNamedRatherThanLeavingABlankWhereItsNameGoes() {
        final Packet<ChatListener> anonymous = new Packet<>() {
            @Override
            public void write(final PacketBuffer buffer) {
            }

            @Override
            public void handle(final ChatListener listener) {
            }
        };
        @SuppressWarnings("unchecked")
        final Class<Packet<ChatListener>> packetType =
                (Class<Packet<ChatListener>>) anonymous.getClass();
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        packetType, ChatListener.class, RegistryFixtures.anyCodec())
                .build();

        assertThat(protocol.describe())
                .as("an anonymous class has no simple name, and the line naming the packet class it "
                        + "files must not read as a blank where that name goes")
                .doesNotContain("  handled by")
                .contains(anonymous.getClass().getName());
    }

    @Test
    void twoClassesSharingASimpleNameAreNotToldApartInTheDescriptionEvenThoughTheProtocolsAreNotEqual() {
        final Protocol withOnePing = protocolNamedByALocalPingClass();
        final Protocol withAnotherPing = protocolNamedByAnotherLocalPingClass();

        assertThat(withOnePing)
                .as("two distinct classes, so the protocols that register them are not the same "
                        + "protocol")
                .isNotEqualTo(withAnotherPing);
        // Documented on Protocol.describe(): a class is named by its simple name, and two classes
        // that share one are not told apart by it. This is the known, written-down limit of that
        // choice rather than a claim that the two descriptions below ought to differ.
        assertThat(withOnePing.describe()).isEqualTo(withAnotherPing.describe());
    }

    @Test
    void aProtocolDescribesItselfTheWayEverythingDescribableDoes() {
        final Describable protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build();

        assertThat(protocol.describe())
                .as("the layout is three levels, two spaces apart, and the description ends with "
                        + "its last line")
                .doesNotContain("\r")
                .doesNotEndWith("\n")
                .containsPattern("(?m)^ {2}\\S");
    }

    private static List<String> describedLines(final Protocol protocol, final String after) {
        return protocol.describe().lines()
                .map(String::strip)
                .filter(line -> line.startsWith(after))
                .map(line -> line.substring(after.length(), line.indexOf('"', after.length())))
                .toList();
    }

    // Two local classes, each declared "Ping" in a method scope of its own, so the two are
    // distinct classes at distinct coordinates that nonetheless share one simple name - the same
    // shape as two classes named alike in two different packages, without this test needing either.
    private static Protocol protocolNamedByALocalPingClass() {
        final class Ping implements Packet<ChatListener> {

            @Override
            public void write(final PacketBuffer buffer) {
            }

            @Override
            public void handle(final ChatListener listener) {
            }
        }
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, ChatListener.class, RegistryFixtures.anyCodec())
                .build();
    }

    private static Protocol protocolNamedByAnotherLocalPingClass() {
        final class Ping implements Packet<ChatListener> {

            @Override
            public void write(final PacketBuffer buffer) {
            }

            @Override
            public void handle(final ChatListener listener) {
            }
        }
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, ChatListener.class, RegistryFixtures.anyCodec())
                .build();
    }
}
