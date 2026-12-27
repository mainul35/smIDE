package com.smide.plugins.assistant;

import com.mdviewer.ai.ChatProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Ask tab's agent: a question, then as many looks at the project as it takes to answer it.
 *
 * <p>The model is given tools and a way to call them, and the loop does the rest: it reads what
 * the model asked for, does it, hands back what happened, and goes round again until the model
 * answers in prose instead of asking for something. The model cannot call anything by itself -
 * every tool here is a method in this IDE, run by this loop, and the two that change the project
 * stop and ask the developer first.
 *
 * <p>The provider this talks to has no idea of tools - it is a chat endpoint, and nothing more -
 * so a call is a fenced block of JSON in the reply, and the result of one is the next thing the
 * developer's side of the conversation says. It is the oldest trick in the book and it has one
 * great virtue: it works with every model the IDE can be pointed at, including the local ones.
 */
public final class AskAgent {

    /**
     * No ceiling. A job takes the steps it takes.
     *
     * <p>There was one - sixty steps - and it was wrong in the way every fixed number is wrong:
     * it stopped work that was going perfectly well, half way through, because somebody had
     * guessed how long the job would be before knowing what the job was. What ends a turn is the
     * model answering, the developer pressing Stop, or the work going round in circles, and none
     * of those is a number.
     *
     * <p>{@code assistant.ask.maxSteps} and {@code assistant.ask.minutes} are still settings, for
     * anybody who wants a ceiling - a metered endpoint, an unattended machine - and zero, the
     * default, means there is none.
     */
    private static final int DEFAULT_MAX_STEPS = 0;
    /** And how long one question may run. Zero: as long as it is getting somewhere. */
    private static final int DEFAULT_MINUTES = 0;
    private static final int DEFAULT_WINDOW_CHARS = 110_000;

    /**
     * How many steps in a row may do nothing new before the work is called stuck.
     *
     * <p>This is what replaces the ceiling. A model that is working asks for something it has not
     * asked for before; a model that is stuck asks for the same three things in turn, for ever,
     * and no number of extra steps will get it out. Counting the steps that found nothing new is
     * the difference between "this is taking a while" and "this is not going anywhere".
     */
    private static final int STUCK_AFTER = 10;

    /** A fenced block asking for a tool: ```smide { "tool": ... } ``` */
    private static final Pattern CALL = Pattern.compile(
            "```(?:smide|json)?\\s*(\\{.*?})\\s*```", Pattern.DOTALL);

    /** What the panel is told as the agent works. */
    public interface Listener {

        /** The model's own words, as they arrive and then whole. */
        void streaming(String soFar);

        /** One step of work, in the present tense: "Reading build.gradle". */
        void doing(String what);

        /** The same step, done, with what came back for the transcript. */
        void did(String what, String result);

        /** A change the developer must accept; the agent waits on the answer. */
        CompletableFuture<Boolean> approve(AskTools.Change change);

        /** The turn ended with this as the answer. */
        void answered(String markdown);

        void failed(String message);

        /**
         * The turn is over, however it ended: answered, failed, stopped, or abandoned.
         *
         * <p>The one thing a panel can rely on. Everything else here is news about the work;
         * this is the news that there is no more work, and it is what the waiting is hung on.
         */
        default void ended() {
        }
    }

    private final Assistant assistant;
    private final AskTools tools;
    private final AskWeb web;
    private final Finishing listener;
    private final List<ChatProvider.Message> history = new ArrayList<>();
    private final ModelRouter router;
    private volatile Assistant.Turn turn;
    private volatile boolean stopped;
    /** Stopped by the developer, as against stopped by anything else. */
    private volatile boolean cancelled;
    private volatile boolean autonomous;
    /** How much this turn is worth, read once when it starts. */
    private volatile Effort effort = Effort.NORMAL;

    public AskAgent(Assistant assistant, AskTools tools, AskWeb web, Listener listener) {
        this.assistant = assistant;
        this.tools = tools;
        this.web = web;
        this.listener = new Finishing(listener);
        this.router = new ModelRouter(assistant);
    }

    /**
     * Whether the developer has said to get on with it.
     *
     * <p>Off for every question. It is turned on when they ask for something to be fixed rather
     * than explained, and only for that one task: an agent that keeps the freedom it was given
     * once is an agent nobody can hand a question to safely.
     */
    public void setAutonomous(boolean autonomous) {
        this.autonomous = autonomous;
    }

    public boolean isAutonomous() {
        return autonomous;
    }

    public void forget() {
        history.clear();
        refused.clear();
    }

