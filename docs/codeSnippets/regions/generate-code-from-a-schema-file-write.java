private static void write(Grammar.Schema schema, Path output)
        throws IOException {
    for (var codec : SchemaCodeGenerator.generate(schema)) {
        Path folder = output.resolve(
                codec.packageName().replace('.', '/'));
        Files.createDirectories(folder);
        Files.writeString(
                folder.resolve(codec.fileName()), codec.source());
    }
}
