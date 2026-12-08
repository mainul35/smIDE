package com.smide.lsp;

import com.smide.api.Ide;
import com.smide.api.editor.Editor;
import com.smide.api.lang.LanguageServerLauncher;
import com.smide.api.lang.LanguageSupport;
import com.smide.api.ui.Notifications;
import com.smide.api.ui.StatusBar;
import com.smide.api.util.Events;
import com.smide.api.workspace.Workspace;
import com.smide.editor.CodeEditor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Owns language-server sessions: one per (server, workspace), started when the first
 * file of that language opens in that workspace, stopped when the workspace closes.
 * Editors are bound to their session so the server sees every keystroke.
 */
public final class LspManager {

    private final Ide ide;
    private final Map<String, LspSession> sessions = new HashMap<>();
    private final Map<Editor, EditorLspBinding> bindings = new HashMap<>();
    /** The other languages inside a file, for files that have any: HTML and its script. */
    private final Map<Editor, VirtualDocuments> embedded = new HashMap<>();
    private final Set<String> offered = new HashSet<>();
    private final Set<String> installing = new HashSet<>();
    private final List<Consumer<LspSession>> sessionListeners = new ArrayList<>();
    private final Set<String> failedNotified = new HashSet<>();

    public LspManager(Ide ide) {
        this.ide = ide;
        ide.editors().addOpenedListener(this::bind);
        ide.editors().addClosedListener(this::unbind);
        ide.workspaces().addClosedListener(this::workspaceClosed);
        ide.events().subscribe(Events.FileSaved.class, ev -> ide.editors().find(ev.path())
                .map(bindings::get).ifPresent(EditorLspBinding::saved));
        for (Editor e : ide.editors().open()) {
            bind(e);
        }
    }

    public void addSessionListener(Consumer<LspSession> listener) {
        sessionListeners.add(listener);
    }

    /** Told whenever what there is to say about a server changes, session or no session. */
    private final List<Runnable> changeListeners = new ArrayList<>();

    /**
     * For anything showing the state of a server rather than of a session.
     *
     * <p>The status bar listened for sessions, which is fine until the interesting case is a
     * server that never got as far as having one: it drew itself once, before the file was
     * bound, and then nothing ever asked it again. So it went on saying what it had said when
     * it knew nothing.
     */
    public void addChangeListener(Runnable listener) {
        changeListeners.add(listener);
    }

