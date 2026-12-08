package com.smide.plugins.java;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What Java version an installed JDT Language Server build needs to run on.
 *
 * <p>It is not a question anybody should have to ask, and for a long time nobody did: the server
 * was downloaded, it ran, and that was that. Then a snapshot arrived whose bundles require Java
 * 25. Run on anything older, OSGi cannot resolve {@code org.eclipse.core.filesystem}, and
 * everything that depends on it - which is the whole server - fails to resolve with it. The
 * process exits with code 13 about a second and a half after it starts, having printed one line
 * on standard output pointing at a log file inside the install directory.
 *
 * <p>Nothing downstream of that made any sense. The IDE waited its two minutes for an initialize
 * that could never come and called it a timeout; the status bar said the server was not
 * installed, which it plainly was; and Java completion, errors and Ctrl+click navigation were
 * all simply gone, with nothing on screen connecting any of it to a Java version. So the version
 * is read out of the bundles before the server is started, and said out loud.
 *
 * <p>Read from the manifests rather than from a number written down here, because it is a
 * property of the build that was downloaded - which changes under us, by design, since the
 * install takes the latest snapshot.
 */
final class JdtRuntime {

    /**
     * The OSGi execution environment a bundle demands.
     *
     * <p>{@code Require-Capability: osgi.ee; filter:="(&(osgi.ee=JavaSE)(version=25))"}, with
     * {@code version>=} and quoted forms about as common. The oldest bundles say it the old way,
     * in {@code Bundle-RequiredExecutionEnvironment: JavaSE-17}.
     */
    private static final Pattern CAPABILITY = Pattern.compile(
            "osgi\\.ee\\s*=\\s*JavaSE\\)?\\s*\\(\\s*version\\s*(?:>=|=)\\s*\"?([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern OLD_STYLE = Pattern.compile("JavaSE-([0-9]+(?:\\.[0-9]+)?)");

    private JdtRuntime() {
    }

    /**
     * The highest Java version any bundle of this install asks for, or 0 when nothing says.
     *
     * <p>Every bundle is read, because the one that stops the server starting is not the one
     * anybody would think to look at: here it was the file system bundle, three levels below
     * anything named Java. Reading a hundred and fifty manifests costs a few hundred
     * milliseconds, once, against a server start that takes seconds.
     */
    static int requiredJava(Path home) {
        Path plugins = home.resolve("plugins");
        if (!Files.isDirectory(plugins)) {
            return 0;
        }
        int needed = 0;
        try (Stream<Path> jars = Files.list(plugins)) {
            for (Path jar : jars.filter(p -> p.toString().endsWith(".jar")).toList()) {
                needed = Math.max(needed, requiredBy(jar));
            }
        } catch (IOException | RuntimeException e) {
            return needed;
        }
        return needed;
    }

    private static int requiredBy(Path jar) {
        try (JarFile file = new JarFile(jar.toFile())) {
            Manifest manifest = file.getManifest();
            if (manifest == null) {
                return 0;
            }
            String required = manifest.getMainAttributes().getValue("Require-Capability");
            int needed = versionIn(CAPABILITY, required);
            if (needed == 0) {
                needed = versionIn(OLD_STYLE,
                        manifest.getMainAttributes().getValue("Bundle-RequiredExecutionEnvironment"));
            }
            return needed;
        } catch (IOException | RuntimeException e) {
            // A jar that cannot be read says nothing about Java versions; the rest still can.
            return 0;
        }
    }

    /** The highest version this pattern finds in the text, or 0. Visible for testing. */
    static int versionIn(Pattern pattern, String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        int highest = 0;
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            highest = Math.max(highest, feature(m.group(1)));
        }
        return highest;
    }

    /** "25" is 25; "1.8" is 8, which is how the old environments are written. */
    private static int feature(String version) {
        try {
            if (version.startsWith("1.")) {
                return Integer.parseInt(version.substring(2));
            }
            int dot = version.indexOf('.');
            return Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** What a manifest line asks for: both spellings, for a test and for one call site. */
    static int requiredByManifest(String requireCapability, String oldStyle) {
        int needed = versionIn(CAPABILITY, requireCapability);
        return needed > 0 ? needed : versionIn(OLD_STYLE, oldStyle);
    }

    /**
     * Why this build cannot run on this JDK, or null when it can.
     *
     * @param needed  what the bundles ask for; zero means nothing said, so nothing is refused
     * @param running the version of the newest JDK that would be used to run it
     */
    static String tooOld(String build, int needed, int running, Path jdk) {
        if (needed <= 0 || running <= 0 || running >= needed) {
            return null;
        }
        return "The JDT Language Server build installed (" + build + ") needs Java " + needed
                + " to run on, and the newest JDK smIDE can find is Java " + running
                + (jdk == null ? "" : " at " + jdk) + "."
                + "\n\nIt is a separate thing from the JDK your projects build against, which can"
                + " stay as old as it likes: this one only runs the server. Install a Java "
                + needed + " or newer, or point " + JavaTools.JDK_HOME + " in settings.json at"
                + " one, and Java completion, errors and Ctrl+click navigation come back.";
    }
}
