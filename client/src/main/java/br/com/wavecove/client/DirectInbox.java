package br.com.wavecove.client;

import br.com.wavecove.protocol.Attachment;
import br.com.wavecove.protocol.DirectChat;
import br.com.wavecove.protocol.Protocol;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/** One inbox belongs to one authenticated session. All view state is owned by the JavaFX thread. */
final class DirectInbox implements AutoCloseable {
    private enum Page { REFRESH, OLDER, LATEST }
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private record ImageDraft(Path file, Attachment type, boolean once) {}
    private static final class Attempt {
        final UUID id = UUID.randomUUID();
        final String text;
        final ImageDraft image;
        boolean sending;
        Attempt(String text, ImageDraft image) { this.text = text; this.image = image; }
    }

    private final Stage stage;
    private final BorderPane root = new BorderPane();
    private final DirectAccess access;
    private final ProfileAvatars avatars;
    private final String username;
    private final Consumer<Integer> unreadBadge;
    private final Timeline timer;
    private final TextField recipient = new TextField();
    private final Button search = new Button("Buscar");
    private final HBox personResult = new HBox(6);
    private final Label friendNotice = new Label();
    private final ListView<DirectChat.Person> friends = new ListView<>();
    private final ListView<DirectChat.Thread> threads = new ListView<>();
    private final ListView<DirectChat.Message> messages = new ListView<>();
    private final PixelBackdrop backdrop = new PixelBackdrop();
    private final Label heading = new Label("Conversas privadas");
    private final Label notice = new Label();
    private final Label inboxNotice = new Label();
    private final Button older = new Button("Carregar anteriores");
    private final Button newer = new Button("Ir para as mensagens mais recentes");
    private final TextArea composer = new TextArea();
    private final Button send = new Button("Enviar");
    private final Button attach = new Button();
    private final Button removeImage = new Button("Remover");
    private final CheckBox viewOnce = new CheckBox("Visualização única");
    private final Label imageName = new Label();
    private final HBox imageOptions = new HBox(8, imageName, viewOnce, removeImage);
    private final Label counter = new Label();
    private final Map<String, String> drafts = new HashMap<>();
    private final Map<String, Attempt> attempts = new HashMap<>();
    private final Map<String, ImageDraft> images = new HashMap<>();
    private final HashSet<Long> openedImages = new HashSet<>();
    private Dialog<Void> imageViewer;
    private int searchGeneration;
    private String peer;
    private int generation, ticks;
    private boolean closed, threadsBusy, threadsPending, changingThreads, pageBusy, peerReady, hasOlder, readBusy, refreshAfterSend;
    private boolean atEnd = true;
    private long readThrough, latestKnown;
    private boolean hasNewerPage;
    private Boolean supported;
    private boolean previousServer;

    DirectInbox(Stage owner, DirectAccess access, String username, ProfileAvatars avatars,
                Runnable openSecretRoom, Runnable backToChannel, Consumer<Integer> unreadBadge) {
        this.username = username;
        this.avatars = avatars;
        this.unreadBadge = unreadBadge;
        this.access = access;
        stage = owner;
        backdrop.setView(PixelBackdrop.View.DIRECT);
        backdrop.setPaused(!WindowsTitleBar.animationsEnabled());
        root.setId("directInbox");
        root.getStyleClass().add("direct-inbox");
        root.setLeft(buildSidebar(openSecretRoom, backToChannel));
        root.setCenter(buildThread());

        timer = new Timeline(new KeyFrame(Duration.seconds(8), e -> {
            if (Boolean.FALSE.equals(supported)) return;
            if (displayed() || ++ticks % 6 == 0) fetchThreads();
        }));
        timer.setCycleCount(Timeline.INDEFINITE);
        timer.play();
        updateControls();
        fetchThreads();
    }

    void open(String optionalPeer) {
        if (closed) return;
        refreshVisibility();
        if (optionalPeer != null) choosePeer(optionalPeer);
        else if (peer == null) recipient.requestFocus();
        // An explicit reopen also checks whether an older server has since been updated.
        fetchThreads();
        fetchFriends();
    }

    void focusFriendSearch() {
        recipient.requestFocus();
    }