    /**
     * Takes the pictures out of what has been said before.
     *
     * <p>A picture stays for the turn it came with - the agent reads files and builds things in
     * between, and the screenshot is usually the thing being worked on - and goes once that turn
     * is over. Every request carries the whole conversation, so a picture left in it is uploaded
     * again with every question for the rest of the afternoon: the one that was 300 KB the first
     * time is 300 KB the twentieth time too, for a model that has already described it.
     */
    private void forgetPictures() {
        for (int i = 0; i < history.size(); i++) {
            ChatProvider.Message said = history.get(i);
            if (said.images() != null && !said.images().isEmpty()) {
                history.set(i, new ChatProvider.Message(said.role(),
                        said.content() + "\n\n(a picture was attached to this question)"));
            }
        }
    }

    /** What the model has been told so far, for the conversation to keep between sessions. */
    List<ChatProvider.Message> history() {
        return List.copyOf(history);
    }

    /**
     * Gives the model back what it knew.
     *
     * <p>Called when a conversation is picked up again - another project brought to the front,
     * or the IDE started afresh - so that "and the other one?" means something. The system prompt
     * is not among these: it is written from the project as it is now, every turn, which is how a
     * conversation from last week asks about today's files.
     */
    void restore(List<ChatProvider.Message> remembered) {
        history.clear();
        if (remembered != null) {
            history.addAll(remembered);
        }
    }

    public void stop() {
        cancelled = true;
        stopped = true;
        Assistant.Turn running = turn;
        if (running != null) {
            running.cancel();
        }
    }

    /**
     * The ceiling somebody asked for, or the one the effort dial implies, or zero: there is none.
     *
     * <p>A number written in settings.json is somebody's instruction and outranks the dial, which
     * is why it is the default rather than the other way round. {@link Effort#NORMAL} asks for
     * nothing, so with neither of them set this is still what it always was.
     */
    private int maxSteps() {
        int set = assistant.ide().settings().getInt("assistant.ask.maxSteps",
                effort.steps() > 0 ? effort.steps() : DEFAULT_MAX_STEPS);
        // Zero passes through: clamping it to a minimum is how "no ceiling" became a ceiling of four.
        return set <= 0 ? 0 : Math.max(4, Math.min(1000, set));
    }

    /** How long one question may take before the answer is asked for. */
    private int minutes() {
        int set = assistant.ide().settings().getInt("assistant.ask.minutes",
                effort.minutes() > 0 ? effort.minutes() : DEFAULT_MINUTES);
        return set <= 0 ? 0 : Math.max(1, Math.min(600, set));
    }

    /**
     * How long the model may say nothing at all before this gives up on the request.
     *
     * <p>There has to be one. The provider's own time limit covers getting a reply started and
     * nothing after it, so a stream that stops half way through - a proxy that drops it, a model
     * that falls over mid-sentence - leaves a thread reading a socket that will never say
     * another word, and the panel waiting on a turn that is never coming back. Three minutes of
     * complete silence is generous for a large model that is still being loaded, and short
     * enough that nobody sits through an afternoon of it. Zero waits for ever, for whoever wants
     * that.
     *
     * <p>Silence means not one fragment of any kind: thinking, the endpoint's keep-alive and the
     * answer all count as speech, and it is only the total absence of all three that is death.
     * See {@link #take}.
     */
    private long quietMillis() {
        int seconds = assistant.ide().settings().getInt("assistant.ask.quietSeconds", QUIET_SECONDS);
        return seconds <= 0 ? 0 : seconds * 1000L;
    }

    /** How long a request may be silent before it is treated as dead. */
    private static final int QUIET_SECONDS = 180;

    private int windowChars() {
        return Math.max(20_000, Math.min(2_000_000,
                assistant.ide().settings().getInt("assistant.ask.windowChars", DEFAULT_WINDOW_CHARS)));
    }

    /** Asks, and works until there is an answer. Runs on the caller's thread: not the window's. */
    public void ask(String question) {
        ask(question, List.of());
    }

    /**
     * Asks, with pictures.
     *
     * <p>They go on the question itself and nowhere else: a screenshot was attached to say what
     * this question is about, and every turn after it is about what the tools found. It stays in
     * the conversation the model sees for as long as the turn lasts, because the thing in the
     * picture is usually the thing being worked on.
     */
    public void ask(String question, List<String> images) {
        try {
            work(question, images);
        } catch (Throwable e) {
            /* The setting up, before the loop below has a catch of its own: asking the endpoint
               what models it has, which is a request over the network and fails like one. Thrown
               from here it went nowhere - the background thread printed it and died, and the tab
               was left waiting on a turn that had never started. */
            if (!cancelled) {
                listener.failed(describe(e));
            }
        } finally {
            /* However that went, the turn is over and the panel is told so. It is the only
               promise this class makes to the thing that is counting the seconds, and every
               path out of the work below - including the ones that return without a word -
               comes through here. */
            listener.end(cancelled);
        }
    }

