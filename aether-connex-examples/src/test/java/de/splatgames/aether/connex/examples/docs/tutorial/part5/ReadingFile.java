package de.splatgames.aether.connex.examples.docs.tutorial.part5;

// @start region="tutorial-5-reading-file"
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class ReadingFile implements ReadingStore {

    private final Path file;

    public ReadingFile(Path file) {
        this.file = file;
    }

    @Override
    public synchronized void store(String station, int number,
                                   int tenthsOfDegree) {
        String line = station + "," + number + "," + tenthsOfDegree + "\n";
        try {
            Files.writeString(file, line,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot store reading " + number, e);
        }
        System.out.println("Reading " + number + " stored by "
                + Thread.currentThread().getName());
    }
}
// @end
