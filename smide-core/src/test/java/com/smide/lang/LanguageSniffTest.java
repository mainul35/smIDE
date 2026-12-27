package com.smide.lang;

import com.smide.api.lang.Highlighter;
import com.smide.api.lang.LanguageSupport;
import com.smide.core.ExtensionRegistry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A file whose name says nothing.
 *
 * <p>Almost every language is claimed by its name or extension alone, and that is enough
 * for the overwhelming majority of files. But some files are a language whatever they are
 * called - XML above all - and for those a language can claim by content instead. This is
 * the mechanism the XML plugin hangs its {@code .iml}, {@code .project} and unknown
 * extensions on.
 */
class LanguageSniffTest {

    /** A language that claims a file by its content when its name says nothing. */
    private static final class SniffingLanguage implements LanguageSupport {
        @Override
        public String id() {
            return "sniffed";
        }

        @Override
        public String displayName() {
            return "Sniffed";
        }

        @Override
        public Set<String> extensions() {
            return Set.of("sniffed");
        }

        @Override
        public Highlighter highlighter() {
            return Highlighter.NONE;
        }

        @Override
        public boolean matchesContent(byte[] head) {
            return new String(head, StandardCharsets.UTF_8).stripLeading().startsWith("<?xml");
        }
    }

    /** A language that claims by name only, the way almost every language does. */
    private static final class NamedLanguage implements LanguageSupport {
        @Override
        public String id() {
            return "named";
        }

        @Override
        public String displayName() {
            return "Named";
        }

        @Override
        public Set<String> extensions() {
            return Set.of("named");
        }

        @Override
        public Highlighter highlighter() {
            return Highlighter.NONE;
        }
    }

    private static LanguageRegistry registryWith(LanguageSupport... languages) {
        ExtensionRegistry registry = new ExtensionRegistry();
        for (LanguageSupport l : languages) {
            registry.addLanguage(l);
        }
        return new LanguageRegistry(registry);
    }

    @Test
    void aFileWithAnUnknownExtensionIsClaimedByItsContent(@TempDir Path dir) throws IOException {
        Path module = dir.resolve("module.iml");
        Files.write(module, "<?xml version=\"1.0\"?>\n<module/>\n".getBytes(StandardCharsets.UTF_8));

        Optional<LanguageSupport> language = registryWith(new SniffingLanguage()).forFile(module);

        assertTrue(language.isPresent(), "the content claimed it");
        assertEquals("sniffed", language.get().id());
    }

    @Test
    void aNameMatchWinsOverContent(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("thing.named");
        Files.write(file, "<?xml version=\"1.0\"?>".getBytes(StandardCharsets.UTF_8));

        Optional<LanguageSupport> language =
                registryWith(new NamedLanguage(), new SniffingLanguage()).forFile(file);

        assertTrue(language.isPresent());
        assertEquals("named", language.get().id(), "the name is the stronger claim");
    }

    @Test
    void aFileWhoseContentMatchesNothingStaysUnclaimed(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("mystery.zzz");
        Files.write(file, "just some text\n".getBytes(StandardCharsets.UTF_8));

        assertFalse(registryWith(new SniffingLanguage()).forFile(file).isPresent());
    }

    @Test
    void aDirectoryIsNotClaimed(@TempDir Path dir) {
        assertFalse(registryWith(new SniffingLanguage()).forFile(dir).isPresent());
    }
}