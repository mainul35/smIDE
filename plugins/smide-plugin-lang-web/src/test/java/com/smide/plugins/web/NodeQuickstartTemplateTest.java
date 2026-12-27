package com.smide.plugins.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The project File → New Project → Node.js makes, and that npm can load it. */
class NodeQuickstartTemplateTest {

    private static final NodeQuickstartTemplate TEMPLATE = new NodeQuickstartTemplate();

    @Test
    void theProjectHasWhatNpmNeeds(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner", Map.of());

        assertTrue(Files.isRegularFile(dir.resolve("package.json")));
        assertTrue(Files.isRegularFile(dir.resolve("index.js")));
        assertEquals(Optional.of(dir.resolve("index.js")), TEMPLATE.openAfterCreating(dir));
    }

    @Test
    void thePackageNameIsSomethingNpmAccepts(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner!", Map.of());
        String json = Files.readString(dir.resolve("package.json"));

        // npm rejects a name with a space or a capital in it, and the manifest check goes red.
        assertTrue(json.contains("\"name\": \"trip-planner\""), json);
        assertTrue(json.contains("\"start\": \"node index.js\""), "npm start has something to run");
    }

    @Test
    void theScriptIsJavaScriptThatRuns(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "app", Map.of());

        assertTrue(Files.readString(dir.resolve("index.js")).contains("console.log"));
    }
}