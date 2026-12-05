package hotelbooking;

// My improvement: the same module borders as ArchitectureTests, checked by reading the
// "import" lines of the source files. It needs no extra library, so it also runs where
// ArchUnit cannot be downloaded, and its failure message shows the exact file and line.
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ImportBorderTests {
    static final Path MAIN = Path.of("src/main/java/hotelbooking");

    // Every "import hotelbooking.x..." line in the given module folder: "File.java: import ..."
    static List<String> importsIn(String module) {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve(module))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    if (line.startsWith("import hotelbooking.")) found.add(file.getFileName() + ": " + line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    static List<String> matching(List<String> imports, String... forbidden) {
        return imports.stream().filter(i -> Stream.of(forbidden).anyMatch(i::contains)).toList();
    }

    @Test
    void reservations_uses_only_public_contracts() {
        assertEquals(List.of(), matching(importsIn("reservations"),
                "rooms.internal", "payments.internal", "notifications.internal"));
    }

    @Test
    void rooms_depends_on_no_other_module() {
        assertEquals(List.of(), matching(importsIn("rooms"),
                "hotelbooking.reservations", "hotelbooking.payments", "hotelbooking.notifications"));
    }

    @Test
    void payments_and_notifications_do_not_depend_on_reservations() {
        assertEquals(List.of(), matching(importsIn("payments"), "hotelbooking.reservations"));
        assertEquals(List.of(), matching(importsIn("notifications"), "hotelbooking.reservations"));
    }
}
