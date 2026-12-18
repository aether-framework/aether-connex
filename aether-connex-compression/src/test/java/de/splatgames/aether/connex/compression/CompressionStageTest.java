package de.splatgames.aether.connex.compression;

import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdException;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.throwable;

class CompressionStageTest {

    private static final int THRESHOLD = 64;

    private static final int CEILING = 64 * 1024;

    private static final int COMPRESSION_LEVEL = 3;

    @Test
    void aFrameDeclaringMoreUncompressedBytesThanTheCeilingIsRefused() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = frameDeclaring(CEILING + 1, zstd(repeating(200)));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(String.valueOf(CEILING + 1))
                .hasMessageContaining(String.valueOf(CEILING))
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT);

        assertThat(frame.refCnt()).as("a refused frame belongs to the stage that refused it").isZero();
    }

    @Test
    void aFrameCarryingMoreUncompressedBytesThanTheCeilingIsRefusedByTheSameLimit() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, THRESHOLD);
        final ByteBuf frame = frameDeclaring(0, repeating(THRESHOLD + 1));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD + 1))
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aPayloadThatDecompressesToFewerBytesThanDeclaredIsRefused() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        // The direction the library reports nothing about: it fills what it can and returns quietly,
        // so only a count taken here tells this frame from an honest one.
        final ByteBuf frame = frameDeclaring(100, zstd(repeating(23)));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("100")
                .hasMessageContaining("23")
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.DECOMPRESSED_LENGTH_MISMATCH);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aPayloadThatDecompressesToMoreBytesThanDeclaredIsRefused() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = frameDeclaring(THRESHOLD, zstd(repeating(4096)));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD))
                .hasMessageContaining("more than that")
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.DECOMPRESSED_LENGTH_MISMATCH);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aCompressedFrameDeclaringFewerBytesThanTheThresholdIsRefusedRatherThanDecompressed() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] belowTheThreshold = repeating(THRESHOLD - 1);
        final ByteBuf frame = frameDeclaring(belowTheThreshold.length, zstd(belowTheThreshold));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD - 1))
                .hasMessageContaining(String.valueOf(THRESHOLD))
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_BELOW_THRESHOLD);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aFrameMarkedUncompressedCarryingAtLeastTheThresholdIsRefusedRatherThanAcceptedLeniently() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] atTheThreshold = repeating(THRESHOLD);
        final ByteBuf frame = frameDeclaring(0, atTheThreshold);

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD))
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_BELOW_THRESHOLD);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aPayloadTruncatedToNothingIsMalformedRatherThanALengthMismatch() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = frameDeclaring(200, new byte[0]);

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aSkippableZstandardFrameThatCarriesNoRealContentIsMalformedRatherThanALengthMismatch() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        // 0x184D2A50 is one of Zstandard's "skippable frame" magic numbers; the four bytes behind it
        // are its own content length, here zero, so the library decompresses the whole thing to
        // nothing without ever raising an error of its own.
        final byte[] skippable = {0x50, 0x2A, 0x4D, 0x18, 0x00, 0x00, 0x00, 0x00};
        final ByteBuf frame = frameDeclaring(200, skippable);

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aLengthPrefixRunningPastAFourthByteIsRefused() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = Unpooled.directBuffer();
        frame.writeBytes(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aLengthPrefixSpelledInMoreBytesThanItsValueNeedsIsRefused() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = Unpooled.directBuffer();
        // Zero, padded with a continuation byte that carries no value of its own.
        frame.writeBytes(new byte[]{(byte) 0x80, 0x00});

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aFrameMarkedCompressedThatIsNotAZstandardPayloadIsRefusedAsAViolationRatherThanALibraryError() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame =
                frameDeclaring(THRESHOLD, "not a compressed payload at all".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .hasCauseInstanceOf(ZstdException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aTruncatedZstandardPayloadIsRefusedAsMalformedRatherThanAsALengthMismatch() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] whole = zstd(repeating(200));
        final byte[] truncated = new byte[whole.length - 3];
        System.arraycopy(whole, 0, truncated, 0, truncated.length);
        final ByteBuf frame = frameDeclaring(200, truncated);

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aFrameWithNoLengthPrefixAtAllIsRefusedAsAViolation() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final ByteBuf frame = Unpooled.directBuffer();

        assertThatThrownBy(() -> stage.decompress(frame))
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.BUFFER_UNDERRUN);

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void aPayloadAtTheThresholdIsCompressedAndNamesItsUncompressedLength() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(4096);

        final ByteBuf frame = stage.compress(payload(packet));
        try {
            assertThat(PacketBuffer.wrapping(frame.duplicate()).readVarInt())
                    .as("a compressed frame names the length it decompresses to")
                    .isEqualTo(packet.length);
            assertThat(frame.readableBytes())
                    .as("a repetitive packet is worth compressing, which is what the threshold is for")
                    .isLessThan(packet.length);
        } finally {
            frame.release();
        }
    }

    @Test
    void aPayloadBelowTheThresholdTravelsVerbatimBehindAZero() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(THRESHOLD - 1);

        final ByteBuf frame = stage.compress(payload(packet));
        try {
            assertThat(frame.getByte(0)).as("zero is what says the bytes behind it are the packet").isZero();
            assertThat(bytesOf(frame.slice(1, frame.readableBytes() - 1)))
                    .as("below the threshold nothing is compressed, so the bytes are the packet's own")
                    .isEqualTo(packet);
        } finally {
            frame.release();
        }
    }

    @Test
    void anEmptyPacketTravelsAsAMarkerAndNothingElse() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);

        final ByteBuf frame = stage.compress(payload(new byte[0]));
        final ByteBuf packet;
        try {
            assertThat(frame.readableBytes()).isEqualTo(1);
            packet = stage.decompress(frame.retain());
        } finally {
            frame.release();
        }
        assertThat(packet.readableBytes()).isZero();
        packet.release();
    }

    @Test
    void aPacketAboveTheThresholdComesBackByteForByteFromTheFrameItWasCompressedInto() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(8192);

        final ByteBuf decompressed = stage.decompress(stage.compress(payload(packet)));
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aPacketBelowTheThresholdComesBackByteForByteFromTheFrameItWasCopiedInto() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(THRESHOLD - 1);

        final ByteBuf decompressed = stage.decompress(stage.compress(payload(packet)));
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aFrameThatArrivesInAHeapBufferIsDecompressedWhereItLies() {
        final byte[] packet = repeating(1024);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(packet.length);
        frame.writeBytes(zstd(packet));

        final ByteBuf decompressed = new CompressionStage(THRESHOLD, CEILING).decompress(frame);
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aFrameThatArrivesInADirectBufferIsDecompressedWhereItLies() {
        final byte[] packet = repeating(1024);
        final ByteBuf frame = frameDeclaring(packet.length, zstd(packet));

        final ByteBuf decompressed = new CompressionStage(THRESHOLD, CEILING).decompress(frame);
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aFrameSpreadOverSeveralComponentsOfACompositeBufferIsDecompressedAfterOneCopy() {
        final byte[] packet = repeating(1024);
        final byte[] compressed = zstd(packet);
        final ByteBuf head = Unpooled.directBuffer();
        PacketBuffer.wrapping(head).writeVarInt(packet.length);
        head.writeBytes(compressed, 0, 10);
        final ByteBuf tail = Unpooled.directBuffer().writeBytes(compressed, 10, compressed.length - 10);
        final ByteBuf frame = Unpooled.compositeBuffer().addComponents(true, head, tail);

        final ByteBuf decompressed = new CompressionStage(THRESHOLD, CEILING).decompress(frame);
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aPacketHandedOverInADirectBufferIsCompressedAfterOneCopy() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(2048);

        final ByteBuf decompressed = stage.decompress(stage.compress(Unpooled.directBuffer().writeBytes(packet)));
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aPacketLongerThanTheCeilingIsRefusedOnTheWayOut() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, THRESHOLD * 2);
        final ByteBuf packet = payload(repeating(THRESHOLD * 2 + 1));

        assertThatThrownBy(() -> stage.compress(packet))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD * 2 + 1))
                .hasMessageContaining(String.valueOf(THRESHOLD * 2));

        assertThat(packet.refCnt()).as("a payload this stage accepted is a payload it owns").isZero();
    }

    @Test
    void theFrameIsReleasedWhenItHasBeenDecompressed() {
        final ByteBuf frame = frameDeclaring(1024, zstd(repeating(1024)));

        new CompressionStage(THRESHOLD, CEILING).decompress(frame).release();

        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void anUncompressedFrameStaysAliveUntilThePacketHandedBackIsReleased() {
        final ByteBuf frame = frameDeclaring(0, repeating(THRESHOLD - 1));

        final ByteBuf packet = new CompressionStage(THRESHOLD, CEILING).decompress(frame);

        assertThat(frame.refCnt())
                .as("a frame that is passed through without a copy is what the packet is a slice of")
                .isOne();
        packet.release();
        assertThat(frame.refCnt()).isZero();
    }

    @Test
    void thePayloadIsReleasedWhenItHasBeenCompressed() {
        final ByteBuf packet = payload(repeating(1024));

        new CompressionStage(THRESHOLD, CEILING).compress(packet).release();

        assertThat(packet.refCnt()).isZero();
    }

    @Test
    void aThresholdOfZeroIsRefusedBecauseZeroIsWhatAnUncompressedFrameDeclares() {
        assertThatThrownBy(() -> new CompressionStage(0, CEILING))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aCeilingBelowTheThresholdIsRefused() {
        assertThatThrownBy(() -> new CompressionStage(THRESHOLD, THRESHOLD - 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(THRESHOLD))
                .hasMessageContaining(String.valueOf(THRESHOLD - 1));
    }

    @Test
    void aCeilingAboveEveryLengthThisGrammarCanSpellIsRefused() {
        assertThatThrownBy(() -> new CompressionStage(THRESHOLD, CompressionStage.LARGEST_UNCOMPRESSED_LENGTH + 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(CompressionStage.LARGEST_UNCOMPRESSED_LENGTH));
    }

    @Test
    void theCeilingTheGrammarItselfImposesIsAccepted() {
        // The three-byte VarInt ceiling this whole framework's length-prefixed framing grammar
        // shares, independently of anything CompressionStage derives its own ceiling from - so this
        // assertion would fail if that derivation were wrong rather than merely repeating it.
        final int wireFrameLengthCeiling = 2_097_151;
        final CompressionStage stage =
                new CompressionStage(THRESHOLD, CompressionStage.LARGEST_UNCOMPRESSED_LENGTH);
        final byte[] incompressible = randomBytes(CompressionStage.LARGEST_UNCOMPRESSED_LENGTH);

        final ByteBuf frame = stage.compress(payload(incompressible.clone()));
        final ByteBuf decompressed;
        try {
            assertThat(frame.readableBytes())
                    .as("an incompressible packet at the ceiling still compresses into a frame the "
                            + "framing layer can carry")
                    .isLessThanOrEqualTo(wireFrameLengthCeiling);
            decompressed = stage.decompress(frame.retain());
        } finally {
            frame.release();
        }
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(incompressible);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void anIncompressiblePayloadWellAboveTheThresholdStillRoundTripsRatherThanShrinking() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = randomBytes(16 * 1024);

        final ByteBuf frame = stage.compress(payload(packet.clone()));
        final ByteBuf decompressed;
        try {
            assertThat(frame.readableBytes())
                    .as("incompressible bytes cannot shrink, and Zstandard's own worst case only ever "
                            + "grows them a little")
                    .isGreaterThan(packet.length);
            decompressed = stage.decompress(frame.retain());
        } finally {
            frame.release();
        }
        try {
            assertThat(bytesOf(decompressed)).isEqualTo(packet);
        } finally {
            decompressed.release();
        }
    }

    @Test
    void aCompressedFrameIsTrimmedToItsActualSizeRatherThanKeepingZstandardsWorstCase() {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final byte[] packet = repeating(4096);

        final ByteBuf frame = stage.compress(payload(packet));
        try {
            assertThat(frame.capacity())
                    .as("nothing wider than the frame itself is kept alive behind the buffer returned")
                    .isEqualTo(frame.readableBytes());
        } finally {
            frame.release();
        }
    }

    // Direct buffers throughout: an unpooled heap buffer is invisible to Netty's leak detector at
    // every level, and the release path is part of what these tests are checking.
    private static ByteBuf frameDeclaring(final int declaredLength, final byte[] payload) {
        final ByteBuf frame = Unpooled.directBuffer(3 + payload.length);
        PacketBuffer.wrapping(frame).writeVarInt(declaredLength);
        frame.writeBytes(payload);
        return frame;
    }

    private static ByteBuf payload(final byte[] packet) {
        return Unpooled.directBuffer(Math.max(1, packet.length)).writeBytes(packet);
    }

    private static byte[] zstd(final byte[] packet) {
        try (ZstdCompressCtx compressor = new ZstdCompressCtx()) {
            compressor.setLevel(COMPRESSION_LEVEL);
            return compressor.compress(packet);
        }
    }

    private static byte[] repeating(final int length) {
        final byte[] packet = new byte[length];
        for (int index = 0; index < length; index++) {
            packet[index] = (byte) ('a' + index % 7);
        }
        return packet;
    }

    // A fixed seed rather than SecureRandom: what matters is that Zstandard cannot compress these
    // bytes, not that nobody can predict them, and a fixed seed keeps the test's failure reproducible.
    private static byte[] randomBytes(final int length) {
        final byte[] packet = new byte[length];
        new Random(1).nextBytes(packet);
        return packet;
    }

    private static byte[] bytesOf(final ByteBuf buffer) {
        final byte[] bytes = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), bytes);
        return bytes;
    }
}
