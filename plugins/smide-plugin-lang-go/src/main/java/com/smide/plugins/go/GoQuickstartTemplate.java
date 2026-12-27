package com.smide.plugins.go;

import com.smide.api.Ide;
import com.smide.api.project.NewProjectTemplate;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** A Go module with one program, one test and a go.mod the gopls can load. */
public final class GoQuickstartTemplate implements NewProjectTemplate {

    @Override
    public String id() {
        return "go.quickstart";
    }

    @Override
    public String displayName() {
        return "Go";
    }

    @Override
    public String description() {
        return "A Go module: go.mod, a main program and a test, ready to run with go run.";
    }

    @Override
    public String iconLiteral() {
        return "mdi2l-language-go";
    }

    @Override
    public Node form(Map<String, String> values) {
        return new Label();
    }

    @Override
    public void generate(Ide ide, Path location, String name, Map<String, String> values) throws Exception {
        String module = sanitize(name);
        Files.writeString(location.resolve("go.mod"),
                "module " + module + "\n\ngo 1.23\n");
        Files.writeString(location.resolve("main.go"), """
                package main

                import "fmt"

                func main() {
                    fmt.Println("Hello from %s")
                }
                """.formatted(name));
        Files.writeString(location.resolve("main_test.go"), """
                package main

                import "testing"

                func TestRuns(t *testing.T) {
                    main()
                }
                """);
        Files.writeString(location.resolve("README.md"),
                "# " + name + "\n\n```bash\ngo run .\ngo test ./...\n```\n");
    }

    /** A module path Go accepts: lower-case, no spaces, no leading or trailing dash. */
    static String sanitize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    @Override
    public Optional<Path> openAfterCreating(Path location) {
        return Optional.of(location.resolve("main.go"));
    }
}