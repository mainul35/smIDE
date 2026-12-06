package com.smide.execution;

import com.smide.ui.Icons;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.StyleClassedTextArea;
import org.fxmisc.richtext.model.TwoDimensional;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A read-only styled log with a stdin line at the bottom, a toolbar down its left edge,
 * and clickable file references in the output.
 */
public final class ConsoleView extends BorderPane {

    /** Something in the output that points at a file: {@code (Foo.java:12)} or {@code /path/x.py:3}. */
    public record FileRef(String fileName, int line, int column) {
    }

    private static final Pattern STACK_FRAME = Pattern.compile("\\(([\\w$]+\\.(?:java|kt|scala|groovy)):(\\d+)\\)");
    private static final Pattern PATH_REF = Pattern.compile(
            "((?:[A-Za-z]:)?[\\w./\\\\~-]+\\.[A-Za-z0-9]{1,8}):(\\d+)(?::(\\d+))?");
    private static final int MAX_CHARS = 2_000_000;

    private final StyleClassedTextArea area = new StyleClassedTextArea();
    private final AnsiParser ansi = new AnsiParser();
    private final TextField input = new TextField();
    private final ToggleButton scrollLock = new ToggleButton();
    private final VBox toolbar = new VBox();
    private final StringBuilder buffer = new StringBuilder();
    private final List<List<String>> bufferStyles = new ArrayList<>();
    private final Object lock = new Object();
    private boolean flushScheduled;
    private Consumer<FileRef> onFileRef;
    private Consumer<String> onInput;

