package com.smide.plugins.python;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The project File → New Project → Python makes, and that it is one worth opening. */
class PythonQuickstartTemplateTest {

    private static final PythonQuickstartTemplate TEMPLATE = new PythonQuickstartTemplate();

    @Test
    void theProjectHasWhatAPythonProjectNeeds(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner", Map.of());

        assertTrue(Files.isRegularFile(dir.resolve("main.py")));
        assertTrue(Files.isRegularFile(dir.resolve("requirements.txt")));
        assertTrue(Files.isRegularFile(dir.resolve(".gitignore")));
        assertTrue(Files.isRegularFile(dir.resolve("README.md")));
        assertEquals(Optional.of(dir.resolve("main.py")), TEMPLATE.openAfterCreating(dir));
    }

    @Test
    void theScriptIsRunnableAndNamesTheProject(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner", Map.of());
        String script = Files.readString(dir.resolve("main.py"));

        assertTrue(script.contains("def main()"), script);
        assertTrue(script.contains("Hello from Trip Planner"), script);
        assertTrue(script.contains("__name__"), "the script runs when python runs it");
    }

    @Test
    void theGitignoreKeepsTheUsualSuspects(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "app", Map.of());
        String ignore = Files.readString(dir.resolve(".gitignore"));

        assertTrue(ignore.contains("__pycache__"), ignore);
        assertTrue(ignore.contains(".venv"), ignore);
    }
}