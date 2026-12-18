package de.splatgames.aether.connex.benchmarks.varint;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;

// The rejected candidate that was tried and measured: the same three-refusal
// VarInt grammar PacketBuffer.readVarIntValueOrIncomplete reads, with each refusal's message built
// with a StringBuilder instead of string concatenation. It is a standalone reproduction and never
// PacketBuffer itself - the candidate was rejected because it moved which refusal
// counts fail rather than removing the failure, and rejecting it is not license to build it into the
// production reader anyway.
final class StringBuilderCandidate {

    private static final int MAX_BYTES = 3;

    private static final int PAYLOAD_MASK = 0x7F;

    private static final int PAYLOAD_BITS = 7;

    private static final int CONTINUATION_BIT = 0x80;

    private StringBuilderCandidate() {
    }

    static int readVarInt(final ByteBuf buffer) {
        int value = 0;
        int bytesRead = 0;
        while (true) {
            if (bytesRead == MAX_BYTES) {
                throw tooLong();
            }
            if (buffer.readableBytes() < Byte.BYTES) {
                throw underrun(buffer.readableBytes());
            }
            final int encoded = buffer.readByte();
            value |= (encoded & PAYLOAD_MASK) << (PAYLOAD_BITS * bytesRead);
            bytesRead++;
            if ((encoded & CONTINUATION_BIT) == 0) {
                break;
            }
        }
        requireCanonical(bytesRead, minimalBytes(value));
        return value;
    }

    private static ProtocolViolationException tooLong() {
        final StringBuilder message = new StringBuilder();
        message.append("A VarInt spans at most ").append(MAX_BYTES)
                .append(" bytes, and this one did not end within them.");
        return new ProtocolViolationException(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG, message.toString());
    }

    private static ProtocolViolationException underrun(final int readable) {
        final StringBuilder message = new StringBuilder();
        message.append("The buffer holds ").append(readable)
                .append(" readable bytes, but a VarInt needs ").append(Byte.BYTES).append('.');
        return new ProtocolViolationException(Diagnostics.BUFFER_UNDERRUN, message.toString());
    }

    private static void requireCanonical(final int bytesRead, final int minimal) {
        if (bytesRead != minimal) {
            final StringBuilder message = new StringBuilder();
            message.append("A VarInt was encoded in ").append(bytesRead).append(" bytes but its value needs ")
                    .append(minimal).append(", and every value has exactly one encoding.");
            throw new ProtocolViolationException(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL,
                    message.toString());
        }
    }

    private static int minimalBytes(final int value) {
        int minimal = 1;
        int remaining = value >>> PAYLOAD_BITS;
        while (remaining != 0) {
            minimal++;
            remaining >>>= PAYLOAD_BITS;
        }
        return minimal;
    }
}