    private void work(String question, List<String> images) {
        stopped = false;
        cancelled = false;
        effort = Effort.of(assistant.ide().settings());
        done.clear();
        changedSomething = false;
        built = false;
        tested = false;
        askedToBuild = false;
        askedToTest = false;
        forgetPictures();
        /* Which model answers this one, decided once for the turn rather than for every step:
           the job does not change half way through, and a question with a picture in it needs a
           model that reads pictures whatever the settings say. */
        routedModel = null;
        boolean hasPicture = images != null && !images.isEmpty();
        ModelRouter.Routed routed = router.routeFor(question, hasPicture, effort);
        if (routed.refused()) {
            /* The turn cannot be done by the model it would go to - a picture in front of
               something that does not read pictures. Nothing is sent and nothing is added to
               the conversation: an empty answer from a model that could not look is what this
               replaces, and it taught nobody anything. */
            listener.failed(routed.refusal());
            return;
        }
        if (routed.changed()) {
            routedModel = routed.model();
            listener.doing("Asking " + routed.model() + " - " + routed.why());
        }
        history.add(images == null || images.isEmpty()
                ? new ChatProvider.Message("user", question)
                : new ChatProvider.Message("user", question, images));
        int steps = maxSteps();
        long until = minutes() <= 0 ? 0 : System.currentTimeMillis() + minutes() * 60_000L;
        stuck = 0;
        try {
            for (int step = 0; !stopped; step++) {
                /* The work is finished when the model answers, not when a counter says so. What
                   stops a turn that is not finishing is the work going round in circles, and a
                   ceiling only if somebody set one. Either way the model is asked for what it
                   has rather than left to trail off: nobody should have to say "carry on" to a
                   thing that was in the middle of doing what they asked. */
                boolean out = steps > 0 && step >= steps
                        || until > 0 && System.currentTimeMillis() > until;
                boolean lastChance = out || stuck >= STUCK_AFTER;
                if (steps > 0 && step == steps - WARN_BEFORE && !lastChance) {
                    history.add(new ChatProvider.Message("user",
                            "You have " + WARN_BEFORE + " steps left before you must answer."
                                    + " Stop exploring and do the part that matters."));
                }
                String reply = lastChance ? finalAnswer() : speak();
                if (stopped) {
                    return;
                }
                String call = lastChance ? null : callIn(reply);
                if (call == null) {
                    String check = unchecked();
                    if (check != null) {
                        /* It has changed the project and is about to say so without having looked
                           at what it did. Nobody would accept that from a person. */
                        history.add(new ChatProvider.Message("assistant", reply));
                        history.add(new ChatProvider.Message("user", check));
                        continue;
                    }
                    history.add(new ChatProvider.Message("assistant", reply));
                    listener.answered(lastChance ? reply + stoppedBecause(out, step) : reply);
                    return;
                }
                history.add(new ChatProvider.Message("assistant", reply));
                /* Whether this step found anything the turn did not already have. Asking for
                   something new is what working looks like; asking again for what it has been
                   given twice already is what being stuck looks like. */
                stuck = done.containsKey(call) ? stuck + 1 : 0;
                if (done.getOrDefault(call, 0) >= 2) {
                    /* Twice is a coincidence, three times is a loop. It happens when a tool keeps
                       failing for a reason the model cannot act on, and it spends the remaining
                       steps trying the same thing again. */
                    history.add(new ChatProvider.Message("user", "TOOL RESULT:\nYou have already done"
                            + " exactly this twice and got the same answer. Do something else, or tell"
                            + " the developer what is in the way."));
                    continue;
                }
                done.merge(call, 1, Integer::sum);
                String result = run(call);
                if (stopped) {
                    return;
                }
                history.add(new ChatProvider.Message("user", "TOOL RESULT:\n" + result));
                trim();
            }
        } catch (Throwable e) {
            /* Everything, not just the runtime kind. Whatever went wrong in here, the developer
               is owed a sentence about it: a turn that ends without one looks exactly like a turn
               that stopped for no reason, and leaves the tab waiting on an answer that is never
               coming. */
            if (!stopped) {
                listener.failed(describe(e));
            }
        }
    }

