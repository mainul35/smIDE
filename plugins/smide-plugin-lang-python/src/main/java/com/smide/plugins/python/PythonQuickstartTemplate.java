package com.smide.plugins.python;

import com.smide.api.Ide;
import com.smide.api.project.NewProjectTemplate;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/** A Python project with one script to run and a requirements file to grow. */
public final class PythonQuickstartTemplate implements NewProjectTemplate {

    @Override
    public String id() {
        return "python.quickstart";
    }

    @Override
    public String displayName() {
        return "Python";
    }

    @Override
    public String description() {
        return "A Python project: a main script, a requirements file and a README, ready to run.";
    }

    @Override
    public String iconLiteral() {
        return "mdi2l-language-python";
    }

    @Override
    public Node form(Map<String, String> values) {
        return new Label();
    }

    @Override
    public void generate(Ide ide, Path location, String name, Map<String, String> values) throws Exception {
        Files.writeString(location.resolve("main.py"), """
                def main() -> None:
                    print("Hello from %s")


                if __name__ == "__main__":
                    main()
                """.formatted(name));
        Files.writeString(location.resolve("requirements.txt"),
                "# One dependency per line; the Python plugin flags the ones not installed.\n");
        Files.writeString(location.resolve(".gitignore"),
                "__pycache__/\n*.pyc\n.venv/\n.smide/\n");
        Files.writeString(location.resolve("README.md"),
                "# " + name + "\n\n```bash\npython main.py\n```\n");
    }

    @Override
    public Optional<Path> openAfterCreating(Path location) {
        return Optional.of(location.resolve("main.py"));
    }
}