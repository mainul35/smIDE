package com.smide.plugins.assistant;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The promise the panel hangs its spinner on: the turn ends out loud, exactly once.
 *
 * <p>Reported as a spinner still turning beside finished work. The panel counts seconds from the
 * moment the question goes out until the agent says the turn is over, and the agent had several
 * ways to stop without saying it.
 */
class FinishingTest {

    @Test
    void anAnswerEndsTheTurnOnceAndSaysNothingExtra() {
        Heard heard = new Heard();
        Finishing finishing = new Finishing(heard);

        finishing.answered("the build fails because `total` is never declared");
        finishing.end(false);

        assertEquals(List.of("answered: the build fails because `total` is never declared", "ended"),
                heard.what);
    }

    @Test
    void aTurnThatEndsSayingNothingSaysSoRatherThanJustStopping() {
        Heard heard = new Heard();
        Finishing finishing = new Finishing(heard);

        finishing.doing("Reading pom.xml");
        finishing.end(false);

        assertEquals(3, heard.what.size(), heard.what.toString());
        assertEquals("doing: Reading pom.xml", heard.what.get(0), "the step it got to stays");
        assertTrue(heard.what.get(1).startsWith("failed: "), heard.what.toString());
        assertTrue(heard.what.get(1).contains("without an answer"), heard.what.get(1));
        assertEquals("ended", heard.what.get(2), "and the waiting still stops");
    }

    @Test
    void stoppingItYourselfNeedsNoExplanation() {
        Heard heard = new Heard();
        Finishing finishing = new Finishing(heard);

        finishing.end(true);

        assertEquals(List.of("ended"), heard.what,
                "they pressed Stop; the panel has already said so in its own words");
    }

    @Test
    void aFailureIsNotFollowedByASecondOne() {
        Heard heard = new Heard();
        Finishing finishing = new Finishing(heard);

        finishing.failed("the endpoint has no key");
        finishing.end(false);
        // Whatever calls it twice - a finally inside a finally - the turn ends once.
        finishing.end(false);

        assertEquals(List.of("failed: the endpoint has no key", "ended"), heard.what);
    }

    @Test
    void everythingElseGoesStraightThrough() {
        Heard heard = new Heard();
        Finishing finishing = new Finishing(heard);

        finishing.streaming("half a sen");
        finishing.doing("Building");
        finishing.did("Building", "BUILD SUCCESS");

        assertEquals(List.of("streaming: half a sen", "doing: Building", "did: Building"),
                heard.what);
        assertTrue(finishing.told() == false, "none of those ended anything");
    }

    /** A listener that writes down what it was told, in the order it was told it. */
    private static final class Heard implements AskAgent.Listener {

        private final List<String> what = new ArrayList<>();

        @Override
        public void streaming(String soFar) {
            what.add("streaming: " + soFar);
        }

        @Override
        public void doing(String doing) {
            what.add("doing: " + doing);
        }

        @Override
        public void did(String did, String result) {
            what.add("did: " + did);
        }

        @Override
        public CompletableFuture<Boolean> approve(AskTools.Change change) {
            what.add("approve");
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public void answered(String markdown) {
            what.add("answered: " + markdown);
        }

        @Override
        public void failed(String message) {
            what.add("failed: " + message);
        }

        @Override
        public void ended() {
            what.add("ended");
        }
    }
}
