package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class DailySummaryTest {

    @Test
    void aSummaryIsTheseBytes() throws Exception {
        final Map<Sensor, Integer> batteries = new LinkedHashMap<>();
        batteries.put(Sensor.AIR, 80);
        batteries.put(Sensor.WIND, 55);
        assertThat(hex(new DailySummary(List.of(new Reading(1, -125), new Reading(2, 40)), batteries,
                Optional.of("ice")))).isEqualTo(Samples.bytesIn("summary-body.txt"));
        assertThat(hex(new DailySummary(List.of(), Map.of(), Optional.empty())))
                .isEqualTo(Samples.bytesIn("summary-empty.txt"));
    }

    // @start region="send-lists-maps-and-optional-values-test"
    @Test
    void summariesComeBackAsTheyWere() {
        CodecProperties.checkAll(DailySummary.CODEC, random -> new DailySummary(
                Collections.nCopies(random.nextInt(25),
                        new Reading(random.nextInt(100), random.nextInt(400))),
                random.nextBoolean() ? Map.of() : Map.of(Sensor.WIND, 55),
                random.nextBoolean() ? Optional.empty() : Optional.of("ice")));
    }

    @Test
    void oneReadingTooManyIsNotSent() {
        DailySummary tooLong = new DailySummary(
                Collections.nCopies(25, new Reading(1, 0)),
                Map.of(), Optional.empty());
        PacketBuffer out = PacketBuffer.wrapping(Unpooled.buffer());
        assertThatThrownBy(() -> DailySummary.CODEC.encode(out, tooLong))
                .isInstanceOf(IllegalArgumentException.class);
    }
    // @end

    @Test
    void theReaderRefusesTooManyElementsAndASecondKey() throws Exception {
        assertThat(violation("19") + violation("00 02 00 50 00 37"))
                .isEqualTo(Samples.text("summary-refused.txt"));
    }

    @Test
    void aCodecWithoutACountIsRefused() throws Exception {
        assertThat(definition(() -> CodecCombinators.list(Codecs.string(16), 4)))
                .isEqualTo(Samples.text("no-count.txt"));
    }

    @Test
    void listsInListsAreMultiplied() throws Exception {
        assertThat(definition(() -> CodecCombinators.list(
                CodecCombinators.list(CodecCombinators.declaring(Codecs.VAR_INT, 1), 300), 300)))
                .isEqualTo(Samples.text("budget.txt"));
    }

    @Test
    void aMissingRemarkIsNotNull() {
        assertThatThrownBy(() -> new DailySummary(List.of(), Map.of(), null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void keysValuesAndFieldsCountToo() {
        assertThatThrownBy(() -> CodecCombinators.list(Position.CODEC, 40_000)).hasMessageContaining("AC2009");
        assertThatThrownBy(() -> CodecCombinators.map(CodecCombinators.declaring(Codecs.INT, 1),
                CodecCombinators.declaring(Codecs.INT, 1), 40_000)).hasMessageContaining("AC2009");
    }

    private static String hex(final DailySummary summary) {
        final ByteBuf bytes = Unpooled.buffer();
        summary.write(PacketBuffer.wrapping(bytes));
        return Samples.spaced(ByteBufUtil.hexDump(bytes));
    }

    private static String violation(final String hex) {
        final PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(Samples.bytes(hex)));
        return catchThrowableOfType(ProtocolViolationException.class, () -> DailySummary.CODEC.decode(in))
                .getMessage() + "\n";
    }

    private static String definition(final ThrowingCallable composition) {
        final var problem = catchThrowableOfType(ProtocolDefinitionException.class, composition)
                .problems().getFirst();
        return problem.code().id() + " " + problem.description() + "\nFix: " + problem.action() + "\n";
    }
}
