package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.buffer.UnpooledDirectByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.EncoderException;
import io.netty.util.IllegalReferenceCountException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FrameEncoderTest {

    private static final int MAX_FRAME_LENGTH = 64 * 1024;

    private static final int ABOVE_THE_LIMIT = MAX_FRAME_LENGTH + 1;

    private static final int ABOVE_THE_WIRE_FORMAT = FrameDecoder.LARGEST_FRAME_LENGTH + 1;

    // Every payload length at which the length prefix changes width, either side of each boundary.
    // A one-pass sizing can only be wrong where the width changes, so this is where it is looked for.
    private static final int[] PAYLOAD_LENGTHS = {0, 1, 2, 127, 128, 129, 300, 16_383, 16_384, 16_385};

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 127, 128, 129, 300, 16_383, 16_384, 16_385})
    void anEncodedFrameIsAcceptedByItsOwnDecoderAtEveryLengthWhereThePrefixChangesWidth(final int length) {
        final byte[] payload = payloadOf(length);

        final byte[] frame = encodedFrameOf(MAX_FRAME_LENGTH, payload);

        assertThat(decodedThrough(frame, MAX_FRAME_LENGTH)).containsExactly(hexOf(payload));
    }

    @Test
    void aPayloadOfExactlyTheLimitBothEndsShareIsAcceptedByADecoderBuiltWithThatSameLimit() {
        final byte[] payload = payloadOf(MAX_FRAME_LENGTH);

        final byte[] frame = encodedFrameOf(MAX_FRAME_LENGTH, payload);

        assertThat(decodedThrough(frame, MAX_FRAME_LENGTH)).containsExactly(hexOf(payload));
    }

    @Test
    void aPayloadOfTheLargestLengthTheWireFormatCanNameIsAcceptedByItsOwnDecoder() {
        final byte[] payload = payloadOf(FrameDecoder.LARGEST_FRAME_LENGTH);

        final byte[] frame = encodedFrameOf(FrameDecoder.LARGEST_FRAME_LENGTH, payload);

        assertThat(frame).hasSize(3 + FrameDecoder.LARGEST_FRAME_LENGTH);
        assertThat(decodedThrough(frame, FrameDecoder.LARGEST_FRAME_LENGTH)).containsExactly(hexOf(payload));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 127, 128, 129, 300, 16_383, 16_384, 16_385})
    void theLengthPrefixIsTheCanonicalVarIntSpellingOfThePayloadLength(final int length) {
        final byte[] expectedPrefix = varIntOf(length);

        final byte[] frame = encodedFrameOf(MAX_FRAME_LENGTH, payloadOf(length));

        assertThat(Arrays.copyOf(frame, expectedPrefix.length)).containsExactly(expectedPrefix);
        assertThat(frame).hasSize(expectedPrefix.length + length);
    }

    @Test
    void onlyTheReadableBytesOfAPartiallyConsumedPayloadAreFramed() {
        final byte[] alreadyRead = {(byte) 0xF1, (byte) 0xF2, (byte) 0xF3, (byte) 0xF4};
        final byte[] stillToSend = payloadOf(300);
        final ByteBuf payload = Unpooled.wrappedBuffer(concat(alreadyRead, stillToSend));
        payload.skipBytes(alreadyRead.length);
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));

        final byte[] frame = frameFrom(channel, payload);

        assertThat(frame).containsExactly(concat(varIntOf(stillToSend.length), stillToSend));
        channel.finishAndReleaseAll();
    }

    @Test
    void everyFrameOfAStreamOfThemComesBackFromTheDecoderInOrder() {
        final EmbeddedChannel encoder = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final List<String> expected = new ArrayList<>();
        try {
            for (final int length : PAYLOAD_LENGTHS) {
                final byte[] payload = payloadOf(length);
                expected.add(hexOf(payload));
                stream.writeBytes(frameFrom(encoder, Unpooled.wrappedBuffer(payload)));
            }
        } finally {
            encoder.finishAndReleaseAll();
        }

        assertThat(decodedThrough(stream.toByteArray(), MAX_FRAME_LENGTH))
                .containsExactlyElementsOf(expected);
    }

    @Test
    void aPayloadLongerThanThisConnectionsFrameLimitIsRefusedNamingTheLengthAndTheLimit() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final ByteBuf payload = unreadPayloadOf(ABOVE_THE_LIMIT);

        assertThatThrownBy(() -> channel.writeOutbound(payload))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more than one frame can carry")
                .hasMessageContaining(String.valueOf(ABOVE_THE_LIMIT))
                .hasMessageContaining(String.valueOf(MAX_FRAME_LENGTH));

        channel.finishAndReleaseAll();
    }

    @Test
    void aPayloadLongerThanTheWireFormatCanNameIsRefusedByAnEncoderThatRefusesNothingElse() {
        final EmbeddedChannel channel =
                new EmbeddedChannel(new FrameEncoder(FrameDecoder.LARGEST_FRAME_LENGTH));
        final ByteBuf payload = unreadPayloadOf(ABOVE_THE_WIRE_FORMAT);

        assertThatThrownBy(() -> channel.writeOutbound(payload))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more than one frame can carry")
                .hasMessageContaining(String.valueOf(ABOVE_THE_WIRE_FORMAT));

        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusedPayloadIsReleasedRatherThanLeaked() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final ByteBuf payload = unreadPayloadOf(ABOVE_THE_LIMIT);

        assertThatThrownBy(() -> channel.writeOutbound(payload)).isInstanceOf(IllegalArgumentException.class);

        assertThat(payload.refCnt()).as("the handler that accepted the write owns the payload it refused").isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusalReachesTheWritePromiseAsItselfRatherThanWrappedInAnEncoderException() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));

        final ChannelFuture write = channel.write(unreadPayloadOf(ABOVE_THE_LIMIT));

        assertThat(write.isDone()).isTrue();
        assertThat(write.isSuccess()).as("a refused frame is not a successful write").isFalse();
        assertThat(write.cause())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(EncoderException.class)
                .hasMessageContaining("more than one frame can carry");
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusalPutsNothingAtAllOnTheWireRatherThanLeavingThePeerToRejectIt() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));

        final ChannelFuture write = channel.writeAndFlush(unreadPayloadOf(ABOVE_THE_LIMIT));

        assertThat(write.isSuccess()).isFalse();
        assertThat((Object) channel.readOutbound()).as("a refused frame is never handed downstream").isNull();
        channel.finishAndReleaseAll();
    }

    @Test
    void aSuccessfulWriteCompletesTheCallersOwnPromise() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));

        final ChannelFuture write = channel.writeAndFlush(Unpooled.wrappedBuffer(payloadOf(300)));

        assertThat(write.isSuccess())
                .as("a promise this encoder never completes is a writeAndFlush that never returns")
                .isTrue();
        releaseOutbound(channel);
        channel.finishAndReleaseAll();
    }

    @Test
    void aMaximumOfZeroIsRefusedByTheConstructor() {
        assertThatThrownBy(() -> new FrameEncoder(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aMaximumLargerThanAThreeByteLengthCanNameIsRefusedByTheConstructor() {
        assertThatThrownBy(() -> new FrameEncoder(FrameDecoder.LARGEST_FRAME_LENGTH + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("above every length this wire format can spell");
    }

    @Test
    void nothingIsAllocatedForAPayloadTheEncoderRefuses() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        assertThatThrownBy(() -> channel.writeOutbound(unreadPayloadOf(ABOVE_THE_LIMIT)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(allocator.buffers()).as("the refusal is decided before anything is asked for").isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void encodingOneFrameTakesExactlyOneBufferFromTheChannelsAllocator() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(300)));

        assertThat(allocator.buffers()).as("one frame, one buffer, no scratch copy").isOne();
        releaseOutbound(channel);
        channel.finishAndReleaseAll();
    }

    @Test
    void encodingTenFramesTakesTenBuffersFromTheChannelsAllocator() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        for (final int length : PAYLOAD_LENGTHS) {
            channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(length)));
        }

        assertThat(allocator.buffers()).isEqualTo(PAYLOAD_LENGTHS.length);
        channel.finishAndReleaseAll();
    }

    @Test
    void thePayloadIsCopiedStraightIntoTheBufferTheChannelsAllocatorHandedOut() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);
        final ByteBuf payload = Unpooled.wrappedBuffer(payloadOf(300));

        channel.writeOutbound(payload);

        assertThat(allocator.buffersCopiedIntoTheOnlyBuffer())
                .as("a scratch buffer copied through would be the source here, and would leave no other trace")
                .singleElement()
                .isSameAs(payload);
        releaseOutbound(channel);
        channel.finishAndReleaseAll();
    }

    @Test
    void theFrameHandedDownstreamIsTheOneBufferTheAllocatorHandedOut() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(300)));

        final ByteBuf frame = channel.readOutbound();
        assertThat(frame)
                .as("a frame built anywhere other than the channel's allocator would pass the count unseen")
                .isSameAs(allocator.onlyBuffer());
        frame.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void theFrameIsAskedForAsIoMemoryRatherThanAsHeapMemory() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(300)));

        final ByteBuf frame = channel.readOutbound();
        assertThat(frame.isDirect())
                .as("a heap frame is one the socket has to copy again on its way out")
                .isTrue();
        frame.release();
        channel.finishAndReleaseAll();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 127, 128, 129, 300, 16_383, 16_384, 16_385})
    void theOneBufferIsAskedForAtExactlyThePrefixPlusThePayloadWithNothingSpare(final int length) {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(length)));

        assertThat(allocator.onlyRequestedCapacity()).isEqualTo(varIntOf(length).length + length);
        channel.finishAndReleaseAll();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 127, 128, 16_383, 16_384})
    void theOneBufferCannotGrowPastTheFrameItWasSizedFor(final int length) {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        channel.writeOutbound(Unpooled.wrappedBuffer(payloadOf(length)));

        final ByteBuf frame = channel.readOutbound();
        assertThat(frame.maxCapacity())
                .as("a buffer that could grow would reallocate where no allocator is watching")
                .isEqualTo(varIntOf(length).length + length);
        frame.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void theAllocationCounterSeesEveryBufferTheChannelsAllocatorHandsOut() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);

        final ByteBuf taken = channel.alloc().buffer(8);

        assertThat(allocator.buffers()).isOne();
        taken.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aFramedPayloadIsReleasedOnceItsBytesHaveBeenCopiedIntoTheFrame() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final ByteBuf payload = Unpooled.wrappedBuffer(payloadOf(300));

        channel.writeOutbound(payload);

        assertThat(payload.refCnt()).isZero();
        releaseOutbound(channel);
        channel.finishAndReleaseAll();
    }

    @Test
    void theFrameIsReleasedWhenThePayloadTurnsOutNotToBeCopyable() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);
        // A payload the application released before writing it: it still reports readable bytes, so
        // the refusal check passes, and both the copy and the encoder's own release of it throw.
        final ByteBuf payload = unreadPayloadOf(16);
        payload.release();

        assertThatThrownBy(() -> channel.writeOutbound(payload))
                .isInstanceOf(IllegalReferenceCountException.class);

        assertThat(allocator.onlyBuffer().refCnt())
                .as("a frame that never reached the wire is nobody else's to release")
                .isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void aPayloadIsReleasedWhenTheFrameItWouldGoIntoCannotBeAllocated() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(new ExhaustedAllocator());
        final ByteBuf payload = unreadPayloadOf(300);

        assertThatThrownBy(() -> channel.writeOutbound(payload))
                .isInstanceOf(OutOfMemoryError.class)
                .hasMessageContaining("direct memory");

        assertThat(payload.refCnt())
                .as("an allocator that says no does not hand the payload back to the caller")
                .isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void aMessageThatIsNotAPayloadIsPassedOnUntouchedRatherThanFramed() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameEncoder(MAX_FRAME_LENGTH));
        final Object notAPayload = new Object();

        channel.writeOutbound(notAPayload);

        assertThat((Object) channel.readOutbound()).isSameAs(notAPayload);
        channel.finishAndReleaseAll();
    }

    private static byte[] encodedFrameOf(final int maxFrameLength, final byte[] payload) {
        final EmbeddedChannel encoder = new EmbeddedChannel(new FrameEncoder(maxFrameLength));
        try {
            return frameFrom(encoder, Unpooled.wrappedBuffer(payload));
        } finally {
            encoder.finishAndReleaseAll();
        }
    }

    private static byte[] frameFrom(final EmbeddedChannel encoder, final ByteBuf payload) {
        encoder.writeOutbound(payload);
        final ByteBuf frame = encoder.readOutbound();
        try {
            final byte[] bytes = new byte[frame.readableBytes()];
            frame.getBytes(frame.readerIndex(), bytes);
            return bytes;
        } finally {
            frame.release();
        }
    }

    private static void releaseOutbound(final EmbeddedChannel channel) {
        for (ByteBuf frame = channel.readOutbound(); frame != null; frame = channel.readOutbound()) {
            frame.release();
        }
    }

    private static List<String> decodedThrough(final byte[] frames, final int maxFrameLength) {
        final EmbeddedChannel decoder = new EmbeddedChannel(new FrameDecoder(maxFrameLength));
        final List<String> payloads = new ArrayList<>();
        try {
            decoder.writeInbound(Unpooled.wrappedBuffer(frames));
            for (ByteBuf payload = decoder.readInbound(); payload != null; payload = decoder.readInbound()) {
                try {
                    payloads.add(hexOf(payload));
                } finally {
                    payload.release();
                }
            }
        } finally {
            decoder.finishAndReleaseAll();
        }
        return payloads;
    }

    // Readable without being written: a refusal is about the declared length, and filling the bytes
    // would only make the test slower. Direct rather than heap because Netty's leak detector tracks
    // an unpooled direct buffer and does not track an unpooled heap one, so a heap payload would
    // leave refCnt as the only instrument watching the refusal path.
    private static ByteBuf unreadPayloadOf(final int length) {
        return Unpooled.directBuffer(length, length).writerIndex(length);
    }

    private static byte[] payloadOf(final int length) {
        final byte[] payload = new byte[length];
        for (int index = 0; index < length; index++) {
            payload[index] = (byte) (index + 1);
        }
        return payload;
    }

    private static byte[] concat(final byte[] first, final byte[] second) {
        final byte[] joined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }

    private static byte[] varIntOf(final int value) {
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            encoded.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        encoded.write(remaining);
        return encoded.toByteArray();
    }

    private static String hexOf(final byte[] payload) {
        return HexFormat.of().formatHex(payload);
    }

    private static String hexOf(final ByteBuf payload) {
        final byte[] bytes = new byte[payload.readableBytes()];
        payload.getBytes(payload.readerIndex(), bytes);
        return hexOf(bytes);
    }

    private static final class CountingAllocator extends AbstractByteBufAllocator {

        private final List<ByteBuf> handedOut = new ArrayList<>();

        private final List<Integer> requestedCapacities = new ArrayList<>();

        private final List<ByteBuf> copiedFrom = new ArrayList<>();

        private CountingAllocator() {
            super(false);
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            return record(initialCapacity,
                    UnpooledByteBufAllocator.DEFAULT.heapBuffer(initialCapacity, maxCapacity));
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            final ByteBuf recording = new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity) {

                @Override
                public ByteBuf setBytes(final int index, final ByteBuf src, final int srcIndex, final int length) {
                    CountingAllocator.this.copiedFrom.add(src);
                    return super.setBytes(index, src, srcIndex, length);
                }
            };
            return record(initialCapacity, toLeakAwareBuffer(recording));
        }

        // A lie about pooling, and the only one: it is what routes ioBuffer() to newDirectBuffer on
        // every JVM rather than only on those that can reliably free a direct buffer, which is what
        // makes "the frame is direct" an assertion about this encoder instead of about the host.
        @Override
        public boolean isDirectBufferPooled() {
            return true;
        }

        private ByteBuf record(final int initialCapacity, final ByteBuf buffer) {
            this.requestedCapacities.add(initialCapacity);
            this.handedOut.add(buffer);
            return buffer;
        }

        private int buffers() {
            return this.handedOut.size();
        }

        private ByteBuf onlyBuffer() {
            assertThat(this.handedOut).hasSize(1);
            return this.handedOut.get(0);
        }

        private int onlyRequestedCapacity() {
            assertThat(this.requestedCapacities).hasSize(1);
            return this.requestedCapacities.get(0);
        }

        private List<ByteBuf> buffersCopiedIntoTheOnlyBuffer() {
            assertThat(this.handedOut).hasSize(1);
            return this.copiedFrom;
        }
    }

    // The shape a pooled allocator takes once the direct memory limit is reached, which is the
    // realistic way an allocation fails on the write path.
    private static final class ExhaustedAllocator extends AbstractByteBufAllocator {

        private ExhaustedAllocator() {
            super(true);
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            throw new OutOfMemoryError("failed to allocate " + initialCapacity + " bytes of direct memory");
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            throw new OutOfMemoryError("failed to allocate " + initialCapacity + " bytes of direct memory");
        }

        @Override
        public boolean isDirectBufferPooled() {
            return true;
        }
    }
}
