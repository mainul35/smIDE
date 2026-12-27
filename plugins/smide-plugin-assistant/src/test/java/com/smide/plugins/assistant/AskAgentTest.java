package com.smide.plugins.assistant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Telling a tool call from an answer, and a request to fix something from a question about it. */
class AskAgentTest {

    @Test
    void anAnswerIsNotACall() {
        assertNull(AskAgent.callIn("The build fails because `total` is never declared."));
        assertNull(AskAgent.callIn("Here is the fix:\n\n```java\nreturn 0;\n```\n"));
        assertNull(AskAgent.callIn(null));
    }

    @Test
    void aCallIsReadWhateverTheFenceSays() {
        String expected = "{\"tool\": \"read_file\", \"path\": \"a/B.java\"}";
        assertEquals(expected, AskAgent.callIn("```smide\n" + expected + "\n```"));
        assertEquals(expected, AskAgent.callIn("```json\n" + expected + "\n```"));
        assertEquals(expected, AskAgent.callIn("```\n" + expected + "\n```"));
    }

    @Test
    void theLastCallIsTheOneThatCounts() {
        String reply = "```smide\n{\"tool\": \"list_files\", \"path\": \"\"}\n```\n"
                + "on reflection:\n```smide\n{\"tool\": \"read_file\", \"path\": \"B.java\"}\n```";

        assertTrue(AskAgent.callIn(reply).contains("read_file"));
    }

    @Test
    void aFencedExampleWithNoToolInItIsJustCode() {
        assertNull(AskAgent.callIn("```json\n{\"name\": \"example\"}\n```"));
    }

    @Test
    void aCallWithoutItsFenceIsStillACall() {
        // What a local Harmony model sends: the routing, no fence, and the call mid-sentence.
        String reply = "Let's replace file content with added methods. to=smide"
                + " {\"tool\": \"replace_in_file\", \"path\": \"a/B.java\","
                + " \"find\": \"void x()\", \"replace\": \"void y()\"}<|eot|>";

        String call = AskAgent.callIn(reply);

        assertNotNull(call, "a turn ends half done when this is read as an answer");
        assertTrue(call.startsWith("{") && call.endsWith("}"), call);
        assertTrue(call.contains("replace_in_file"), call);
    }

    @Test
    void anObjectWithBracesInsideItIsTakenWhole() {
        String reply = "to=smide {\"tool\": \"write_file\", \"path\": \"A.java\","
                + " \"content\": \"class A { int x; }\"}";

        String call = AskAgent.callIn(reply);

        assertNotNull(call);
        assertTrue(call.endsWith("}\"}"), call);
        assertTrue(call.contains("class A { int x; }"), call);
    }

    /**
     * The dialect small models actually write is a call.
     *
     * <p>What the transcript showed when the fence contract was ignored: a function tag,
     * the parameter as an attribute with its closing quote dropped, and a plural name for a
     * tool this IDE spells singular. Read as prose it ended the turn; read as a call it is
     * one step of many.
     */
    @Test
    void theDialectSmallModelsActuallyWriteIsAReadWriteFileCall() {
        String call = AskAgent.callIn("  <function=read_files> <parameter=path=\"Cargo.toml>  ");

        assertNotNull(call, "the call leaked into the answer as prose");
        assertTrue(call.contains("read_file"), call);
        assertTrue(call.contains("Cargo.toml"), call);
    }

    @Test
    void theParameterAsATagAroundTheValueIsTakenToo() {
        String call = AskAgent.callIn(
                "<function=read_file</function><parameter=path>src/main.rs</parameter>");

        assertNotNull(call);
        assertTrue(call.contains("read_file"), call);
        assertTrue(call.contains("src/main.rs"), call);
    }

    @Test
    void proseWithNoFunctionTagIsNotACall() {
        assertNull(AskAgent.callIn("I will look at Cargo.toml now."));
        assertNull(AskAgent.callIn("The <parameter> of a function is not a call."));
    }

