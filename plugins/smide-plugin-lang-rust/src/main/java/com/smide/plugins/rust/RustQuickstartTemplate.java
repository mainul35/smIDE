package com.smide.plugins.rust;

import com.smide.api.Ide;
import com.smide.api.project.NewProjectTemplate;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** A Cargo crate with one binary, ready for cargo run. */
public final class RustQuickstartTemplate implements NewProjectTemplate {

    @Override
    public String id() {
        return "rust.quickstart";
    }

    @Override
    public String displayName() {
        return "Rust";
    }

    @Override
    public String description() {
        return "A Cargo crate: Cargo.toml and a main binary, ready to run with cargo run.";
    }

    @Override
    public String iconLiteral() {
        return "mdi2l-language-rust";
    }

    @Override
    public Node form(Map<String, String> values) {
        return new Label();
    }

    @Override
    public void generate(Ide ide, Path location, String name, Map<String, String> values) throws Exception {
        String crate = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("^-+|-+$", "");
        Files.createDirectories(location.resolve("src"));
        Files.writeString(location.resolve("Cargo.toml"), """
                [package]
                name = "%s"
                version = "0.1.0"
                edition = "2021"
                """.formatted(crate));
        Files.writeString(location.resolve("src/main.rs"), """
                fn main() {
                    println!("Hello from %s");
                }
                """.formatted(name));
        Files.writeString(location.resolve(".gitignore"), "/target\n.smide/\n");
        Files.writeString(location.resolve("README.md"),
                "# " + name + "\n\n```bash\ncargo run\n```\n");
    }

    @Override
    public Optional<Path> openAfterCreating(Path location) {
        return Optional.of(location.resolve("src").resolve("main.rs"));
    }
}