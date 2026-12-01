package br.com.batepapo.client;

import br.com.batepapo.protocol.Protocol;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** A single volatile conversation. All view state belongs to the FX thread. */
final class SecretRoomWindow {
    private record Line(boolean own, String body, SecretMedia media, String time) {
        String description() { return media == null ? body : media.name(); }
    }
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final int MEDIA_HISTORY_BYTES = 32_000_000;
    private final Stage stage = new Stage();
    private final WaterfallBackdrop waterfall = new WaterfallBackdrop();
    private final StackPane landscape = new StackPane(waterfall);
    private final BorderPane root = new BorderPane(landscape);
    private final VBox card = new VBox(14);
    private final Label status = label("Sem conta", "secret-status");
    private final Label notice = label("", "secret-notice");
    private final ListView<Line> messages = new ListView<>();
    private final TextArea editor = new TextArea();
    private final Button send = new Button("Enviar");
    private final Button attach = new Button("Anexar");
    private final Button leave = button("Encerrar sala", "secretLeave", false, this::leave);
    private final Label count = new Label();
    private final Label mediaNotice = label("", "secret-notice");
    private final String address;
    private final MessageComposer composer;
    private SecretSession session;
    private int generation;
    private int mediaBytes;
    private boolean ready, sending;

    SecretRoomWindow(Stage owner, String address, Runnable onHidden) {
        this.address = address;
        stage.initOwner(owner);
        stage.setTitle("Sala da Cachoeira · Wavecove");
        stage.getIcons().addAll(owner.getIcons());
        root.getStyleClass().add("secret-root");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var header = new HBox(12, emblem(), label("Wavecove", "secret-brand"),
                label("/", "secret-slash"), label("Conversa privada", "secret-section"), spacer, status, leave);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("secret-header");
        root.setTop(header);
        card.getStyleClass().add("secret-card");
        card.setMaxSize(370, Region.USE_PREF_SIZE);
        StackPane.setAlignment(card, Pos.CENTER_LEFT);
        StackPane.setMargin(card, new Insets(18, 24, 18, 34));
        notice.setId("secretNotice");
        notice.managedProperty().bind(notice.textProperty().isNotEmpty());
        notice.visibleProperty().bind(notice.managedProperty());
        messages.setId("secretMessages");
        messages.setAccessibleText("Mensagens desta sessão");
        messages.getStyleClass().add("messages");
        messages.setPlaceholder(new Region());
        messages.setCellFactory(list -> new SecretCell());
        editor.setId("secretEditor");
        editor.setPromptText("Escreva uma mensagem privada…");
        editor.setAccessibleText("Mensagem criptografada");
        send.setId("secretSend");
        send.setOnAction(e -> send());
        attach.setId("secretAttach");
        attach.setTooltip(new Tooltip("Anexar foto JPG/PNG (5 MB) ou vídeo MP4 (15 MB)"));
        attach.setOnAction(e -> chooseMedia());
        mediaNotice.managedProperty().bind(mediaNotice.textProperty().isNotEmpty());
        mediaNotice.visibleProperty().bind(mediaNotice.managedProperty());
        editor.textProperty().addListener(o -> updateComposer());
        composer = new MessageComposer(editor, send, count, attach);
        var scene = new Scene(root, 920, 610);
        scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("/secret.css")).toExternalForm());
        stage.setScene(scene);
        stage.setMinWidth(640);
        stage.setMinHeight(510);
        boolean animate = WindowsTitleBar.animationsEnabled();
        waterfall.setPaused(!animate);
        stage.iconifiedProperty().addListener((o, before, minimized) -> waterfall.setPaused(!animate || minimized));
        stage.setOnShown(e -> WindowsTitleBar.apply(stage));
        stage.setOnHidden(e -> {
            reset();
            waterfall.close();
            onHidden.run();
        });
        lobby("");
    }

    void show() { stage.show(); stage.setIconified(false); stage.toFront(); stage.requestFocus(); }
    void close() { stage.close(); }

    private void lobby(String feedback) {
        leave.setVisible(false);
        leave.setManaged(false);
        status.setText("Sem conta");
        root.setBottom(footer("Sessão temporária", "O servidor pode ver seu IP e os horários de conexão."));
        landscape.getChildren().setAll(waterfall, card);
        notice.setText(feedback);
        var create = button("Criar sala", "secretCreate", true, () -> connect(null));
        var join = button("Entrar com convite", "secretJoin", false, this::joinForm);
        card.getChildren().setAll(label("Sala da Cachoeira", "secret-title"),
                label("Uma conversa entre duas pessoas, com criptografia de ponta a ponta.", "secret-copy"),
                create, join, notice);
    }

    private void joinForm() {
        notice.setText("");
        var invite = new PasswordField();
        invite.setId("secretCode");
        invite.setPromptText("Cole o código do convite");
        invite.setAccessibleText("Código do convite");
        var enter = button("Entrar na sala", "secretEnter", true, () -> {
            String value = invite.getText();
            invite.clear();
            connect(value);
        });
        enter.disableProperty().bind(invite.textProperty().isEmpty());
        invite.setOnAction(e -> enter.fire());
        card.getChildren().setAll(label("Entrar com convite", "secret-title"),
                label("Use o código de quem criou a sala no mesmo servidor.", "secret-copy"), invite, enter,
                button("Voltar", "secretBack", false, () -> lobby("")), notice);
        invite.requestFocus();
    }

    private void connect(String invite) {
        int attempt = ++generation;
        var listener = new SecretSession.Listener() {
            private void onFx(Runnable action) {
                Platform.runLater(() -> { if (attempt == generation) action.run(); });
            }
            public void waiting() { onFx(SecretRoomWindow.this::waiting); }
            public void ready() { onFx(SecretRoomWindow.this::chat); }
            public void message(String text) { onFx(() -> append(false, text, null)); }
            public void media(SecretMedia received) {
                Platform.runLater(() -> {
                    if (attempt == generation && ready) append(false, null, received);
                    else received.clear();
                });
            }
            public void ended(String reason) { onFx(() -> { reset(); lobby(reason); }); }
        };
        try {
            session = invite == null ? SecretSession.create(address, listener) : SecretSession.join(address, invite, listener);
        } catch (IllegalArgumentException ex) {
            notice.setText(ex.getMessage());
            return;
        }
        notice.setText("");
        status.setText("Conectando…");
        leave.setVisible(true);
        leave.setManaged(true);
        card.getChildren().setAll(label("Abrindo a sala…", "secret-title"),
                label("Aguarde a conexão com o servidor.", "secret-copy"));
    }

    private void waiting() {
        status.setText("1 de 2 na sala");
        var copy = button("Copiar convite", "secretCopy", true, () -> {
            String invite = session == null ? null : session.invite();
            if (invite == null) return;
            var content = new ClipboardContent();
            content.putString(invite);
            boolean copied = Clipboard.getSystemClipboard().setContent(content);
            notice.setText(copied ? "Convite copiado." : "Não foi possível copiar. Tente novamente.");
        });
        card.getChildren().setAll(label("Convide alguém", "secret-title"),
                label("Envie o código por um canal de confiança. Quem o receber poderá ocupar a segunda vaga.", "secret-copy"),
                copy, notice);
    }

    private void chat() {
        ready = true;
        status.setText("2 de 2 na sala");
        notice.setText("");
        var info = footer("Sala da Cachoeira", "Criptografia de ponta a ponta");
        var feed = new BorderPane(messages);
        feed.setTop(info);
        landscape.getChildren().setAll(waterfall, feed);
        var dock = new VBox(4, composer, mediaNotice);
        dock.getStyleClass().add("secret-dock");
        root.setBottom(dock);
        if (!session.supportsMedia()) mediaNotice.setText("Anexos indisponíveis nesta conexão.");
        updateComposer();
        editor.requestFocus();
    }

    private void updateComposer() {
        String body = editor.getText();
        MessageComposer.updateCounter(count, body.codePointCount(0, body.length()), 2000);
        boolean valid = true;
        try { Protocol.validateText(body); }
        catch (IllegalArgumentException ex) { valid = false; }
        send.setDisable(!ready || sending || !valid);
        attach.setDisable(!ready || sending || !session.supportsMedia());
    }

    private void send() {
        if (send.isDisabled() || !ready) return;
        String body = editor.getText();
        int attempt = generation;
        sending = true;
        updateComposer();
        session.send(body).whenComplete((unused, failure) -> Platform.runLater(() -> {
            if (attempt != generation) return;
            sending = false;
            if (failure != null) {
                reset();
                lobby("A conexão foi interrompida. A entrega da mensagem ficou sem confirmação.");
                return;
            }
            append(true, body, null);
            if (editor.getText().equals(body)) editor.clear();
            updateComposer();
            editor.requestFocus();
        }));
    }

    private void chooseMedia() {
        if (attach.isDisabled()) return;
        var chooser = new FileChooser();
        chooser.setTitle("Anexar foto ou vídeo");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Fotos e vídeos", "*.jpg", "*.jpeg", "*.png", "*.mp4"));
        int attempt = generation;
        var file = chooser.showOpenDialog(stage);
        if (file == null || attempt != generation) return;
        sending = true;
        updateComposer();
        mediaNotice.setText("Preparando anexo…");
        CompletableFuture.supplyAsync(() -> {
            try { return SecretMedia.read(file.toPath()); }
            catch (IOException error) { throw new CompletionException(error); }
        }).whenComplete((media, failure) -> Platform.runLater(() -> {
            if (attempt != generation) {
                if (media != null) media.clear();
                return;
            }
            if (failure != null) {
                sending = false;
                updateComposer();
                var cause = failure instanceof CompletionException ? failure.getCause() : failure;
                mediaNotice.setText(cause instanceof IllegalArgumentException ? cause.getMessage() : "Não foi possível ler o arquivo.");
                return;
            }
            mediaNotice.setText("Enviando anexo…");
            session.sendMedia(media).whenComplete((unused, failed) -> Platform.runLater(() -> {
                if (attempt != generation) {
                    media.clear();
                    return;
                }
                sending = false;
                updateComposer();
                if (failed != null) {
                    media.clear();
                    mediaNotice.setText("Não foi possível confirmar a entrega do anexo.");
                    return;
                }
                append(true, null, media);
                mediaNotice.setText("");
                editor.requestFocus();
            }));
        }));
    }

    private void append(boolean own, String text, SecretMedia media) {
        if (!ready) return;
        var items = messages.getItems();
        if (items.size() >= 500) removeLine(0);
        if (media != null) {
            while (mediaBytes + media.data().length > MEDIA_HISTORY_BYTES) {
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).media() == null) continue;
                    removeLine(i);
                    break;
                }
            }
            mediaBytes += media.data().length;
        }
        items.add(new Line(own, text, media, TIME.format(LocalTime.now())));
        messages.scrollTo(items.size() - 1);
    }

    private void removeLine(int index) {
        var media = messages.getItems().remove(index).media();
        if (media == null) return;
        mediaBytes -= media.data().length;
        media.clear();
    }

    private void leave() { reset(); lobby("Sala encerrada."); }

    private void reset() {
        ++generation;
        if (session != null) session.close();
        session = null;
        ready = sending = false;
        editor.clear();
        mediaNotice.setText("");
        for (var line : messages.getItems()) {
            if (line.media() != null) line.media().clear();
        }
        messages.getItems().clear();
        mediaBytes = 0;
    }

    private void saveMedia(SecretMedia media) {
        var chooser = new FileChooser();
        chooser.setTitle("Salvar anexo");
        chooser.setInitialFileName(media.name());
        int attempt = generation;
        var target = chooser.showSaveDialog(stage);
        if (target == null || attempt != generation ||
                messages.getItems().stream().noneMatch(line -> line.media() == media)) return;
        byte[] copy = media.data().clone();
        CompletableFuture.runAsync(() -> {
            try { Files.write(target.toPath(), copy); }
            catch (IOException error) { throw new CompletionException(error); }
            finally { Arrays.fill(copy, (byte) 0); }
        }).whenComplete((unused, failure) -> Platform.runLater(() -> {
            if (attempt == generation) mediaNotice.setText(failure == null ? "Anexo salvo." : "Não foi possível salvar o anexo.");
        }));
    }

    private static HBox footer(String title, String description) {
        var first = label(title, "secret-foot-title");
        var row = new HBox(14, first, label(description, "secret-foot-copy"));
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("secret-strip");
        return row;
    }

    private static Button button(String title, String id, boolean primary, Runnable action) {
        var button = new Button(title);
        button.setId(id);
        button.getStyleClass().add(primary ? "secret-primary" : "secret-secondary");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setOnAction(e -> action.run());
        return button;
    }

    private static Label label(String value, String style) {
        var label = new Label(value);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    private static Canvas emblem() {
        var icon = new Canvas(32, 32);
        var g = icon.getGraphicsContext2D();
        g.setFill(Color.web("#aff18c"));
        g.fillRect(2, 6, 26, 3);
        g.fillRect(6, 9, 4, 12);
        g.fillRect(13, 9, 5, 17);
        g.fillRect(21, 9, 4, 10);
        g.setFill(Color.web("#5da879"));
        g.fillRect(2, 23, 8, 3);
        g.fillRect(20, 21, 8, 3);
        g.fillRect(7, 28, 17, 2);
        return icon;
    }

    private final class SecretCell extends ListCell<Line> {
        @Override protected void updateItem(Line line, boolean empty) {
            super.updateItem(line, empty);
            setText(null);
            if (empty || line == null) { setGraphic(null); setAccessibleText(null); return; }
            String speaker = line.own() ? "Você" : "Visitante";
            var meta = label(speaker + "  ·  " + line.time(), "secret-speaker");
            var bubble = new VBox(4, meta, label(line.description(), "message-text"));
            if (line.media() != null) {
                var media = line.media();
                if (media.kind().photo()) {
                    var image = new Image(new ByteArrayInputStream(media.data()), 420, 250, true, true);
                    if (!image.isError()) {
                        var preview = new ImageView(image);
                        preview.setId("secretMediaPreview");
                        preview.setPreserveRatio(true);
                        preview.setFitHeight(250);
                        preview.fitWidthProperty().bind(messages.widthProperty().multiply(.64));
                        bubble.getChildren().add(preview);
                    }
                }
                bubble.getChildren().add(button(media.kind().photo() ? "Salvar foto" : "Salvar vídeo",
                        "secretSaveMedia", false, () -> saveMedia(media)));
            }
            bubble.maxWidthProperty().bind(messages.widthProperty().multiply(.68));
            bubble.getStyleClass().addAll("bubble", line.own() ? "own" : "peer");
            var row = new HBox(bubble);
            row.setAlignment(line.own() ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            setGraphic(row);
            setAccessibleText(speaker + ", " + line.time() + ", " + line.description());
        }
    }
}
