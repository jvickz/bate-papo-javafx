package br.com.batepapo.client;

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.ListChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds messages in the displayed channel without filtering the timeline or changing its selection. */
final class ChannelSearch extends HBox {
    private final ListView<ChatApp.Line> timeline;
    private final TextField query = new TextField();
    private final Label count = new Label();
    private final Button previous = new Button("Anterior");
    private final Button next = new Button("Próxima");
    private final List<ChatApp.Line> matches = new ArrayList<>();
    private final SimpleObjectProperty<ChatApp.Line> current = new SimpleObjectProperty<>();
    private Node previousFocus;

    ChannelSearch(ListView<ChatApp.Line> timeline) {
        super(8);
        this.timeline = timeline;
        setId("channelSearch");
        getStyleClass().add("channel-search");
        setAlignment(Pos.CENTER_LEFT);
        setVisible(false);
        managedProperty().bind(visibleProperty());
        query.setId("searchQuery");
        query.setPromptText("Buscar texto, @usuário ou arquivo");
        query.setAccessibleText("Buscar no histórico deste canal");
        query.setMinWidth(75);
        HBox.setHgrow(query, Priority.ALWAYS);
        count.setId("searchCount");
        count.getStyleClass().add("muted");
        count.setMinWidth(USE_PREF_SIZE);
        previous.setId("previousMatch");
        next.setId("nextMatch");
        previous.setOnAction(event -> step(-1));
        next.setOnAction(event -> step(1));
        var close = new Button("Fechar");
        close.setId("closeSearch");
        close.setOnAction(event -> dismiss());
        for (var button : List.of(previous, next, close)) {
            button.getStyleClass().add("secondary-button");
            button.setMinWidth(USE_PREF_SIZE);
        }
        getChildren().addAll(query, count, previous, next, close);
        query.textProperty().addListener((observable, before, after) -> rebuild(true));
        query.setOnAction(event -> step(1));
        timeline.getItems().addListener((ListChangeListener<ChatApp.Line>) change -> rebuild(false));
    }

    ReadOnlyObjectProperty<ChatApp.Line> currentMatch() {
        return current;
    }

    void open() {
        if (!isVisible()) {
            previousFocus = getScene().getFocusOwner();
            setVisible(true);
            rebuild(false);
        }
        query.requestFocus();
        query.selectAll();
    }

    void reset() {
        setVisible(false);
        previousFocus = null;
        query.clear();
        matches.clear();
        current.set(null);
    }

    void dismiss() {
        Node target = previousFocus;
        reset();
        if (target != null) target.requestFocus();
    }

    private void rebuild(boolean newQuery) {
        if (!isVisible()) return;
        var term = query.getText().strip().toLowerCase(Locale.ROOT);
        var author = term.startsWith("@") && term.length() > 1 ? term.substring(1) : term;
        matches.clear();
        if (!term.isEmpty()) {
            for (var line : timeline.getItems()) {
                if (line.name() != null && (line.text().toLowerCase(Locale.ROOT).contains(term)
                        || line.name().toLowerCase(Locale.ROOT).contains(author))) matches.add(line);
            }
        }
        var position = newQuery ? -1 : matches.indexOf(current.get());
        if (position < 0) position = matches.size() - 1;
        previous.setDisable(matches.size() < 2);
        next.setDisable(matches.size() < 2);
        if (position < 0) {
            current.set(null);
            count.setText(term.isEmpty() ? "" : "Nenhum resultado");
        } else {
            show(position, newQuery || current.get() != matches.get(position));
        }
    }

    private void step(int direction) {
        if (matches.isEmpty()) return;
        int position = Math.floorMod(matches.indexOf(current.get()) + direction, matches.size());
        show(position, true);
    }

    private void show(int position, boolean reveal) {
        var line = matches.get(position);
        current.set(line);
        count.setText((position + 1) + " de " + matches.size());
        if (reveal) timeline.scrollTo(line);
    }
}
