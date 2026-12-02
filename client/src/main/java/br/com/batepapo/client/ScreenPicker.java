package br.com.batepapo.client;

import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Window;
import java.util.List;
import java.util.function.BiConsumer;

final class ScreenPicker {
    private ScreenPicker() {}

    static ChoiceDialog<VoiceEngine.Screen> create(Window owner, String title, List<VoiceEngine.Screen> screens,
                                                  boolean supportsAudio, BiConsumer<VoiceEngine.Screen, Boolean> confirmed) {
        var dialog = new ChoiceDialog<>(screens.getFirst(), screens);
        dialog.initOwner(owner);
        dialog.setTitle("Wavecove");
        dialog.setHeaderText(title);
        dialog.setContentText("Monitor");
        var pane = dialog.getDialogPane();
        pane.setId("screenPicker");
        pane.setAccessibleText("Selecione o monitor que ficará visível durante a chamada.");
        pane.getStylesheets().addAll(owner.getScene().getStylesheets());
        pane.getStyleClass().add("screen-picker");
        var includeAudio = new CheckBox("Incluir áudio do computador");
        if (supportsAudio) {
            includeAudio.setId("screenIncludeAudio");
            includeAudio.setTextFill(Color.web("#e2f3f4"));
            var explanation = new Label("Inclui os sons reproduzidos por outros aplicativos.");
            explanation.setWrapText(true);
            pane.setContent(new VBox(8, pane.getContent(), new VBox(3, includeAudio, explanation)));
        }
        ((Button) pane.lookupButton(ButtonType.OK)).setText("Compartilhar");
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setText("Cancelar");
        dialog.setOnHidden(e -> confirmed.accept(dialog.getResult(), includeAudio.isSelected()));
        return dialog;
    }
}
