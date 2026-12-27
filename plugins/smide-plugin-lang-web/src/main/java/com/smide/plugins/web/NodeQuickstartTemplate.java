package com.smide.plugins.web;

import com.smide.api.Ide;
import com.smide.api.project.NewProjectTemplate;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** A Node.js project with one script to run and a package.json the npm importer reads. */
public final class NodeQuickstartTemplate implements NewProjectTemplate {

    @Override
    public String id() {
        return "node.quickstart";
    }

    @Override
    public String displayName() {
        return "Node.js";
    }

    @Override
    public String description() {
        return "A Node.js project: package.json with a start script and an index.js, ready to run.";
    }

    @Override
    public String iconLiteral() {
        return "mdi2l-language-javascript";
    }

    @Override
    public Node form(Map<String, String> values) {
        return new Label();
    }

    @Override
    public void generate(Ide ide, Path location, String name, Map<String, String> values) throws Exception {
        String pkgName = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        Files.writeString(location.resolve("package.json"), """
                {
                  "name": "%s",
                  "version": "0.1.0",
                  "private": true,
                  "scripts": {
                    "start": "node index.js"
                  }
                }
                """.formatted(pkgName));
        Files.writeString(location.resolve("index.js"), """
                console.log("Hello from %s");
                """.formatted(name));
        Files.writeString(location.resolve(".gitignore"), "node_modules/\n.smide/\n");
        Files.writeString(location.resolve("README.md"),
                "# " + name + "\n\n```bash\nnpm start\n```\n");
    }

    @Override
    public Optional<Path> openAfterCreating(Path location) {
        return Optional.of(location.resolve("index.js"));
    }
}