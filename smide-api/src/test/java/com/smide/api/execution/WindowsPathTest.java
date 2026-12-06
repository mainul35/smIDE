package com.smide.api.execution;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The PATH a program started now would be given, against the one this program was given.
 *
 * <p>Reported as the assistant saying Maven was not installed while {@code mvn -v}
 * answered in the terminal of the same window. Maven had been added to the PATH after the
 * IDE was started; Windows hands a process its environment once and never mentions it
 * again, and this machine had no PowerShell profile, so asking the shell answered with
 * the same stale copy.
 */
class WindowsPathTest {

    private static Map<String, String> environment() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("USERPROFILE", "C:\\Users\\dev");
        out.put("SystemRoot", "C:\\Windows");
        return out;
    }

    @Test
    void theValueIsReadOutOfWhatRegQueryPrints() {
        String printed = "\r\n"
                + "HKEY_CURRENT_USER\\Environment\r\n"
                + "    Path    REG_EXPAND_SZ    C:\\tools\\apache-maven-3.9.16\\bin;C:\\Users\\dev\\bin\r\n";

        assertEquals("C:\\tools\\apache-maven-3.9.16\\bin;C:\\Users\\dev\\bin",
                WindowsPath.valueIn(printed));
    }

    @Test
    void andNothingIsReadOutOfAKeyThatHasNoPath() {
        assertEquals("", WindowsPath.valueIn(
                "ERROR: The system was unable to find the specified registry key or value."));
        assertEquals("", WindowsPath.valueIn(""));
        assertEquals("", WindowsPath.valueIn(null));
    }

    @Test
    void anotherValueBeginningWithPathIsNotThePath() {
        String printed = "    PATHEXT    REG_SZ    .COM;.EXE\r\n"
                + "    Path    REG_SZ    C:\\real\r\n";

        assertEquals("C:\\real", WindowsPath.valueIn(printed),
                "PATHEXT starts with Path and is not it");
    }

    @Test
    void storedVariablesAreExpandedTheWayWindowsExpandsThem() {
        assertEquals("C:\\Users\\dev\\bin;C:\\Windows\\system32",
                WindowsPath.expand("%USERPROFILE%\\bin;%SystemRoot%\\system32", environment()));
    }

    @Test
    void aNameNothingAnswersToIsLeftAsItStands() {
        // An entry that matches no folder is harmless; a PATH cut short at that point is not.
        assertEquals("C:\\a;%NOTHING%\\b;C:\\Windows",
                WindowsPath.expand("C:\\a;%NOTHING%\\b;%SystemRoot%", environment()));
    }

    @Test
    void theNameHasNoCase() {
        assertEquals("C:\\Users\\dev", WindowsPath.expand("%userprofile%", environment()));
    }

    @Test
    void whatIsStoredIsAddedToWhatWeHaveRatherThanReplacingIt() {
        String inherited = "C:\\Windows;C:\\Users\\dev\\only-in-this-session";
        String stored = "C:\\Windows;C:\\tools\\apache-maven-3.9.16\\bin";

        String merged = WindowsPath.merge(inherited, stored);

        assertEquals("C:\\Windows;C:\\Users\\dev\\only-in-this-session;"
                + "C:\\tools\\apache-maven-3.9.16\\bin", merged);
    }

    @Test
    void aFolderAlreadyThereIsNotAddedHoweverItIsSpelled() {
        String merged = WindowsPath.merge("C:\\Tools\\Bin", "c:\\tools\\bin\\;C:/tools/bin");

        assertEquals("C:\\Tools\\Bin", merged, "one folder, three spellings");
    }

    @Test
    void whatWeAlreadyHadIsPassedThroughUntouched() {
        // Duplicates, blanks and order are the developer's; something may depend on them,
        // and the promise here is only that the PATH can gain a place to look.
        assertEquals("C:\\a;;  ;C:\\b;C:\\a\\;C:\\c",
                WindowsPath.merge("C:\\a;;  ;C:\\b;C:\\a\\", "C:\\c;C:\\b"));
    }

    @Test
    void andNothingToAddLeavesItExactlyAsItWas() {
        assertEquals("C:\\a;;  ;C:\\b", WindowsPath.merge("C:\\a;;  ;C:\\b", null));
        assertEquals("C:\\a;C:\\b", WindowsPath.merge("C:\\a;C:\\b", "   "));
        assertEquals("C:\\a;C:\\b", WindowsPath.merge("C:\\a;C:\\b", "C:\\A\\;c:\\b"));
    }

    @Test
    void aTrailingSeparatorDoesNotBecomeAnEmptyEntry() {
        assertEquals("C:\\a;C:\\c", WindowsPath.merge("C:\\a;", "C:\\c"));
    }

    @Test
    void onThisMachineTheStoredPathIsReadableAndSaysSomething() {
        // Only on Windows, and only that it answered: what is in it belongs to whoever runs it.
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            return;
        }
        String stored = WindowsPath.stored(System.getenv());

        assertFalse(stored.isBlank(), "the registry holds a PATH on every Windows machine");
        assertTrue(stored.toLowerCase(java.util.Locale.ROOT).contains("windows"),
                "and it has Windows' own folders in it: " + stored);
        assertFalse(stored.contains("%"), "fully expanded: " + stored);
    }
}
