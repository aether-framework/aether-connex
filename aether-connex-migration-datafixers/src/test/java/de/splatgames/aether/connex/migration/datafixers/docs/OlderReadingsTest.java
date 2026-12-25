package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.MigrationDirectionRefusedException;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.connex.migration.PacketTree.NamedField;
import de.splatgames.aether.connex.migration.datafixers.DatafixersMigrator;
import de.splatgames.aether.datafixers.api.DataVersion;
import de.splatgames.aether.datafixers.api.TypeReference;
import de.splatgames.aether.datafixers.api.dynamic.Dynamic;
import de.splatgames.aether.datafixers.api.exception.FixException;
import de.splatgames.aether.datafixers.api.fix.DataFix;
import de.splatgames.aether.datafixers.api.fix.DataFixerContext;
import de.splatgames.aether.datafixers.core.fix.DataFixerBuilder;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OlderReadingsTest {

    private static final PhaseId REPORTING_1 = PhaseId.of("reporting-1");
    private static final PacketTree TREE = new PacketTree.Fields(List.of(
            new NamedField("number", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 1)),
            new NamedField("tenths", new PacketTree.Int32(PacketTree.WireForm.VAR_INT_ZIG_ZAG, -125))));

    // @start region="migrate-datafixers-test"
    @Test
    void aReadingOfVersion1GetsItsSensor() {
        // number 1, then -125 tenths of a degree, as version 1 wrote them
        byte[] version1 = HexFormat.of().parseHex("01f901");
        PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(version1));

        assertThat(OlderReadings.VERSION_1.decode(in))
                .isEqualTo(new Reading(1, -125, "main"));
        assertThat(in.readableBytes()).isZero();
    }
    // @end

    @Test
    void theCodecCanBeRegistered() {
        PacketRegistry registry = new PacketRegistry()
                .declarePhase(REPORTING_1)
                .declareInitialPhase(REPORTING_1);
        // @start region="migrate-datafixers-register"
        registry.register(REPORTING_1, PacketDirection.TO_ACCEPTOR, 1,
                Reading.class, ReadingListener.class,
                OlderReadings.VERSION_1);
        // @end
        assertThat(registry.build().phases()).containsExactly(REPORTING_1);
    }

    @Test
    void theWayBackIsRefused() {
        assertThat(OlderReadings.MIGRATOR.supports(MigrationDirection.BACKWARD)).isFalse();
        assertThatThrownBy(() -> OlderReadings.MIGRATOR.migrate(TREE, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class);
    }

    @Test
    void aNumberOrTextWithoutItsFormIsRefused() {
        assertThatThrownBy(() -> migrated(reading -> reading.set("battery", reading.createInt(80))))
                .isInstanceOf(FixException.class)
                .hasMessageContaining("The tree form has no node for an int built without its wire form");
        assertThatThrownBy(() -> migrated(reading -> reading.set("sensor", reading.createString("main"))))
                .isInstanceOf(FixException.class)
                .hasMessageContaining("The tree form has no node for a string built without its maximum");
        assertThat(migrated(reading -> reading.set("indoors", reading.createBoolean(true)))).isNotNull();
    }

    @Test
    void aNumberAndATextWithTheirFormAreAccepted() {
        assertThat(migrated(reading -> reading
                .set("battery", new Dynamic<>(reading.ops(),
                        new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 60)))
                .set("sensor", new Dynamic<>(reading.ops(), new PacketTree.Text("main", 32))))).isNotNull();
    }

    @Test
    void aListIsRefused() {
        assertThatThrownBy(() -> migrated(reading ->
                reading.set("all", new Dynamic<>(reading.ops(), reading.ops().emptyList()))))
                .isInstanceOf(FixException.class)
                .hasMessageContaining("This tree has no list node.");
    }

    @Test
    void aFieldBehindTheNewOneIsTakenOutAndPutBack() {
        final PacketTree result = migrated(FieldOrder::sensorBeforeTenths);
        assertThat(((PacketTree.Fields) result).fields()).extracting(NamedField::name)
                .containsExactly("number", "sensor", "tenths");
    }

    @Test
    void withoutAFixForTheTypeTheTreeStaysAsItIs() {
        final DatafixersMigrator migrator = new DatafixersMigrator(
                new DataFixerBuilder(new DataVersion(2)).build(), new TypeReference("reading"),
                new DataVersion(1), new DataVersion(2));
        assertThat(migrator.migrate(TREE, MigrationDirection.FORWARD)).isEqualTo(TREE);
    }

    private static PacketTree migrated(final UnaryOperator<Dynamic<PacketTree>> change) {
        final DataFix<PacketTree> fix = new DataFix<>() {
            @Override
            public String name() {
                return "sample";
            }

            @Override
            public DataVersion fromVersion() {
                return new DataVersion(1);
            }

            @Override
            public DataVersion toVersion() {
                return new DataVersion(2);
            }

            @Override
            public Dynamic<PacketTree> apply(final TypeReference type, final Dynamic<PacketTree> input,
                                             final DataFixerContext context) {
                return change.apply(input);
            }
        };
        final TypeReference type = new TypeReference("reading");
        return new DatafixersMigrator(new DataFixerBuilder(new DataVersion(2)).addFix(type, fix).build(), type,
                new DataVersion(1), new DataVersion(2)).migrate(TREE, MigrationDirection.FORWARD);
    }
}
