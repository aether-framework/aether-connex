package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

// What the record actually sees once it is wired between the two framing handlers. The class's own
// test says what a record does with what it is given; this says that it is given the right things -
// every frame's payload, in both directions, and nothing of this framework's own bookkeeping.
class PrologueRecordWiringTest {

    private static final int MAX_FRAME_LENGTH = 1024;

    private static ByteBuf framed(final String text) {
        final byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        return Unpooled.buffer(payload.length + 1)
                .writeByte(payload.length)
                .writeBytes(payload);
    }

    @Test
    void aFrameThatArrivesAndAFrameThatLeavesBothReachTheRecord() {
        final PrologueRecord shared = PrologueRecord.recording();
        final EmbeddedChannel channel = new EmbeddedChannel(
                new FrameEncoder(MAX_FRAME_LENGTH, shared),
                new FrameDecoder(MAX_FRAME_LENGTH, shared));
        final PrologueRecord inboundOnly = PrologueRecord.recording();
        final EmbeddedChannel oneDirection = new EmbeddedChannel(
                new FrameEncoder(MAX_FRAME_LENGTH, inboundOnly),
                new FrameDecoder(MAX_FRAME_LENGTH, inboundOnly));
        try {
            channel.writeInbound(framed("arrived"));
            channel.writeOutbound(Unpooled.copiedBuffer("left", StandardCharsets.UTF_8));

            oneDirection.writeInbound(framed("arrived"));

            assertThat(shared.freeze())
                    .as("a prologue is what the connection exchanged rather than what one end sent, "
                            + "so a record that saw only the inbound half describes something else")
                    .isNotEqualTo(inboundOnly.freeze());
        } finally {
            channel.finishAndReleaseAll();
            oneDirection.finishAndReleaseAll();
        }
    }

    @Test
    void whatIsRecordedIsThePayloadRatherThanTheFrameThisFrameworkWroteAroundIt() {
        final PrologueRecord throughTheFraming = PrologueRecord.recording();
        final EmbeddedChannel channel = new EmbeddedChannel(
                new FrameDecoder(MAX_FRAME_LENGTH, throughTheFraming));
        final PrologueRecord ofThePayloadAlone = PrologueRecord.recording();
        final ByteBuf payload = Unpooled.copiedBuffer("arrived", StandardCharsets.UTF_8);
        try {
            channel.writeInbound(framed("arrived"));
            ofThePayloadAlone.add(payload);

            assertThat(throughTheFraming.freeze())
                    .as("the length prefix is this framework's own bookkeeping and the two ends do "
                            + "not agree on how a payload was split across reads; they do agree on "
                            + "the payloads, so that is what is digested")
                    .isEqualTo(ofThePayloadAlone.freeze());
        } finally {
            payload.release();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aFrameArrivingAfterTheFreezeDoesNotChangeWhatTheRecordHolds() {
        final PrologueRecord record = PrologueRecord.recording();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(MAX_FRAME_LENGTH, record));
        try {
            channel.writeInbound(framed("before"));
            final byte[] atTheHandover = record.freeze();

            channel.writeInbound(framed("after"));

            assertThat(record.freeze())
                    .as("everything after the handover belongs to the encrypted conversation, and a "
                            + "value another end may already have used must not move under it")
                    .isEqualTo(atTheHandover);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aConnectionWhoseProtocolNeverEncryptsRecordsNothingAtAll() {
        final PrologueRecord record = PrologueRecord.disabled();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(MAX_FRAME_LENGTH, record));
        try {
            channel.writeInbound(framed("arrived"));

            final Object decoded = channel.readInbound();
            assertThat(decoded)
                    .as("the anchor: the frame still has to have been decoded, or this passes "
                            + "because nothing happened at all")
                    .isNotNull();
            assertThat(record.freeze())
                    .as("the great majority of connections never encrypt anything, and what they "
                            + "pay is a branch rather than a digest")
                    .isEmpty();
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
