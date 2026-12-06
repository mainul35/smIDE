package com.smide.plugins.assistant;

import java.util.concurrent.CompletableFuture;

/**
 * The listener, told exactly once that the turn is over - whatever the turn did.
 *
 * <p>Reported as a spinner that keeps turning after the work has finished, and that is what it
 * was: the panel starts waiting when the question goes out and stops when the agent says it has
 * answered or failed, and there were ways for the agent to stop saying neither. A stream that
 * went quiet half way through, a sleep interrupted, a turn abandoned on a flag - each of them
 * left the loop by a door with nobody standing at it, and the panel went on counting seconds for
 * a turn that had been over for five minutes.
 *
 * <p>So the door is here instead, and there is one of it. {@link #end} is called however the turn
 * leaves - answer, failure, stop, or something nobody thought of - and the panel hears about it
 * every time. A turn that ends without having said anything gets a sentence put in the
 * transcript as well, because a spinner that stops beside an unfinished conversation only moves
 * the question from "is it working" to "did it do anything".
 */
final class Finishing implements AskAgent.Listener {

    /** What is said when a turn ends with nothing said: rare, and not to be passed over quietly. */
    static final String NOTHING_SAID =
            "That turn ended without an answer. Nothing more came back from the model, so I have"
            + " stopped waiting for it - what is above is everything it did. Ask again and it"
            + " will pick up from there.";

    private final AskAgent.Listener to;
    private boolean told;
    private boolean over;

    Finishing(AskAgent.Listener to) {
        this.to = to;
    }

    /**
     * The turn is over.
     *
     * @param cancelled whether the developer stopped it, in which case they know why it ended
     *                  and do not need telling
     */
    void end(boolean cancelled) {
        if (over) {
            return;
        }
        over = true;
        if (!told && !cancelled) {
            to.failed(NOTHING_SAID);
        }
        told = true;
        to.ended();
    }

    /** Whether the turn has already been given an ending. */
    boolean told() {
        return told;
    }

    @Override
    public void streaming(String soFar) {
        to.streaming(soFar);
    }

    @Override
    public void doing(String what) {
        to.doing(what);
    }

    @Override
    public void did(String what, String result) {
        to.did(what, result);
    }

    @Override
    public CompletableFuture<Boolean> approve(AskTools.Change change) {
        return to.approve(change);
    }

    @Override
    public void answered(String markdown) {
        told = true;
        to.answered(markdown);
    }

    @Override
    public void failed(String message) {
        told = true;
        to.failed(message);
    }

    @Override
    public void ended() {
        end(false);
    }
}
