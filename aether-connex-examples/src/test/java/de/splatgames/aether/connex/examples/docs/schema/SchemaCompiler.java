package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.apt.idl.Grammar;
import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Writes the codecs of schema files. Arguments: output folder, files. */
public final class SchemaCompiler {

    private SchemaCompiler() {
    }

    // @start region="generate-code-from-a-schema-file-main"
    public static void main(String[] args) throws IOException {
        Path output = Path.of(args[0]);
        boolean refused = false;
        for (String file : Arrays.copyOfRange(args, 1, args.length)) {
            Parser.Result result;
            try (InputStream in = Files.newInputStream(Path.of(file))) {
                result = Parser.parse(in, 10_000, 500);
            }
            for (Parser.Problem problem : result.problems()) {
                refused = true;
                System.err.println(file + ":" + problem.position().line()
                        + ":" + problem.position().column()
                        + ": " + problem.code()
                        + "\n  " + problem.description()
                        + "\n  Fix: " + problem.action());
            }
            if (result.problems().isEmpty()) {
                write(result.schema(), output);
            }
        }
        if (refused) {
            System.exit(1);
        }
    }
    // @end

    // @start region="generate-code-from-a-schema-file-write"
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
    // @end
}
