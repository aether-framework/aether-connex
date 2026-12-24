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
