package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class PrologueRecordTest {

    private static ByteBuf frame(final String text) {
        return Unpooled.copiedBuffer(text, StandardCharsets.UTF_8);
    }

    @Test
    void aRecordCoversWhatWasAddedBeforeItWasFrozenAndNothingAfterIt() {
        final PrologueRecord record = PrologueRecord.recording();
        final ByteBuf before = frame("before");
        final ByteBuf after = frame("after");
        try {
            record.add(before);
            final byte[] atTheHandover = record.freeze();
            record.add(after);

            assertThat(record.freeze())
                    .as("a frame added after the freeze is a frame of the encrypted conversation, "
                            + "and a record that took it would change a value another end has "
                            + "already used")
                    .isEqualTo(atTheHandover);
        } finally {
            before.release();
            after.release();
        }
    }

    @Test
    void twoRecordsGivenTheSameFramesInTheSameOrderAgreeAndOneGivenMoreDoesNot() {
        final ByteBuf one = frame("one");
        final ByteBuf two = frame("two");
        try {
            final PrologueRecord shorter = PrologueRecord.recording();
            shorter.add(one.duplicate());
            final PrologueRecord longer = PrologueRecord.recording();
            longer.add(one.duplicate());
            final PrologueRecord same = PrologueRecord.recording();
            same.add(one.duplicate());
            longer.add(two.duplicate());

            assertThat(same.freeze())
                    .as("the same prologue is the same value, or nothing built on it can compare "
                            + "two ends")
                    .isEqualTo(shorter.freeze());
            assertThat(longer.freeze())
                    .as("and a prologue with one more frame in it is a different value, or the "
                            + "digest describes nothing")
                    .isNotEqualTo(shorter.freeze());
        } finally {
            one.release();
            two.release();
        }
    }

    @Test
    void aDisabledRecordTakesNothingAndAnswersEmpty() {
        final PrologueRecord record = PrologueRecord.disabled();
        final ByteBuf frame = frame("ignored");
        try {
            record.add(frame);

            assertThat(record.isRecording())
                    .as("a connection whose protocol never asks for encryption pays one field and "
                            + "one branch per frame, not a digest")
                    .isFalse();
            assertThat(record.freeze())
                    .as("and it answers empty rather than the digest of nothing, which would be a "
                            + "value that looks like a prologue")
                    .isEmpty();
        } finally {
            frame.release();
        }
    }

    @Test
    void freezingTwiceAnswersTheSameBytesRatherThanTheDigestOfNothing() {
        final PrologueRecord record = PrologueRecord.recording();
        final ByteBuf frame = frame("once");
        try {
            record.add(frame);

            assertThat(record.freeze()).isEqualTo(record.freeze());
            assertThat(record.isFrozen()).isTrue();
        } finally {
            frame.release();
        }
    }

    @Test
    void theBuffersIndexesAreLeftWhereTheyWereFound() {
        final PrologueRecord record = PrologueRecord.recording();
        final ByteBuf frame = frame("payload");
        try {
            final int reader = frame.readerIndex();
            final int writer = frame.writerIndex();

            record.add(frame);

            assertThat(frame.readerIndex())
                    .as("the frame is on its way to a decoder that has not read it yet; a record "
                            + "that consumed it would take the packet away from the connection")
                    .isEqualTo(reader);
            assertThat(frame.writerIndex()).isEqualTo(writer);
        } finally {
            frame.release();
        }
    }

    @Test
    void aCompositeFrameIsDigestedAsItsBytesRatherThanRefusedOrCopied() {
        final ByteBuf head = frame("head");
        final ByteBuf tail = frame("tail");
        final ByteBuf composite = Unpooled.wrappedBuffer(head.retainedDuplicate(), tail.retainedDuplicate());
        final ByteBuf flat = frame("headtail");
        try {
            final PrologueRecord fromComposite = PrologueRecord.recording();
            fromComposite.add(composite);
            final PrologueRecord fromFlat = PrologueRecord.recording();
            fromFlat.add(flat);

            assertThat(composite.nioBufferCount())
                    .as("the fixture has to actually be composite for this to mean anything")
                    .isGreaterThan(1);
            assertThat(fromComposite.freeze())
                    .as("what a payload is made of is Netty's business; the digest is over the "
                            + "bytes, so a frame that arrived in two pieces and one that arrived in "
                            + "one are the same prologue")
                    .isEqualTo(fromFlat.freeze());
        } finally {
            composite.release();
            head.release();
            tail.release();
            flat.release();
        }
    }
}