    private void changed() {
        for (Runnable listener : List.copyOf(changeListeners)) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                System.err.println("smIDE: a language server listener failed: " + e);
            }
        }
    }

    public Optional<EditorLspBinding> bindingOf(Editor editor) {
        return Optional.ofNullable(bindings.get(editor));
    }

    public Optional<LspSession> sessionFor(Editor editor) {
        return bindingOf(editor).map(EditorLspBinding::session);
    }

    /** Why a server that is installed cannot be started, remembered so it is asked once. */
    private final Map<String, String> blocked = new HashMap<>();

    private Optional<String> cannotRun(LanguageServerLauncher launcher) {
        Optional<String> why;
        try {
            why = launcher.cannotRun(ide);
        } catch (RuntimeException e) {
            why = Optional.empty();
        }
        if (why.isPresent()) {
            blocked.put(launcher.serverId(), why.get());
        } else {
            blocked.remove(launcher.serverId());
        }
        return why;
    }

    private void reportBlocked(LanguageServerLauncher launcher, LanguageSupport language, String why) {
        if (!offered.add("blocked:" + launcher.serverId())) {
            return;
        }
        ide.notifications().error(launcher.displayName() + " cannot start",
                why + "\n\nUntil then there is no completion, no errors and no go-to-declaration"
                        + " for " + language.displayName() + ".");
    }

    /**
     * Why this editor's language has no server, in the fewest words that are true.
     *
     * <p>For the status bar, which said "not installed" of everything it had no session for -
     * of a server downloaded months ago, sitting in the tools directory, unable to start for a
     * reason the IDE had already been told. Empty when there is nothing to say: no server for
     * this language, or one that is running.
     */
    public Optional<String> whyNoSession(Editor editor) {
        if (!(editor instanceof CodeEditor code) || sessionFor(editor).isPresent()) {
            return Optional.empty();
        }
        Optional<LanguageServerLauncher> launcher = code.language().languageServer();
        if (launcher.isEmpty()) {
            return Optional.empty();
        }
        LanguageServerLauncher l = launcher.get();
        if (!l.isInstalled(ide)) {
            return Optional.of("not installed");
        }
        return Optional.of(blocked.containsKey(l.serverId()) ? "cannot start" : "not started");
    }

    /** The whole of why, for the tooltip and for the notification the click puts back up. */
    public Optional<String> blockedReason(Editor editor) {
        if (!(editor instanceof CodeEditor code)) {
            return Optional.empty();
        }
        return code.language().languageServer()
                .map(l -> blocked.get(l.serverId()));
    }

    /**
     * What clicking the status bar does when there is no session.
     *
     * <p>It used to call {@link #restart}, which for an editor with no binding binds it again -
     * and binding offers the install only once a session, so the second click and every click
     * after it did nothing whatsoever. A widget that invites a click has to answer one.
     */
    public void showWhy(Editor editor) {
        if (!(editor instanceof CodeEditor code)) {
            return;
        }
        Optional<LanguageServerLauncher> launcher = code.language().languageServer();
        if (launcher.isEmpty()) {
            return;
        }
        LanguageServerLauncher l = launcher.get();
        if (!l.isInstalled(ide)) {
            offered.remove(l.serverId());
            offerInstall(l, code.language());
            return;
        }
        String why = blocked.get(l.serverId());
        if (why != null) {
            offered.remove("blocked:" + l.serverId());
            reportBlocked(l, code.language(), why);
            return;
        }
        restart(editor);
    }

    private String key(LanguageServerLauncher launcher, Workspace workspace) {
        return launcher.serverId() + "@" + (launcher.perWorkspace() ? workspace.root() : "*");
    }

    private void bind(Editor editor) {
        if (!(editor instanceof CodeEditor code)) {
            return;
        }
        LanguageSupport language = code.language();
        // Done first and on its own: a page's script and style are checked whether or not
        // the server for the page itself is installed.
        bindEmbedded(code);
        Optional<LanguageServerLauncher> launcher = language.languageServer();
        if (launcher.isEmpty()) {
            return;
        }
        LanguageServerLauncher l = launcher.get();
        if (!l.isInstalled(ide)) {
            offerInstall(l, language);
            changed();
            return;
        }
        /* Installed, and still unable to run - which is a different thing and has to be said
           differently. Starting it anyway means a process that exits in a second, two minutes
           of waiting for an answer that cannot come, and a language that quietly has no
           completion, no errors and no navigation. */
        Optional<String> why = cannotRun(l);
        if (why.isPresent()) {
            reportBlocked(l, language, why.get());
            changed();
            return;
        }
        Workspace workspace = editor.workspace();
        String key = key(l, workspace);
        LspSession session = sessions.get(key);
        if (session == null || session.state() == LspSession.State.FAILED
                || session.state() == LspSession.State.STOPPED) {
            if (session != null && session.state() == LspSession.State.FAILED
                    && !failedNotified.add(key)) {
                return; // Already failed once; do not retry on every open.
            }
            session = startSession(l, workspace, key);
        }
        EditorLspBinding binding = new EditorLspBinding(ide, this, code, session);
        bindings.put(editor, binding);
        binding.attach();
    }

    private LspSession startSession(LanguageServerLauncher launcher, Workspace workspace, String key) {
        LspSession session = new LspSession(ide, launcher, launcher.perWorkspace() ? workspace : null);
        sessions.put(key, session);
        StatusBar.Progress progress = ide.statusBar().progress("Starting " + launcher.displayName(), false);
        session.addStateListener(state -> {
            if (state != LspSession.State.STARTING) {
                progress.done();
            }
            if (state == LspSession.State.FAILED) {
                ide.notifications().error(launcher.displayName() + " failed",
                        session.failure() + "\nLog: " + ide.homeDir().resolve("logs")
                                .resolve(launcher.serverId() + ".log"));
            }
            if (state == LspSession.State.READY) {
                // Open every already-bound document for this session.
                for (EditorLspBinding b : List.copyOf(bindings.values())) {
                    if (b.session() == session) {
                        b.serverReady();
                    }
                }
                List.copyOf(embedded.values()).forEach(VirtualDocuments::serverReady);
            }
        });
        sessionListeners.forEach(l -> l.accept(session));
        session.start();
        return session;
    }

    private void unbind(Editor editor) {
        EditorLspBinding binding = bindings.remove(editor);
        if (binding != null) {
            binding.detach();
        }
        VirtualDocuments documents = embedded.remove(editor);
        if (documents != null) {
            documents.detach();
        }
    }

    /** Starts checking the other languages inside this file, if there are any. */
    private void bindEmbedded(CodeEditor editor) {
        if (embedded.containsKey(editor)) {
            return;
        }
        VirtualDocuments.forEditor(ide, this, editor).ifPresent(documents -> {
            embedded.put(editor, documents);
            documents.attach();
        });
    }

    /**
     * The session for a language inside another one, started if it is not running.
     *
     * <p>Empty when that language has no server or its server is not installed, and
     * nothing is offered either way: see {@link VirtualDocuments}.
     */
    Optional<LspSession> sessionForEmbedded(LanguageSupport language, Workspace workspace) {
        Optional<LanguageServerLauncher> launcher = language.languageServer();
        if (launcher.isEmpty() || workspace == null || !launcher.get().isInstalled(ide)) {
            return Optional.empty();
        }
        LanguageServerLauncher l = launcher.get();
        String key = key(l, workspace);
        LspSession session = sessions.get(key);
        if (session == null || session.state() == LspSession.State.FAILED
                || session.state() == LspSession.State.STOPPED) {
            if (session != null && session.state() == LspSession.State.FAILED) {
                return Optional.empty();
            }
            session = startSession(l, workspace, key);
        }
        return Optional.of(session);
    }

    private void workspaceClosed(Workspace workspace) {
        for (Map.Entry<String, LspSession> e : List.copyOf(sessions.entrySet())) {
            LspSession s = e.getValue();
            if (s.workspace() == workspace) {
                s.stop();
                sessions.remove(e.getKey());
                failedNotified.remove(e.getKey());
            }
        }
    }

    /** Restarts the session serving the active editor. */
    public void restart(Editor editor) {
        EditorLspBinding binding = bindings.get(editor);
        if (binding == null) {
            bind(editor);
            return;
        }
        LspSession old = binding.session();
        String key = key(old.launcher(), editor.workspace() == null ? old.workspace() : editor.workspace());
        old.stop();
        sessions.remove(key);
        failedNotified.remove(key);
        List<Editor> affected = new ArrayList<>();
        for (Map.Entry<Editor, EditorLspBinding> e : List.copyOf(bindings.entrySet())) {
            if (e.getValue().session() == old) {
                e.getValue().detach();
                bindings.remove(e.getKey());
                affected.add(e.getKey());
            }
        }
        affected.forEach(this::bind);
    }

    public List<LspSession> sessions() {
        return List.copyOf(sessions.values());
    }

    public void stopAll() {
        sessions.values().forEach(LspSession::stop);
        sessions.clear();
    }

    // ------------------------------------------------------------------ install

    private void offerInstall(LanguageServerLauncher launcher, LanguageSupport language) {
        if (!offered.add(launcher.serverId())) {
            return;
        }
        Optional<LanguageServerLauncher.InstallRecipe> recipe = launcher.installRecipe();
        if (recipe.isEmpty()) {
            ide.notifications().info(launcher.displayName() + " not installed",
                    "Install it and put it on PATH to get completion and navigation for " + language.displayName() + ".");
            return;
        }
        ide.notifications().info(launcher.displayName() + " not installed",
                "Completion, navigation and errors for " + language.displayName() + " need it. "
                        + recipe.get().description(),
                new Notifications.NotificationAction("Install", () -> install(launcher, recipe.get())),
                new Notifications.NotificationAction("Not now", () -> {
                }));
    }

    public void install(LanguageServerLauncher launcher, LanguageServerLauncher.InstallRecipe recipe) {
        if (!installing.add(launcher.serverId())) {
            return;
        }
        StatusBar.Progress progress = ide.statusBar().progress("Installing " + launcher.displayName(), false);
        ide.window().runInBackground(() -> {
            try {
                recipe.run(ide, progress::update);
                ide.notifications().info(launcher.displayName() + " installed",
                        "Reopen a file to start it.");
                offered.remove(launcher.serverId());
                ide.window().runLater(() -> {
                    for (Editor e : ide.editors().open()) {
                        if (!bindings.containsKey(e)) {
                            bind(e);
                        }
                    }
                });
            } catch (Exception e) {
                ide.notifications().error("Install failed", launcher.displayName() + ": " + e.getMessage());
                offered.remove(launcher.serverId());
            } finally {
                installing.remove(launcher.serverId());
                progress.done();
            }
        });
    }
}
