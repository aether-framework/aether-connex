package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProtocolTableTest {

    // Written out rather than read off the registry that enforces it, which holds it privately one
    // module away. The two tests either side of it are the pin: one builds a definition at exactly
    // this many slots and freezes it, the other adds a single slot and watches AC1011 refuse it.
    // What the registry's own budget is: one slot per id a registration may take. The top id is
    // reserved for a packet of this framework's own and is never a row in a protocol's table, so the
    // budget is one below the number of ids a plain VarInt can spell.
    private static final int BUDGETED_ID_SLOTS = 2_097_151;

    private static final PhaseId CHAT = PhaseId.of("chat");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    // Shared instances rather than fresh ones per build, so that two tables built from two
    // protocols can be compared by reference and a test cannot pass on a codec's equals method.
    private static final Codec<Ping> PING_CODEC = new PingCodec();

    private static final Codec<Message> MESSAGE_CODEC = new MessageCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    @Test
    void theCodecAndTheListenerRegisteredUnderAnIdAreBothFoundUnderThatId() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, 0x00)).isSameAs(PING_CODEC);
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, 0x00)).isEqualTo(PingListener.class);
    }

    @Test
    void aClassRegisteredInAnotherPhaseOrDirectionOrNowhereAtAllCarriesNoIdHere() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x07,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x09,
                        Greeting.class, PingListener.class, GREETING_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.packetId(login, PacketDirection.TO_ACCEPTOR, Greeting.class))
                .as("a class registered only in another phase")
                .isEqualTo(ProtocolTable.NOT_REGISTERED);
        assertThat(table.packetId(login, PacketDirection.TO_ACCEPTOR, Message.class))
                .as("a class registered only in the other direction of this phase")
                .isEqualTo(ProtocolTable.NOT_REGISTERED);
        assertThat(table.packetId(login, PacketDirection.TO_ACCEPTOR, LoudGreeting.class))
                .as("a subclass of a registered packet is a class this protocol never registered, "
                        + "and answering with its superclass's id would be this table choosing "
                        + "which of a packet's ancestors a peer gets to see")
                .isEqualTo(ProtocolTable.NOT_REGISTERED);
    }

    @Test
    void theIdFoundFromAPacketClassIsTheIdWhoseCodecDecodesThatClassBack() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x2A,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.packetId(login, PacketDirection.TO_ACCEPTOR, Message.class)).isEqualTo(0x2A);
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR,
                table.packetId(login, PacketDirection.TO_ACCEPTOR, Message.class)))
                .as("the two halves are frozen out of one registration, so an id answered for a "
                        + "class answers that class's own codec")
                .isSameAs(MESSAGE_CODEC);
    }

    @Test
    void oneClassRegisteredInTwoRowsCarriesTheIdOfWhicheverRowIsAsked() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x02,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x03,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());

        assertThat(table.packetId(table.phaseIndex(LOGIN), PacketDirection.TO_ACCEPTOR, Ping.class))
                .isEqualTo(0x01);
        assertThat(table.packetId(table.phaseIndex(LOGIN), PacketDirection.TO_INITIATOR, Ping.class))
                .isEqualTo(0x02);
        assertThat(table.packetId(table.phaseIndex(PLAY), PacketDirection.TO_ACCEPTOR, Ping.class))
                .isEqualTo(0x03);
    }

    @Test
    void aPhaseIndexThisTableDidNotAssignIsRefusedByTheReverseReadAsWell() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());

        assertThatThrownBy(() -> table.packetId(Integer.MIN_VALUE, PacketDirection.TO_ACCEPTOR, Ping.class))
                .as("the bounds check is the same one the forward read makes, before the row "
                        + "arithmetic that would otherwise wrap onto a real row")
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> table.packetId(0, PacketDirection.TO_ACCEPTOR, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("packetType");
        assertThatThrownBy(() -> table.packetId(0, null, Ping.class))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
    }

    @Test
    void aLookupForAnIdRegisteredInAnotherPhaseAnswersExactlyAsOneRegisteredNowhereDoes() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x03,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x01,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x63,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, 0x01))
                .as("id 1 is registered in play and sits inside login's row as a hole")
                .isNull();
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, 0x63))
                .as("id 99 is registered in play and sits past the end of login's row")
                .isNull();
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, 0x2A))
                .as("id 42 is registered nowhere at all, and answers the same as both of those")
                .isNull();
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, 0x01)).isNull();
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, 0x63)).isNull();
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, 0x2A)).isNull();
    }

    @Test
    void aMissAnswersFromTheQueriedPhaseAloneWhateverAnotherPhaseRegistered() {
        final ProtocolTable withoutTheOtherPhase = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());
        final ProtocolTable withTheOtherPhaseFull = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0x07,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .register(PLAY, PacketDirection.TO_INITIATOR, 0x07,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .build());

        final int bare = withoutTheOtherPhase.phaseIndex(LOGIN);
        final int full = withTheOtherPhaseFull.phaseIndex(LOGIN);
        final List<String> answersWithoutIt = everyAnswerFor(withoutTheOtherPhase, bare, 0, 200);
        final List<String> answersWithIt = everyAnswerFor(withTheOtherPhaseFull, full, 0, 200);

        assertThat(answersWithIt)
                .as("every answer login gives has to be a function of login's own row; a miss that "
                        + "consulted another phase would differ between these two tables, and "
                        + "differing at all is what a peer would be timing for")
                .isEqualTo(answersWithoutIt);
    }

    @Test
    void theTableAnswersNoQuestionAboutWhereElseAnIdIsRegistered() {
        final List<String> published = Arrays.stream(ProtocolTable.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> !method.isSynthetic())
                .map(Method::getName)
                .sorted()
                .toList();

        assertThat(published)
                .as("a query naming the phases that do accept an id belongs to the cold rejection "
                        + "path, not to this type; putting one here is what would make a miss for "
                        + "an id registered elsewhere cost more than a miss for one registered "
                        + "nowhere")
                .containsExactly("codec", "idsIndexed", "listener", "packetId", "phase",
                        "phaseCount", "phaseIndex", "toString");
    }

    @Test
    void anIdNoFrameCouldCarryIsAMissRatherThanAnException() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, -1)).isNull();
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, Integer.MAX_VALUE)).isNull();
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, -1)).isNull();
        assertThat(table.listener(login, PacketDirection.TO_ACCEPTOR, Integer.MAX_VALUE)).isNull();
    }

    @Test
    void oneDirectionOfAPhaseSaysNothingAboutTheOther() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.codec(login, PacketDirection.TO_INITIATOR, 0x00)).isNull();
        assertThat(table.idsIndexed(login, PacketDirection.TO_INITIATOR))
                .as("a direction nothing is registered in indexes no ids and costs nothing")
                .isZero();
    }

    @Test
    void everyPhaseIndexFromZeroToTheLastNamesADeclaredPhaseInNameOrder() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(PLAY)
                .declarePhase(LOGIN)
                .declarePhase(CHAT)
                .declareInitialPhase(PLAY)
                .declareTransition(PLAY, LOGIN)
                .declareTransition(PLAY, CHAT)
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);

        assertThat(table.phaseCount())
                .as("the indexes are dense, so the count is exactly the number of declared phases "
                        + "and the table has no unused row")
                .isEqualTo(3);
        final List<PhaseId> byIndex = new ArrayList<>();
        for (int index = 0; index < table.phaseCount(); index++) {
            byIndex.add(table.phase(index));
            assertThat(table.phaseIndex(table.phase(index))).isEqualTo(index);
        }
        assertThat(byIndex).containsExactly(CHAT, LOGIN, PLAY);
    }

    @Test
    void theSamePhaseIdentityTakesADifferentIndexInADifferentProtocol() {
        final ProtocolTable alone = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build());
        final ProtocolTable besideAnEarlierName = ProtocolTables.of(new PacketRegistry()
                .declarePhase(CHAT)
                .declarePhase(LOGIN)
                .declareInitialPhase(CHAT)
                .declareTransition(CHAT, LOGIN)
                .build());

        assertThat(alone.phaseIndex(LOGIN)).isZero();
        assertThat(besideAnEarlierName.phaseIndex(LOGIN))
                .as("the index belongs to the table rather than to the name, which is what keeps "
                        + "one protocol's numbering out of another's")
                .isEqualTo(1);
    }

    @Test
    void aPhaseThisTableDoesNotHoldIsRefusedByNameRatherThanAnsweredWithAnIndex() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build());

        assertThatThrownBy(() -> table.phaseIndex(PLAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("play")
                .hasMessageContaining("login");
    }

    @Test
    void theTableHoldsNoMapToTurnAPhaseIdentityIntoAnIndex() {
        final List<Class<?>> fieldTypes = Arrays.stream(ProtocolTable.class.getDeclaredFields())
                .filter(field -> !field.isSynthetic())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .map(Field::getType)
                .toList();

        assertThat(fieldTypes).isNotEmpty();
        assertThat(fieldTypes)
                .as("a phase is turned into an index by a scan over an array of names, and a packet "
                        + "class into an id by a value attached to that class - neither by hashing "
                        + "an identity into a structure the lookup path would then have to promise "
                        + "never to read")
                .allSatisfy(type -> {
                    assertThat(Map.class.isAssignableFrom(type)).isFalse();
                    assertThat(Collection.class.isAssignableFrom(type)).isFalse();
                    assertThat(type.isArray() || type == ClassValue.class)
                            .as(type + " must be an array, or the ClassValue the other direction "
                                    + "of a registration is held in")
                            .isTrue();
                });
    }

    @Test
    void everyFieldOfTheTableIsPrivateAndFinalSoItIsWrittenOnceAndPublishedSafely() {
        assertThat(ProtocolTable.class.getDeclaredFields())
                .isNotEmpty()
                .allSatisfy(field -> {
                    assertThat(Modifier.isFinal(field.getModifiers()))
                            .as(field + " must be final")
                            .isTrue();
                    assertThat(Modifier.isPrivate(field.getModifiers()) || Modifier.isStatic(field.getModifiers()))
                            .as(field + " must be private unless it is a constant")
                            .isTrue();
                });
    }

    @Test
    void noPublishedMethodHandsOutSomethingTheCallerCouldWriteThrough() {
        final List<Method> published = new ArrayList<>();
        published.addAll(Arrays.asList(ProtocolTable.class.getMethods()));
        published.addAll(Arrays.asList(ProtocolTables.class.getMethods()));

        assertThat(published)
                .filteredOn(method -> method.getDeclaringClass() != Object.class)
                .isNotEmpty()
                .allSatisfy(method -> {
                    assertThat(method.getReturnType().isArray())
                            .as(method + " must not hand back a backing array")
                            .isFalse();
                    assertThat(Collection.class.isAssignableFrom(method.getReturnType())
                            || Map.class.isAssignableFrom(method.getReturnType()))
                            .as(method + " must not hand back a collection either")
                            .isFalse();
                });
    }

    @Test
    void registeringMorePacketsAfterATableWasFrozenDoesNotChangeThatTable() {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC);
        final ProtocolTable frozen = ProtocolTables.of(registry.build());
        final int login = frozen.phaseIndex(LOGIN);

        registry.register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x01,
                Message.class, MessageListener.class, MESSAGE_CODEC);
        final ProtocolTable later = ProtocolTables.of(registry.build());

        assertThat(frozen.idsIndexed(login, PacketDirection.TO_ACCEPTOR)).isEqualTo(1);
        assertThat(frozen.codec(login, PacketDirection.TO_ACCEPTOR, 0x01)).isNull();
        assertThat(later.codec(later.phaseIndex(LOGIN), PacketDirection.TO_ACCEPTOR, 0x01))
                .isSameAs(MESSAGE_CODEC);
    }

    @Test
    void aRowIsAsLongAsItsHighestIdSoASparseDefinitionPaysForEveryRowBelowIt() {
        // One class per id: a row is allowed to be sparse, but one class carrying two of its ids is
        // AC1013 and the definition would not build at all.
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 9,
                        Greeting.class, PingListener.class, GREETING_CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 2000,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.idsIndexed(login, PacketDirection.TO_ACCEPTOR))
                .as("three packets numbered 0, 9 and 2000 reserve two thousand and one slots, "
                        + "which is the cost this type documents rather than refuses")
                .isEqualTo(2001);
        assertThat(table).hasToString("ProtocolTable[1 phases, 3 registrations, 2001 id slots]");
    }

    @Test
    void aTableForAProtocolThatRegistersNothingIndexesNothing() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.idsIndexed(login, PacketDirection.TO_ACCEPTOR)).isZero();
        assertThat(table.idsIndexed(login, PacketDirection.TO_INITIATOR)).isZero();
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, 0)).isNull();
        assertThat(table).hasToString("ProtocolTable[1 phases, 0 registrations, 0 id slots]");
    }

    @Test
    void aTableOverNoPhaseAtAllHasNoRows() {
        // Built here rather than frozen out of a definition: a protocol declares the phase a
        // connection starts in, so a definition that declares no phase at all no longer builds and
        // ProtocolTables.of can never be handed one. What a table with no rows answers is still
        // this class's own contract.
        final ProtocolTable table =
                new ProtocolTable(new PhaseId[0], codecRows(0), listenerRows(0), noPacketIds());

        assertThat(table.phaseCount()).isZero();
        assertThat(table).hasToString("ProtocolTable[0 phases, 0 registrations, 0 id slots]");
        assertThatThrownBy(() -> table.codec(0, PacketDirection.TO_ACCEPTOR, 0))
                .as("a table with no rows addresses nothing, so even index zero is out of bounds")
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> table.phaseIndex(LOGIN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login");
    }

    @Test
    void aNullDirectionIsRefusedByNameByEveryMethodThatTakesOne() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build());
        final int login = table.phaseIndex(LOGIN);

        assertThatThrownBy(() -> table.codec(login, null, 0x00))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
        assertThatThrownBy(() -> table.listener(login, null, 0x00))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
        assertThatThrownBy(() -> table.idsIndexed(login, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
    }

    @Test
    void aNullPhaseIsRefusedByNameRatherThanScannedFor() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .build());

        assertThatThrownBy(() -> table.phaseIndex(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void aNullProtocolIsARejectedArgumentRatherThanADiagnostic() {
        assertThatThrownBy(() -> ProtocolTables.of(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("protocol");
    }

    @Test
    void theLargestDefinitionTheRegistryAcceptsIsActuallyAllocatedAndAnsweredFrom() {
        final ProtocolTable table = ProtocolTables.of(atTheBudget().build());
        final int login = table.phaseIndex(LOGIN);

        assertThat(table.idsIndexed(login, PacketDirection.TO_ACCEPTOR))
                .as("one packet at the largest id a plain VarInt carries reserves the whole "
                        + "budget on its own, and this side of the module wall is where those "
                        + "slots are actually allocated rather than merely counted")
                .isEqualTo(BUDGETED_ID_SLOTS);
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, BUDGETED_ID_SLOTS - 1))
                .isSameAs(MESSAGE_CODEC);
        assertThat(table.codec(login, PacketDirection.TO_ACCEPTOR, BUDGETED_ID_SLOTS))
                .as("one past the last slot is a miss, as any other unregistered id is")
                .isNull();
        assertThat(table).hasToString(
                "ProtocolTable[1 phases, 1 registrations, " + BUDGETED_ID_SLOTS + " id slots]");
    }

    @Test
    void aDefinitionOneSlotPastTheBudgetNeverReachesTheTableAtAll() {
        final PacketRegistry registry = atTheBudget()
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC);

        assertThatThrownBy(registry::build)
                .as("the second row costs one slot and there is none left, so the definition is "
                        + "refused where the line that wrote it can be named rather than "
                        + "discovered as an OutOfMemoryError while the table is allocated")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC1011");
    }

    private static PacketRegistry atTheBudget() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, BUDGETED_ID_SLOTS - 1,
                        Message.class, MessageListener.class, MESSAGE_CODEC);
    }

    @Test
    void twoTablesBuiltFromOneProtocolAreTwoTablesRatherThanOneCachedOne() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build();

        assertThat(ProtocolTables.of(protocol))
                .as("a cache here would be state on a factory the safe-publication tests only "
                        + "ever look for on the table")
                .isNotSameAs(ProtocolTables.of(protocol));
    }

    @Test
    void theFactoryHoldsNothingBetweenTwoTablesItBuilds() {
        assertThat(ProtocolTables.class.getDeclaredFields())
                .isNotEmpty()
                .allSatisfy(field -> {
                    assertThat(Modifier.isStatic(field.getModifiers()) && Modifier.isFinal(field.getModifiers()))
                            .as(field + " must be a constant")
                            .isTrue();
                    assertThat(Map.class.isAssignableFrom(field.getType())
                            || Collection.class.isAssignableFrom(field.getType()))
                            .as(field + " must not be a collection; final says nothing about what "
                                    + "can be put into one")
                            .isFalse();
                    if (field.getType().isArray()) {
                        field.setAccessible(true);
                        assertThat(Array.getLength(field.get(null)))
                                .as(field + " must be empty; a final array with room in it is "
                                        + "mutable static state")
                                .isZero();
                    }
                });
    }

    @Test
    void aTableWhoseRowsDoNotAgreeIsRefusedWhereItIsBuiltRatherThanWhereItIsRead() {
        final PhaseId[] phases = {LOGIN};
        final Codec<? extends Packet<?>>[][] codecs = codecRows(2);
        final Class<? extends PacketListener>[][] listeners = listenerRows(1);

        assertThatThrownBy(() -> new ProtocolTable(phases, codecs, listeners, noPacketIds()))
                .as("a codec row without the listener row beside it would answer a codec and a "
                        + "null listener, which is a NullPointerException one layer out")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2")
                .hasMessageContaining("1");
        assertThatThrownBy(() -> new ProtocolTable(phases, codecRows(1), listenerRows(1), noPacketIds()))
                .as("one phase needs one row per direction, so a single row is a table that "
                        + "cannot address TO_INITIATOR at all")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1 phase");
    }

    // The row-shape checks under test run before anything reads this, so what it answers never
    // matters to them; a table that never gets that far needs a reverse half all the same.
    private static ClassValue<int[]> noPacketIds() {
        return new ClassValue<>() {
            @Override
            protected int[] computeValue(final Class<?> type) {
                return new int[0];
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static Codec<? extends Packet<?>>[][] codecRows(final int rows) {
        final Codec<? extends Packet<?>>[][] built = (Codec<? extends Packet<?>>[][]) new Codec<?>[rows][];
        Arrays.setAll(built, row -> (Codec<? extends Packet<?>>[]) new Codec<?>[0]);
        return built;
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends PacketListener>[][] listenerRows(final int rows) {
        final Class<? extends PacketListener>[][] built =
                (Class<? extends PacketListener>[][]) new Class<?>[rows][];
        Arrays.setAll(built, row -> (Class<? extends PacketListener>[]) new Class<?>[0]);
        return built;
    }

    @Test
    void anIndexBelowZeroDoesNotWrapOntoAnotherPhasesRow() {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 5,
                        Ping.class, PingListener.class, PING_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 9,
                        Message.class, MessageListener.class, MESSAGE_CODEC)
                .build());

        assertThatThrownBy(() -> table.codec(Integer.MIN_VALUE, PacketDirection.TO_ACCEPTOR, 5))
                .as("Integer.MIN_VALUE doubled is zero, so a multiplication that is not bounds "
                        + "checked first would hand this caller login's own row")
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("-2147483648");
        assertThatThrownBy(() -> table.codec(Integer.MIN_VALUE + 1, PacketDirection.TO_ACCEPTOR, 9))
                .as("and the index above it wraps onto play's")
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("-2147483647");
        assertThatThrownBy(() -> table.listener(Integer.MIN_VALUE, PacketDirection.TO_ACCEPTOR, 5))
                .isInstanceOf(IndexOutOfBoundsException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 2, Integer.MIN_VALUE, Integer.MAX_VALUE})
    void everyMethodTakingAPhaseIndexRefusesOneThisTableNeverAssigned(final int phaseIndex) {
        final ProtocolTable table = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());

        assertThat(table.phaseCount())
                .as("2 is one past the last index this table assigned, so the four values under "
                        + "test are exactly -1, phaseCount(), MIN_VALUE and MAX_VALUE")
                .isEqualTo(2);
        assertThatThrownBy(() -> table.phase(phaseIndex))
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> table.idsIndexed(phaseIndex, PacketDirection.TO_ACCEPTOR))
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> table.codec(phaseIndex, PacketDirection.TO_ACCEPTOR, 0x00))
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> table.listener(phaseIndex, PacketDirection.TO_INITIATOR, 0x00))
                .isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    void anIndexAssignedByOneProtocolIsRefusedByAnotherProtocolsTableRatherThanAnswered() {
        final ProtocolTable three = ProtocolTables.of(new PacketRegistry()
                .declarePhase(CHAT)
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(CHAT)
                .declareTransition(CHAT, LOGIN)
                .declareTransition(CHAT, PLAY)
                .build());
        final ProtocolTable one = ProtocolTables.of(new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0x00,
                        Ping.class, PingListener.class, PING_CODEC)
                .build());
        final int play = three.phaseIndex(PLAY);

        assertThatThrownBy(() -> one.codec(play, PacketDirection.TO_ACCEPTOR, 0x00))
                .as("an index is only meaningful inside the table that assigned it, and the "
                        + "refusal has to name the index the caller passed and the number of "
                        + "phases this table has, rather than a row number computed out of them "
                        + "that the caller never saw")
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("Index 2")
                .hasMessageContaining("length 1");
        assertThatThrownBy(() -> one.listener(play, PacketDirection.TO_ACCEPTOR, 0x00))
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("Index 2");
        assertThatThrownBy(() -> one.idsIndexed(play, PacketDirection.TO_ACCEPTOR))
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("Index 2");
    }

    private static List<String> everyAnswerFor(final ProtocolTable table,
                                               final int phaseIndex,
                                               final int firstId,
                                               final int lastId) {
        final List<String> answers = new ArrayList<>();
        for (final PacketDirection direction : PacketDirection.values()) {
            answers.add(direction + " indexes " + table.idsIndexed(phaseIndex, direction));
            for (int packetId = firstId; packetId <= lastId; packetId++) {
                answers.add(direction + " " + packetId + " -> "
                        + table.codec(phaseIndex, direction, packetId) + " / "
                        + table.listener(phaseIndex, direction, packetId));
            }
        }
        return answers;
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    interface MessageListener extends PacketListener {

        void onMessage(Message packet);
    }

    record Ping() implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // A ping carries nothing; this fixture exists to be registered, never to be encoded.
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record Message() implements Packet<MessageListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // As above: the table indexes packets, it does not read them.
        }

        @Override
        public void handle(final @NotNull MessageListener listener) {
            listener.onMessage(this);
        }
    }

    // Not a record, because the subclass below is the point of it: a record cannot be extended, and
    // whether a subclass of a registered packet carries its superclass's id is a real question.
    static class Greeting implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            // As above: the table indexes packets, it does not read them.
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(new Ping());
        }
    }

    static final class LoudGreeting extends Greeting {
    }

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            // Nothing to write, and nothing here ever calls this.
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting();
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            // Nothing to write, and nothing here ever calls this.
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping();
        }
    }

    record MessageCodec() implements Codec<Message> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Message value) {
            // Nothing to write, and nothing here ever calls this.
        }

        @Override
        public @NotNull Message decode(final @NotNull PacketBuffer buffer) {
            return new Message();
        }
    }
}
