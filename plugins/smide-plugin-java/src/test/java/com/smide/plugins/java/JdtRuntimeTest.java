package com.smide.plugins.java;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reading the Java version a JDT build needs, and saying so before it is started.
 *
 * <p>Reported as Ctrl+click doing nothing in a test class. It was: the installed build needs
 * Java 25, the newest JDK on that machine is 21, and the server exits with code 13 a second and
 * a half after it starts. Everything the IDE said about it afterwards was wrong - a timeout
 * after two minutes, and a status bar reading "not installed" of a server installed in November.
 */
class JdtRuntimeTest {

    /** What org.eclipse.core.filesystem actually says - the bundle that stopped the server. */
    @Test
    void theOldSpellingIsReadBecauseThatIsTheOneThatBitUs() {
        assertEquals(25, JdtRuntime.requiredByManifest(null, "JavaSE-25"));
        assertEquals(17, JdtRuntime.requiredByManifest("", "JavaSE-17"));
        assertEquals(8, JdtRuntime.requiredByManifest(null, "JavaSE-1.8"), "1.8 is Java 8");
    }

    @Test
    void andTheNewOne() {
        assertEquals(25, JdtRuntime.requiredByManifest(
                "osgi.ee; filter:=\"(&(osgi.ee=JavaSE)(version=25))\"", null));
        assertEquals(11, JdtRuntime.requiredByManifest(
                "osgi.ee;filter:=\"(&(osgi.ee=JavaSE)(version>=11))\"", null));
        assertEquals(21, JdtRuntime.requiredByManifest(
                "osgi.ee; filter:=\"(&(osgi.ee=JavaSE)(version=21))\","
                        + "osgi.extender; filter:=\"(osgi.extender=osgi.serviceloader.registrar)\"", null));
    }

    @Test
    void aBundleThatSaysNothingAsksForNothing() {
        assertEquals(0, JdtRuntime.requiredByManifest(null, null));
        assertEquals(0, JdtRuntime.requiredByManifest("osgi.extender; filter:=\"(x=1)\"", ""));
        // Not a Java version at all: an OSGi framework version.
        assertEquals(0, JdtRuntime.requiredByManifest(
                "osgi.ee; filter:=\"(&(osgi.ee=OSGi/Minimum)(version=1.2))\"", null));
    }

    @Test
    void aBuildThatNeedsMoreJavaThanIsHereSaysSoInNumbers() {
        String said = JdtRuntime.tooOld("jdt-language-server-latest.tar.gz", 25, 21,
                Path.of("C:\\Program Files\\Eclipse Adoptium\\jdk-21.0.12.8-hotspot"));

        assertNotNull(said);
        assertTrue(said.contains("needs Java 25"), said);
        assertTrue(said.contains("Java 21"), said);
        assertTrue(said.contains("jdk-21.0.12.8-hotspot"), "which JDK, so it can be replaced");
        assertTrue(said.contains(JavaTools.JDK_HOME), "and how to point it somewhere else");
    }

    @Test
    void andOtherwiseNothingIsSaidAtAll() {
        assertNull(JdtRuntime.tooOld("build", 25, 25, null), "exactly enough is enough");
        assertNull(JdtRuntime.tooOld("build", 25, 26, null));
        // Nothing was read out of the bundles: a reason to say nothing, not to refuse to start.
        assertNull(JdtRuntime.tooOld("build", 0, 21, null));
        assertNull(JdtRuntime.tooOld("build", 25, 0, null));
    }

    @Test
    void aDirectoryWithNoServerInItAsksForNothing(@org.junit.jupiter.api.io.TempDir Path empty) {
        assertEquals(0, JdtRuntime.requiredJava(empty), "nothing installed, nothing to refuse");
    }
}