    @Test
    void writingAboutAToolIsNotCallingOne() {
        assertNull(AskAgent.callIn("The IDE takes {\"tool\": \"not_a_real_tool\"} and ignores it."));
        assertNull(AskAgent.callIn("It sends a JSON object with a \"tool\" in it."));
        assertNull(AskAgent.callIn("An unfinished one: {\"tool\": \"build\""));
    }

    @Test
    void theControlTokensOfTheModelAreNotForTheReader() {
        assertEquals("The build fails.", Replies.cleaned("The build fails.<|eot|>"));
        assertEquals("The build fails.",
                Replies.cleaned("<|start|>assistant<|message|>The build fails.<|im_end|>"));
        assertEquals("", Replies.cleaned("<|eot|>"));
        assertNull(Replies.cleaned(null));
    }

    @Test
    void whenTheModelSaysWhichPartIsTheAnswerThatIsTheAnswer() {
        String harmony = "<|channel|>analysis<|message|>They want the cause, not the fix. Look at"
                + " the field first.<|end|><|channel|>final<|message|>`total` is never declared.<|eot|>";

        assertEquals("`total` is never declared.", Replies.cleaned(harmony));
    }

    @Test
    void asentenceAboutGoingToSomewhereIsLeftAlone() {
        String said = "Set spring.datasource.url to=jdbc and it connects.";

        assertEquals(said, Replies.cleaned(said));
    }

    @Test
    void anUnclosedFenceDoesNotSwallowTheRestOfTheConversation() {
        String cutOff = "Here is the fix:\n\n```java\nreturn 0;";

        String fixed = AskPanel.closed(cutOff);

        assertTrue(fixed.endsWith("```\n"), fixed);
        assertEquals(2, fixed.lines().filter(line -> line.strip().startsWith("```")).count());
    }

    @Test
    void oneThatIsClosedAlreadyIsLeftAlone() {
        String whole = "Look:\n\n```java\nreturn 0;\n```\n";

        assertEquals(whole, AskPanel.closed(whole));
    }

    @Test
    void enterInsideACodeBlockIsALineRatherThanASend() {
        String opened = "Look at this:\n\n```java\nint a = 1;";

        assertTrue(AskPanel.insideCode(opened, opened.length()));
        // The caret before the fence is not in a block, whatever comes after it.
        assertFalse(AskPanel.insideCode(opened, 5));
    }

    @Test
    void aClosedBlockIsBehindYouAgain() {
        String closed = "Look:\n\n```java\nint a = 1;\n```\nand then?";

        assertFalse(AskPanel.insideCode(closed, closed.length()));
        assertTrue(AskPanel.insideCode(closed, closed.indexOf("int a")));
    }

    @Test
    void plainTextIsNeverACodeBlock() {
        assertFalse(AskPanel.insideCode("Why will this not build?", 24));
        assertFalse(AskPanel.insideCode("", 0));
        assertFalse(AskPanel.insideCode(null, 0));
    }

    @Test
    void askingForAFixIsNotTheSameAsAskingAboutOne() {
        assertTrue(AskPanel.meansFixIt("Why will this not build? Fix it for me."));
        assertTrue(AskPanel.meansFixIt("go ahead and sort it out"));
        assertTrue(AskPanel.meansFixIt("do it yourself"));
        assertFalse(AskPanel.meansFixIt("Why does this test fail?"));
        assertFalse(AskPanel.meansFixIt("What would fix this?"));
        assertFalse(AskPanel.meansFixIt("Where is the retry handled?"));
    }