    public ConsoleView() {
        area.setEditable(false);
        area.setWrapText(true);
        area.getStyleClass().add("console-area");
        area.addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 1 && onFileRef != null) {
                handleClick();
            }
        });
        VirtualizedScrollPane<StyleClassedTextArea> output = new VirtualizedScrollPane<>(area);
        output.setMinHeight(0);
        setCenter(output);

        input.getStyleClass().add("console-input");
        input.setPromptText("Send to the process's standard input, Enter to send");
        input.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER && onInput != null) {
                onInput.accept(input.getText() + System.lineSeparator());
                appendTyped("> " + input.getText());
                input.clear();
                e.consume();
            }
        });
        setBottom(input);

        scrollLock.setGraphic(Icons.of("fth-arrow-down-circle", 14));
        scrollLock.setTooltip(com.smide.api.ui.Tooltips.of("Scroll to the end"));
        scrollLock.setSelected(true);
        scrollLock.getStyleClass().add("icon-button");
        scrollLock.setFocusTraversable(false);
        toolbar.getStyleClass().add("console-toolbar");
        toolbar.getChildren().add(scrollLock);
        toolbar.setAlignment(Pos.TOP_CENTER);
        /* A column of buttons is at least as tall as its buttons, and a border pane is at
           least as tall as its tallest side. A Run window shorter than the four buttons
           therefore kept the console at their height and cut off its bottom - the input
           field, so a program asking for input could not be answered. The column may now
           shrink, hiding the buttons that do not fit rather than the field. */
        toolbar.setMinHeight(0);
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(toolbar.widthProperty());
        clip.heightProperty().bind(toolbar.heightProperty());
        toolbar.setClip(clip);
        input.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        setMinHeight(0);
        setLeft(toolbar);
    }

    public VBox toolbar() {
        return toolbar;
    }

    public void setOnFileRef(Consumer<FileRef> handler) {
        this.onFileRef = handler;
    }

    public void setOnInput(Consumer<String> handler) {
        this.onInput = handler;
        input.setDisable(handler == null);
    }

    public void setInputEnabled(boolean enabled) {
        input.setDisable(!enabled);
    }

    /**
     * What the program said. Any thread.
     *
     * <p>Marked as the program's own words rather than left unstyled, because three
     * different things are written into this one window - what the IDE says about running
     * the program, what the program says, and what the reader typed at it - and telling
     * them apart by reading them is work the colours should be doing. A run the program
     * coloured itself with an escape code keeps that colour: it asked for it.
     */
    public void append(String chunk) {
        List<AnsiParser.Run> runs;
        synchronized (ansi) {
            runs = ansi.feed(chunk);
        }
        synchronized (lock) {
            for (AnsiParser.Run run : runs) {
                buffer.append(run.text());
                String styles = run.styles().isEmpty()
                        ? "console-output" : String.join(" ", run.styles());
                bufferStyles.add(List.of(run.text().length() + "", styles));
            }
        }
        scheduleFlush();
    }

    /** A line from the IDE itself - the command, where it ran, how it ended. Any thread. */
    public void appendSystem(String line) {
        Platform.runLater(() -> {
            flushNow();
            appendStyled(line + "\n", List.of("console-system"), "console-system-line");
        });
    }

    /**
     * A line the reader typed and sent to the program. Any thread.
     *
     * <p>On a line of its own, always. A program that asks a question prints it without a
     * newline and waits - "Enter your name: " - so the echo would otherwise land in the
     * same paragraph as the question, and the band that says "this came from you" would
     * reach back over a sentence that came from the program.
     */
    public void appendTyped(String line) {
        Platform.runLater(() -> {
            flushNow();
            if (area.getLength() > 0 && !"\n".equals(area.getText(area.getLength() - 1, area.getLength()))) {
                area.appendText("\n");
            }
            appendStyled(line + "\n", List.of("console-typed"), "console-typed-line");
        });
    }

    public void appendError(String line) {
        Platform.runLater(() -> {
            flushNow();
            appendStyled(line + "\n", List.of("console-error"), "console-error-line");
        });
    }

    private void scheduleFlush() {
        synchronized (lock) {
            if (flushScheduled) {
                return;
            }
            flushScheduled = true;
        }
        Platform.runLater(this::flushNow);
    }

    private void flushNow() {
        String text;
        List<List<String>> styles;
        synchronized (lock) {
            flushScheduled = false;
            if (buffer.length() == 0) {
                return;
            }
            text = buffer.toString();
            styles = new ArrayList<>(bufferStyles);
            buffer.setLength(0);
            bufferStyles.clear();
        }
        int pos = 0;
        for (List<String> s : styles) {
            int len = Integer.parseInt(s.get(0));
            String piece = text.substring(pos, pos + len);
            List<String> classes = s.get(1).isEmpty() ? List.of() : List.of(s.get(1).split(" "));
            appendStyled(piece, classes);
            pos += len;
        }
    }

    private void appendStyled(String text, List<String> classes) {
        appendStyled(text, classes, null);
    }

    /**
     * Appends text, and optionally gives the lines it lands on a style of their own.
     *
     * <p>The line's style, not the letters': a line style is on the paragraph, so it
     * paints the whole width of the window rather than stopping where the words stop.
     * That is what makes the IDE's own lines read as a band of chrome at a glance, and
     * the program's output read as the thing written on the paper between them -
     * reported as "the black output among the grey is still hard to pick out", which it
     * was, because a shade of grey is not much to go on when the lines are long.
     */
    private void appendStyled(String text, List<String> classes, String lineClass) {
        int start = area.getLength();
        area.appendText(text);
        if (!classes.isEmpty()) {
            area.setStyle(start, start + text.length(), classes);
        }
        if (lineClass != null) {
            styleLines(start, text, lineClass);
        }
        markLinks(start, text);
        if (area.getLength() > MAX_CHARS) {
            area.deleteText(0, area.getLength() - MAX_CHARS);
        }
        if (scrollLock.isSelected()) {
            area.moveTo(area.getLength());
            area.requestFollowCaret();
        }
    }

    /**
     * Marks every paragraph the new text actually wrote something on.
     *
     * <p>Only those: a line that begins with a blank line - "\nProcess finished" - would
     * otherwise band the empty paragraph above it as well, and a band with nothing on it
     * is a stripe across the window for no reason.
     */
    private void styleLines(int base, String text, String lineClass) {
        int first = 0;
        while (first < text.length() && (text.charAt(first) == '\n' || text.charAt(first) == '\r')) {
            first++;
        }
        int last = text.length() - 1;
        while (last > first && (text.charAt(last) == '\n' || text.charAt(last) == '\r')) {
            last--;
        }
        if (first > last) {
            return;
        }
        int from = paragraphAt(base + first);
        int to = paragraphAt(base + last);
        for (int paragraph = from; paragraph <= to && paragraph < area.getParagraphs().size();
                paragraph++) {
            area.setParagraphStyle(paragraph, List.of(lineClass));
        }
    }

    private int paragraphAt(int offset) {
        return area.offsetToPosition(Math.min(offset, Math.max(0, area.getLength() - 1)),
                TwoDimensional.Bias.Forward).getMajor();
    }

    private void markLinks(int base, String text) {
        for (Pattern p : List.of(STACK_FRAME, PATH_REF)) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                int start = base + m.start(1);
                int end = base + m.end(2);
                List<String> existing = new ArrayList<>(area.getStyleOfChar(start));
                if (!existing.contains("console-link")) {
                    existing.add("console-link");
                    area.setStyle(start, end, existing);
                }
            }
        }
    }

    private void handleClick() {
        int offset = area.getCaretPosition();
        if (offset < 0 || offset >= area.getLength()) {
            return;
        }
        if (!area.getStyleOfChar(offset).contains("console-link")) {
            return;
        }
        int par = area.offsetToPosition(offset, TwoDimensional.Bias.Forward).getMajor();
        int col = area.offsetToPosition(offset, TwoDimensional.Bias.Forward).getMinor();
        String line = area.getParagraph(par).getText();
        for (Pattern p : List.of(STACK_FRAME, PATH_REF)) {
            Matcher m = p.matcher(line);
            while (m.find()) {
                if (col >= m.start() && col <= m.end()) {
                    int column = p == PATH_REF && m.group(3) != null ? Integer.parseInt(m.group(3)) : 1;
                    onFileRef.accept(new FileRef(m.group(1), Integer.parseInt(m.group(2)), column));
                    return;
                }
            }
        }
    }

    public void clear() {
        area.clear();
    }

    public String text() {
        return area.getText();
    }
}
