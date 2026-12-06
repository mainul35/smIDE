package com.smide.plugins.java.run;

import com.smide.api.Ide;
import com.smide.api.execution.BaseRunConfiguration;
import com.smide.api.execution.Forms;
import com.smide.api.execution.ExecutionMode;
import com.smide.api.execution.ProcessSpec;
import com.smide.api.execution.RunConfiguration;
import com.smide.api.execution.RunConfigurationType;
import com.smide.api.workspace.Workspace;
import com.smide.plugins.java.JavaProjectInfo;
import com.smide.plugins.java.JavaProjectRegistry;
import com.smide.plugins.java.JavaTools;
import javafx.scene.Node;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Runs tests through Surefire ({@code mvn test -Dtest=...}) or Gradle ({@code test --tests}). */
public final class JUnitRunType implements RunConfigurationType {

    public static final String ID = "java.junit";

    private final Ide ide;
    private final JavaProjectRegistry registry;

    public JUnitRunType(Ide ide, JavaProjectRegistry registry) {
        this.ide = ide;
        this.registry = registry;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "JUnit";
    }

    @Override
    public String iconLiteral() {
        return "fth-check-square";
    }

    @Override
    public RunConfiguration create(Workspace workspace) {
        return new Config(workspace);
    }

    @Override
    public List<RunConfiguration> detect(Workspace workspace) {
        Optional<JavaProjectInfo> info = registry.get(workspace);
        if (info.isEmpty()) {
            return List.of();
        }
        List<RunConfiguration> out = new ArrayList<>();
        if (!info.get().testClasses().isEmpty()) {
            Config all = new Config(workspace);
            all.setName("All tests");
            all.temporary();
            out.add(all);
        }
        for (JavaProjectInfo.RunnableClass rc : info.get().testClasses()) {
            Config c = new Config(workspace);
            c.setName(rc.simpleName());
            c.set("testClass", rc.fqn());
            c.set("module", Forms.relative(workspace.root(), rc.moduleRoot()));
            c.temporary();
            out.add(c);
        }
        return out;
    }

    /** A test annotation at the start of a line: JUnit 5's, and JUnit 4's plain {@code @Test}. */
    private static final java.util.regex.Pattern TEST_ANNOTATION = java.util.regex.Pattern.compile(
            "^[ \\t]*@(?:[\\w.]*\\.)?(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\\b",
            java.util.regex.Pattern.MULTILINE);

    /** A name with a bracket after it that is not an annotation's: the method being declared. */
    private static final java.util.regex.Pattern CALLABLE =
            java.util.regex.Pattern.compile("(?<![@\\w.])(\\w+)\\s*\\(");

    private static final java.util.regex.Pattern CLASS_DECLARATION =
            java.util.regex.Pattern.compile("^[ \\t]*(?:[\\w@]+\\s+)*(?:class|record)\\s+(\\w+)",
                    java.util.regex.Pattern.MULTILINE);

    private static final java.util.regex.Pattern PACKAGE =
            java.util.regex.Pattern.compile("^[ \\t]*package\\s+([\\w.]+)\\s*;",
                    java.util.regex.Pattern.MULTILINE);

    /** Words that can stand before a bracket without being a method being declared. */
    private static final java.util.List<String> NOT_A_METHOD = List.of(
            "if", "for", "while", "switch", "catch", "return", "new", "synchronized", "do", "assert");

