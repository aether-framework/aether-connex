package de.splatgames.aether.connex.migration.datafixers;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.MigrationDirectionRefusedException;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.datafixers.api.DataVersion;
import de.splatgames.aether.datafixers.api.TypeReference;
import de.splatgames.aether.datafixers.api.dynamic.Dynamic;
import de.splatgames.aether.datafixers.api.exception.DataFixerException;
import de.splatgames.aether.datafixers.api.fix.DataFix;
import de.splatgames.aether.datafixers.api.fix.DataFixer;
import de.splatgames.aether.datafixers.api.fix.DataFixerContext;
import de.splatgames.aether.datafixers.api.result.DataResult;
import de.splatgames.aether.datafixers.core.fix.DataFixerBuilder;
import de.splatgames.aether.datafixers.core.fix.noop.NoOpDataFixerContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatafixersMigratorTest {

    private static final TypeReference STATUS = new TypeReference("player_status");

    private static final DataVersion VERSION_ONE = new DataVersion(1);

    private static final DataVersion VERSION_TWO = new DataVersion(2);

    private static final int NAME_MAX_BYTES = 96;

    private static final PacketTree AS_VERSION_ONE_WROTE_IT = new PacketTree.Fields(List.of(
            new PacketTree.NamedField("name", new PacketTree.Text("Rowan", NAME_MAX_BYTES)),
            new PacketTree.NamedField("entityId", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 4242)),
            new PacketTree.NamedField("legacyHealth", new PacketTree.Int16((short) 20))));

    private static final PacketTree AS_VERSION_TWO_READS_IT = new PacketTree.Fields(List.of(
            new PacketTree.NamedField("name", new PacketTree.Text("Rowan", NAME_MAX_BYTES)),
            new PacketTree.NamedField("entity", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 4242))));

    @Test
    void forwardMigrationAcrossTwoVersionsProducesThePacketTheNewerVersionReads() {
        final DatafixersMigrator migrator = migratorRunning(renamesEntityIdAndDropsLegacyHealth());

        final PacketTree migrated = migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(migrated).isEqualTo(AS_VERSION_TWO_READS_IT);
    }

    @Test
    void aRenamedFieldKeepsTheWireFormAndTheMaximumItWasReadUnder() {
        final DatafixersMigrator migrator = migratorRunning(renamesEntityIdAndDropsLegacyHealth());

        final PacketTree migrated = migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(((PacketTree.Int32) fieldOf(migrated, "entity")).form())
                .as("a migration that only moves a leaf must not decide again how that leaf is spelled")
                .isEqualTo(PacketTree.WireForm.VAR_INT);
        assertThat(((PacketTree.Text) fieldOf(migrated, "name")).maxBytes())
                .as("the maximum bounds what reading the field back allocates and is not a "
                        + "migration's to widen")
                .isEqualTo(NAME_MAX_BYTES);
    }

    @Test
    void theReverseDirectionIsRefusedWithAMessageNamingTheVersionPair() {
        final DatafixersMigrator migrator = migratorRunning(renamesEntityIdAndDropsLegacyHealth());

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class)
                .hasMessageContaining("version 1 to version 2")
                .hasMessageContaining("player_status")
                .hasMessageContaining("BACKWARD");
    }

    @Test
    void theReverseDirectionIsDeclinedOutrightRatherThanFailedInsideTheMigration() {
        final AtomicInteger fixesRun = new AtomicInteger();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("counts", VERSION_ONE, VERSION_TWO,
                input -> {
                    fixesRun.incrementAndGet();
                    return input;
                }));

        assertThat(migrator.supports(MigrationDirection.BACKWARD)).isFalse();
        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class);

        assertThat(fixesRun)
                .as("a direction declined up front must not reach the library at all, which is where "
                        + "a refusal disguised as a failed migration would come from")
                .hasValue(0);
    }

    @Test
    void aVersionPairThatDoesNotRunForwardIsRefusedWhereTheMigratorIsBuilt() {
        final DataFixer fixer = fixerRunning();

        assertThatThrownBy(() -> new DatafixersMigrator(fixer, STATUS, VERSION_TWO, VERSION_ONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 to 1");
        assertThatThrownBy(() -> new DatafixersMigrator(fixer, STATUS, VERSION_TWO, VERSION_TWO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 to 2");
    }

    @Test
    void aTargetVersionAboveTheFixersOwnCurrentVersionIsRefusedWhereTheMigratorIsBuilt() {
        final DataFixer fixer = fixerRunning();

        assertThatThrownBy(() -> new DatafixersMigrator(fixer, STATUS, VERSION_ONE, new DataVersion(9)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("above the version 2");
    }

    @Test
    void aFixNestingTheTreePastItsDepthCeilingRaisesTheViolationRatherThanTheLibrarysWrapper() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("wraps", VERSION_ONE, VERSION_TWO,
                input -> input.set("wrapped", input)));

        assertThatThrownBy(() -> migrator.migrate(deepestGroupAllowed(), MigrationDirection.FORWARD))
                .as("a caller tells a peer's misbehavior from a broken fix by type, so the violation "
                        + "must not arrive wearing the library's own exception")
                .isInstanceOf(ProtocolViolationException.class)
                .isNotInstanceOf(DataFixerException.class)
                .hasMessageContaining("AC6000");
    }

    @Test
    void synthesisingAnIntWithoutItsWireFormIsRefusedWhereTheFixAsksForIt() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("added", input.createInt(7))));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("without its wire form")
                .hasMessageContaining("PacketTree.Int32");
    }

    @Test
    void synthesisingAStringWithoutItsMaximumIsRefusedWhereTheFixAsksForIt() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("added", input.createString("value"))));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("without its maximum")
                .hasMessageContaining("PacketTree.Text");
    }

    @Test
    void aBooleanIsSynthesisedBecauseItsJavaTypeAlreadySettlesHowItIsWritten() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("migrated", input.createBoolean(true))));

        final PacketTree migrated = migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(fieldOf(migrated, "migrated")).isEqualTo(new PacketTree.Bool(true));
    }

    @Test
    void noNodeIsAListAndEveryListReadReportsTheShapeTheTreeDoesNotHave() {
        final AtomicBoolean sawAList = new AtomicBoolean(true);
        final AtomicBoolean listReadFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    sawAList.set(input.isList());
                    listReadFailed.set(input.asListStream().isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(sawAList)
                .as("a group whose children happen to be numbered is still a group, and answering "
                        + "otherwise would invent a convention the tree form does not have")
                .isFalse();
        assertThat(listReadFailed).isTrue();
    }

    @Test
    void aFieldNameIsNotAValueSoReadingTheGroupAsEntriesReportsItRatherThanInventingAKeyNode() {
        final AtomicBoolean entryReadFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    entryReadFailed.set(input.asMapStream().isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(entryReadFailed).isTrue();
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aCyclicCauseChainInWhatAFixThrowsDoesNotHangMigrateInsteadOfHonestlyFailing() {
        final RuntimeException first = new RuntimeException("first");
        final RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("throws", VERSION_ONE, VERSION_TWO,
                input -> {
                    throw first;
                }));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .as("two exceptions holding each other as cause is legal, and walking the chain "
                        + "looking for a violation must still terminate rather than spin forever")
                .isInstanceOf(DataFixerException.class);
    }

    @Test
    void synthesisingALongWithoutItsWireFormIsRefusedWhereTheFixAsksForIt() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("added", input.createLong(7L))));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("without its wire form")
                .hasMessageContaining("PacketTree.Int64");
    }

    @Test
    void synthesisingANumberWithoutNamingWhichLeafItCameFromIsRefusedWhereTheFixAsksForIt() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> {
                    input.ops().createNumeric(7);
                    return input;
                }));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("without its wire form");
    }

    @Test
    void convertingFromAnotherValueModelIsRefusedBecauseNoOtherModelCarriesTheWireForm() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> {
                    input.convert(input.ops());
                    return input;
                }));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("converted from another value model");
    }

    @Test
    void anEmptyListIsRefusedBecauseTheTreeHasNoListNode() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> {
                    input.emptyList();
                    return input;
                }));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("no list node");
    }

    @Test
    void anAbsentValueIsRefusedBecauseAFieldIsEitherInItsGroupOrItIsNot() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> {
                    input.empty();
                    return input;
                }));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("an absent value");
    }

    @Test
    void createListIsRefusedTheSameWayEmptyListIs() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.createList(Stream.of(input))));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("no list node");
    }

    @Test
    void mergeToListReportsTheMissingListShapeAsAnErrorRatherThanThrowing() {
        final AtomicBoolean mergeFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    final DataResult<PacketTree> merged = input.ops().mergeToList(input.value(), input.value());
                    mergeFailed.set(merged.isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(mergeFailed).isTrue();
    }

    @Test
    void mergeToMapWithAKeyNodeReportsThatAFieldNameIsNotAValueRatherThanThrowing() {
        final AtomicBoolean mergeFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    final DataResult<PacketTree> merged =
                            input.ops().mergeToMap(input.value(), input.value(), input.value());
                    mergeFailed.set(merged.isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(mergeFailed).isTrue();
    }

    @Test
    void mergeToMapOfTwoGroupsUnionsTheirFields() {
        final PacketTree target = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("a", new PacketTree.Bool(true))));
        final PacketTree source = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("b", new PacketTree.Bool(false))));
        final AtomicBoolean mergedNamesSeen = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("merges", VERSION_ONE, VERSION_TWO,
                input -> {
                    final DataResult<PacketTree> merged = input.ops().mergeToMap(target, source);
                    mergedNamesSeen.set(merged.result().orElseThrow() instanceof PacketTree.Fields fields
                            && fields.fields().size() == 2);
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(mergedNamesSeen).isTrue();
    }

    @Test
    void mergeToMapReportsAnErrorWhenEitherSideIsNotAGroup() {
        final PacketTree leaf = new PacketTree.Bool(true);
        final PacketTree group = new PacketTree.Fields(List.of());
        final AtomicBoolean targetNotAGroupFailed = new AtomicBoolean();
        final AtomicBoolean sourceNotAGroupFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    targetNotAGroupFailed.set(input.ops().mergeToMap(leaf, group).isError());
                    sourceNotAGroupFailed.set(input.ops().mergeToMap(group, leaf).isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(targetNotAGroupFailed).isTrue();
        assertThat(sourceNotAGroupFailed).isTrue();
    }

    @Test
    void mergingTwoGroupsAtTheDepthCeilingStaysWithinItBecauseAMergeOnlyUnionsDirectFields() {
        final PacketTree deep = deepestGroupAllowed();
        final PacketTree otherDeep = deepestGroupAllowedNamed("otherNested");
        final AtomicInteger mergedDepth = new AtomicInteger();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("merges", VERSION_ONE, VERSION_TWO,
                input -> {
                    final DataResult<PacketTree> merged = input.ops().mergeToMap(deep, otherDeep);
                    mergedDepth.set(merged.result().orElseThrow().depth());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(mergedDepth)
                .as("mergeToMap(map, other) unions map's and other's own direct fields rather than "
                        + "nesting one group inside the other the way set(String, Dynamic) does, and a "
                        + "valid group's own direct fields are always shallow enough that their union "
                        + "never exceeds the ceiling either input already respected")
                .hasValue(PacketTree.MAX_TREE_DEPTH);
    }

    @Test
    void createByteCreateFloatAndCreateDoubleAreSynthesisedBecauseTheirJavaTypeSettlesTheWireForm() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("aByte", input.createByte((byte) 3))
                        .set("aFloat", input.createFloat(1.5f))
                        .set("aDouble", input.createDouble(2.5))));

        final PacketTree migrated = migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(fieldOf(migrated, "aByte")).isEqualTo(new PacketTree.Int8((byte) 3));
        assertThat(fieldOf(migrated, "aFloat")).isEqualTo(new PacketTree.Float32(1.5f));
        assertThat(fieldOf(migrated, "aDouble")).isEqualTo(new PacketTree.Float64(2.5));
    }

    @Test
    void hasAnswersWhetherAGroupHoldsTheNamedFieldWithoutReadingItsValue() {
        final AtomicBoolean hasExisting = new AtomicBoolean();
        final AtomicBoolean hasMissing = new AtomicBoolean(true);
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    hasExisting.set(input.has("entityId"));
                    hasMissing.set(input.has("doesNotExist"));
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(hasExisting).isTrue();
        assertThat(hasMissing).isFalse();
    }

    @Test
    void readingALeafAsTheWrongShapeReportsAnErrorNamingWhatItActuallyIs() {
        final AtomicBoolean stringReadOnAnIntFailed = new AtomicBoolean();
        final AtomicBoolean numberReadOnABooleanFailed = new AtomicBoolean();
        final AtomicBoolean booleanReadOnAStringFailed = new AtomicBoolean();
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("reads", VERSION_ONE, VERSION_TWO,
                input -> {
                    stringReadOnAnIntFailed.set(input.get("entityId").asString().isError());
                    numberReadOnABooleanFailed.set(input.set("aBool", input.createBoolean(true))
                            .get("aBool").asNumber().isError());
                    booleanReadOnAStringFailed.set(input.get("name").asBoolean().isError());
                    return input;
                }));

        migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(stringReadOnAnIntFailed).isTrue();
        assertThat(numberReadOnABooleanFailed).isTrue();
        assertThat(booleanReadOnAStringFailed).isTrue();
    }

    @Test
    void settingAFieldWithABlankNameIsRefusedWithWhatToBuildInsteadRatherThanABareIllegalArgumentException() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("adds", VERSION_ONE, VERSION_TWO,
                input -> input.set("   ", input.createBoolean(true))));

        assertThatThrownBy(() -> migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .as("every other inexpressible shape in this dialect is refused with an "
                        + "UnsupportedOperationException naming what to build instead, and a blank "
                        + "field name must not be the one exception that leaks NamedField's own "
                        + "bare IllegalArgumentException")
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("blank name");
    }

    @Test
    void aBytesFieldsMaximumSurvivesARenameARemoveAndASet() {
        final int maxLength = 32;
        final PacketTree.Bytes moved = new PacketTree.Bytes(new byte[] {1, 2, 3}, maxLength);
        final PacketTree.Bytes replacedInPlace = new PacketTree.Bytes(new byte[] {9}, maxLength);
        final PacketTree.Bytes dropped = new PacketTree.Bytes(new byte[] {7, 7}, maxLength);
        final PacketTree source = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("signature", moved),
                new PacketTree.NamedField("thumbnail", replacedInPlace),
                new PacketTree.NamedField("scratch", dropped)));

        final DatafixersMigrator migrator = migratorRunning(new TreeFix("bytes", VERSION_ONE, VERSION_TWO,
                input -> input.remove("scratch")
                        .set("signatureRenamed", input.get("signature"))
                        .remove("signature")
                        .set("thumbnail", input.get("thumbnail"))));

        final PacketTree migrated = migrator.migrate(source, MigrationDirection.FORWARD);

        assertThat(namesOf(migrated)).containsExactly("thumbnail", "signatureRenamed");
        assertThat(((PacketTree.Bytes) fieldOf(migrated, "signatureRenamed")).maxLength())
                .as("a rename must not decide a new maximum for a bytes leaf it only moved")
                .isEqualTo(maxLength);
        assertThat(((PacketTree.Bytes) fieldOf(migrated, "signatureRenamed")).value())
                .isEqualTo(new byte[] {1, 2, 3});
        assertThat(((PacketTree.Bytes) fieldOf(migrated, "thumbnail")).maxLength())
                .as("setting a field back onto itself is still a set, and must not decide a new "
                        + "maximum for it either")
                .isEqualTo(maxLength);
    }

    @Test
    void settingAFieldTheGroupAlreadyHoldsReplacesItWhereItStandsBecauseOrderIsWhatReachesTheWire() {
        final DatafixersMigrator migrator = migratorRunning(new TreeFix("replaces", VERSION_ONE, VERSION_TWO,
                input -> input.set("entityId", input.createShort((short) 7))));

        final PacketTree migrated = migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD);

        assertThat(namesOf(migrated)).containsExactly("name", "entityId", "legacyHealth");
        assertThat(fieldOf(migrated, "entityId")).isEqualTo(new PacketTree.Int16((short) 7));
    }

    @Test
    void aPacketNoRegisteredFixTouchesComesBackAsItWent() {
        final DatafixersMigrator migrator = migratorRunning();

        assertThat(migrator.migrate(AS_VERSION_ONE_WROTE_IT, MigrationDirection.FORWARD))
                .isEqualTo(AS_VERSION_ONE_WROTE_IT);
    }

    private static PacketTree deepestGroupAllowed() {
        return deepestGroupAllowedNamed("nested");
    }

    private static PacketTree deepestGroupAllowedNamed(final String childName) {
        PacketTree deep = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("leaf", new PacketTree.Bool(true))));
        for (int level = 1; level < PacketTree.MAX_TREE_DEPTH; level++) {
            deep = new PacketTree.Fields(List.of(new PacketTree.NamedField(childName, deep)));
        }
        assertThat(deep.depth()).isEqualTo(PacketTree.MAX_TREE_DEPTH);
        return deep;
    }

    private static PacketTree fieldOf(final PacketTree tree, final String name) {
        for (final PacketTree.NamedField field : ((PacketTree.Fields) tree).fields()) {
            if (field.name().equals(name)) {
                return field.value();
            }
        }
        throw new AssertionError("The migrated packet holds no field named '" + name + "'.");
    }

    private static List<String> namesOf(final PacketTree tree) {
        final List<String> names = new ArrayList<>();
        for (final PacketTree.NamedField field : ((PacketTree.Fields) tree).fields()) {
            names.add(field.name());
        }
        return names;
    }

    private static TreeFix renamesEntityIdAndDropsLegacyHealth() {
        return new TreeFix("renames entityId and drops legacyHealth", VERSION_ONE, VERSION_TWO,
                input -> input.remove("entityId")
                        .remove("legacyHealth")
                        .set("entity", input.get("entityId")));
    }

    private static DatafixersMigrator migratorRunning(final TreeFix... fixes) {
        return new DatafixersMigrator(fixerRunning(fixes), STATUS, VERSION_ONE, VERSION_TWO);
    }

    private static DataFixer fixerRunning(final TreeFix... fixes) {
        final DataFixerBuilder builder = new DataFixerBuilder(VERSION_TWO)
                .withDefaultContext(NoOpDataFixerContext.INSTANCE);
        for (final TreeFix fix : fixes) {
            builder.addFix(STATUS, fix);
        }
        return builder.build();
    }

    private record TreeFix(@NotNull String name,
                           @NotNull DataVersion fromVersion,
                           @NotNull DataVersion toVersion,
                           @NotNull UnaryOperator<Dynamic<PacketTree>> body) implements DataFix<PacketTree> {

        @Override
        public @NotNull Dynamic<PacketTree> apply(final @NotNull TypeReference type,
                                                  final @NotNull Dynamic<PacketTree> input,
                                                  final @NotNull DataFixerContext context) {
            return this.body.apply(input);
        }
    }
}
