package com.smide.plugins.assistant;

import com.smide.api.settings.Settings;

import java.util.Locale;

/**
 * How much work one question is worth.
 *
 * <p>Not every question deserves the same answer. "What does this method do" wants a look and a
 * sentence; "why does the build fail on CI and not here" wants the build run, the output read,
 * and the fix checked. Until now both got the same treatment, and there was no way to say which
 * one this was - reported as exactly that: there is no way to change the effort.
 *
 * <p>Three settings of one dial, and each of them changes things the IDE actually controls:
 *
 * <ul>
 *   <li><b>How long it may go on.</b> Quick has a ceiling, in steps and in minutes, because a
 *       quick answer that takes four minutes is not a quick answer. The other two have none -
 *       see {@link AskAgent}, where a fixed step count is argued against at length and for good
 *       reason: what ends a turn is the model answering, not a number.</li>
 *   <li><b>What the model is told to do.</b> A paragraph in the system prompt, in the prompt's
 *       own voice, saying how much looking and how much checking this question is worth.</li>
 *   <li><b>Which model answers it</b>, when the model is on Auto and the endpoint offers several.
 *       Thorough asks for the one kept for hard jobs, Quick for the near one, and Normal judges
 *       by the question as it always did. A model named in Settings still answers everything:
 *       see {@link ModelRouter}.</li>
 * </ul>
 *
 * <p>The ceilings are defaults rather than orders: {@code assistant.ask.maxSteps} and
 * {@code assistant.ask.minutes}, when somebody has written them down, still win. This dial is
 * for the person who has not.
 */
enum Effort {

    /**
     * Answer from what is already there.
     *
     * <p>Six steps is enough to read a handful of files and say what they do, and not enough to
     * wander into building the project - which is the point. Three minutes is the same ceiling
     * said in the other currency, for a model slow enough that six steps would outlast the
     * question being interesting.
     */
    QUICK("Quick", "quick", 6, 3,
            """
            This one is worth a quick answer. Look at what you need to answer it and no further:
            do not build the project, do not run the tests, and do not go through the codebase
            looking for everything related. If answering it properly would take more than that,
            say what you would have to do rather than doing it."""),

    /** What this tab has always done: as many steps as the job takes, and no instructions about it. */
    NORMAL("Normal", "normal", 0, 0, ""),

    /**
     * Do the job properly.
     *
     * <p>No ceiling, and the system prompt's "check your own work" said again with weight behind
     * it. For the questions where being told "it should work now" is worse than being told
     * nothing.
     */
    THOROUGH("Thorough", "thorough", 0, 0,
            """
            This one is worth doing properly. Read around what you change rather than only the
            line that is wrong; after any change, build, and if it builds run the tests, and read
            what they actually said. Look for the other places with the same fault. When you
            answer, say what you verified and what you did not - an unchecked change described as
            finished is worse than no change at all.""");

    /** Settings: which of these is on. */
    static final String KEY = "assistant.ask.effort";

    private final String label;
    private final String stored;
    private final int steps;
    private final int minutes;
    private final String instruction;

    Effort(String label, String stored, int steps, int minutes, String instruction) {
        this.label = label;
        this.stored = stored;
        this.steps = steps;
        this.minutes = minutes;
        this.instruction = instruction;
    }

    /** What the panel shows on the dial. */
    String label() {
        return label;
    }

    /** How many steps a turn may take before the answer is asked for; zero is no ceiling. */
    int steps() {
        return steps;
    }

    /** How long it may run, the same way. */
    int minutes() {
        return minutes;
    }

    /** What the model is told about how much this question is worth, or "" for nothing. */
    String instruction() {
        return instruction;
    }

    /**
     * Whether this counts as a job for the model kept for hard work.
     *
     * <p>Only consulted when nobody has named a model. Normal keeps the judgement that was there
     * before - the question's own shape - and the other two overrule it in their own direction,
     * which is what picking them says.
     */
    boolean hardJob(String question) {
        return switch (this) {
            case QUICK -> false;
            case NORMAL -> ModelChoice.looksHard(question);
            case THOROUGH -> true;
        };
    }

    /** What is written in settings.json, which is a word rather than an ordinal. */
    String stored() {
        return stored;
    }

    /** The one that is on, or Normal when nothing has been chosen or the word is not one of these. */
    static Effort of(Settings settings) {
        return from(settings == null ? "" : settings.get(KEY, ""));
    }

    static Effort from(String word) {
        if (word != null) {
            String said = word.strip().toLowerCase(Locale.ROOT);
            for (Effort effort : values()) {
                if (effort.stored.equals(said) || effort.label.toLowerCase(Locale.ROOT).equals(said)) {
                    return effort;
                }
            }
        }
        return NORMAL;
    }

    @Override
    public String toString() {
        return label;
    }
}
