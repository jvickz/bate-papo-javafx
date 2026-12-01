package br.com.batepapo.client;

import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.ClosePath;
import javafx.scene.shape.CubicCurveTo;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.PathElement;
import javafx.scene.text.Text;

final class MessageComposer extends VBox {
    private static final PseudoClass WRITING = PseudoClass.getPseudoClass("writing");
    private static final PseudoClass NEAR_LIMIT = PseudoClass.getPseudoClass("near-limit");
    private static final PseudoClass OVER_LIMIT = PseudoClass.getPseudoClass("over-limit");
    private static final int MAX_ROWS = 4;

    MessageComposer(TextArea editor, Button send, Label counter, Button attachment) {
        super(6);
        getStyleClass().add("message-composer");
        var surface = new HBox(8);
        surface.getStyleClass().add("compose-surface");
        surface.setAlignment(Pos.CENTER_LEFT);
        surface.setFillHeight(false);

        editor.getStyleClass().add("compose-editor");
        editor.setWrapText(true);
        editor.setMinWidth(0);
        editor.setAccessibleHelp("Enter envia a mensagem. Shift+Enter insere uma nova linha.");
        HBox.setHgrow(editor, Priority.ALWAYS);
        editor.focusedProperty().addListener((o, old, focused) -> surface.pseudoClassStateChanged(WRITING, focused));
        surface.pseudoClassStateChanged(WRITING, editor.isFocused());
        fitRows(editor);
        editor.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() != KeyCode.ENTER) return;
            event.consume();
            if (event.isAltDown() || event.isControlDown() || event.isMetaDown() || editor.isDisabled()) return;
            if (event.isShiftDown()) {
                if (editor.isEditable()) editor.replaceSelection("\n");
            } else if (!send.isDisabled()) {
                send.fire();
            }
        });
        // Windows can also deliver a typed carriage return following the handled key press.
        editor.addEventFilter(KeyEvent.KEY_TYPED, event -> {
            if ("\r".equals(event.getCharacter()) || "\n".equals(event.getCharacter())) event.consume();
        });

        if (attachment != null) {
            attachment.getStyleClass().add("compose-attach");
            attachment.setAccessibleText("Anexar foto ou vídeo");
            attachment.setGraphic(icon(new MoveTo(6, 11), new LineTo(11.2, 5.8),
                    new CubicCurveTo(13.5, 3.5, 16.3, 6.5, 14.2, 8.6), new LineTo(7.7, 15.1),
                    new CubicCurveTo(3.8, 19, -1.1, 14, 2.6, 10.3), new LineTo(10.2, 2.7),
                    new CubicCurveTo(15.7, -2.8, 23.2, 4.8, 17.8, 10.2), new LineTo(10.7, 17.3)));
            attachment.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            surface.getChildren().add(attachment);
        }
        send.getStyleClass().add("compose-send");
        send.setContentDisplay(ContentDisplay.RIGHT);
        send.setGraphic(icon(new MoveTo(2, 8), new LineTo(17, 2), new LineTo(11, 17),
                new LineTo(8.4, 10.6), new ClosePath(), new MoveTo(8.4, 10.6), new LineTo(17, 2)));
        send.setMinWidth(Region.USE_PREF_SIZE);
        surface.getChildren().addAll(editor, send);

        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var hints = new HBox(4, key("Enter"), new Label("envia"), key("Shift+Enter"), new Label("nova linha"));
        hints.getStyleClass().add("compose-shortcuts");
        hints.setAlignment(Pos.CENTER_LEFT);
        var details = new HBox(6, hints, spacer, counter);
        details.setAlignment(Pos.CENTER_LEFT);
        details.getStyleClass().add("compose-details");
        counter.getStyleClass().add("compose-count");
        counter.setMinWidth(Region.USE_PREF_SIZE);
        getChildren().addAll(surface, details);
    }

    static void updateCounter(Label counter, int used, int limit) {
        counter.setText(used + " / " + limit);
        counter.setVisible(used > 0);
        counter.pseudoClassStateChanged(NEAR_LIMIT, used >= limit * 9 / 10 && used <= limit);
        counter.pseudoClassStateChanged(OVER_LIMIT, used > limit);
        counter.setAccessibleText(used > limit ? "Limite excedido em " + (used - limit) + " caracteres"
                : used + " de " + limit + " caracteres");
    }

    private static Label key(String text) {
        var key = new Label(text);
        key.getStyleClass().add("compose-key");
        return key;
    }

    private static StackPane icon(PathElement... strokes) {
        var path = new Path(strokes);
        path.getStyleClass().add("compose-icon");
        var box = new StackPane(path);
        box.setMinSize(20, 20);
        box.setPrefSize(20, 20);
        box.setMaxSize(20, 20);
        box.setMouseTransparent(true);
        return box;
    }

    private static void fitRows(TextArea editor) {
        var sample = new Text();
        var single = new Text("Ag");
        Runnable resize = () -> {
            String value = editor.getText();
            if (value.isEmpty() || editor.getWidth() < 24) {
                editor.setPrefRowCount(1);
                return;
            }
            // Bound layout work on a long paste; the editor keeps the complete text.
            String start = value.substring(0, Math.min(value.length(), 4096));
            single.setFont(editor.getFont());
            sample.setFont(editor.getFont());
            sample.setWrappingWidth(Math.max(1, editor.getWidth() - 16));
            sample.setText(start.endsWith("\n") ? start + " " : start);
            double lines = sample.getLayoutBounds().getHeight() / single.getLayoutBounds().getHeight();
            editor.setPrefRowCount(Math.clamp((int) Math.ceil(lines - 0.05), 1, MAX_ROWS));
        };
        editor.textProperty().addListener(observable -> resize.run());
        editor.widthProperty().addListener(observable -> resize.run());
        editor.fontProperty().addListener(observable -> resize.run());
        resize.run();
    }
}
