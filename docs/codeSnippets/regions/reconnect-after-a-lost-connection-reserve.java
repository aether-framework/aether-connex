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
