package com.smide.plugins.assistant;

import com.smide.api.settings.Settings;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The effort dial: what each setting of it changes, and what it leaves alone.
 *
 * <p>Reported as missing - there was no way to change the effort at all - so the thing worth
 * holding on to is that the middle setting changes nothing. A dial whose default position is not
 * the behaviour everybody already had is a dial that broke something the day it arrived.
 */
class EffortTest {

    @Test
    void nothingChosenIsNormalAndNormalIsWhatWasThereBefore() {
        assertSame(Effort.NORMAL, Effort.of(settings("")));
        assertSame(Effort.NORMAL, Effort.of(null));
        assertSame(Effort.NORMAL, Effort.from("something nobody wrote"));

        assertEquals(0, Effort.NORMAL.steps(), "no ceiling, as before");
        assertEquals(0, Effort.NORMAL.minutes());
        assertEquals("", Effort.NORMAL.instruction(), "nothing added to the prompt");
        assertEquals("", AskPrompts.howMuch(Effort.NORMAL));
        assertEquals("", AskPrompts.howMuch(null));
    }

    @Test
    void theOneInSettingsIsTheOneThatIsOn() {
        assertSame(Effort.QUICK, Effort.of(settings("quick")));
        assertSame(Effort.THOROUGH, Effort.of(settings("thorough")));
        // However it got written down: the panel writes the word, a person writes what they like.
        assertSame(Effort.THOROUGH, Effort.from(" Thorough "));
        assertSame(Effort.QUICK, Effort.from("QUICK"));
    }

    @Test
    void quickIsTheOnlyOneWithACeiling() {
        assertTrue(Effort.QUICK.steps() > 0 && Effort.QUICK.minutes() > 0,
                "a quick answer that takes all afternoon is not a quick answer");
        assertEquals(0, Effort.THOROUGH.steps(), "a job takes the steps it takes");
        assertEquals(0, Effort.THOROUGH.minutes());
    }

    @Test
    void eachOneSaysSomethingDifferentToTheModel() {
        assertTrue(AskPrompts.howMuch(Effort.QUICK).contains("HOW MUCH THIS ONE IS WORTH"));
        assertTrue(Effort.QUICK.instruction().toLowerCase().contains("do not build"));
        assertTrue(Effort.THOROUGH.instruction().toLowerCase().contains("run the tests"));
        assertFalse(Effort.QUICK.instruction().equals(Effort.THOROUGH.instruction()));
    }

    @Test
    void whichModelAnswersFollowsTheDialExceptAtNormal() {
        String easy = "what does this method do?";
        String hard = "refactor the whole persistence layer and explain the migration";

        assertFalse(Effort.QUICK.hardJob(hard), "they asked for the near one; give them it");
        assertTrue(Effort.THOROUGH.hardJob(easy), "they asked for the good one; give them it");
        // Normal keeps the judgement the router was making on its own.
        assertEquals(ModelChoice.looksHard(easy), Effort.NORMAL.hardJob(easy));
        assertEquals(ModelChoice.looksHard(hard), Effort.NORMAL.hardJob(hard));
    }

    /** A settings object that answers one question, which is all this asks of it. */
    private static Settings settings(String effort) {
        return (Settings) java.lang.reflect.Proxy.newProxyInstance(
                Settings.class.getClassLoader(), new Class<?>[] {Settings.class},
                (proxy, method, args) -> "get".equals(method.getName())
                        && Effort.KEY.equals(args[0]) ? effort : null);
    }
}
