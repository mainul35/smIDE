package com.smide.plugins.assistant;

import com.mdviewer.ai.AiConfig;
import com.mdviewer.ai.ChatProvider;
import com.smide.api.Ide;

import java.util.List;
import java.util.function.Consumer;

/**
 * The one place the assistant talks to a model.
 *
 * <p>Every request goes out on a thread of its own and comes back on the JavaFX thread,
 * because a reply takes as long as the model takes and the window has to stay alive
 * meanwhile. The host allowlist is enforced inside {@link ChatProvider}, before a request
 * is built, so nothing here can route around it.
 *
 * <p>This assistant does not write code. That is a property of the prompts in
 * {@link Prompts}, not of this class, which would send anything it was given.
 */
public final class Assistant {

    /** A request in flight, so a panel can stop waiting for one it no longer wants. */
    public static final class Turn {

        private volatile boolean cancelled;
        private volatile Thread worker;

        public void cancel() {
            cancelled = true;
            Thread thread = worker;
            if (thread != null) {
                thread.interrupt();
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    /** Raised inside the stream to unwind a turn the panel has given up on. */
    private static final class Abandoned extends RuntimeException {
        private Abandoned() {
            super(null, null, false, false);
        }
    }

    private final Ide ide;
    private final AssistantConfig config;
    private final ChatProvider provider;

    public Assistant(Ide ide, AssistantConfig config) {
        this.ide = ide;
        this.config = config;
        this.provider = new ChatProvider(config.ai());
    }

    public Ide ide() {
        return ide;
    }

    public AssistantConfig config() {
        return config;
    }

    /**
     * Sends a conversation and streams the reply.
     *
     * <p>{@code onToken} arrives many times on the JavaFX thread as fragments come in;
     * exactly one of {@code onDone} or {@code onError} follows, unless the turn was
     * cancelled, in which case neither does.
     */
    public Turn ask(List<ChatProvider.Message> messages, Consumer<String> onToken,
                    Consumer<String> onDone, Consumer<String> onError) {
        return ask(messages, null, onToken, onDone, onError);
    }

    /**
     * The same, on a named model rather than the one in the settings.
     *
     * <p>For a turn that has been routed: an endpoint fronting a dozen models has one that reads
     * pictures and one that writes code, and which of them answers is a decision about the job
     * rather than a setting. Null means the setting, as before.
     */
    public Turn ask(List<ChatProvider.Message> messages, String model, Consumer<String> onToken,
                    Consumer<String> onDone, Consumer<String> onError) {
        return askFragments(messages, model, fragment -> {
            if (ChatProvider.Fragment.ANSWER.equals(fragment.kind())) {
                onToken.accept(fragment.text());
            }
        }, onDone, onError);
    }

    /**
     * The same, with the whole stream reported as it arrives - answer, thinking, keep-alive.
     *
     * <p>For a caller watching over the request's health rather than just reading it. A thinking
     * model says nothing through {@code content} while it reasons, and an endpoint says nothing
     * through {@code data} while it waits on its upstream, yet both are alive in both cases. A
     * watchdog keyed on answer tokens alone reads that silence as death and cancels a turn that
     * was working perfectly well - which is how a question came to be thought about for three
     * minutes and then given up on, three times over.
     *
     * <p>Not an overload of {@link #ask}: the callbacks differ only in the type they consume,
     * and Java erases both to the same signature.
     */
    public Turn askFragments(List<ChatProvider.Message> messages, String model,
                             Consumer<ChatProvider.Fragment> onFragments,
                             Consumer<String> onDone, Consumer<String> onError) {
        Turn turn = new Turn();
        if (!config.ready()) {
            ide.window().runLater(() -> onError.accept(config.whyNotReady()));
            return turn;
        }
        AiConfig.Endpoint endpoint = on(config.endpoint(), model);
        ide.window().runInBackground(() -> {
            turn.worker = Thread.currentThread();
            try {
                String whole = provider.streamFragments(endpoint, messages, fragment -> {
                    if (turn.cancelled) {
                        throw new Abandoned();
                    }
                    ide.window().runLater(() -> {
                        if (!turn.cancelled) {
                            onFragments.accept(fragment);
                        }
                    });
                });
                if (!turn.cancelled) {
                    // Every tab gets the reply with the model's own machinery taken out of it.
                    String said = Replies.cleaned(whole);
                    ide.window().runLater(() -> onDone.accept(said));
                }
            } catch (Abandoned e) {
                // Asked for by the panel; there is nobody left to tell.
            } catch (Exception e) {
                if (!turn.cancelled) {
                    String message = describe(e);
                    ide.window().runLater(() -> onError.accept(message));
                }
            } finally {
                turn.worker = null;
                // interrupt() may have arrived after the request finished.
                Thread.interrupted();
            }
        });
        return turn;
    }

    /** The same endpoint, with a different model on it. */
    private static AiConfig.Endpoint on(AiConfig.Endpoint endpoint, String model) {
        return model == null || model.isBlank() || model.equals(endpoint.model())
                ? endpoint
                : new AiConfig.Endpoint(endpoint.name(), endpoint.baseUrl(), model, endpoint.apiKey());
    }

    /**
     * One question, one answer, no streaming. Blocks for at most {@code seconds}.
     *
     * <p>For the asking that is not the work: which model should do this job. It is a sentence
     * long and nobody is watching it arrive, so it has none of the machinery of a turn.
     */
    public String askOnce(AiConfig.Endpoint endpoint, String model, String question, int seconds) {
        java.util.concurrent.CompletableFuture<String> answer = new java.util.concurrent.CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try {
                answer.complete(provider.stream(on(endpoint, model),
                        List.of(new ChatProvider.Message("user", question)), fragment -> { }));
            } catch (Exception e) {
                answer.complete(null);
            }
        }, "smide-model-choice");
        worker.setDaemon(true);
        worker.start();
        try {
            return answer.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            worker.interrupt();
            return null;
        }
    }

