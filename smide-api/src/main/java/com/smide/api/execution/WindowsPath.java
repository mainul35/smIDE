package com.smide.api.execution;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The PATH Windows would give a program started now, rather than the one this program
 * was given when it started.
 *
 * <p>On Unix a shell reads a profile, and asking the shell for its environment is enough
 * to find what the developer has installed. Windows has no such thing. The PATH lives in
 * the registry; a process is handed a copy of it when it is created and never hears about
 * it again, and a shell started from that process inherits the same copy. So on a machine
 * with no PowerShell profile - which is most of them - asking the shell answers with
 * exactly what the IDE already had, however long ago that was.
 *
 * <p>Which is how this was reported: {@code mvn -v} answering with a version and a Maven
 * home in the terminal, while the assistant in the same window said Maven was not on the
 * PATH. Both were right. Maven had been added to the user's PATH in the registry after
 * the IDE was started, the terminal window was opened afterwards and had it, and the IDE
 * was still carrying the environment it was launched with. Short of restarting the IDE,
 * nothing the IDE could ask would have found it.
 *
 * <p>So the stored PATH is read instead - machine first, then user, which is the order
 * Windows itself joins them in - and added to what we have. Added, not substituted: a
 * profile or a terminal session may have put something on the PATH that was never stored,
 * and that is just as real. The result is everything either of them knows about, in the
 * order the running process had them, which is the one a developer tuned.
 */
public final class WindowsPath {

    /** Where Windows keeps the two halves of the PATH. */
    private static final String MACHINE_KEY =
            "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment";
    private static final String USER_KEY = "HKCU\\Environment";

    /** {@code %USERPROFILE%} and friends, which the registry stores unexpanded. */
    private static final Pattern VARIABLE = Pattern.compile("%([^%]+)%");

    /** Reading two registry values is fast; a machine where it is not is not worth waiting for. */
    private static final long SECONDS = 10;

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    /** How long the registry's answer is taken to still be true. */
    private static final long FRESH_NANOS = TimeUnit.SECONDS.toNanos(5);

    /** What the registry last said, and when. */
    private record Remembered(String path, long at) {
    }

    private static volatile Remembered REMEMBERED;

    /** The clock, so a test can move time rather than wait for it. */
    static volatile java.util.function.LongSupplier now = System::nanoTime;

    private WindowsPath() {
    }

    /**
     * The inherited PATH with everything the registry knows about added to the end.
     *
     * <p>Unchanged off Windows, and unchanged when the registry cannot be read: this can
     * only ever add places to look, never take one away.
     */
    public static String enlarged(String inherited, Map<String, String> environment) {
        if (!WINDOWS) {
            return inherited;
        }
        return merge(inherited, stored(environment));
    }

    /**
     * The PATH as the registry holds it, expanded, or empty when it cannot be read.
     *
     * <p>Remembered for a few seconds. Two registry reads cost about sixty milliseconds
     * on the machine this was written on, which is nothing once and too much to pay for
     * every command when the assistant checks half a dozen in a row - and a PATH that
     * changed while the IDE was open is still noticed within those few seconds, which is
     * the whole point of reading it at all.
     */
    public static String stored(Map<String, String> environment) {
        Remembered last = REMEMBERED;
        if (last != null && now.getAsLong() - last.at() < FRESH_NANOS) {
            return last.path();
        }
        String machine = expand(read(MACHINE_KEY), environment);
        String user = expand(read(USER_KEY), environment);
        String path = machine.isEmpty() ? user
                : user.isEmpty() ? machine : machine + ";" + user;
        REMEMBERED = new Remembered(path, now.getAsLong());
        return path;
    }

    /** Forgets what the registry said, so the next question asks it again. */
    public static void forget() {
        REMEMBERED = null;
    }

    /**
     * The PATH we have, with anything from the stored one it does not already have.
     *
     * <p>The inherited PATH is passed through exactly as it came, duplicates, blanks and
     * all. It is the developer's, something may depend on its order, and this is not the
     * place to tidy it: the one promise worth keeping here is that a PATH can only gain
     * places to look. Only the entries being added are compared, and those without case
     * and without a trailing slash, because {@code C:\tools\bin} and {@code c:\tools\bin\}
     * are one folder and listing it twice helps nobody.
     */
    static String merge(String inherited, String extra) {
        if (extra == null || extra.isBlank()) {
            return inherited;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String entry : split(inherited)) {
            seen.add(normalise(entry));
        }
        List<String> adding = new ArrayList<>();
        for (String entry : split(extra)) {
            if (seen.add(normalise(entry))) {
                adding.add(entry);
            }
        }
        if (adding.isEmpty()) {
            return inherited;
        }
        String joined = String.join(";", adding);
        if (inherited == null || inherited.isBlank()) {
            return joined;
        }
        return inherited.endsWith(";") ? inherited + joined : inherited + ";" + joined;
    }

    private static List<String> split(String path) {
        List<String> out = new ArrayList<>();
        if (path == null) {
            return out;
        }
        for (String entry : path.split(";")) {
            String trimmed = entry.strip();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String normalise(String entry) {
        String out = entry.strip().toLowerCase(Locale.ROOT).replace('/', '\\');
        while (out.endsWith("\\") && out.length() > 1) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /**
     * {@code %NAME%} replaced by what the environment says, as Windows does when it hands
     * the value to a new process. A name nothing answers to is left as it stands, which
     * makes it an entry that matches no folder rather than a broken PATH.
     */
    static String expand(String value, Map<String, String> environment) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        Matcher m = VARIABLE.matcher(value);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String replacement = lookup(m.group(1), environment);
            m.appendReplacement(out, Matcher.quoteReplacement(
                    replacement == null ? m.group() : replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * Environment variable names do not have a case on Windows.
     *
     * <p>And a caller may hand over an environment that is only the handful of variables
     * it wants added, so what this process has is the second place to look: a stored PATH
     * is written in terms of {@code %SystemRoot%} whether or not the caller mentioned it.
     */
    private static String lookup(String name, Map<String, String> environment) {
        String found = in(name, environment);
        return found != null ? found : in(name, System.getenv());
    }

    private static String in(String name, Map<String, String> environment) {
        if (environment == null) {
            return null;
        }
        String direct = environment.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** The {@code Path} value under a key, by asking {@code reg.exe}, which is always there. */
    private static String read(String key) {
        Process process = null;
        try {
            process = new ProcessBuilder("reg.exe", "query", key, "/v", "Path")
                    .redirectErrorStream(true)
                    .start();
            process.getOutputStream().close();
            String printed = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
            if (!process.waitFor(SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) {
                return "";
            }
            return valueIn(printed);
        } catch (IOException | RuntimeException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * The value out of what {@code reg query} prints.
     *
     * <p>The line is three columns separated by runs of spaces - name, type, value - and
     * the value is everything after the type, semicolons, spaces and all.
     */
    static String valueIn(String printed) {
        if (printed == null) {
            return "";
        }
        for (String line : printed.split("\r?\n")) {
            String[] columns = line.strip().split("\\s{2,}|\\t+", 3);
            // The whole name, not the start of it: PATHEXT is also a value under this key
            // and is a list of extensions, which as a PATH is nonsense.
            if (columns.length == 3 && columns[0].equalsIgnoreCase("Path")
                    && columns[1].startsWith("REG_")) {
                return columns[2].strip();
            }
        }
        return "";
    }
}
