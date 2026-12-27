package com.smide.plugins.rust;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The project File → New Project → Rust makes, and that Cargo can load it. */
class RustQuickstartTemplateTest {

    private static final RustQuickstartTemplate TEMPLATE = new RustQuickstartTemplate();

    @Test
    void theCrateHasWhatCargoNeeds(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner", Map.of());

        assertTrue(Files.isRegularFile(dir.resolve("Cargo.toml")));
        assertTrue(Files.isRegularFile(dir.resolve("src").resolve("main.rs")));
        assertEquals(Optional.of(dir.resolve("src").resolve("main.rs")), TEMPLATE.openAfterCreating(dir));
    }

    @Test
    void theCrateNameIsSomethingCargoAccepts(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "Trip Planner!", Map.of());
        String toml = Files.readString(dir.resolve("Cargo.toml"));

        // Cargo crate names are lower-case with dashes; a space in one is an error, not a warning.
        assertTrue(toml.contains("name = \"trip-planner\""), toml);
        assertTrue(toml.contains("edition = \"2021\""), toml);
    }

    @Test
    void theBinaryIsABinary(@TempDir Path dir) throws Exception {
        TEMPLATE.generate(null, dir, "app", Map.of());

        assertTrue(Files.readString(dir.resolve("src").resolve("main.rs")).contains("fn main()"));
    }
}