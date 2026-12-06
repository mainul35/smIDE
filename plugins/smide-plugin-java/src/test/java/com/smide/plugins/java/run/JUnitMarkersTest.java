package com.smide.plugins.java.run;

import com.smide.api.execution.RunMarker;
import com.smide.api.workspace.Workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The run icons beside a test class and beside each test in it.
 *
 * <p>Reported as missing: a test file is where running one thing from the gutter matters
 * most, and the only way to run a single test was to write a configuration by hand.
 */
class JUnitMarkersTest {

    private static final String TEST_FILE = String.join("\n",
            "package com.nomura;",
            "",
            "import org.junit.jupiter.api.Test;",
            "import static org.junit.jupiter.api.Assertions.assertEquals;",
            "",
            "class SolutionTest {",
            "",
            "    @Test",
            "    void testFirstExample() {",
            "        Solution solution = new Solution();",
            "        assertEquals(5, solution.solution(new int[] {1, 3, 6, 4, 1, 2}));",
            "    }",
            "",
            "    @Test",
            "    void testSecondExample() {",
            "        if (true) {",
            "            assertEquals(4, 4);",
            "        }",
            "    }",
            "}",
            "");

    private List<RunMarker> markersFor(Path root, String name, String text) throws IOException {
        Path file = root.resolve("src/test/java/com/nomura").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        return new JUnitRunType(null, new com.smide.plugins.java.JavaProjectRegistry())
                .markers(workspace(root), file, text);
    }

    /** Marker name to the line it sits on. */
    private static Map<String, Integer> byName(List<RunMarker> markers) {
        return markers.stream().collect(Collectors.toMap(RunMarker::name, RunMarker::line));
    }

    @Test
    void thereIsOneForTheClassAndOneForEachTest(@TempDir Path root) throws IOException {
        Map<String, Integer> markers = byName(markersFor(root, "SolutionTest.java", TEST_FILE));

        assertEquals(3, markers.size(), markers.toString());
        assertEquals(5, markers.get("SolutionTest"), "the line the class is declared on");
        assertEquals(8, markers.get("SolutionTest.testFirstExample()"));
        assertEquals(14, markers.get("SolutionTest.testSecondExample()"));
    }

    @Test
    void andEachOneRunsWhatItSaysItDoes(@TempDir Path root) throws IOException {
        List<RunMarker> markers = markersFor(root, "SolutionTest.java", TEST_FILE);

        for (RunMarker marker : markers) {
            Map<String, String> settings = marker.configuration().get().toMap();
            assertEquals("com.nomura.SolutionTest", settings.get("testClass"), marker.name());
            if (marker.name().equals("SolutionTest")) {
                assertEquals(null, settings.get("method"), "the whole class, not one test");
            } else {
                assertTrue(marker.name().startsWith("SolutionTest." + settings.get("method") + "("),
                        marker.name() + " should run " + settings.get("method"));
            }
        }
    }

    @Test
    void aFileWithNoTestsInItGetsNone(@TempDir Path root) throws IOException {
        String plain = "package com.nomura;\n\nclass Solution {\n    int solution(int[] a) {\n"
                + "        if (a.length == 0) {\n            return 1;\n        }\n"
                + "        return 2;\n    }\n}\n";

        assertEquals(List.of(), markersFor(root, "Solution.java", plain));
    }

    @Test
    void theOtherKindsOfTestCountToo(@TempDir Path root) throws IOException {
        String text = String.join("\n",
                "package com.nomura;",
                "class ManyTest {",
                "    @ParameterizedTest",
                "    @ValueSource(ints = {1, 2, 3})",
                "    void eachValue(int n) { }",
                "    @RepeatedTest(5)",
                "    void againAndAgain() { }",
                "    @org.junit.jupiter.api.Test",
                "    void writtenOutInFull() { }",
                "}",
                "");

        Map<String, Integer> markers = byName(markersFor(root, "ManyTest.java", text));

        // An annotation's own brackets are not a method being declared: @ValueSource(ints = ...)
        assertEquals(4, markers.size(), markers.toString());
        assertEquals(4, markers.get("ManyTest.eachValue()"), "past the @ValueSource line");
        assertTrue(markers.containsKey("ManyTest.againAndAgain()"));
        assertTrue(markers.containsKey("ManyTest.writtenOutInFull()"));
    }

    @Test
    void aFileOutsideTheProjectGetsNone(@TempDir Path root, @TempDir Path elsewhere) throws IOException {
        Path file = elsewhere.resolve("SolutionTest.java");
        Files.writeString(file, TEST_FILE);

        assertEquals(List.of(), new JUnitRunType(null, new com.smide.plugins.java.JavaProjectRegistry())
                .markers(workspace(root), file, TEST_FILE));
    }

    /** A workspace that is only its root, which is all this asks of it. */
    private static Workspace workspace(Path root) {
        return (Workspace) java.lang.reflect.Proxy.newProxyInstance(
                Workspace.class.getClassLoader(), new Class<?>[] {Workspace.class},
                (proxy, method, args) -> "root".equals(method.getName()) ? root
                        : "name".equals(method.getName()) ? String.valueOf(root.getFileName()) : null);
    }
}