    /** What to put in front of the developer when something threw. */
    private static String describe(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName() + " - nothing was said about why.";
        }
        return message;
    }

    /**
     * The model's next reply, insisted upon.
     *
     * <p>A provider that drops a connection, rate-limits, or returns an empty body used to end the
     * turn on the spot: the steps so far stayed on screen, no answer arrived, and nothing said
     * why. None of those are reasons to abandon work that is half done, so they are simply tried
     * again, and only a provider that will not speak three times running is given up on - out
     * loud.
     */
    private String speak() {
        RuntimeException last = null;
        for (int attempt = 0; attempt < ATTEMPTS && !stopped; attempt++) {
            if (attempt > 0) {
                listener.doing("The model did not answer, trying again");
                sleep(1500L * attempt);
                if (stopped) {
                    break;
                }
            }
            try {
                String reply = round();
                if (reply != null && !reply.isBlank()) {
                    return reply;
                }
            } catch (RuntimeException e) {
                last = e;
            }
        }
        if (stopped) {
            return "";
        }
        throw last != null ? last
                : new IllegalStateException("the model sent nothing back, " + ATTEMPTS + " times over."
                        + " The provider may be rate limiting, or the conversation may be too long"
                        + " for its window - `assistant.ask.windowChars` in settings.json sets how"
                        + " much of it is kept.");
    }

    /** How many times a silent provider is asked again before the developer is told. */
    private static final int ATTEMPTS = 3;

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopped = true;
        }
    }

    /** How many steps before the end the model is told to start finishing. */
    private static final int WARN_BEFORE = 5;

    /**
     * The answer, asked for with the tools taken away.
     *
     * <p>What a reader gets when the work has gone on too long: not "I gave up, ask me to carry
     * on", but what was found, what was done, and what is left - which is worth having even when
     * the job is half done, and which the model can only write if it is asked for it.
     */
    private String finalAnswer() {
        listener.doing("Writing up what I found");
        history.add(new ChatProvider.Message("user",
                "Stop here. Do not use another tool - any tool call in this reply will be ignored."
                        + " Answer now with what you have: what you found, what you changed, what is"
                        + " still wrong, and what you would do next."));
        return speak();
    }

    /**
     * The note under an answer that was asked for rather than offered.
     *
     * <p>Two different things, and they want different words. A ceiling was reached: somebody set
     * one, and the message should say where it is set. The work went round in circles: no ceiling
     * was involved, nothing is misconfigured, and telling the developer to raise a limit would
     * send them to fix the wrong thing.
     */
    private String stoppedBecause(boolean ceiling, int steps) {
        if (ceiling) {
            return "\n\n---\n\n*I stopped here after " + steps + " steps"
                    + (lastStep == null ? "" : ", the last being " + lastStep)
                    + ". Ask me to go on and I will pick this up; `assistant.ask.maxSteps` and"
                    + " `assistant.ask.minutes` in settings.json set that ceiling, and zero"
                    + " means there is none.*";
        }
        return "\n\n---\n\n*I stopped because I was going round in circles: the last "
                + STUCK_AFTER + " steps asked for things I had already been given"
                + (lastStep == null ? "" : ", the last being " + lastStep)
                + ". Tell me what to try instead and I will pick this up.*";
    }

    /** One exchange with the model, blocking until it has finished speaking. */
    private String round() {
        List<ChatProvider.Message> messages = new ArrayList<>();
        messages.add(new ChatProvider.Message("system",
                AskPrompts.system(tools, web, autonomous, effort)));
        messages.addAll(history);
        CompletableFuture<String> done = new CompletableFuture<>();
        StringBuilder streamed = new StringBuilder();
        java.util.concurrent.atomic.AtomicLong heard =
                new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        java.util.concurrent.atomic.AtomicBoolean thought = new java.util.concurrent.atomic.AtomicBoolean();
        Assistant.Turn asking = assistant.askFragments(messages, routedModel,
                fragment -> take(fragment, heard, streamed, thought,
                        soFar -> {
                            // A tool call is not for reading: it is shown as the step it turns into.
                            if (callIn(soFar) == null) {
                                listener.streaming(Replies.cleaned(soFar));
                            }
                        },
                        () -> listener.doing("Thinking")),
                whole -> done.complete(Replies.cleaned(whole)),
                error -> done.completeExceptionally(new IllegalStateException(error)));
        turn = asking;
        try {
            return waitFor(done, heard, asking);
        } catch (java.util.concurrent.CompletionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cause.getMessage(), cause);
        }
    }

    /**
     * The reply, waited for - but not for ever, and not past being told to stop.
     *
     * <p>Watched rather than joined. {@code join()} is the whole of the waiting it used to do,
     * and it has no opinion about a request that has gone silent: the panel counted up past five
     * minutes, past ten, on a socket nobody was ever going to write to again. This looks up every
     * second, and when nothing has been heard for longer than it is willing to wait, it gives up
     * on the request out loud - which {@link #speak} then simply tries again, as it does for
     * every other way a provider can fail to answer.
     */
    private String waitFor(CompletableFuture<String> done,
                           java.util.concurrent.atomic.AtomicLong heard, Assistant.Turn asking) {
        long quiet = quietMillis();
        while (true) {
            try {
                return done.get(1, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException waitingStill) {
                if (stopped) {
                    asking.cancel();
                    return "";
                }
                if (tooQuiet(heard.get(), System.currentTimeMillis(), quiet)) {
                    asking.cancel();
                    throw new IllegalStateException("nothing came back from the model for "
                            + (quiet / 1000) + " seconds, so I stopped waiting for this one."
                            + " `assistant.ask.quietSeconds` in settings.json is how long that is;"
                            + " zero waits for ever.");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                asking.cancel();
                stopped = true;
                return "";
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw new IllegalStateException(cause.getMessage(), cause);
            }
        }
    }

    /**
     * Whether a request that last said something at {@code heard} has been silent too long.
     *
     * @param quiet how long silence may last, in milliseconds; zero means it may last for ever
     */
    static boolean tooQuiet(long heard, long now, long quiet) {
        return quiet > 0 && now - heard > quiet;
    }

    /**
     * One fragment of the stream, for the watchdog and the screen.
     *
     * <p>Everything counts as hearing something: a thought, the endpoint's keep-alive, a word of
     * the answer. The watchdog keyed on answer tokens alone, and a thinking model says nothing
     * through them while it reasons - so a question that took longer to think about than the
     * watchdog's patience was cancelled mid-thought, tried again, and cancelled again, which is
     * what "it thinks, then gives up" was. The first thought of a round is also said out loud,
     * so the panel shows work rather than a spinner that has stopped meaning anything.
     *
     * <p>Thinking never goes into {@code streamed}: it is the road to the answer, not the answer,
     * and a tool call read out of it would be a tool call the model never made.
     *
     * @param heard     when the last thing was heard; reset on every fragment
     * @param streamed  the answer said so far this round
     * @param thought   whether this round has begun thinking already
     * @param onStreamed what to show for the answer so far, after the append
     * @param onThinking what to show the first time this round thinks
     */
    static void take(ChatProvider.Fragment fragment,
                     java.util.concurrent.atomic.AtomicLong heard,
                     StringBuilder streamed,
                     java.util.concurrent.atomic.AtomicBoolean thought,
                     java.util.function.Consumer<String> onStreamed,
                     Runnable onThinking) {
        heard.set(System.currentTimeMillis());
        if (ChatProvider.Fragment.THINKING.equals(fragment.kind())) {
            if (thought.compareAndSet(false, true)) {
                onThinking.run();
            }
            return;
        }
        if (!ChatProvider.Fragment.ANSWER.equals(fragment.kind())) {
            return; // A keep-alive: proof of life, and nothing to show.
        }
        streamed.append(fragment.text());
        onStreamed.accept(streamed.toString());
    }

    /** The JSON of the tool call in a reply, or null when the model is answering rather than asking. */
    static String callIn(String reply) {
        if (reply == null) {
            return null;
        }
        String text = Replies.cleaned(reply);
        Matcher matcher = CALL.matcher(text);
        String last = null;
        while (matcher.find()) {
            String body = matcher.group(1);
            if (body.contains("\"tool\"")) {
                last = body;
            }
        }
        if (last != null) {
            return last;
        }
        String written = unfenced(text);
        return written != null ? written : xmlCall(text);
    }

    /**
     * A call the model wrote without the fence it was asked for.
     *
     * <p>Models put a tool call where their training told them to: in a fence, on a line of its
     * own, after {@code to=smide}, or in the middle of a sentence explaining what it is about to
     * do. The fence is what the prompt asks for and what the hosted models give, but a local model
     * that writes {@code Let's replace the file. to=smide {"tool": "replace_in_file", ...}} means
     * exactly the same thing - and reading that as an answer ends the turn in the middle of the
     * job, which is what it looked like from the outside: the work stopping half done.
     *
     * <p>Only a complete object naming a tool this IDE has counts, so a model writing about tool
     * calls is still writing rather than calling.
     */
    private static String unfenced(String text) {
        String found = null;
        for (int i = text.indexOf('{'); i >= 0; i = text.indexOf('{', i + 1)) {
            String object = objectAt(text, i);
            if (object == null || !object.contains("\"tool\"")) {
                continue;
            }
            try {
                JsonObject call = JsonParser.parseString(object).getAsJsonObject();
                if (TOOLS.contains(string(call, "tool"))) {
                    found = object;
                    i += object.length() - 1;
                }
            } catch (RuntimeException e) {
                // Not JSON after all; the next brace may be.
            }
        }
        return found;
    }

    /**
     * A call the model wrote in the XML dialect of its own training, or null when it wrote
     * none.
     *
     * <p>The fence is a contract this IDE proposes and a small model - the local ones
     * especially - signs only sometimes. What those models always write is the shape their
     * training used: a function tag, parameters as attributes of it or as tags around the
     * value, often wrapped in call tokens nobody here has seen before. The wrapper is
     * therefore not looked for: the function tag is, and whatever follows it up to the next
     * one or the end of the reply. A value's closing quote is tolerated missing, because
     * these models drop it.
     */
    static String xmlCall(String reply) {
        if (reply == null) {
            return null;
        }
        Matcher functions = FUNCTION.matcher(reply);
        String found = null;
        while (functions.find()) {
            String one = callFrom(functions.group(1), reply.substring(functions.end()));
            if (one != null) {
                found = one;
            }
        }
        return found;
    }

    /** A function tag and the name it carries, in any of the spellings seen. */
    private static final Pattern FUNCTION = Pattern.compile(
            "<function\\s*(?:=|>)\\s*([A-Za-z_][A-Za-z0-9_.-]*)", Pattern.CASE_INSENSITIVE);

    /** Names models write for tools this IDE spells differently. */
    private static final java.util.Map<String, String> ALIASES = java.util.Map.of(
            "read_files", "read_file");

    /** The call as JSON, from a function name and whatever followed the tag it was in. */
    private static String callFrom(String name, String rest) {
        JsonObject call = new JsonObject();
        call.addProperty("tool", ALIASES.getOrDefault(name.toLowerCase(java.util.Locale.ROOT), name));
        int at = 0;
        while ((at = rest.indexOf("<parameter", at)) >= 0) {
            int tag = rest.indexOf('>', at);
            if (tag < 0) {
                break;
            }
            String head = rest.substring(at + "<parameter".length(), tag).strip();
            if (head.startsWith("=")) {
                head = head.substring(1).strip();
            }
            int eq = head.indexOf('=');
            String param = eq < 0 ? head : head.substring(0, eq).strip();
            String value = eq < 0 ? valueUpTo(rest, tag + 1) : unquote(head.substring(eq + 1));
            if (!param.isBlank()) {
                call.addProperty(param, value);
            }
            at = tag + 1;
        }
        return call.toString();
    }

    /** The value of a parameter written as a tag, up to whatever ends it. */
    private static String valueUpTo(String text, int from) {
        int end = text.length();
        for (String stop : new String[] {"</parameter", "</function", "<parameter"}) {
            int at = text.indexOf(stop, from);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        return text.substring(from, end).strip();
    }

    /** A value as written in a tag attribute, with the quotes these models drop or leave. */
    private static String unquote(String value) {
        String text = value.strip();
        if (text.startsWith("\"")) {
            text = text.substring(1);
        }
        if (text.endsWith("\"")) {
            text = text.substring(0, text.length() - 1);
        }
        return text.strip();
    }

    /** The whole JSON object starting at this brace, or null if it never finishes. */
    private static String objectAt(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (inString && c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = !inString;
            } else if (!inString && c == '{') {
                depth++;
            } else if (!inString && c == '}' && --depth == 0) {
                return text.substring(start, i + 1);
            }
        }
        return null;
    }

    /** What this IDE can be asked for; anything else in a JSON object is not a call. */
    private static final java.util.Set<String> TOOLS = java.util.Set.of(
            "project_info", "list_files", "tree", "read_file", "find_text", "problems", "build",
            "test", "run", "run_configs", "set_run_config", "web_search", "fetch_url",
            "write_file", "replace_in_file", "delete_file",
            "git", "git_status", "git_log", "git_diff", "git_branches");

    /** Does what the call asks for, and says what happened. */
    private String run(String json) {
        JsonObject call;
        try {
            call = JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException e) {
            return "That was not a tool call I could read. Send one fenced block of JSON with a \"tool\" in it.";
        }
        String tool = string(call, "tool");
        String path = string(call, "path");
        switch (tool) {
            case "read_file" -> {
                List<String> several = strings(call, "paths");
                if (!several.isEmpty()) {
                    return step("Reading " + several.size() + " files", () -> tools.readFiles(several));
                }
                return step("Reading " + tools.shortened(path), () -> tools.readFile(path));
            }
            case "tree" -> {
                int depth = call.has("depth") && call.get("depth").isJsonPrimitive()
                        ? call.get("depth").getAsInt() : 3;
                return step("Looking through " + (path.isBlank() ? "the project" : tools.shortened(path)),
                        () -> tools.tree(path, depth));
            }
            case "list_files" -> {
                return step("Listing " + (path.isBlank() ? "the project" : tools.shortened(path)),
                        () -> tools.listFiles(path));
            }
            case "find_text" -> {
                String text = string(call, "text");
                return step("Looking for \"" + text + "\"", () -> tools.findText(text));
            }
            case "project_info" -> {
                return step("Looking at the project", tools::projectInfo);
            }
            case "problems" -> {
                return step("Reading the problems", tools::problems);
            }
            case "git_status" -> {
                return step("Reading what git says", tools::gitStatus);
            }
            case "git_log" -> {
                int count = call.has("count") && call.get("count").isJsonPrimitive()
                        ? call.get("count").getAsInt() : 10;
                return step("Reading the last commits", () -> tools.gitLog(count));
            }
            case "git_diff" -> {
                boolean staged = call.has("staged") && call.get("staged").isJsonPrimitive()
                        && call.get("staged").getAsBoolean();
                return step("Reading what has changed", () -> tools.gitDiff(path, staged));
            }
            case "git_branches" -> {
                return step("Reading the branches", tools::gitBranches);
            }
            case "git" -> {
                List<String> arguments = strings(call, "arguments");
                if (arguments.isEmpty()) {
                    return "A git command needs arguments, as a list of words:"
                            + " {\"tool\": \"git\", \"arguments\": [\"checkout\", \"-b\", \"develop\"]}";
                }
                return git(arguments);
            }
            case "run_configs" -> {
                return step("Reading how this project is run", tools::runConfigurations);
            }
            case "set_run_config" -> {
                String name = string(call, "name");
                AskTools.Proposal proposal = tools.proposeRunConfig(name, string(call, "kind"),
                        settings(call));
                if (proposal.problem() != null) {
                    return proposal.problem();
                }
                return write(proposal.change());
            }
            case "build" -> {
                built = true;
                return step("Building the project", tools::build);
            }
            case "test" -> {
                tested = true;
                return step("Running the tests", tools::test);
            }
            case "run" -> {
                List<String> command = strings(call, "command");
                if (command.isEmpty()) {
                    return "A run needs a command, as a list of words.";
                }
                if (!allowedToRun(command)) {
                    return "The developer did not agree to run that.";
                }
                // Checking its work by hand counts as checking its work.
                String what = String.join(" ", command).toLowerCase(java.util.Locale.ROOT);
                built |= what.contains("build") || what.contains("compile") || what.contains("test");
                tested |= what.contains("test");
                return step("Running " + String.join(" ", command),
                        () -> tools.run(command, path.isBlank() ? null : tools.root().resolve(path),
                                "The assistant: " + String.join(" ", command)));
            }
            case "web_search" -> {
                String query = string(call, "query");
                return step("Searching the web for \"" + query + "\"", () -> web.search(query));
            }
            case "fetch_url" -> {
                String url = string(call, "url");
                return step("Reading " + url, () -> web.fetch(url));
            }
            case "write_file" -> {
                return write(tools.proposeWrite(path, string(call, "content")));
            }
            case "delete_file" -> {
                try {
                    return write(tools.proposeDelete(path));
                } catch (IllegalArgumentException e) {
                    return e.getMessage();
                }
            }
            case "replace_in_file" -> {
                try {
                    return write(tools.proposeReplace(path, string(call, "find"), string(call, "replace")));
                } catch (IllegalArgumentException e) {
                    return e.getMessage();
                }
            }
            default -> {
                return "There is no tool called " + tool + ".";
            }
        }
    }

    /**
     * Files the developer has already said no to.
     *
     * <p>Kept, because a model that is told "no, and do not try that again" will try it again:
     * in the session this was built from, a file was refused, two folders were listed, and the
     * same file was proposed a second time - which is the IDE asking the same question twice and
     * hoping for a different answer. A refusal is about the file, not about the wording.
     */
    private final java.util.Set<String> refused = new java.util.HashSet<>();
    /** What has been done this turn and how often, so a loop is cut short rather than run out. */
    private final java.util.Map<String, Integer> done = new java.util.HashMap<>();
    /** Whether the project has been changed since it was last built and tested, and by how far. */
    private volatile boolean changedSomething;
    private volatile boolean built;
    private volatile boolean tested;
    /** Each reason to send it back is used once: a model that ignores it will ignore it twice. */
    private boolean askedToBuild;
    private boolean askedToTest;

    /**
     * What the agent still owes the developer before it is allowed to say it is finished.
     *
     * <p>A change that has not been built is a guess, and a change that builds but was never run
     * is half an answer: "it compiles" is not what anybody asked. So a turn that changed the
     * project and then went quiet is sent back to look at what it did - once for the build, once
     * for the tests, and no further, because an agent that cannot get a clean build is not helped
     * by being told to try again forever. Null when there is nothing owed.
     */
    private String unchecked() {
        if (!changedSomething) {
            return null;
        }
        if (!built && !askedToBuild) {
            askedToBuild = true;
            return "You changed this project and have not built it since. Build it now, and if it"
                    + " fails, fix what you broke before you answer.";
        }
        if (built && !tested && !askedToTest && !tools.testCommand().isEmpty()) {
            askedToTest = true;
            return "It builds. Now run the tests - " + String.join(" ", tools.testCommand())
                    + " - and tell the developer what passed and what failed. Do not describe a"
                    + " change as working until something other than you has said so.";
        }
        return null;
    }
    /** The model this turn was routed to, or null for whatever the settings say. */
    private volatile String routedModel;
    /** The last step taken, for the message when the turn is asked to wrap up. */
    private volatile String lastStep;
    /** How many steps in a row have asked for nothing new; see STUCK_AFTER. */
    private int stuck;

    /** A change the developer says yes or no to, unless they have already said to get on with it. */
    private String write(AskTools.Change change) {
        String where = change.relativeTo(tools.root());
        String what = change.verb() + " " + where;
        if (refused.contains(where)) {
            listener.did(what, "already refused");
            return "The developer has already said no to " + where + " in this task."
                    + " Leave it alone and tell them what you would do instead.";
        }
        listener.doing(what);
        /* Asked about, unless the developer has said to get on with it - and even then the change
           goes through the editor, so it is one Ctrl+Z away and the file is theirs again. */
        boolean allowed;
        try {
            allowed = autonomous || listener.approve(change).join();
        } catch (RuntimeException e) {
            allowed = false;
        }
        if (!allowed) {
            refused.add(where);
            listener.did(what, "the developer said no");
            return "The developer did not accept that change, and it will not be offered again."
                    + " Ask them what they would prefer instead.";
        }
        String outcome = tools.apply(change);
        // Whatever it built or ran before this, it was a different project a moment ago.
        changedSomething = true;
        built = false;
        tested = false;
        listener.did(what, outcome);
        return outcome;
    }

    /**
     * A git command that changes something, once the developer has agreed to it.
     *
     * <p>Reading from git - the status, a log, a diff - happens like any other reading. Changing
     * it does not: a commit joins the project's history and a push leaves the machine, and
     * neither is something to discover afterwards.
     *
     * <p>A push always asks, even when the developer has said to get on with the task. "Let it
     * change files for this task" is about this project on this disk; sending that work to a
     * server other people pull from is a different thing to agree to, and the one action here
     * that nobody can quietly undo.
     */
    private String git(List<String> arguments) {
        String what = String.join(" ", arguments);
        boolean pushing = !arguments.isEmpty() && arguments.get(0).equalsIgnoreCase("push");
        boolean changes = pushing || CHANGES_GIT.contains(arguments.get(0).toLowerCase(java.util.Locale.ROOT));
        if (changes && !(autonomous && !pushing) && !allowed("git " + what, pushing)) {
            return pushing
                    ? "The developer did not agree to push. Nothing has left this machine."
                    : "The developer did not agree to run that.";
        }
        if (pushing) {
            pushed = true;
        }
        return step("Running git " + what, () -> tools.git(arguments, "git " + what));
    }

    /** Git commands that change something, as opposed to asking it a question. */
    private static final java.util.Set<String> CHANGES_GIT = java.util.Set.of(
            "add", "commit", "push", "pull", "fetch", "merge", "rebase", "checkout", "switch",
            "branch", "reset", "revert", "restore", "stash", "tag", "cherry-pick", "clean", "rm", "mv");

    /** Whether a push has happened this turn, so the answer can say so. */
    private volatile boolean pushed;

    /** Puts a command in front of the developer and waits. */
    private boolean allowed(String command, boolean pushing) {
        AskTools.Change asking = new AskTools.Change(AskTools.Change.Kind.COMMAND,
                tools.root(), null, pushing ? command + "\n\n(this sends work off this machine)"
                        : command);
        try {
            return listener.approve(asking).join();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether a command may run.
     *
     * <p>Reading the project is one thing; starting a process is another, and the developer is
     * asked unless they have already said to get on with it. A build is not covered by this - it
     * is the project's own build, and it is what "why will this not compile" means.
     */
    private boolean allowedToRun(List<String> command) {
        if (autonomous) {
            return true;
        }
        AskTools.Change asking = new AskTools.Change(AskTools.Change.Kind.COMMAND,
                tools.root(), null, String.join(" ", command));
        try {
            return listener.approve(asking).join();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String step(String what, java.util.function.Supplier<String> work) {
        lastStep = what;
        listener.doing(what);
        String result = work.get();
        listener.did(what, result);
        return result;
    }

    /** Keeps the conversation inside the window by forgetting the oldest tool results first. */
    private void trim() {
        int window = windowChars();
        while (size() > window && history.size() > 4) {
            for (int i = 0; i < history.size(); i++) {
                if (history.get(i).content().startsWith("TOOL RESULT:")) {
                    history.remove(i);
                    if (i < history.size() && "assistant".equals(history.get(i).role())) {
                        history.remove(i);
                    }
                    break;
                }
            }
            if (history.stream().noneMatch(m -> m.content().startsWith("TOOL RESULT:"))) {
                history.remove(0);
            }
        }
    }

    private int size() {
        int total = 0;
        for (ChatProvider.Message message : history) {
            total += message.content().length();
        }
        return total;
    }

    private static String string(JsonObject call, String name) {
        return call.has(name) && call.get(name).isJsonPrimitive() ? call.get(name).getAsString() : "";
    }

    /** The fields of a run configuration, as the dialog's form names them. */
    private static java.util.Map<String, String> settings(JsonObject call) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (call.has("settings") && call.get("settings").isJsonObject()) {
            call.getAsJsonObject("settings").entrySet().forEach(entry -> {
                if (entry.getValue().isJsonPrimitive()) {
                    out.put(entry.getKey(), entry.getValue().getAsString());
                }
            });
        }
        return out;
    }

    private static List<String> strings(JsonObject call, String name) {
        List<String> out = new ArrayList<>();
        if (call.has(name) && call.get(name).isJsonArray()) {
            call.get(name).getAsJsonArray().forEach(element -> out.add(element.getAsString()));
        } else if (call.has(name) && call.get(name).isJsonPrimitive()) {
            out.addAll(List.of(call.get(name).getAsString().split("\\s+")));
        }
        return out;
    }
}
