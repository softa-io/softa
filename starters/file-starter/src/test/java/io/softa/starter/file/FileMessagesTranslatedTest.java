package io.softa.starter.file;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A translation is found by the exact text of the message, so one reworded in the code alone goes back to English
 * without a word. Each original the Chinese file carries has to be in the code still.
 */
class FileMessagesTranslatedTest {

    @Test
    void everyTranslatedMessageIsStillInTheCode() throws IOException {
        String translations = Files.readString(Path.of("src/main/resources/i18n/file.zh-CN.json"), StandardCharsets.UTF_8);
        List<String> originals = translations.lines().map(String::trim).filter(line -> line.startsWith("\"original\""))
                .map(line -> line.substring(line.indexOf(": \"") + 3, line.lastIndexOf('"'))).toList();
        StringBuilder code = new StringBuilder();
        // The column and file names of a result are constants of the ORM.
        for (Path root : List.of(Path.of("src/main/java"), Path.of("../../framework/softa-orm/src/main/java"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    code.append(Files.readString(file, StandardCharsets.UTF_8));
                }
            }
        }
        // A message split over lines reads as one.
        String joined = code.toString().replaceAll("\"\\s*\\+\\s*\"", "");

        assertThat(originals).isNotEmpty().allSatisfy(original -> assertThat(joined).contains("\"" + original + "\""));
    }
}
