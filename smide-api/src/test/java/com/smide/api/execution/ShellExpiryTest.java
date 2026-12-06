package com.smide.api.execution;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How long the IDE goes on believing what it was told.
 *
 * <p>The shell is asked once rather than once per command, which is right - a profile can
 * take a second to read - and used to mean once per run of the IDE. Install something at
 * lunchtime and the IDE kept saying it was not there until it was restarted, which is the
 * complaint this whole area exists to answer. So the answers grow old: the shell's after
 * ten minutes, the registry's after five seconds, and a shell that could not be asked at
 * all is left alone for half an hour, because the expensive failure is the one that hangs.
 *
 * <p>Time is moved rather than waited for; the clock in each class is there for this.
 */
class ShellExpiryTest {

    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);

    @BeforeEach
    @AfterEach
    void startFresh() {
        Shell.now = System::nanoTime;
        WindowsPath.now = System::nanoTime;
        Shell.forget();
    }

    /** Pretends the given number of minutes have gone by since the IDE started. */
    private static void after(long minutes) {
        long start = System.nanoTime();
        Shell.now = () -> start + minutes * MINUTE;
        WindowsPath.now = () -> start + minutes * MINUTE;
    }

    /**
     * Which answer this is, as a number.
     *
     * <p>Rather than the maps themselves: a failed {@code assertSame} prints both of them,
     * and an environment printed into a log is every variable the developer has, secrets
     * included. What is being tested is whether the shell was asked again, and that is one
     * number against another.
     */
    private static int which(Map<String, String> environment) {
        return System.identityHashCode(environment);
    }

    @Test
    void withinTheTenMinutesTheShellIsNotAskedAgain() {
        int once = which(Shell.environment(""));

        after(9);

        assertEquals(once, which(Shell.environment("")), "the shell was started a second time");
    }

    @Test
    void butAnOldEnoughAnswerIsAskedForAgain() {
        int once = which(Shell.environment(""));

        after(11);

        assertNotEquals(once, which(Shell.environment("")),
                "ten minutes on, the shell should have been asked again");
    }

    @Test
    void aShellThatCouldNotBeAskedIsLeftAloneForLonger() {
        // The costly failure is a profile that hangs: twenty seconds, every time it is tried.
        String missing = "there-is-no-such-shell-as-this-one";
        int once = which(Shell.environment(missing));

        after(11);
        assertEquals(once, which(Shell.environment(missing)), "not worth asking again this soon");

        after(31);
        assertNotEquals(once, which(Shell.environment(missing)), "but worth it eventually");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void theRegistryIsRereadMuchSoonerThanThat() {
        // Which is the part that changes when somebody installs something and adds it to
        // the PATH, and it costs two registry reads rather than a process and a profile.
        String once = WindowsPath.stored(System.getenv());
        assertSame(once, WindowsPath.stored(System.getenv()), "read twice within five seconds");

        long start = System.nanoTime();
        WindowsPath.now = () -> start + TimeUnit.SECONDS.toNanos(6);

        assertNotSame(once, WindowsPath.stored(System.getenv()), "six seconds on, read again");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void andTheEnvironmentFollowsItWithoutTheShellBeingAskedAgain() {
        int once = which(Shell.environment(""));
        assertTrue(Executables.pathIn(Shell.environment("")).length() > 0);

        // Five seconds on: the registry is read again, says the same thing, and the answer
        // is the same answer - no new map, no new process.
        long start = System.nanoTime();
        WindowsPath.now = () -> start + TimeUnit.SECONDS.toNanos(6);

        assertEquals(once, which(Shell.environment("")),
                "nothing changed, so nothing should have been rebuilt");
    }
}
