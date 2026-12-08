package com.smide.lsp;

import com.smide.api.Ide;
import com.smide.api.editor.Editor;
import com.smide.api.ui.StatusBarWidget;
import com.smide.editor.CodeEditor;
import com.smide.ui.Icons;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

import java.util.Optional;

/** "JDT LS: ready" on the status bar, for the active editor's language. Click to restart. */
public final class LspStatusWidget implements StatusBarWidget {

    private final Ide ide;
    private final LspManager manager;
    private final HBox box = new HBox(4);
    private final Label label = new Label();
    private final Tooltip tooltip = com.smide.api.ui.Tooltips.of(
            "Language server for this file. Click to restart.");
    private Editor current;

    public LspStatusWidget(Ide ide, LspManager manager) {
        this.ide = ide;
        this.manager = manager;
        box.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(label);
        box.setOnMouseClicked(e -> {
            if (current == null) {
                return;
            }
            if (manager.sessionFor(current).isPresent()) {
                manager.restart(current);
            } else {
                // No session: restarting one that does not exist is how this did nothing at all.
                manager.showWhy(current);
            }
        });
        Tooltip.install(box, tooltip);
        ide.editors().addActiveListener(e -> {
            current = e.orElse(null);
            update();
        });
        manager.addSessionListener(s -> s.addStateListener(state -> update()));
        // And for the servers that never get a session to listen to.
        manager.addChangeListener(() -> ide.window().runLater(this::update));
        update();
    }

    private void update() {
        Optional<LspSession> session = current == null ? Optional.empty() : manager.sessionFor(current);
        /* Whatever is actually the matter, rather than "not installed" for all of it. A server
           sitting in the tools directory that cannot start is not an uninstalled server, and
           telling somebody to install what they installed in November is how a Java project
           ends up with no navigation and nobody any the wiser. */
        Optional<String> why = current == null ? Optional.empty() : manager.whyNoSession(current);
        if (current instanceof CodeEditor code && session.isEmpty() && why.isPresent()) {
            label.setText(code.language().languageServer().get().displayName() + ": " + why.get());
            label.setGraphic(Icons.of(
                    "not installed".equals(why.get()) ? "fth-download" : "fth-alert-circle", 12));
            tooltip.setText(manager.blockedReason(current)
                    .orElse("Language server for this file. Click to see why it is not running."));
            box.setVisible(true);
            box.setManaged(true);
            return;
        }
        tooltip.setText("Language server for this file. Click to restart.");
        if (session.isEmpty()) {
            box.setVisible(false);
            box.setManaged(false);
            return;
        }
        LspSession s = session.get();
        String state = switch (s.state()) {
            case STARTING -> "starting";
            case READY -> "ready";
            case FAILED -> "failed";
            case STOPPED -> "stopped";
        };
        label.setText(s.displayName() + ": " + state);
        label.setGraphic(Icons.of(switch (s.state()) {
            case READY -> "fth-check-circle";
            case STARTING -> "fth-loader";
            default -> "fth-alert-circle";
        }, 12));
        box.setVisible(true);
        box.setManaged(true);
    }

    @Override
    public String id() {
        return "lsp";
    }

    @Override
    public Node node() {
        return box;
    }

    @Override
    public int order() {
        return 50;
    }
}