    /**
     * A request that has gone silent is given up on - eventually, and never while it is talking.
     *
     * <p>The provider's own time limit covers getting a reply started, not finishing one, so a
     * stream that stopped half way through was waited on for ever and the panel counted seconds
     * beside it. This is the line between "slow" and "dead", and the thing it must not do is
     * call a model that is thinking hard dead.
     */
    @Test
    void aModelThatHasSaidNothingForLongEnoughIsNotComingBack() {
        long minutes = 180_000L;

        assertFalse(AskAgent.tooQuiet(1_000_000L, 1_000_000L + minutes, minutes),
                "at the limit it is still waiting");
        assertFalse(AskAgent.tooQuiet(1_000_000L, 1_000_000L + 179_000L, minutes));
        assertTrue(AskAgent.tooQuiet(1_000_000L, 1_000_000L + minutes + 1, minutes));
        // A token resets it: a model speaking slowly is a model speaking.
        assertFalse(AskAgent.tooQuiet(1_000_000L + minutes, 1_000_000L + minutes + 1, minutes));
    }

    @Test
    void andNobodyIsMadeToWaitWhoAskedNotToBe() {
        // Zero in settings: wait for ever, which is what it did before and is somebody's to choose.
        assertFalse(AskAgent.tooQuiet(0L, Long.MAX_VALUE, 0L));
    }

    /** The pieces one fragment passes through, shared by the tests below. */
    private static final class Round {
        final java.util.concurrent.atomic.AtomicLong heard =
                new java.util.concurrent.atomic.AtomicLong(1_000_000L);
        final StringBuilder streamed = new StringBuilder();
        final java.util.concurrent.atomic.AtomicBoolean thought =
                new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.List<String> shown = new java.util.ArrayList<>();
        final java.util.List<String> thoughts = new java.util.ArrayList<>();

        void take(com.mdviewer.ai.ChatProvider.Fragment fragment) {
            AskAgent.take(fragment, heard, streamed, thought,
                    soFar -> shown.add(soFar), () -> thoughts.add("Thinking"));
        }
    }

    /**
     * A model that is thinking is a model that is working.
     *
     * <p>The watchdog used to hear only the answer, so a thinking model - silent through content
     * while it reasons - was cancelled mid-thought for being quiet, and the turn was retried and
     * cancelled again. Thinking and keep-alive are proof of life, and the first thought is said
     * out loud once, not per token.
     */
    @Test
    void thinkingIsSpeechAndIsSaidOnce() {
        Round round = new Round();

        round.take(new com.mdviewer.ai.ChatProvider.Fragment(
                com.mdviewer.ai.ChatProvider.Fragment.THINKING, "The"));
        round.take(new com.mdviewer.ai.ChatProvider.Fragment(
                com.mdviewer.ai.ChatProvider.Fragment.THINKING, " user"));

        assertTrue(round.heard.get() > 1_000_000L, "thinking reset the watchdog");
        assertEquals(1, round.thoughts.size(), "said once per round, not once per token");
        assertEquals("", round.streamed.toString(), "thinking is the road, not the answer");
        assertTrue(round.shown.isEmpty());
    }

    @Test
    void aKeepAliveKeepsTheWatchdogQuietAndSaysNothing() {
        Round round = new Round();

        round.take(new com.mdviewer.ai.ChatProvider.Fragment(
                com.mdviewer.ai.ChatProvider.Fragment.ALIVE, "keep-alive"));

        assertTrue(round.heard.get() > 1_000_000L);
        assertTrue(round.thoughts.isEmpty());
        assertTrue(round.shown.isEmpty());
        assertEquals("", round.streamed.toString());
    }

    @Test
    void anAnswerIsAppendedAndShownAndIsStillSpeech() {
        Round round = new Round();

        round.take(new com.mdviewer.ai.ChatProvider.Fragment(
                com.mdviewer.ai.ChatProvider.Fragment.ANSWER, "Hello"));
        round.take(new com.mdviewer.ai.ChatProvider.Fragment(
                com.mdviewer.ai.ChatProvider.Fragment.ANSWER, " there"));

        assertTrue(round.heard.get() > 1_000_000L);
        assertEquals("Hello there", round.streamed.toString());
        assertEquals(java.util.List.of("Hello", "Hello there"), round.shown);
        assertTrue(round.thoughts.isEmpty());
    }
}
