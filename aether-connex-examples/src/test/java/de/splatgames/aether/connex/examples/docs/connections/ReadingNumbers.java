package de.splatgames.aether.connex.examples.docs.connections;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Numbers that go on after a restart. A file holds the first number that no run has reserved. */
// @start region="reconnect-after-a-lost-connection-numbers"
public final class ReadingNumbers {

    private static final int BLOCK = 1_000;

    private final Path file;
    private long next = 1;
    private long end = 1;

    public ReadingNumbers(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file) && Files.size(file) > 0) {
            this.next = ByteBuffer.wrap(Files.readAllBytes(file)).getLong();
            this.end = this.next;
        }
    }

    public synchronized long take() throws IOException {
        if (this.next == this.end) {
            reserve(Math.addExact(this.end, BLOCK));
        }
        return this.next++;
    }
    // @end

    // @start region="reconnect-after-a-lost-connection-reserve"
    private void reserve(long newEnd) throws IOException {
        ByteBuffer number = ByteBuffer.allocate(Long.BYTES).putLong(0, newEnd);
        try (FileChannel out = FileChannel.open(this.file,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            out.write(number);
            out.force(true);
        }
        this.end = newEnd;
    }
}
// @end
