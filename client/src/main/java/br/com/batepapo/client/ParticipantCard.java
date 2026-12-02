package br.com.batepapo.client;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class ParticipantCard extends VBox {
    ParticipantCard(ListView<String> people, TextArea composer, Consumer<String> openDirect, Runnable showChannel, Supplier<String> ownName) {
        super(6);
        setId("participantCard");
        getStyleClass().add("participant-card");

        var initials = new Label();
        initials.getStyleClass().add("participant-initials");
        var account = new Label();
        account.setId("participantAccount");
        account.setWrapText(true);
        account.setMinWidth(0);
        var heading = new HBox(8, initials, account);
        heading.setAlignment(Pos.CENTER_LEFT);
        var mention = new Button("Mencionar");
        mention.setId("mentionParticipant");
        mention.getStyleClass().add("secondary-button");
        mention.setMaxWidth(Double.MAX_VALUE);
        mention.disableProperty().bind(composer.disabledProperty());
        var selection = people.getSelectionModel().selectedItemProperty();
        mention.setOnAction(event -> {
            String name = selection.get();
            if (name != null) { showChannel.run(); insertMention(composer, name); }
        });
        var direct = new Button("Privado");
        direct.setId("directParticipant");
        direct.getStyleClass().add("secondary-button");
        direct.setOnAction(event -> {
            String name = selection.get();
            if (name != null && !name.equalsIgnoreCase(ownName.get())) openDirect.accept(name);
        });
        getChildren().addAll(heading, new HBox(6, mention, direct));
        visibleProperty().bind(selection.isNotNull());
        managedProperty().bind(visibleProperty());
        selection.addListener((observable, before, name) -> {
            if (name == null) return;
            var letters = new StringBuilder(2);
            for (String part : name.split("_")) {
                if (!part.isEmpty()) letters.append(part.charAt(0));
                if (letters.length() == 2) break;
            }
            initials.setText(letters.isEmpty() ? "_" : letters.toString().toUpperCase(Locale.ROOT));
            account.setText("@" + name);
            direct.setDisable(name.equalsIgnoreCase(ownName.get()));
            direct.setAccessibleText("Abrir conversa privada com @" + name);
            mention.setAccessibleText("Mencionar @" + name + " na mensagem");
        });
    }

    private static void insertMention(TextArea composer, String name) {
        String text = composer.getText();
        var range = composer.getSelection();
        int start = range.getStart(), end = range.getEnd();
        String prefix = start > 0 && !Character.isWhitespace(text.codePointBefore(start)) ? " " : "";
        boolean nextIsWord = end < text.length() && (Character.isLetterOrDigit(text.codePointAt(end))
                || text.charAt(end) == '_' || text.charAt(end) == '@');
        String suffix = end == text.length() || nextIsWord ? " " : "";
        composer.replaceText(start, end, prefix + "@" + name + suffix);
        composer.requestFocus();
    }
}