    private VBox buildSidebar(Runnable openSecretRoom, Runnable backToChannel) {
        var title = new Label("Privadas");
        title.getStyleClass().add("title");
        var accountId = wrapped("Seu ID: @" + username, "muted");
        recipient.setId("directRecipient");
        recipient.setPromptText("@usuario");
        recipient.setAccessibleText("ID do amigo");
        recipient.setMinWidth(0);
        search.setId("directSearch");
        search.getStyleClass().add("secondary-button");
        search.setMinWidth(Region.USE_PREF_SIZE);
        search.setOnAction(e -> searchPerson());
        recipient.setOnAction(e -> searchPerson());
        recipient.textProperty().addListener((o, old, text) -> clearSearch());
        HBox.setHgrow(recipient, Priority.ALWAYS);
        var newThread = new HBox(5, recipient, search);
        personResult.setAlignment(Pos.CENTER_LEFT);
        personResult.setVisible(false);
        personResult.managedProperty().bind(personResult.visibleProperty());
        statusLabel(friendNotice, "directFriendNotice");
        var friendsTitle = wrapped("Amigos", "muted");
        friendsTitle.setLabelFor(friends);
        friends.setId("directFriends");
        friends.setAccessibleText("Amigos adicionados");
        friends.getStyleClass().add("direct-threads");
        friends.setFixedCellSize(29);
        friends.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(DirectChat.Person item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : "@" + item.username());
            }
        });
        friends.getSelectionModel().selectedItemProperty().addListener((o, before, next) -> {
            if (next != null) {
                choosePeer(next.username());
                friends.getSelectionModel().clearSelection();
            }
        });
        var friendsPanel = new VBox(4, friendsTitle, friends);
        friendsPanel.setVisible(false);
        friendsPanel.managedProperty().bind(friendsPanel.visibleProperty());
        friends.getItems().addListener((javafx.collections.ListChangeListener<DirectChat.Person>) change -> {
            int count = friends.getItems().size();
            friends.setPrefHeight(Math.min(4, count) * 29 + 2);
            friendsPanel.setVisible(count > 0);
        });
        threads.setId("directThreads");
        threads.getStyleClass().add("direct-threads");
        threads.setAccessibleText("Suas conversas privadas");
        threads.setPlaceholder(wrapped("Nenhuma conversa ainda.", "muted"));
        threads.setCellFactory(list -> new ThreadCell());
        threads.getSelectionModel().selectedItemProperty().addListener((o, before, next) -> {
            if (!changingThreads && next != null) choosePeer(next.peer());
        });
        VBox.setVgrow(threads, Priority.ALWAYS);
        statusLabel(inboxNotice, "directInboxNotice");
        var anonymous = new Button("Sala anônima");
        anonymous.getStyleClass().add("secret-entry");
        anonymous.setMaxWidth(Double.MAX_VALUE);
        anonymous.setOnAction(e -> openSecretRoom.run());
        var back = new Button("Voltar ao canal");
        back.setId("directBack");
        back.setMaxWidth(Double.MAX_VALUE);
        back.setOnAction(e -> backToChannel.run());
        var sidebar = new VBox(10, back, title, accountId, newThread, personResult, friendNotice, friendsPanel,
                inboxNotice, threads, anonymous);
        sidebar.getStyleClass().add("direct-sidebar");
        sidebar.setPrefWidth(245);
        sidebar.setMinWidth(205);
        return sidebar;
    }

    private VBox buildThread() {
        heading.setId("directHeading");
        heading.getStyleClass().add("title");
        older.setId("directOlder");
        older.getStyleClass().add("secondary-button");
        older.managedProperty().bind(older.visibleProperty());
        older.setOnAction(e -> loadPage(Page.OLDER));
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var top = new HBox(8, heading, spacer, older);
        top.getStyleClass().add("direct-header");
        top.setAlignment(Pos.CENTER_LEFT);
        heading.setMinWidth(0);
        older.setMinWidth(Region.USE_PREF_SIZE);
        messages.setId("directMessages");
        messages.setAccessibleText("Histórico privado");
        messages.getStyleClass().add("messages");
        messages.setPlaceholder(wrapped("Escolha uma conversa ou digite um nome de usuário.", "muted"));
        messages.setCellFactory(list -> new MessageCell());
        messages.skinProperty().addListener((o, old, skin) -> Platform.runLater(this::watchScroll));
        var feed = new StackPane(backdrop, messages);
        feed.setMinSize(0, 0);
        VBox.setVgrow(feed, Priority.ALWAYS);
        newer.setId("directLatest");
        newer.getStyleClass().add("new-messages");
        newer.managedProperty().bind(newer.visibleProperty());
        newer.setOnAction(e -> loadPage(Page.LATEST));
        composer.setId("directComposer");
        composer.setAccessibleText("Mensagem privada");
        composer.setPromptText("Escolha uma conversa para escrever…");
        composer.textProperty().addListener((o, old, next) -> updateControls());
        send.setId("directSend");
        send.setOnAction(e -> send());
        counter.setId("directCounter");
        attach.setId("directAttachImage");
        attach.setOnAction(e -> attachImage());
        var compose = new MessageComposer(composer, send, counter, attach);
        attach.setAccessibleText("Anexar imagem");
        attach.setTooltip(new Tooltip("Anexar imagem JPG ou PNG"));
        imageName.setWrapText(true);
        imageName.setMinWidth(0);
        imageOptions.setAlignment(Pos.CENTER_LEFT);
        imageOptions.managedProperty().bind(imageOptions.visibleProperty());
        viewOnce.setMinWidth(Region.USE_PREF_SIZE);
        viewOnce.setTooltip(new Tooltip("A foto fica guardada até a primeira abertura. Ainda é possível capturar a tela."));
        viewOnce.setOnAction(e -> {
            String key = key(peer);
            var current = images.get(key);
            if (current != null) images.put(key, new ImageDraft(current.file(), current.type(), viewOnce.isSelected()));
        });
        removeImage.setOnAction(e -> {
            images.remove(key(peer));
            updateControls();
            composer.requestFocus();
        });
        statusLabel(notice, "directNotice");
        var footer = new VBox(6, newer, notice, imageOptions, compose);
        footer.getStyleClass().add("composer");
        return new VBox(top, feed, footer);
    }

    BorderPane view() { return root; }

    private boolean displayed() { return root.getScene() != null && stage.isShowing() && !stage.isIconified(); }

    void refreshVisibility() {
        backdrop.setActive(!closed && displayed());
        refreshIfBehind();
        markRead();
    }

    private static Label wrapped(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    private static void statusLabel(Label label, String id) {
        label.setId(id);
        label.setWrapText(true);
        label.getStyleClass().add("error");
        label.visibleProperty().bind(label.textProperty().isNotEmpty());
        label.managedProperty().bind(label.visibleProperty());
    }

    private void clearSearch() {
        searchGeneration++;
        search.setDisable(false);
        friendNotice.setText("");
        personResult.getChildren().clear();
        personResult.setVisible(false);
    }

    private void searchPerson() {
        clearSearch();
        String name = recipient.getText().strip().replaceFirst("^@", "");
        if (!DirectAccess.validUser(name) || username.equalsIgnoreCase(name)) {
            friendNotice.setText("Digite o ID de outra conta.");
            return;
        }
        int request = searchGeneration;
        search.setDisable(true);
        friendNotice.setText("Buscando…");
        access.findPerson(name).whenComplete((match, failure) -> Platform.runLater(() -> {
            if (closed || request != searchGeneration) return;
            search.setDisable(false);
            if (failure != null) { friendNotice.setText(cause(failure).getMessage()); return; }
            friendNotice.setText("");
            showPerson(match, request);
        }));
    }

    private void showPerson(DirectAccess.PersonMatch match, int request) {
        var person = match.person();
        var name = wrapped("@" + person.username(), "sender");
        var add = new Button("Adicionar");
        var chat = new Button("Conversar");
        add.setId("directAddFriend");
        chat.setId("directChatWithPerson");
        if (friends.getItems().contains(person)) {
            add.setText("Adicionado");
            add.setDisable(true);
        }
        add.setOnAction(e -> {
            add.setDisable(true);
            access.addFriend(person.username()).whenComplete((saved, failure) -> Platform.runLater(() -> {
                if (closed) return;
                if (failure == null) {
                    rememberFriend(saved);
                    add.setText("Adicionado");
                } else if (request == searchGeneration) {
                    friendNotice.setText(cause(failure).getMessage());
                    add.setDisable(false);
                }
            }));
        });
        chat.setOnAction(e -> choosePeer(person.username()));
        var buttons = match.canAdd() ? new HBox(4, add, chat) : new HBox(chat);
        personResult.getChildren().setAll(new VBox(4, name, buttons));
        personResult.setVisible(true);
    }

    private void fetchFriends() {
        access.friends().whenComplete((people, failure) -> Platform.runLater(() -> {
            if (closed) return;
            previousServer = failure != null && cause(failure) instanceof DirectAccess.RequestFailure status && status.missingRoute;
            if (failure == null) people.forEach(this::rememberFriend);
            updateControls();
        }));
    }

    private void rememberFriend(DirectChat.Person person) {
        var items = friends.getItems();
        if (!items.contains(person)) {
            items.add(person);
            items.sort(java.util.Comparator.comparing(DirectChat.Person::username, String.CASE_INSENSITIVE_ORDER));
        }
    }

    private void choosePeer(String input) {
        String name = input == null ? "" : input.strip();
        if (name.startsWith("@")) name = name.substring(1);
        if (!DirectAccess.validUser(name) || username.equalsIgnoreCase(name)) {
            inboxNotice.setText("Digite o nome de outra conta: 3 a 24 letras, números ou _.");
            recipient.requestFocus();
            return;
        }
        if (peer != null && peer.equalsIgnoreCase(name)) {
            recipient.clear();
            if (Boolean.TRUE.equals(supported)) loadPage(hasNewerPage ? Page.LATEST : Page.REFRESH);
            return;
        }
        if (peer != null) rememberDraft(key(peer), composer.getText());
        generation++;
        peer = name;
        peerReady = pageBusy = hasOlder = readBusy = refreshAfterSend = false;
        readThrough = latestKnown = 0;
        hasNewerPage = false;
        atEnd = true;
        heading.setText("@" + name);
        composer.setPromptText("Mensagem privada para @" + name + "…");
        composer.setAccessibleText("Mensagem privada para @" + name);
        messages.getItems().clear();
        messages.setPlaceholder(wrapped("Carregando a conversa…", "muted"));
        notice.setText("");
        recipient.clear();
        composer.setText(drafts.getOrDefault(key(peer), ""));
        selectCurrentThread();
        updateControls();
        if (Boolean.TRUE.equals(supported)) loadPage(Page.REFRESH);
        else fetchThreads();
    }

    void messageAvailable(String sender, String id, DirectChat.Delivery delivery) {
        if (closed) return;
        if (peer != null && peer.equalsIgnoreCase(sender)) {
            try {
                long incoming = Long.parseLong(id);
                latestKnown = Math.max(latestKnown, incoming);
                if (delivery != null && delivery.message() != null && incoming == delivery.message().id()
                        && peer.equalsIgnoreCase(delivery.message().sender())) appendCommitted(delivery);
            } catch (NumberFormatException ignored) { /* Recover from the catalog below. */ }
            refreshIfBehind();
        }
        fetchThreads();
    }

    // A global ID gap can belong to another conversation. Only append when this pair's
    // previous ID matches our tail. If history is loading, let that request reconcile it.
    private boolean appendCommitted(DirectChat.Delivery delivery) {
        if (!peerReady || pageBusy || hasNewerPage || !displayed()) return false;
        var message = delivery.message();
        var items = messages.getItems();
        long last = items.isEmpty() ? 0 : items.getLast().id();
        if (message.id() <= last) return true;
        if (delivery.previousId() != last || message.image() != null) return false;
        try { access.checkMessage(message, peer); }
        catch (IllegalStateException invalid) { return false; }
        boolean follow = atEnd;
        items.add(message);
        if (follow) scrollToLatest();
        markRead();
        return true;
    }

    private void refreshIfBehind() {
        var items = messages.getItems();
        long loaded = items.isEmpty() ? 0 : items.getLast().id();
        if (displayed() && !hasNewerPage && latestKnown > loaded) loadPage(Page.REFRESH);
    }

    void fetchThreads() {
        if (closed) return;
        if (threadsBusy) {
            threadsPending = true;
            return;
        }
        threadsBusy = true;
        access.threads().whenComplete((rows, failure) -> Platform.runLater(() -> {
            if (closed) return;
            threadsBusy = false;
            if (threadsPending) {
                threadsPending = false;
                fetchThreads();
            }
            if (failure != null) {
                var cause = cause(failure);
                if (cause instanceof DirectAccess.RequestFailure error
                        && (error.status == 404 || error.status == 405 || error.status == 501)) {
                    supported = false;
                    peerReady = false;
                    messages.setPlaceholder(wrapped("Conversas privadas indisponíveis neste servidor.", "muted"));
                    updateControls();
                }
                inboxNotice.setText(cause.getMessage());
                return;
            }
            boolean firstCatalog = !Boolean.TRUE.equals(supported);
            supported = true;
            inboxNotice.setText("");
            unreadBadge.accept((int) rows.stream().filter(DirectChat.Thread::unread).count());
            if (!rows.equals(threads.getItems())) {
                changingThreads = true;
                try { threads.getItems().setAll(rows); selectCurrentThread(); }
                finally { changingThreads = false; }
            }
            if (peer != null) {
                var current = rows.stream().filter(row -> row.peer().equalsIgnoreCase(peer)).findFirst();
                if (current.isPresent()) latestKnown = Math.max(latestKnown, current.get().latestId());
                if (firstCatalog && displayed()) loadPage(Page.REFRESH);
                else refreshIfBehind();
            }
        }));
    }

    private void selectCurrentThread() {
        boolean wasChanging = changingThreads;
        changingThreads = true;
        try {
            var selected = threads.getItems().stream().filter(row -> row.peer().equalsIgnoreCase(peer)).findFirst();
            if (selected.isPresent()) threads.getSelectionModel().select(selected.get());
            else threads.getSelectionModel().clearSelection();
        } finally { changingThreads = wasChanging; }
    }

    private void loadPage(Page direction) {
        if (pageBusy || peer == null || closed || !Boolean.TRUE.equals(supported)) return;
        var items = messages.getItems();
        boolean earlier = direction == Page.OLDER;
        if (earlier && (!hasOlder || items.isEmpty())) return;
        Long before = earlier ? items.getFirst().id() : null;
        boolean incremental = direction == Page.REFRESH && !items.isEmpty();
        var request = incremental ? access.messagesAfter(peer, items.getLast().id()) : access.messages(peer, before);
        int requestGeneration = generation;
        long knownAtStart = latestKnown;
        pageBusy = true;
        updateControls();
        request.whenComplete((page, failure) -> Platform.runLater(() -> {
            if (closed || generation != requestGeneration) return;
            pageBusy = false;
            if (failure == null) {
                boolean first = !peerReady;
                peerReady = true;
                if (first) {
                    notice.setText("");
                    messages.setPlaceholder(wrapped("Envie a primeira mensagem para @" + peer + ".", "muted"));
                    updateControls();
                    if (displayed() && recipient.getText().isEmpty()) composer.requestFocus();
                }
                if (earlier) {
                    items.addAll(0, page);
                    hasOlder = page.size() == DirectChat.PAGE_SIZE;
                    if (!page.isEmpty()) { atEnd = false; messages.scrollTo(page.size()); }
                } else if (!incremental) {
                    items.setAll(page);
                    hasOlder = page.size() == DirectChat.PAGE_SIZE;
                    hasNewerPage = false;
                    atEnd = true;
                    if (!items.isEmpty()) scrollToLatest();
                } else if (!page.isEmpty()) {
                    boolean follow = atEnd;
                    items.addAll(page);
                    // Leave a long backlog available on demand instead of downloading an entire absence.
                    hasNewerPage = page.size() == DirectChat.PAGE_SIZE && latestKnown > page.getLast().id();
                    if (follow) scrollToLatest();
                }
                markRead();
            } else {
                var error = cause(failure);
                notice.setText(error.getMessage());
                if (!peerReady) messages.setPlaceholder(wrapped("Histórico indisponível.", "muted"));
            }
            updateControls();
            if (refreshAfterSend) {
                refreshAfterSend = false;
                loadPage(hasNewerPage ? Page.LATEST : Page.REFRESH);
            } else if (latestKnown > knownAtStart) {
                // Coalesce notifications that raced this request, without retrying indefinitely.
                refreshIfBehind();
            }
        }));
    }

    private void send() {
        if (send.isDisabled() || peer == null || closed) return;
        String destination = peer;
        String key = key(destination);
        String body = composer.getText();
        var image = images.get(key);
        var existing = attempts.get(key);
        var attempt = existing != null && (image == null ? existing.image == null && existing.text.equals(body)
                : existing.image == image) ? existing : new Attempt(body, image);
        attempts.put(key, attempt);
        attempt.sending = true;
        notice.setText("");
        updateControls();
        var request = image == null ? access.sendWithReceipt(destination, attempt.id, body)
                : access.sendImage(destination, attempt.id, image.file(), image.type(), image.once())
                        .thenApply(saved -> new DirectChat.Delivery(saved, -1));
        request.whenComplete((delivery, failure) -> Platform.runLater(() -> {
            if (closed) return;
            attempt.sending = false;
            boolean selected = key.equals(key(peer));
            if (failure == null) {
                attempts.remove(key);
                if (image != null) images.remove(key, image);
                else {
                    if (selected && composer.getText().equals(body)) composer.clear();
                    if (body.equals(drafts.get(key))) drafts.remove(key);
                }
                if (selected) {
                    notice.setText("");
                    latestKnown = Math.max(latestKnown, delivery.message().id());
                    if (pageBusy) refreshAfterSend = true;
                    else if (!appendCommitted(delivery)) loadPage(hasNewerPage ? Page.LATEST : Page.REFRESH);
                    updateControls();
                    composer.requestFocus();
                }
                fetchThreads();
            } else if (selected) {
                notice.setText(cause(failure).getMessage() + " O rascunho foi preservado.");
            }
            updateControls();
        }));
    }

    private void attachImage() {
        if (!peerReady || closed) return;
        var picker = new FileChooser();
        picker.setTitle("Anexar imagem");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("Imagens JPG e PNG", "*.jpg", "*.jpeg", "*.png"));
        var picked = picker.showOpenDialog(stage);
        if (picked == null) return;
        try {
            var type = Attachment.forName(picked.getName());
            if (!type.photo()) throw new IllegalArgumentException();
            images.put(key(peer), new ImageDraft(picked.toPath(), type, false));
            notice.setText("");
            updateControls();
        } catch (IllegalArgumentException e) {
            notice.setText("Escolha uma imagem JPG ou PNG de até 5 MB.");
        }
    }

    private void rememberDraft(String key, String text) {
        if (text.isEmpty()) drafts.remove(key); else drafts.put(key, text);
    }

    private void updateControls() {
        var attempt = attempts.get(key(peer));
        boolean busy = attempt != null && attempt.sending;
        var image = images.get(key(peer));
        String text = composer.getText();
        int size = text.codePointCount(0, text.length());
        MessageComposer.updateCounter(counter, size, 2000);
        boolean valid;
        try { Protocol.validateText(text); valid = true; }
        catch (IllegalArgumentException ex) { valid = false; }
        composer.setDisable(!peerReady || image != null);
        attach.setDisable(!peerReady || busy || previousServer);
        imageOptions.setVisible(peerReady && image != null);
        viewOnce.setSelected(image != null && image.once());
        viewOnce.setDisable(busy);
        removeImage.setDisable(busy);
        imageName.setText(image == null ? "" : image.file().getFileName().toString());
        send.setText(busy ? "Enviando…" : image != null ? "Enviar imagem" : "Enviar");
        send.setDisable(!peerReady || busy || image == null && !valid);
        older.setVisible(hasOlder);
        older.setDisable(pageBusy);
        newer.setVisible(hasNewerPage);
        newer.setDisable(pageBusy);
    }

    private void scrollToLatest() {
        // scrollTo alone can leave the last variable-height bubble partly clipped.
        // Measure the new cells before pinning the viewport, only if we were following the tail.
        var last = messages.getItems().getLast();
        messages.scrollTo(messages.getItems().size() - 1);
        messages.layout();
        if (messages.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) {
            flow.setPosition(1);
            // A second layout pulse may change the estimated height of wrapped rows.
            Platform.runLater(() -> {
                if (closed || messages.getItems().isEmpty() || messages.getItems().getLast() != last) return;
                messages.layout();
                var cell = flow.getLastVisibleCell();
                if (cell != null && cell.getIndex() == messages.getItems().size() - 1) {
                    double clipped = cell.getBoundsInParent().getMaxY() - flow.getHeight();
                    if (clipped > 0) flow.scrollPixels(Math.ceil(clipped));
                }
            });
        }
    }

    private void watchScroll() {
        if (closed) return;
        messages.applyCss();
        for (var node : messages.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar bar && bar.getOrientation() == Orientation.VERTICAL
                    && bar.getProperties().putIfAbsent("directScroll", true) == null) {
                bar.valueProperty().addListener((o, old, value) -> {
                    atEnd = !bar.isVisible() || value.doubleValue() >= bar.getMax() - 0.01;
                    if (atEnd) markRead();
                });
            }
        }
    }

    private void markRead() {
        if (closed || readBusy || !peerReady || !atEnd || !displayed() || !stage.isFocused()) return;
        var items = messages.getItems();
        long through = 0;
        for (int i = items.size() - 1; i >= 0; i--) {
            var message = items.get(i);
            if (message.sender().equalsIgnoreCase(peer)) { through = message.id(); break; }
        }
        if (through <= readThrough) return;
        int requestGeneration = generation;
        long target = through;
        readBusy = true;
        access.read(peer, target).whenComplete((ignored, failure) -> Platform.runLater(() -> {
            if (closed || requestGeneration != generation) return;
            readBusy = false;
            if (failure == null) {
                readThrough = target;
                fetchThreads();
                markRead();
            }
        }));
    }

    private static String key(String name) { return name == null ? "" : name.toLowerCase(Locale.ROOT); }

    private static Throwable cause(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
    }

    private void viewImage(DirectChat.Message message) {
        if (imageViewer != null || closed) return;
        var dialog = new Dialog<Void>();
        imageViewer = dialog;
        dialog.initOwner(stage);
        dialog.initModality(Modality.WINDOW_MODAL);
        boolean once = message.image().viewOnce();
        dialog.setTitle(once ? "Imagem de visualização única" : "Imagem");
        var pane = dialog.getDialogPane();
        pane.getStylesheets().addAll(stage.getScene().getStylesheets());
        var cancel = new ButtonType(once ? "Cancelar" : "Fechar", ButtonBar.ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().add(cancel);
        var status = wrapped("Abrindo imagem…", "muted");
        if (once) {
            var prompt = wrapped("Só dá para abrir esta foto uma vez. Se a conexão cair depois de confirmar, você pode perder a foto antes de vê-la.", "message-text");
            prompt.setPrefWidth(352);
            var open = new Button("Confirmar abertura");
            open.setId("confirmViewOnce");
            open.setOnAction(e -> {
                if (open.isDisabled() || closed || !dialog.isShowing()) return;
                open.setDisable(true);
                ((Button) pane.lookupButton(cancel)).setText("Fechar");
                pane.setContent(status);
                loadImage(message, dialog, status);
            });
            pane.setContent(new VBox(14, prompt, open));
        } else pane.setContent(status);
        dialog.setOnHidden(e -> {
            pane.setContent(null);
            imageViewer = null;
        });
        dialog.show();
        if (!once) loadImage(message, dialog, status);
    }

    private void loadImage(DirectChat.Message message, Dialog<Void> dialog, Label status) {
        var pane = dialog.getDialogPane();
        boolean once = message.image().viewOnce();
        access.image(message).whenComplete((bytes, failure) -> Platform.runLater(() -> {
            if (closed) return;
            var error = failure == null ? null : cause(failure);
            if (once && (error == null || error instanceof DirectAccess.RequestFailure request && request.status == 410)) {
                openedImages.add(message.id());
                messages.refresh();
            }
            if (!dialog.isShowing()) return;
            if (error != null) { status.setText(error.getMessage()); return; }
            var image = new Image(new ByteArrayInputStream(bytes), 1280, 960, true, true);
            if (image.isError()) { status.setText("Não foi possível exibir a imagem."); return; }
            var preview = new ImageView(image);
            preview.setAccessibleText("Imagem enviada na conversa");
            preview.setPreserveRatio(true);
            preview.setFitWidth(Math.min(640, stage.getWidth() - 65));
            preview.setFitHeight(Math.min(480, stage.getHeight() - 100));
            pane.setContent(preview);
            dialog.getDialogPane().getScene().getWindow().sizeToScene();
        }));
    }

    private static final class ThreadCell extends ListCell<DirectChat.Thread> {
        @Override protected void updateItem(DirectChat.Thread row, boolean empty) {
            super.updateItem(row, empty);
            setText(null);
            if (empty || row == null) { setGraphic(null); setAccessibleText(null); return; }
            var name = new Label("@" + row.peer());
            name.getStyleClass().add("sender");
            var line = new HBox(6, name);
            if (row.unread()) {
                var unread = new Label("Nova");
                unread.getStyleClass().add("direct-unread");
                line.getChildren().add(unread);
            }
            var preview = new Label(row.preview().replaceAll("\\s+", " "));
            preview.getStyleClass().add("muted");
            preview.maxWidthProperty().bind(widthProperty().subtract(24));
            setGraphic(new VBox(3, line, preview));
            setAccessibleText("@" + row.peer() + (row.unread() ? ", nova mensagem" : "") + ", " + row.preview());
        }
    }

    private final class MessageCell extends ListCell<DirectChat.Message> {
        @Override protected void updateItem(DirectChat.Message message, boolean empty) {
            super.updateItem(message, empty);
            setText(null);
            if (empty || message == null) { setGraphic(null); setAccessibleText(null); return; }
            boolean own = username.equalsIgnoreCase(message.sender());
            var image = message.image();
            var body = new VBox();
            if (image == null || image.viewOnce() && (own || image.opened() || openedImages.contains(message.id()))) {
                boolean consumed = image != null && (image.opened() || openedImages.contains(message.id()));
                var text = wrapped(consumed ? "Imagem já visualizada" : message.text(), "message-text");
                text.maxWidthProperty().bind(messages.widthProperty().subtract(131));
                body.getChildren().add(text);
            } else {
                var open = new Button(image.viewOnce() ? "Abrir imagem uma vez" : "Ver imagem");
                open.getStyleClass().add("secondary-button");
                open.setOnAction(e -> viewImage(message));
                body.getChildren().add(open);
            }
            var sent = Instant.parse(message.time()).atZone(ZoneId.systemDefault());
            String stamp = TIMESTAMP.format(sent);
            String senderAndDate = (own ? "Você" : "@" + message.sender()) + " · " + stamp;
            var meta = new Label(sent.toLocalDate().equals(LocalDate.now(sent.getZone())) ? TIME.format(sent) : stamp);
            meta.getStyleClass().add("message-meta");
            meta.setTooltip(new Tooltip(senderAndDate));
            var metadata = new HBox(7, meta);
            metadata.setAlignment(own ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
            if (own) {
                var saved = new Label("✓ Salva");
                saved.getStyleClass().add("delivery-confirmed");
                saved.setTooltip(new Tooltip("Salva no histórico privado"));
                saved.setAccessibleText("Mensagem salva no histórico privado");
                metadata.getChildren().add(saved);
            }
            var bubble = new VBox(4, body, metadata);
            bubble.getStyleClass().add("bubble");
            if (own) bubble.getStyleClass().add("own");
            setGraphic(avatars.messageRow(message.sender(), bubble));
            setAccessibleText(senderAndDate + ", " + message.text() + (own ? ", salva no histórico privado" : ""));
        }
    }

    @Override public void close() {
        closed = true;
        timer.stop();
        backdrop.close();
        if (imageViewer != null) imageViewer.close();
        drafts.clear();
        attempts.clear();
        images.clear();
        openedImages.clear();
        composer.clear();
        messages.getItems().clear();
        threads.getItems().clear();
    }
}