    /**
     * An icon beside the class and beside every test in it.
     *
     * <p>Reported as missing, and it was: a test file is the one kind of file where
     * running a single thing from the gutter matters most, and the only way to run one
     * test was to write a configuration by hand. The class icon runs the detected
     * configuration of that name when the import has seen the class, so a class path
     * worked out by the import still applies; a method icon runs that method alone.
     */
    @Override
    public List<com.smide.api.execution.RunMarker> markers(Workspace workspace, Path file, String text) {
        if (!file.getFileName().toString().endsWith(".java") || !file.startsWith(workspace.root())) {
            return List.of();
        }
        java.util.regex.Matcher annotation = TEST_ANNOTATION.matcher(text);
        java.util.LinkedHashMap<String, Integer> methods = new java.util.LinkedHashMap<>();
        while (annotation.find()) {
            String name = methodAfter(text, annotation.end());
            if (name != null) {
                methods.putIfAbsent(name, com.smide.api.execution.RunMarker.lineOf(text,
                        text.indexOf(name + "(", annotation.end())));
            }
        }
        if (methods.isEmpty()) {
            return List.of();
        }
        String simple = file.getFileName().toString().replaceFirst("\\.java$", "");
        java.util.regex.Matcher pkg = PACKAGE.matcher(text);
        String fqn = pkg.find() ? pkg.group(1) + "." + simple : simple;
        String module = Forms.relative(workspace.root(),
                ApplicationRunType.moduleOf(workspace.root(), file));

        List<com.smide.api.execution.RunMarker> out = new ArrayList<>();
        java.util.regex.Matcher declaration = CLASS_DECLARATION.matcher(text);
        while (declaration.find()) {
            if (declaration.group(1).equals(simple)) {
                out.add(new com.smide.api.execution.RunMarker(
                        com.smide.api.execution.RunMarker.lineOf(text, declaration.start(1)),
                        simple, () -> config(workspace, simple, fqn, "", module)));
                break;
            }
        }
        methods.forEach((name, line) -> out.add(new com.smide.api.execution.RunMarker(
                line, simple + "." + name + "()",
                () -> config(workspace, simple + "." + name + "()", fqn, name, module))));
        return out;
    }

    /** The name of the method an annotation is on, or null when the file stops first. */
    private static String methodAfter(String text, int from) {
        java.util.regex.Matcher m = CALLABLE.matcher(text);
        m.region(from, text.length());
        while (m.find()) {
            String name = m.group(1);
            if (!NOT_A_METHOD.contains(name)) {
                return name;
            }
        }
        return null;
    }

    private Config config(Workspace workspace, String name, String testClass, String method,
                          String module) {
        Config c = new Config(workspace);
        c.setName(name);
        c.set("testClass", testClass);
        if (!method.isEmpty()) {
            c.set("method", method);
        }
        c.set("module", module);
        c.temporary();
        return c;
    }

    @Override
    public Node editor(RunConfiguration configuration) {
        Config c = (Config) configuration;
        GridPane grid = Forms.grid();
        List<String> tests = registry.get(c.workspace()).map(i -> i.testClasses().stream()
                .map(JavaProjectInfo.RunnableClass::fqn).toList()).orElse(List.of());
        Forms.combo(grid, 0, "Test class (blank = all)", c, "testClass", tests);
        Forms.text(grid, 1, "Method (optional)", c, "method", "");
        Forms.text(grid, 2, "Module (relative)", c, "module", "root module");
        Forms.text(grid, 3, "Extra arguments", c, "extra", "-Dspring.profiles.active=test");
        return new VBox(8, grid, Forms.note("Maven: mvn test -Dtest=Class#method. Gradle: gradle test --tests Class.method."));
    }

    private final class Config extends BaseRunConfiguration {
        Config(Workspace workspace) {
            super(JUnitRunType.this, workspace);
        }

        @Override
        public ProcessSpec prepare(Ide ide, ExecutionMode mode) {
            JavaProjectInfo info = registry.get(workspace).orElse(null);
            String testClass = get("testClass", "");
            String method = get("method", "");
            List<String> cmd;
            MavenLayout maven = null;
            if (info != null && info.isGradle()) {
                cmd = JavaTools.gradle(ide, info.buildRoot());
                cmd.add("test");
                if (!testClass.isBlank()) {
                    cmd.add("--tests");
                    cmd.add(method.isBlank() ? testClass : testClass + "." + method);
                }
            } else {
                maven = MavenLayout.of(workspace.root(), moduleDir());
                cmd = maven.command(ide);
                cmd.add("-B");
                cmd.add("test");
                if (!testClass.isBlank()) {
                    cmd.add("-Dtest=" + testClass + (method.isBlank() ? "" : "#" + method));
                    cmd.add("-Dsurefire.failIfNoSpecifiedTests=false");
                }
            }
            cmd.addAll(Forms.splitArgs(get("extra", "")));
            return new ProcessSpec(name(), cmd, maven != null ? maven.directory()
                    : info != null ? info.buildRoot() : workspace.root(),
                    JavaTools.environment(JavaTools.launchJdk(ide, workspace, registry).home()));
        }
    }
}
