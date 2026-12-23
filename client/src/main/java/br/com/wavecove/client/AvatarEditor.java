package br.com.wavecove.client;

import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class AvatarEditor {
    private final ProfileAvatars profiles;
    private final ProfileAvatars.Photo target;
    private final Dialog<ButtonType> dialog = new Dialog<>();
    private final SimpleObjectProperty<Image> preview = new SimpleObjectProperty<>();
    private final Button choose = new Button("Escolher foto…");
    private final Button remove = new Button("Remover");
    private final Label status = new Label();
    private final Button save;
    private final Button cancel;
    private boolean dirty;
    private boolean preparing;
    private boolean saving;
    private boolean closed;
    private byte[] chosen;

    AvatarEditor(ProfileAvatars profiles, ProfileAvatars.Photo target, Window owner) {
        this.profiles = profiles;
        this.target = target;
        String id = target.group() ? "groupPhoto" : "profilePhoto";
        dialog.initOwner(owner);
        dialog.setTitle(target.group() ? "Ícone do grupo · Wave Cove" : "Foto de perfil · Wave Cove");
        var pane = dialog.getDialogPane();
        pane.getStyleClass().addAll("wavecove-dialog", "profile-avatar-editor");
        pane.getStylesheets().addAll(owner.getScene().getStylesheets());
        var picture = ProfileAvatars.picture(target.name(), 72, preview);
        picture.getStyleClass().add("profile-avatar-preview");
        picture.setId(id + "Preview");
        var name = new Label(target.group() ? target.name() : "@" + target.name());
        name.getStyleClass().add("sender");
        var help = new Label("JPG ou PNG, até 8 MB");
        help.getStyleClass().add("muted");
        var details = new VBox(4, name, help);
        details.setAlignment(Pos.CENTER_LEFT);
        var identity = new HBox(14, picture, details);
        identity.setAlignment(Pos.CENTER_LEFT);
        choose.setId(id + "Choose");
        remove.setId(id + "Remove");
        choose.getStyleClass().add("secondary-button");
        remove.getStyleClass().add("secondary-button");
        choose.setOnAction(e -> choose());
        remove.setOnAction(e -> {
            dirty = true;
            chosen = null;
            preview.set(null);
            status(target.group() ? "A inicial do grupo aparecerá no lugar da imagem." : "Sua inicial aparecerá no lugar da foto.", false);
            updateButtons();
        });
        status.setId(id + "Status");
        status.setWrapText(true);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        var controls = new VBox(14, identity, new HBox(8, choose, remove), status);
        controls.setPrefWidth(320);
        pane.setContent(controls);
        var saveType = new ButtonType("Salvar", ButtonBar.ButtonData.OK_DONE);
        var cancelType = new ButtonType("Cancelar", ButtonBar.ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(cancelType, saveType);
        cancel = (Button) pane.lookupButton(cancelType);
        cancel.setId(id + "Cancel");
        save = (Button) pane.lookupButton(saveType);
        save.setId(id + "Save");
        save.getStyleClass().add("primary");
        save.addEventFilter(ActionEvent.ACTION, e -> { e.consume(); commit(); });
        dialog.setOnCloseRequest(e -> { if (saving && !closed) e.consume(); });
        dialog.setOnHidden(e -> closed = true);
        dialog.setOnShown(e -> WindowsTitleBar.apply((Stage) pane.getScene().getWindow()));
        updateButtons();
    }

    void show() {
        dialog.show();
        profiles.currentPhoto(target).whenCompleteAsync((image, failure) -> {
            if (closed || dirty) return;
            if (failure == null) preview.set(image);
            else if (!preparing) status(message(failure), true);
            updateButtons();
        }, Platform::runLater);
    }

    boolean showing() { return dialog.isShowing(); }
    void focus() { dialog.getDialogPane().getScene().getWindow().requestFocus(); }

    private void choose() {
        var chooser = new FileChooser();
        chooser.setTitle(target.group() ? "Escolher ícone do grupo" : "Escolher foto de perfil");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fotos JPG ou PNG", "*.jpg", "*.jpeg", "*.png"));
        var file = chooser.showOpenDialog(dialog.getDialogPane().getScene().getWindow());
        if (file == null) return;
        prepare(file.toPath());
    }

    void prepare(java.nio.file.Path path) {
        preparing = true;
        status("Preparando a foto…", false);
        updateButtons();
        CompletableFuture.supplyAsync(() -> AvatarPhoto.prepare(path)).whenCompleteAsync((png, failure) -> {
            if (closed) return;
            preparing = false;
            if (failure == null) {
                preview.set(ProfileAvatars.decode(png));
                chosen = png;
                dirty = true;
                status("", false);
            } else status(message(failure), true);
            updateButtons();
        }, Platform::runLater);
    }

    private void commit() {
        if (!dirty || saving || preparing) return;
        saving = true;
        status("Salvando…", false);
        updateButtons();
        profiles.save(target, chosen).whenCompleteAsync((unused, failure) -> {
            if (closed) return;
            saving = false;
            if (failure == null) dialog.close();
            else {
                status(message(failure), true);
                updateButtons();
            }
        }, Platform::runLater);
    }

    private static String message(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? "Não foi possível carregar a foto." : failure.getMessage();
    }

    private void status(String text, boolean error) {
        status.getStyleClass().removeAll("error", "muted");
        status.getStyleClass().add(error ? "error" : "muted");
        status.setText(text);
    }

    private void updateButtons() {
        choose.setDisable(saving || preparing);
        remove.setDisable(saving || preparing || preview.get() == null);
        save.setDisable(saving || preparing || !dirty);
        cancel.setDisable(saving);
    }

    void close() {
        closed = true;
        dialog.close();
    }
}