    /** The model names the endpoint offers. Blocks; callers are already off the FX thread. */
    public List<String> models(AiConfig.Endpoint endpoint) {
        List<String> offered = provider.listModels(endpoint);
        return offered.isEmpty() ? Ollama.models(endpoint, config.ai()) : offered;
    }

    /** Proves the host and key work, sending no code at all. Blocks. */
    public String test(AiConfig.Endpoint endpoint) {
        return provider.testConnection(endpoint);
    }

    /** The part of a failure worth putting on screen. Never the stack trace. */
    private String describe(Exception e) {
        if (e instanceof ChatProvider.NotAllowedException) {
            return e.getMessage();
        }
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        String text = message.length() > 400 ? message.substring(0, 400) + "..." : message;
        /* A 401 is configuration, not a fault, and the endpoint says so in its own words -
           "No api key passed in" - which tells somebody what is wrong and nothing about
           where to put one. The answer is two levels into Settings, so it gets said. */
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("401") || lower.contains("api key") || lower.contains("unauthorized")) {
            text += "\n\nThis provider has no key. Press **Configure** to add one, or set"
                    + " the environment variable named against it in " + config.file() + ".";
        } else if (gatewayGaveUp(lower)) {
            /* 524 is Cloudflare's, and it says nothing anybody can act on. What it means
               is that the proxy in front of the model waited its limit and heard nothing,
               which for a large model that has just been asked its first question in a
               while is ordinary - it is still being loaded. Saying so is the difference
               between trying again and concluding the assistant is broken. */
            text += "\n\nThat is the proxy in front of the model giving up, not the IDE and"
                    + " not your request: nothing came back within its time limit. Usually"
                    + " the model is still loading on the server, or is busy with somebody"
                    + " else. Try again in a minute; if it keeps happening, choose a smaller"
                    + " model in Settings > Tools > Assistant, or point the assistant at one"
                    + " running on this machine, which has no proxy in front of it.";
        }
        return text;
    }

    /** Whether a failure is something in front of the model timing out rather than answering. */
    private static boolean gatewayGaveUp(String lower) {
        return lower.contains("524") || lower.contains("504") || lower.contains("502")
                || lower.contains("503") || lower.contains("timed out")
                || lower.contains("timeout") || lower.contains("gateway");
    }
}
