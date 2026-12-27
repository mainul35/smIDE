package com.smide.plugins.go;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The project File → New Project → Go makes, and that go and gopls can load it. */
class GoQuickstartTemplateTest {

    private static final GoQuickstartTemplate TEMPLATE = new GoQuickstartTemplate();

    @Test
    void theModuleHasWhatGoNeeds(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner", Map.of());

        assertTrue(Files.isRegularFile(dir.resolve("go.mod")));
        assertTrue(Files.isRegularFile(dir.resolve("main.go")));
        assertTrue(Files.isRegularFile(dir.resolve("main_test.go")));
        assertEquals(Optional.of(dir.resolve("main.go")), TEMPLATE.openAfterCreating(dir));
    }

    @Test
    void theModuleNameIsSomethingGoAccepts(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner!", Map.of());
        String mod = Files.readString(dir.resolve("go.mod"));

        // A module path with spaces or capitals in it is a module go will not load.
        assertTrue(mod.startsWith("module trip-planner"), mod);
        assertTrue(mod.contains("\ngo "), "the go directive: " + mod);
    }

    @Test
    void theProgramIsAProgramAndTheTestATest(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "app", Map.of());

        assertTrue(Files.readString(dir.resolve("main.go")).contains("package main"));
        assertTrue(Files.readString(dir.resolve("main_test.go")).contains("package main"));
        assertTrue(Files.readString(dir.resolve("main_test.go")).contains("func Test"),
                "go test looks for Test functions");
    }
}