package br.com.wavecove.client;

import br.com.wavecove.protocol.Event;
import br.com.wavecove.protocol.DirectChat;
import br.com.wavecove.protocol.VoiceConfig;
import br.com.wavecove.server.ChatServer;
import br.com.wavecove.server.VoiceTestServer;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class ChatAppTest {
    @TempDir Path temporary;
    private static final String PASSWORD = "uma-senha-de-teste-42";

    private static void saveExamplePhoto(int port, String token) throws Exception {
        byte[] png;
        try (var input = ChatAppTest.class.getResourceAsStream("/wavecove.png");
             var output = new java.io.ByteArrayOutputStream()) {
            var source = javax.imageio.ImageIO.read(input);
            var thumbnail = new java.awt.image.BufferedImage(96, 96, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            var g = thumbnail.createGraphics();
            try { g.drawImage(source, 0, 0, 96, 96, null); } finally { g.dispose(); }
            javax.imageio.ImageIO.write(thumbnail, "png", output);
            png = output.toByteArray();
        }
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/profile/avatar"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png)).build();
        try (var http = HttpClient.newHttpClient()) {
            assertEquals(204, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    private static boolean showsAvatar(Stage stage, String listId, String author, boolean hasPhoto) {
        var feed = stage.getScene().lookup(listId);
        return feed.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance).map(ListCell.class::cast)
                .filter(cell -> switch (cell.getItem()) {
                    case ChatApp.Line line -> author.equals(line.name());
                    case DirectChat.Message dm -> author.equals(dm.sender());
                    case null, default -> false;
                }).anyMatch(cell -> {
                    if (hasPhoto) return cell.lookup(".profile-avatar-photo") instanceof ImageView view
                            && view.getImage() != null && view.isVisible();
                    return cell.lookup(".profile-avatar-initial") instanceof Label label && label.isVisible()
                            && author.substring(0, 1).equalsIgnoreCase(label.getText());
                });
    }

    private static void fillAccount(Stage stage, String name, String password, boolean register) {
        ((ToggleButton) stage.getScene().lookup(register ? "#registerTab" : "#loginTab")).fire();
        ((TextField) stage.getScene().lookup("#username")).setText(name);
        ((PasswordField) stage.getScene().lookup("#password")).setText(password);
        ((Button) stage.getScene().lookup("#join")).fire();
    }

    static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action); Platform.runLater(task); return task.get(45, TimeUnit.SECONDS);
    }
    @Test void profilePhotoCanBePreviewedSavedAndReplacedOnlyAfterConfirmation() throws Exception {
        Path blue = temporary.resolve("mar.png");
        Path orange = temporary.resolve("sol.png");
        var sample = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
        sample.setRGB(0, 0, 0xff246a88);
        javax.imageio.ImageIO.write(sample, "png", blue.toFile());
        sample.setRGB(0, 0, 0xffe9a056);
        javax.imageio.ImageIO.write(sample, "png", orange.toFile());
        try (var server = ChatServer.localAccounts(temporary.resolve("perfil.db"), 0).start();
             var accounts = new AccountAccess(); var http = HttpClient.newHttpClient()) {
            String address = "http://localhost:" + server.port();
            var session = accounts.authenticate(address, "Marina", PASSWORD, true).get(10, TimeUnit.SECONDS);
            var request = HttpRequest.newBuilder(URI.create(address + "/profiles/Marina/avatar"))
                    .header("Authorization", "Bearer " + session.token()).GET().build();
            var profiles = fx(() -> new ProfileAvatars(address, session.username(), session.token()));
            Stage owner = fx(() -> {
                var window = new Stage();
                window.setScene(new javafx.scene.Scene(new javafx.scene.layout.StackPane(), 320, 160));
                window.show();
                return window;
            });
            try {
                var first = fx(() -> new AvatarEditor(profiles, ProfileAvatars.Photo.profile(session.username()), owner));
                fx(() -> { first.show(); first.prepare(blue); return null; });
                var scene = fx(() -> profileEditorStage(owner).getScene());
                awaitFx(() -> !scene.lookup("#profilePhotoSave").isDisabled());
                assertEquals(0xff246a88, fx(() -> profilePreviewColor(scene)));
                assertEquals(204, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode(),
                        "Escolher e recortar uma foto ainda deve manter o perfil anterior no servidor");
                fx(() -> { ((Button) scene.lookup("#profilePhotoSave")).fire(); return null; });
                awaitFx(() -> !first.showing());
                var uploaded = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, uploaded.statusCode());
                var saved = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(uploaded.body()));
                assertEquals(96, saved.getWidth());
                assertEquals(0xff246a88, saved.getRGB(48, 48));

                var second = fx(() -> new AvatarEditor(profiles, ProfileAvatars.Photo.profile(session.username()), owner));
                fx(() -> { second.show(); return null; });
                var reopened = fx(() -> profileEditorStage(owner).getScene());
                awaitFx(() -> !reopened.lookup("#profilePhotoRemove").isDisabled());
                assertEquals(0xff246a88, fx(() -> profilePreviewColor(reopened)));
                fx(() -> { second.prepare(orange); return null; });
                awaitFx(() -> !reopened.lookup("#profilePhotoSave").isDisabled());
                assertEquals(0xffe9a056, fx(() -> profilePreviewColor(reopened)));
                fx(() -> { ((Button) reopened.lookup("#profilePhotoCancel")).fire(); return null; });
                awaitFx(() -> !second.showing());
                var retained = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, retained.statusCode());
                assertArrayEquals(uploaded.body(), retained.body());
            } finally { fx(() -> { profiles.close(); owner.close(); return null; }); }
        }
    }

    @Test void groupOwnerEditsAnIconAndMemberRailRevalidatesItsPhoto() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("group-icons"), 0).start();
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + host.port();
            var ownerApp = new ChatApp(address);
            var memberApp = new ChatApp(address);
            var owner = loginForVoice(ownerApp, "Clara");
            var member = loginForVoice(memberApp, "Otavio");
            try {
                sharedGroup(owner, "Otavio");
                enterSharedGroup(member);
                var group = fx(() -> groupSelector(owner).getSelectionModel().getSelectedItem());
                fx(() -> {
                    assertTrue(groupPhotoAction(owner).isVisible());
                    assertFalse(groupPhotoAction(member).isVisible());
                    groupPhotoAction(owner).fire();
                    return null;
                });
                var dialog = fx(() -> groupEditorStage(owner).getScene());
                fx(() -> { ((Button) dialog.lookup("#groupPhotoCancel")).fire(); return null; });

                var path = temporary.resolve("grupo.jpg");
                var sample = new java.awt.image.BufferedImage(180, 96, java.awt.image.BufferedImage.TYPE_INT_RGB);
                var graphics = sample.createGraphics();
                try {
                    graphics.setColor(java.awt.Color.ORANGE);
                    graphics.fillRect(0, 0, 180, 96);
                } finally { graphics.dispose(); }
                javax.imageio.ImageIO.write(sample, "jpg", path.toFile());
                var account = accounts.authenticate(address, "Clara", PASSWORD, false).get(10, TimeUnit.SECONDS);
                var photos = fx(() -> new ProfileAvatars(address, "Clara", account.token()));
                try {
                    var editor = fx(() -> new AvatarEditor(photos, ProfileAvatars.Photo.group(group), owner));
                    fx(() -> { editor.show(); editor.prepare(path); return null; });
                    var prepared = fx(() -> groupEditorStage(owner).getScene());
                    awaitFx(() -> !prepared.lookup("#groupPhotoSave").isDisabled());
                    fx(() -> { ((Button) prepared.lookup("#groupPhotoSave")).fire(); return null; });
                    awaitFx(() -> !editor.showing());
                    awaitFx(() -> railHasPhoto(owner));
                    awaitFx(() -> railHasPhoto(member));
                    fx(() -> {
                        var selected = selectedGroupCell(member);
                        assertEquals(group.name(), selected.getAccessibleText());
                        assertEquals(group.name(), ((ListCell<?>) selected).getTooltip().getText());
                        snapshot(member, "grupo-com-icone");
                        groupPhotoAction(owner).fire();
                        return null;
                    });
                    var removal = fx(() -> groupEditorStage(owner).getScene());
                    awaitFx(() -> !removal.lookup("#groupPhotoRemove").isDisabled());
                    fx(() -> {
                        ((Button) removal.lookup("#groupPhotoRemove")).fire();
                        ((Button) removal.lookup("#groupPhotoSave")).fire();
                        return null;
                    });
                    awaitFx(() -> !railHasPhoto(owner) && !railHasPhoto(member));
                } finally { fx(() -> { photos.close(); return null; }); }
            } finally { fx(() -> { ownerApp.stop(); memberApp.stop(); owner.close(); member.close(); return null; }); }
        }
    }

    @Test void membersStayListedAndOwnersCanRenameGroupAndChannelWithoutChangingItsType() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("settings"), 0).start()) {
            String address = "ws://localhost:" + host.port();
            var ownerApp = new ChatApp(address);
            var memberApp = new ChatApp(address);
            var owner = loginForVoice(ownerApp, "Clara");
            var member = loginForVoice(memberApp, "Otavio");
            try {
                sharedGroup(owner, "Otavio");
                enterSharedGroup(member);
                awaitFx(() -> onlineMember(owner, "Otavio"));
                fx(() -> {
                    assertFalse(member.getScene().lookup("#channelSettings").isVisible());
                    assertTrue(memberRow(owner, "Otavio").getAccessibleText().contains("online"));
                    assertNull(owner.getScene().lookup(".compose-shortcuts"));
                    assertTrue(owner.getScene().lookup("#composer").getAccessibleHelp().contains("Shift+Enter"));
                    var settings = (MenuButton) owner.getScene().lookup("#manageGroups");
                    settings.getItems().stream().filter(item -> "renameGroup".equals(item.getId())).findFirst().orElseThrow().fire();
                    ((TextField) owner.getScene().lookup("#groupEntry")).setText("Navegantes");
                    ((Button) owner.getScene().lookup("#submitGroup")).fire();
                    return null;
                });
                awaitFx(() -> "Navegantes".equals(((Label) member.getScene().lookup("#selectedGroupName")).getText()));
                fx(() -> {
                    var settings = (MenuButton) owner.getScene().lookup("#channelSettings");
                    settings.getItems().stream().filter(item -> "newChannel".equals(item.getId())).findFirst().orElseThrow().fire();
                    assertTrue(owner.getScene().lookup("#channelName").getParent().isVisible());
                    ((ComboBox<?>) owner.getScene().lookup("#channelType")).getSelectionModel().select(1);
                    ((TextField) owner.getScene().lookup("#channelName")).setText("Rádio");
                    ((Button) owner.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> owner.getScene().lookup("#voiceChannel") != null);
                fx(() -> {
                    var settings = (MenuButton) owner.getScene().lookup("#channelSettings");
                    settings.getItems().stream().filter(item -> "renameChannel".equals(item.getId())).findFirst().orElseThrow().fire();
                    ((TextField) owner.getScene().lookup("#groupEntry")).setText("Ponte");
                    ((Button) owner.getScene().lookup("#submitGroup")).fire();
                    return null;
                });
                awaitFx(() -> "Ponte".equals(((Label) owner.getScene().lookup("#channelHeading")).getText())
                        && groupSelector(member).getSelectionModel().getSelectedItem().channels().stream()
                        .anyMatch(ch -> ch.name().equals("Ponte") && ch.voice()));
                fx(() -> { ((Button) member.getScene().lookup("#signOut")).fire(); return null; });
                awaitFx(() -> memberRow(owner, "Otavio") != null && !onlineMember(owner, "Otavio"));
                fx(() -> {
                    assertTrue(onlineMember(owner, "Clara"));
                    snapshot(owner, "grupo-configuracoes-e-presenca");
                    return null;
                });
            } finally { fx(() -> { ownerApp.stop(); memberApp.stop(); owner.close(); member.close(); return null; }); }
        }
    }

    private static ListCell<?> memberRow(Stage owner, String name) {
        var list = (ListView<?>) owner.getScene().lookup("#groupMembers");
        return list.lookupAll(".list-cell:filled").stream().filter(cell -> cell instanceof ListCell<?> row && name.equals(row.getItem()))
                .map(ListCell.class::cast).findFirst().orElse(null);
    }

    private static boolean onlineMember(Stage owner, String name) {
        var row = memberRow(owner, name);
        return row != null && row.lookup(".member-online") != null;
    }

    private static MenuItem groupPhotoAction(Stage window) {
        return ((MenuButton) window.getScene().lookup("#manageGroups")).getItems().stream()
                .filter(item -> "editGroupPhoto".equals(item.getId())).findFirst().orElseThrow();
    }

    private static Stage groupEditorStage(Stage owner) {
        return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof Stage child && child.getOwner() == owner
                && child.getScene().lookup("#groupPhotoPreview") != null).map(Stage.class::cast).findFirst().orElseThrow();
    }

    private static ListCell<?> selectedGroupCell(Stage window) {
        var list = groupSelector(window);
        return list.lookupAll(".list-cell").stream().filter(node -> node instanceof ListCell<?> cell
                && cell.isSelected() && cell.getItem() instanceof DirectAccess.Group g
                && g.id().equals(list.getSelectionModel().getSelectedItem().id()))
                .map(ListCell.class::cast).findFirst().orElseThrow();
    }

    private static boolean railHasPhoto(Stage window) {
        return selectedGroupCell(window).lookup(".profile-avatar-photo") instanceof ImageView image
                && image.getImage() != null && image.getImage().getWidth() == 96;
    }

    private static Stage profileEditorStage(Stage owner) {
        return javafx.stage.Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(window -> window.getOwner() == owner && window.getScene().lookup("#profilePhotoPreview") != null)
                .findFirst().orElseThrow();
    }

    private static int profilePreviewColor(javafx.scene.Scene scene) {
        var photo = (ImageView) scene.lookup("#profilePhotoPreview").lookup(".profile-avatar-photo");
        return photo.getImage().getPixelReader().getArgb(48, 48);
    }

    @BeforeAll static void toolkit() throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); ready.countDown(); });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
    }
    private static void snapshot(Stage stage, String name) throws Exception {
        String directory = System.getProperty("wavecove.screenshotDir");
        if (directory == null) return;
        stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
        var image = stage.getScene().snapshot(null);
        var raster = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var reader = image.getPixelReader();
        for (int y = 0; y < raster.getHeight(); y++) for (int x = 0; x < raster.getWidth(); x++) raster.setRGB(x, y, reader.getArgb(x, y));
        var folder = java.nio.file.Path.of(directory); java.nio.file.Files.createDirectories(folder);
        javax.imageio.ImageIO.write(raster, "png", folder.resolve(name + ".png").toFile());
    }
    @Test void secretRoomCanBeOpenedWithoutLoginAndErasesConversationOnDeparture() throws Exception {
        try (var relay = new ChatServer("unused-account-token-for-local-test", 0).start()) {
            String address = "ws://localhost:" + relay.port();
            var app = new ChatApp(address);
            Stage main = fx(() -> {
                var window = new Stage();
                app.start(window);
                ((Button) window.getScene().lookup("#openSecretRoom")).fire();
                return window;
            });
            var incoming = new LinkedBlockingQueue<String>();
            var waiting = new CountDownLatch(1);
            var connected = new CountDownLatch(1);
            try (var host = SecretSession.create(address, new SecretSession.Listener() {
                public void waiting() { waiting.countDown(); }
                public void ready() { connected.countDown(); }
                public void message(String body) { incoming.add(body); }
                public void ended(String reason) {}
            })) {
                Stage guest = main;
                assertTrue(fx(() -> guest.getScene().lookup("#secretCreate") != null));
                assertFalse(fx(() -> javafx.stage.Window.getWindows().stream().anyMatch(w ->
                        w instanceof Stage child && child.getOwner() == main)));
                assertTrue(waiting.await(10, TimeUnit.SECONDS));
                var invite = host.invite();
                fx(() -> {
                    snapshot(guest, "sala-da-cachoeira");
                    ((Button) guest.getScene().lookup("#secretCreate")).fire();
                    return null;
                });
                awaitFx(() -> guest.getScene().lookup("#secretCopy") != null);
                fx(() -> {
                    var scene = guest.getScene();
                    ((Button) scene.lookup("#secretLeave")).fire();
                    ((Button) scene.lookup("#secretJoin")).fire();
                    ((PasswordField) scene.lookup("#secretCode")).setText(invite);
                    ((Button) scene.lookup("#secretEnter")).fire();
                    return null;
                });
                assertTrue(connected.await(10, TimeUnit.SECONDS));
                host.send("Cheguei! Você trouxe o mapa da trilha?").get(10, TimeUnit.SECONDS);
                awaitFx(() -> guest.getScene().lookup("#secretMessages") instanceof ListView<?> list
                        && list.getItems().size() == 1);
                var feed = fx(() -> (ListView<?>) guest.getScene().lookup("#secretMessages"));
                fx(() -> {
                    ((TextArea) guest.getScene().lookup("#secretEditor")).setText("Trouxe sim. Vamos pela cachoeira?");
                    ((Button) guest.getScene().lookup("#secretSend")).fire();
                    return null;
                });
                assertEquals("Trouxe sim. Vamos pela cachoeira?", incoming.poll(10, TimeUnit.SECONDS));
                awaitFx(() -> feed.getItems().size() == 2);
                assertFalse(fx(() -> guest.getScene().lookup("#secretAttach").isDisabled()));
                var image = new java.awt.image.BufferedImage(4, 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
                var photo = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(image, "png", photo);
                host.sendMedia(new SecretMedia("mapa.png", photo.toByteArray())).get(10, TimeUnit.SECONDS);
                awaitFx(() -> feed.getItems().size() == 3
                        && feed.lookup("#secretMediaPreview") instanceof javafx.scene.image.ImageView preview
                        && preview.getImage().getWidth() > 0);
                fx(() -> { snapshot(guest, "conversa-na-cachoeira"); return null; });
                host.close();
                awaitFx(() -> guest.getScene().lookup("#secretCreate") != null && feed.getItems().isEmpty());
                assertEquals("A outra pessoa saiu. Sala encerrada.",
                        fx(() -> ((Label) guest.getScene().lookup("#secretNotice")).getText()));
                fx(() -> { ((Button) guest.getScene().lookup("#secretExit")).fire(); return null; });
                assertNotNull(fx(() -> main.getScene().lookup("#join")));
            } finally { fx(() -> { app.stop(); main.close(); return null; }); }
        }
    }

    @Test void voiceRemainsUnavailableWhenServerHasNoTurnConfiguration() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("accounts.db"), 0).start()) {
            var app = new ChatApp("ws://localhost:" + host.port());
            Stage stage = fx(() -> {
                var window = new Stage();
                app.start(window);
                window.setWidth(900);
                window.setHeight(720);
                fillAccount(window, "TesteVoz", PASSWORD, true);
                return window;
            });
            try {
                awaitFx(() -> stage.getScene().lookup("#composer") instanceof TextArea composer && !composer.isDisabled());
                fx(() -> {
                    assertInstanceOf(Button.class, stage.getScene().lookup("#voiceCall"));
                    assertTrue(stage.getScene().lookup("#voiceCall").isDisabled());
                    assertFalse(assertInstanceOf(Label.class, stage.getScene().lookup("#voiceStatus")).getText().isBlank());
                    assertFalse(stage.getScene().lookup("#composer").isDisabled());
                    snapshot(stage, "voice-unavailable-small");
                    return null;
                });
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    @Test void voiceControlsRequireConsentAndCloseAudioOnChannelChange() throws Exception {
        var callers = new ArrayList<UiVoiceEngine>();
        var recipients = new ArrayList<UiVoiceEngine>();
        try (var host = VoiceTestServer.startAccounts(temporary.resolve("accounts.db"))) {
            var alice = new ChatApp("ws://localhost:" + host.port(), () -> new UiVoiceEngine(callers));
            var beto = new ChatApp("ws://localhost:" + host.port(), () -> new UiVoiceEngine(recipients));
            Stage caller = loginForVoice(alice, "Alice");
            Stage recipient = loginForVoice(beto, "Beto");
            try {
                sharedGroup(caller, "Beto");
                enterSharedGroup(recipient);
                fx(() -> {
                    return null;
                });
                awaitFx(() -> {
                    var list = (ListView<?>) caller.getScene().lookup("#groupMembers");
                    return list != null && list.getItems().contains("Beto")
                            && caller.getScene().lookup("#composer") instanceof TextArea field && !field.isDisabled();
                });
                fx(() -> {
                    var list = (ListView<?>) caller.getScene().lookup("#groupMembers");
                    list.getSelectionModel().select(list.getItems().indexOf("Alice"));
                    assertTrue(caller.getScene().lookup("#voiceCall").isDisabled(), "Você não pode ligar para si");
                    list.getSelectionModel().select(list.getItems().indexOf("Beto"));
                    return null;
                });
                awaitFx(() -> !caller.getScene().lookup("#voiceCall").isDisabled());
                fx(() -> {
                    var scene = caller.getScene();
                    assertTrue(scene.lookup("#participantCard").isVisible());
                    assertEquals("@Beto", ((Label) scene.lookup("#participantAccount")).getText());
                    assertEquals("B", ((Label) scene.lookup(".participant-initials")).getText());
                    var composer = (TextArea) scene.lookup("#composer");
                    var mention = (Button) scene.lookup("#mentionParticipant");
                    assertTrue(mention.getAccessibleText().contains("@Beto"));
                    composer.setText("Oi amigo, tudo bem?");
                    composer.selectRange(3, 8);
                    mention.fire();
                    assertEquals("Oi @Beto, tudo bem?", composer.getText());
                    composer.positionCaret(composer.getLength());
                    mention.fire();
                    assertEquals("Oi @Beto, tudo bem? @Beto ", composer.getText());
                    assertEquals("Beto", ((ListView<?>) scene.lookup("#groupMembers")).getSelectionModel().getSelectedItem());
                    assertFalse(((ListView<?>) scene.lookup("#messages")).getItems().toString().contains("Oi @Beto"));
                    composer.clear();
                    ((Button) caller.getScene().lookup("#voiceCall")).fire();
                    assertEquals("Cancelar", ((Button) caller.getScene().lookup("#voiceEnd")).getText());
                    snapshot(caller, "voice-ringing-small");
                    return null;
                });
                awaitFx(() -> recipient.getScene().lookup("#voiceAccept") != null
                        && recipient.getScene().lookup("#voiceAccept").isVisible());
                fx(() -> {
                    assertTrue(callers.isEmpty());
                    assertTrue(recipients.isEmpty());
                    snapshot(recipient, "voice-incoming-small");
                    ((Button) recipient.getScene().lookup("#voiceReject")).fire();
                    return null;
                });

                awaitFx(() -> caller.getScene().lookup("#voiceCall").isVisible()
                        && !caller.getScene().lookup("#voiceCall").isDisabled());
                fx(() -> {
                    var list = (ListView<?>) recipient.getScene().lookup("#groupMembers");
                    list.getSelectionModel().select(list.getItems().indexOf("Alice"));
                    var returnCall = (Button) recipient.getScene().lookup("#voiceCall");
                    assertFalse(returnCall.isDisabled());
                    returnCall.fire();
                    return null;
                });
                awaitFx(() -> caller.getScene().lookup("#voiceAccept").isVisible());
                fx(() -> {
                    assertTrue(callers.isEmpty());
                    assertTrue(recipients.isEmpty());
                    ((Button) caller.getScene().lookup("#voiceAccept")).fire();
                    return null;
                });
                awaitFx(() -> caller.getScene().lookup("#voiceDuration").isVisible()
                        && recipient.getScene().lookup("#voiceDuration").isVisible());
                fx(() -> {
                    assertEquals(1, callers.size());
                    assertEquals(1, recipients.size());
                    var mute = (ToggleButton) caller.getScene().lookup("#voiceMute");
                    snapshot(caller, "voice-connected-small");
                    mute.fire();
                    assertTrue(mute.isSelected());
                    assertTrue(callers.getFirst().muted);
                    assertTrue(((Label) caller.getScene().lookup("#voiceDuration")).getText().matches("\\d{2}:\\d{2}"));
                    snapshot(caller, "voice-muted-small");
                    ((TextArea) caller.getScene().lookup("#composer")).setText("Texto durante a chamada");
                    ((Button) caller.getScene().lookup("#send")).fire();
                    return null;
                });
                awaitFx(() -> ((ListView<?>) recipient.getScene().lookup("#messages")).getItems().toString()
                        .contains("Texto durante a chamada"));
                fx(() -> {
                    ((TextField) caller.getScene().lookup("#channelName")).setText("porto");
                    ((Button) caller.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> callers.getFirst().closed && recipients.getFirst().closed && !recipient.getScene().lookup("#voiceDuration").isVisible());
            } finally {
                fx(() -> { alice.stop(); beto.stop(); caller.close(); recipient.close(); return null; });
            }
        }
    }

    private static Stage loginForVoice(ChatApp app, String name) throws Exception {
        return loginForVoice(app, name, true);
    }

    private static Stage loginForVoice(ChatApp app, String name, boolean register) throws Exception {
        var stage = fx(() -> {
            var window = new Stage();
            app.start(window);
            window.setWidth(900);
            window.setHeight(720);
            fillAccount(window, name, PASSWORD, register);
            return window;
        });
        awaitFx(() -> {
            if (stage.getScene().lookup("#authError") instanceof Label error && !error.getText().isEmpty())
                fail("Falha ao entrar com " + name + " — " + error.getText());
            return stage.getScene().lookup("#composer") instanceof TextArea field && !field.isDisabled();
        });
        return stage;
    }

    private static Stage privateView(Stage owner) {
        assertFalse(javafx.stage.Window.getWindows().stream().anyMatch(w -> w instanceof Stage child
                && child.getOwner() == owner && child.getScene().lookup("#directInbox") != null));
        return owner.getScene().lookup("#directInbox") == null ? null : owner;
    }

    @SuppressWarnings("unchecked")
    private static ListView<DirectAccess.Group> groupSelector(Stage stage) {
        return (ListView<DirectAccess.Group>) stage.getScene().lookup("#groups");
    }

    private static void groupAction(Stage stage, String id, String value) throws Exception {
        fx(() -> {
            var menu = (MenuButton) stage.getScene().lookup("#manageGroups");
            menu.getItems().stream().filter(item -> id.equals(item.getId())).findFirst().orElseThrow().fire();
            ((TextField) stage.getScene().lookup("#groupEntry")).setText(value);
            ((Button) stage.getScene().lookup("#submitGroup")).fire();
            return null;
        });
    }

    private static String sharedGroup(Stage owner, String... members) throws Exception {
        groupAction(owner, "newGroup", "Tripulação");
        awaitFx(() -> groupSelector(owner).getSelectionModel().getSelectedItem() != null && "Tripulação".equals(groupSelector(owner).getSelectionModel().getSelectedItem().name())
                && !owner.getScene().lookup("#composer").isDisabled());
        for (var member : members) {
            groupAction(owner, "newGroupMember", member);
            awaitFx(() -> groupSelector(owner).getSelectionModel().getSelectedItem().members().contains(member));
        }
        return fx(() -> groupSelector(owner).getSelectionModel().getSelectedItem().channels().getFirst().id());
    }

    private static String channelId(Stage owner, String title) {
        return groupSelector(owner).getSelectionModel().getSelectedItem().channels().stream().filter(c -> c.name().equals(title))
                .map(DirectAccess.Channel::id).findFirst().orElseThrow();
    }

    private static void enterSharedGroup(Stage stage) throws Exception {
        awaitFx(() -> groupSelector(stage).getItems().stream().anyMatch(g -> "Tripulação".equals(g.name())));
        fx(() -> {
            var groups = groupSelector(stage);
            groups.getSelectionModel().select(groups.getItems().stream().filter(g -> "Tripulação".equals(g.name())).findFirst().orElseThrow());
            return null;
        });
        awaitFx(() -> "Tripulação".equals(((Label) stage.getScene().lookup("#selectedGroupName")).getText())
                && !stage.getScene().lookup("#composer").isDisabled());
    }

    private static PixelBackdrop conversationBackdrop(Stage stage, String messagesId, PixelBackdrop.View expectedView) {
        var scene = stage.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var background = assertInstanceOf(PixelBackdrop.class, scene.lookup("#pixelBackdrop"));
        assertEquals(expectedView, background.view());
        assertTrue(background.isMouseTransparent());
        var feed = assertInstanceOf(ListView.class, scene.lookup(messagesId));
        var bounds = feed.localToScene(feed.getBoundsInLocal());
        var center = background.sceneToLocal(bounds.getCenterX(), bounds.getCenterY());
        assertTrue(background.contains(center), "A paisagem deve cobrir a área onde as mensagens aparecem");
        return background;
    }

    @Test void onlinePrivateMessagesFollowTheLastBubbleUnlessReadingHistory() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("direct-live"), 0).start();
             var accounts = new AccountAccess()) {
            String address = "http://localhost:" + host.port();
            var sender = accounts.authenticate(address, "Marina", PASSWORD, true).get(10, TimeUnit.SECONDS);
            var app = new ChatApp(address);
            Stage owner = loginForVoice(app, "Pedro");
            try (var direct = new DirectAccess(address, "Marina", sender.token())) {
                for (int i = 1; i <= 16; i++) {
                    direct.send("Pedro", java.util.UUID.randomUUID(), "Histórico " + i).get(5, TimeUnit.SECONDS);
                    // Stay within the server's five private messages per second.
                    if (i % 4 == 0) Thread.sleep(1050);
                }
                fx(() -> {
                    ((Button) owner.getScene().lookup("#openDirectInbox")).fire();
                    ((TextField) owner.getScene().lookup("#directRecipient")).setText("@Marina");
                    ((Button) owner.getScene().lookup("#directSearch")).fire();
                    return null;
                });
                awaitFx(() -> owner.getScene().lookup("#directChatWithPerson") != null);
                fx(() -> { ((Button) owner.getScene().lookup("#directChatWithPerson")).fire(); return null; });
                awaitFx(() -> !owner.getScene().lookup("#directComposer").isDisabled());
                var messages = fx(() -> (ListView<?>) owner.getScene().lookup("#directMessages"));
                var flow = fx(() -> (javafx.scene.control.skin.VirtualFlow<?>) messages.lookup(".virtual-flow"));
                awaitFx(() -> messages.getItems().size() == 16 && flow.getPosition() == 1);
                // Several updates must arrive within a single eight-second fallback interval.
                assertTimeout(java.time.Duration.ofSeconds(6), () -> {
                    for (int i = 17; i <= 20; i++) {
                        var sent = direct.send("Pedro", java.util.UUID.randomUUID(), "Nova " + i).get(5, TimeUnit.SECONDS);
                        awaitFx(() -> flow.getLastVisibleCell() != null && sent.equals(flow.getLastVisibleCell().getItem())
                                && flow.getLastVisibleCell().getBoundsInParent().getMaxY() <= flow.getHeight() + 1);
                    }
                });
                fx(() -> { flow.setPosition(0); return null; });
                awaitFx(() -> flow.getFirstVisibleCell().getIndex() == 0);
                direct.send("Pedro", java.util.UUID.randomUUID(), "Lendo o início").get(5, TimeUnit.SECONDS);
                awaitFx(() -> messages.getItems().size() == 21);
                assertEquals(0, fx(() -> flow.getFirstVisibleCell().getIndex()).intValue());
            } finally { fx(() -> { app.stop(); owner.close(); return null; }); }
        }
    }

    @Test void recipientReadsTheirOfflinePrivateMessageAfterRestartThroughTheApp() throws Exception {
        var database = temporary.resolve("private-accounts");
        String text = "Oi, Marina!\nTe encontro no cais às oito.";
        try (var host = ChatServer.localAccounts(database, 0).start(); var accounts = new AccountAccess()) {
            String address = "http://localhost:" + host.port();
            var registered = accounts.authenticate(address, "Marina", PASSWORD, true).get(10, TimeUnit.SECONDS);
            saveExamplePhoto(host.port(), registered.token());
            accounts.logout(address, registered.token());
            var app = new ChatApp("ws://localhost:" + host.port());
            Stage owner = loginForVoice(app, "Pedro");
            try {
                fx(() -> { ((Button) owner.getScene().lookup("#openDirectInbox")).fire(); return null; });
                awaitFx(() -> privateView(owner) != null);
                var inbox = fx(() -> privateView(owner));
                var background = fx(() -> conversationBackdrop(inbox, "#directMessages", PixelBackdrop.View.DIRECT));
                if (WindowsTitleBar.animationsEnabled()) {
                    long before = fx(background::frameCount);
                    awaitFx(() -> background.frameCount() > before);
                }
                fx(() -> {
                    assertEquals(WindowsTitleBar.animationsEnabled(), background.isRunning());
                    ((Button) inbox.getScene().lookup("#directBack")).fire();
                    assertFalse(background.isRunning(), "Voltar ao canal deve pausar a animação do privado");
                    ((Button) owner.getScene().lookup("#openDirectInbox")).fire();
                    assertSame(inbox, privateView(owner));
                    assertEquals(WindowsTitleBar.animationsEnabled(), background.isRunning());
                    ((TextField) inbox.getScene().lookup("#directRecipient")).setText("@marina");
                    ((Button) inbox.getScene().lookup("#directSearch")).fire();
                    return null;
                });
                awaitFx(() -> inbox.getScene().lookup("#directAddFriend") != null);
                fx(() -> {
                    ((Button) inbox.getScene().lookup("#directAddFriend")).fire();
                    return null;
                });
                awaitFx(() -> !((ListView<?>) inbox.getScene().lookup("#directFriends")).getItems().isEmpty());
                fx(() -> {
                    ((ListView<?>) inbox.getScene().lookup("#directFriends")).getSelectionModel().select(0);
                    return null;
                });
                awaitFx(() -> !inbox.getScene().lookup("#directComposer").isDisabled());
                fx(() -> {
                    var editor = (TextArea) inbox.getScene().lookup("#directComposer");
                    String overLimit = "🌊".repeat(2001);
                    editor.setText(overLimit);
                    assertTrue(inbox.getScene().lookup("#directSend").isDisabled());
                    pressEnter(editor, false);
                    assertEquals(overLimit, editor.getText());

                    editor.setText("Oi, Marina! Aqui vai uma pausa. Te encontro no cais às oito.");
                    editor.selectRange("Oi, Marina!".length(), editor.getText().indexOf("Te encontro"));
                    pressEnter(editor, true);
                    assertEquals(text, editor.getText());
                    assertEquals("Oi, Marina!\n".length(), editor.getCaretPosition());
                    assertFalse(inbox.getScene().lookup("#directSend").isDisabled());
                    pressEnter(editor, false);
                    return null;
                });
                awaitFx(() -> ((ListView<?>) inbox.getScene().lookup("#directMessages")).getItems().stream()
                        .anyMatch(item -> item instanceof DirectChat.Message dm && text.equals(dm.text())));
                fx(() -> {
                    assertEquals("", ((TextArea) inbox.getScene().lookup("#directComposer")).getText());
                    ((Button) inbox.getScene().lookup("#directBack")).fire();
                    assertFalse(((ListView<?>) owner.getScene().lookup("#messages")).getItems().toString().contains(text));
                    ((Button) owner.getScene().lookup("#signOut")).fire();
                    assertNull(privateView(owner), "Sair da conta deve fechar o privado");
                    assertFalse(background.isRunning(), "A animação do privado deve parar ao sair da conta");
                    return null;
                });
            } finally { fx(() -> { app.stop(); owner.close(); return null; }); }
        }

        try (var host = ChatServer.localAccounts(database, 0).start()) {
            var app = new ChatApp("ws://localhost:" + host.port());
            var owner = fx(() -> {
                var stage = new Stage();
                app.start(stage);
                fillAccount(stage, "Marina", PASSWORD, false);
                return stage;
            });
            try {
                awaitFx(() -> owner.getScene().lookup("#openDirectInbox") instanceof Button button
                        && button.getText().contains("(1)"));
                fx(() -> { ((Button) owner.getScene().lookup("#openDirectInbox")).fire(); return null; });
                awaitFx(() -> privateView(owner) != null);
                var inbox = fx(() -> privateView(owner));
                var scene = inbox.getScene();
                awaitFx(() -> !((ListView<?>) scene.lookup("#directThreads")).getItems().isEmpty());
                fx(() -> { ((ListView<?>) scene.lookup("#directThreads")).getSelectionModel().select(0); return null; });
                awaitFx(() -> ((ListView<?>) scene.lookup("#directMessages")).getItems().stream()
                        .anyMatch(item -> item instanceof DirectChat.Message dm && dm.sender().equals("Pedro")
                                && dm.recipient().equals("Marina") && text.equals(dm.text())));
                fx(() -> {
                    assertEquals(1, ((ListView<?>) scene.lookup("#directMessages")).getItems().size(),
                            "O histórico deve conter apenas o envio confirmado com Enter");
                    snapshot(inbox, "privado-recebido");
                    var editor = (TextArea) scene.lookup("#directComposer");
                    editor.setText("Combinado, Pedro!\nQuando chegar, me avisa por aqui.");
                    editor.end();
                    editor.requestFocus();
                    snapshot(inbox, "envio-no-privado");
                    pressEnter(editor, false);
                    return null;
                });
                awaitFx(() -> ((ListView<?>) scene.lookup("#directMessages")).getItems().stream()
                        .anyMatch(item -> item instanceof DirectChat.Message dm && dm.sender().equals("Marina")
                                && dm.text().startsWith("Combinado, Pedro!")));
                awaitFx(() -> showsAvatar(inbox, "#directMessages", "Marina", true)
                        && showsAvatar(inbox, "#directMessages", "Pedro", false));
                fx(() -> {
                    conversationBackdrop(inbox, "#directMessages", PixelBackdrop.View.DIRECT);
                    snapshot(inbox, "conversa-privada");
                    ((Button) owner.getScene().lookup("#editProfilePhoto")).fire();
                    return null;
                });
                var photoEditor = fx(() -> profileEditorStage(owner));
                awaitFx(() -> !photoEditor.getScene().lookup("#profilePhotoRemove").isDisabled());
                fx(() -> {
                    snapshot(photoEditor, "foto-de-perfil");
                    ((Button) photoEditor.getScene().lookup("#profilePhotoRemove")).fire();
                    ((Button) photoEditor.getScene().lookup("#profilePhotoSave")).fire();
                    return null;
                });
                awaitFx(() -> !photoEditor.isShowing() && showsAvatar(inbox, "#directMessages", "Marina", false));
            } finally { fx(() -> { app.stop(); owner.close(); return null; }); }
        }
    }

    private static final class UiVoiceEngine implements VoiceEngine {
        private boolean muted;
        private boolean closed;
        private Consumer<String> states, signals;
        private Consumer<Frame> viewer;
        private Screen shared;
        private boolean screenCapable;

        private final List<UiVoiceEngine> instances;
        UiVoiceEngine(List<UiVoiceEngine> instances) { this.instances = instances; }

        @Override public ScreenPreview createScreenPreview() {
            return new ScreenPreview() {
                @Override public CompletableFuture<List<Screen>> screens() { return UiVoiceEngine.this.screens(); }
                @Override public CompletableFuture<Void> start(Screen selected, Consumer<Frame> frames, Runnable ended) {
                    frames.accept(screenSample());
                    return CompletableFuture.completedFuture(null);
                }
                @Override public void close() { }
            };
        }

        @Override public void enableScreenSharing(boolean supported) { screenCapable = supported; }
        @Override public void start(VoiceConfig config, Consumer<String> signals, Consumer<String> states) {
            instances.add(this);
            this.states = states;
            this.signals = signals;
            states.accept("connected");
        }
        @Override public CompletableFuture<List<Screen>> screens() {
            return CompletableFuture.completedFuture(List.of(new Screen(1, "Monitor 1"), new Screen(2, "Monitor 2")));
        }
        @Override public void startScreen(Screen screen, boolean includeAudio) {
            assertTrue(screenCapable);
            shared = screen;
            signals.accept(ScreenSignal.START);
            states.accept("screenstarted");
        }
        @Override public void stopScreen() {
            shared = null;
            signals.accept(ScreenSignal.STOP);
            states.accept("screenstopped");
        }
        @Override public void signal(String payload) {
            if (ScreenSignal.START.equals(payload)) states.accept("remotescreenstarted");
            else if (ScreenSignal.STOP.equals(payload)) states.accept("remotescreenstopped");
        }
        @Override public void onScreenFrame(Consumer<Frame> viewer) { this.viewer = viewer; }
        @Override public void setMuted(boolean muted) { this.muted = muted; }
        @Override public void close() { closed = true; }
    }

    @Test void sixPersonDashboardFitsBothWindowSizesWithTheScreenOpen() throws Exception {
        var engines = new ArrayList<UiVoiceEngine>();
        var sockets = new ArrayList<ChatConnection>();
        try (var host = ChatServer.localAccounts(temporary.resolve("six-seats"), 0).start();
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + host.port();
            var app = new ChatApp(address, () -> new UiVoiceEngine(engines));
            var main = loginForVoice(app, "Alice");
            try {
                var members = new ArrayList<AccountAccess.Session>();
                var names = List.of("Beto", "Coral", "Duda", "Eric", "Flora");
                for (var name : names) members.add(accounts.authenticate(address, name, PASSWORD, true).get(10, TimeUnit.SECONDS));
                saveExamplePhoto(host.port(), members.getFirst().token());
                sharedGroup(main, names.toArray(String[]::new));
                fx(() -> {
                    ((ComboBox<?>) main.getScene().lookup("#channelType")).getSelectionModel().select(1);
                    ((TextField) main.getScene().lookup("#channelName")).setText("Convés");
                    ((Button) main.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> main.getScene().lookup("#voiceChannel") != null);
                String channel = fx(() -> channelId(main, "Convés"));
                fx(() -> { ((Button) main.getScene().lookup("#channelCallAction")).fire(); return null; });
                awaitFx(() -> main.getScene().lookup("#callTile-Alice") != null);
                var firstPair = new CompletableFuture<String>();
                for (var member : members) {
                    var online = new CompletableFuture<Void>();
                    var socket = new ChatConnection(event -> {
                        if (member == members.getFirst() && "confpeer".equals(event.type()) && "Alice".equals(event.name()))
                            firstPair.complete(event.id());
                    }, state -> { if ("connected".equals(state)) online.complete(null); });
                    sockets.add(socket);
                    socket.connect(address, member.username(), member.token(), channel);
                    online.get(10, TimeUnit.SECONDS);
                    socket.conference(new Event("confjoin", java.util.UUID.randomUUID().toString(), null,
                            VoiceConfig.SCREEN_CAPABILITY, null, null, null, null, channel));
                }
                awaitFx(() -> main.getScene().getRoot().lookupAll(".call-tile").size() == 6);
                awaitFx(() -> main.getScene().lookup("#callTile-Beto .profile-avatar-photo") instanceof ImageView image && image.getImage() != null);
                fx(() -> {
                    snapshot(main, "painel-seis-sem-tela-minimo");
                    assertFalse(main.getScene().lookup("#voicePanel").isManaged());
                    assertEquals(javafx.geometry.Pos.CENTER, ((Label) main.getScene().lookup("#callTile-Alice .call-name")).getAlignment());
                    assertNodesFit(main, "#channelHeading", "#callTile-Alice", "#callTile-Flora", "#channelCallAction");
                    main.setWidth(1080); main.setHeight(760);
                    return null;
                });
                fx(() -> {
                    snapshot(main, "painel-seis-sem-tela");
                    assertNodesFit(main, "#channelHeading", "#callTile-Alice", "#callTile-Flora", "#channelCallAction");
                    return null;
                });
                sockets.getFirst().conference(new Event("confsignal", firstPair.get(10, TimeUnit.SECONDS), null,
                        ScreenSignal.START, null, null, null, null, channel));
                awaitFx(() -> main.getScene().lookup("#watchScreen-Beto") != null);
                fx(() -> {
                    ((Button) main.getScene().lookup("#watchScreen-Beto")).fire();
                    engines.stream().filter(engine -> engine.viewer != null).findFirst().orElseThrow().viewer.accept(screenSample());
                    return null;
                });
                awaitFx(() -> main.getScene().lookup("#channelScreenImage") instanceof ImageView image && image.getImage() != null);
                fx(() -> {
                    snapshot(main, "painel-seis-com-tela");
                    assertNodesFit(main, "#channelHeading", "#callTile-Flora", "#channelScreenImage", "#channelCallAction");
                    main.setWidth(900); main.setHeight(720);
                    return null;
                });
                fx(() -> {
                    snapshot(main, "painel-seis-com-tela-minimo");
                    assertNodesFit(main, "#channelHeading", "#callTile-Flora", "#channelScreenImage", "#channelCallAction");
                    return null;
                });
            } finally {
                sockets.forEach(ChatConnection::close);
                fx(() -> { app.stop(); main.close(); return null; });
            }
        }
    }

    private static VoiceEngine.Frame screenSample() {
        var sample = new javafx.scene.image.Image(ChatAppTest.class.getResource("/waterfall-atlas.png").toExternalForm());
        byte[] pixels = new byte[416 * 248 * 4];
        sample.getPixelReader().getPixels(0, 0, 416, 248, javafx.scene.image.PixelFormat.getByteBgraPreInstance(), pixels, 0, 416 * 4);
        return new VoiceEngine.Frame(416, 248, pixels);
    }

    private static void assertNodesFit(Stage stage, String... ids) {
        var scene = stage.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        for (String id : ids) {
            var node = scene.lookup(id);
            var bounds = node.localToScene(node.getBoundsInLocal());
            assertTrue(bounds.getMinY() >= 0 && bounds.getMaxY() <= scene.getHeight() + 1
                    && bounds.getMinX() >= 0 && bounds.getMaxX() <= scene.getWidth() + 1, id + " " + bounds);
        }
    }

    @Test void groupCallConnectsThreeMembersAndClosesTracksOnMediaFailure() throws Exception {
        var first = new ArrayList<UiVoiceEngine>();
        var second = new ArrayList<UiVoiceEngine>();
        var third = new ArrayList<UiVoiceEngine>();
        try (var host = ChatServer.localAccounts(temporary.resolve("conference"), 0).start()) {
            var appA = new ChatApp("ws://localhost:" + host.port(), () -> new UiVoiceEngine(first));
            var appB = new ChatApp("ws://localhost:" + host.port(), () -> new UiVoiceEngine(second));
            var appC = new ChatApp("ws://localhost:" + host.port(), () -> new UiVoiceEngine(third));
            try (var accounts = new AccountAccess()) {
                var profile = accounts.authenticate("ws://localhost:" + host.port(), "Beto", PASSWORD, true)
                        .get(10, TimeUnit.SECONDS);
                saveExamplePhoto(host.port(), profile.token());
            }
            var a = loginForVoice(appA, "Alice");
            var b = loginForVoice(appB, "Beto", false);
            var c = loginForVoice(appC, "Coral");
            try {
                assertFalse(fx(() -> a.getScene().lookup("#channelCall").isVisible()));
                sharedGroup(a, "Beto", "Coral");
                enterSharedGroup(b);
                enterSharedGroup(c);
                awaitFx(() -> {
                    var members = (ListView<?>) a.getScene().lookup("#groupMembers");
                    return members.lookupAll(".list-cell:filled").stream().anyMatch(cell ->
                            cell instanceof ListCell<?> row && "Beto".equals(row.getItem())
                            && row.lookup(".profile-avatar-photo") instanceof ImageView image && image.getImage() != null);
                });
                fx(() -> {
                    var scene = a.getScene();
                    assertFalse(scene.lookup("#channelCall").isVisible());
                    ((ComboBox<?>) scene.lookup("#channelType")).getSelectionModel().select(1);
                    ((TextField) scene.lookup("#channelName")).setText("Convés");
                    ((Button) scene.lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> a.getScene().lookup("#voiceChannel") != null);
                for (var member : List.of(b, c)) {
                    awaitFx(() -> groupSelector(member).getSelectionModel().getSelectedItem().channels().stream().anyMatch(ch -> ch.voice() && ch.name().equals("Convés")));
                    fx(() -> {
                        ((ListView<String>) member.getScene().lookup("#channels")).getSelectionModel().select(channelId(member, "Convés"));
                        return null;
                    });
                    awaitFx(() -> member.getScene().lookup("#voiceChannel") != null);
                }
                fx(() -> {
                    assertNull(a.getScene().lookup("#messages"));
                    assertTrue(a.getScene().lookup("#composer").isDisabled());
                    assertTrue(first.isEmpty() && second.isEmpty() && third.isEmpty());
                    assertFalse(a.getScene().lookup("#channelCallMute").isVisible());
                    ((Button) a.getScene().lookup("#channelCallAction")).fire();
                    return null;
                });
                awaitFx(() -> a.getScene().lookup("#channelCallMute").isVisible());
                fx(() -> {
                    assertTrue(c.getScene().lookup("#callTiles").lookupAll(".call-tile").isEmpty());
                    ((Button) a.getScene().lookup("#channelCallMute")).fire();
                    return null;
                });
                awaitFx(() -> a.getScene().lookup("#channelShareScreen").isVisible());
                fx(() -> { ((Button) a.getScene().lookup("#channelShareScreen")).fire(); return null; });
                awaitFx(() -> javafx.stage.Window.getWindows().stream().anyMatch(w -> "screenPicker".equals(w.getScene().getRoot().getId())));
                fx(() -> {
                    assertTrue(first.isEmpty());
                    var dialog = screenPicker();
                    var warning = (Label) dialog.lookup("#screenAudience");
                    assertTrue(warning.isVisible() && warning.getText().contains("inclusive quem entrar depois"));
                    assertTrue(warning.getText().contains("monitor inteiro"));
                    ((ComboBox<?>) dialog.lookup(".combo-box")).getSelectionModel().select(1);
                    ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                    return null;
                });
                awaitFx(() -> a.getScene().lookup("#localScreenImage") instanceof ImageView local && local.getImage() != null);
                fx(() -> {
                    assertTrue(first.isEmpty() && second.isEmpty());
                    snapshot(a, "tela-compartilhada-sozinho");
                    ((Button) b.getScene().lookup("#channelCallAction")).fire();
                    return null;
                });
                awaitFx(() -> b.getScene().lookup("#watchScreen-Alice") != null);
                awaitFx(() -> a.getScene().lookup("#channelShareStatus") instanceof Label shared
                        && shared.isVisible() && shared.getText().contains("Beto entrou na chamada"));
                fx(() -> {
                    ((Button) b.getScene().lookup("#watchScreen-Alice")).fire();
                    assertNotNull(second.getFirst().viewer);
                    second.getFirst().viewer.accept(screenSample());
                    ((Button) c.getScene().lookup("#channelCallAction")).fire();
                    return null;
                });
                awaitFx(() -> b.getScene().lookup("#channelScreenImage") instanceof ImageView image && image.getImage() != null);
                awaitFx(() -> c.getScene().lookup("#watchScreen-Alice") != null
                        && b.getScene().getRoot().lookupAll(".call-tile").size() == 3
                        && b.getScene().lookup("#callTile-Beto .profile-avatar-photo") instanceof ImageView photo
                        && photo.getImage() != null);
                fx(() -> {
                    assertEquals(3, b.getScene().getRoot().lookupAll(".call-tile").size());
                    assertTrue(b.getScene().lookup("#callTile-Beto").getStyleClass().contains("self"));
                    assertTrue(b.getScene().lookup("#callTile-Beto .profile-avatar-photo") instanceof ImageView image && image.getImage() != null);
                    assertNotNull(b.getScene().lookup("#callTile-Alice"));
                    snapshot(b, "painel-chamada-com-tela");
                    assertNodesFit(b, "#channelHeading", "#callTile-Beto", "#channelScreenImage", "#channelCallAction");
                    assertTrue(first.stream().allMatch(peer -> new VoiceEngine.Screen(2, "Monitor 2").equals(peer.shared)));
                    return null;
                });
                awaitFx(() -> first.size() == 2 && second.size() == 2 && third.size() == 2);
                awaitFx(() -> ((Label) a.getScene().lookup("#channelShareStatus")).getText().contains("Coral entrou na chamada"));
                fx(() -> {
                    assertTrue(first.stream().allMatch(peer -> peer.muted));
                    assertFalse(third.stream().anyMatch(peer -> peer.muted));
                    third.getFirst().states.accept("mediaunavailable");
                    return null;
                });
                awaitFx(() -> third.stream().allMatch(peer -> peer.closed)
                        && first.stream().filter(peer -> !peer.closed).count() == 1);
                fx(() -> {
                    second.stream().filter(peer -> !peer.closed).findFirst().orElseThrow().states.accept("failed");
                    return null;
                });
                awaitFx(() -> second.stream().allMatch(peer -> peer.closed) && first.stream().allMatch(peer -> peer.closed));
                fx(() -> {
                    assertNotNull(a.getScene().lookup("#localScreenImage"));
                    var sharing = (Button) a.getScene().lookup("#channelShareScreen");
                    assertEquals("Parar compartilhamento", sharing.getText());
                    sharing.fire();
                    assertFalse(a.getScene().lookup("#channelShareStatus").isVisible());
                    assertEquals("", ((Label) a.getScene().lookup("#channelShareStatus")).getText());
                    assertNull(a.getScene().lookup("#localScreenImage"));
                    ((Button) a.getScene().lookup("#channelCallAction")).fire();
                    assertEquals("Chamada de voz do canal", ((Label) a.getScene().lookup("#channelCallStatus")).getText());
                    assertTrue(a.getScene().getRoot().lookupAll(".call-tile").isEmpty());
                    return null;
                });
            } finally {
                fx(() -> { appA.stop(); appB.stop(); appC.stop(); a.close(); b.close(); c.close(); return null; });
            }
        }
    }

    @Test void screenControlsRequireConfirmationAndDisplayFramesUntilPeerStops() throws Exception {
        class Media implements VoiceEngine {
            Consumer<String> states;
            Consumer<Frame> viewer;
            Screen shared;
            boolean stopped;
            boolean sharingAudio;
            boolean listeningToScreen;
            boolean microphoneMuted;
            @Override public void start(VoiceConfig config, Consumer<String> signals, Consumer<String> states) {
                this.states = states;
                states.accept("connected");
            }
            @Override public CompletableFuture<List<Screen>> screens() {
                return CompletableFuture.completedFuture(List.of(new Screen(7, "Monitor 1"), new Screen(9, "Monitor 2")));
            }
            @Override public boolean supportsScreenAudio() { return true; }
            @Override public void startScreen(Screen screen, boolean includeAudio) {
                shared = screen;
                sharingAudio = includeAudio;
                states.accept("screenstarted");
            }
            @Override public void stopScreen() { stopped = true; states.accept("screenstopped"); }
            @Override public void onScreenFrame(Consumer<Frame> next) { viewer = next; }
            @Override public void listenToScreenAudio(boolean listen) { listeningToScreen = listen; }
            @Override public void signal(String signal) {}
            @Override public void setMuted(boolean muted) { microphoneMuted = muted; }
            @Override public void close() {}
        }
        var media = new Media();
        var panel = fx(VoicePanel::new);
        var commands = new ArrayList<Event>();
        var voice = new VoiceController(commands::add, () -> media, Platform::runLater, panel::render);
        var window = fx(() -> {
            panel.bind(voice);
            var stage = new Stage();
            var scene = new javafx.scene.Scene(panel, 620, 160);
            scene.getStylesheets().add(getClass().getResource("/chat.css").toExternalForm());
            stage.setScene(scene);
            stage.show();
            voice.connection(true, false);
            voice.participant("Alice", "Beto");
            voice.receive(new Event("voice", "ready", null, null, null, null, null, null));
            panel.setVoiceChannel(true);
            assertFalse(panel.isVisible());
            voice.invite();
            assertTrue(panel.isVisible());
            voice.receive(new Event("callready", commands.getLast().id(), "Beto",
                    new VoiceConfig(List.of(), true).encode(), null, null, List.of("screen-v1"), null));
            return stage;
        });
        try {
            fx(() -> { ((Button) panel.lookup("#screenShare")).fire(); return null; });
            fx(() -> {
                var dialog = screenPicker();
                var warning = (Label) dialog.lookup("#screenAudience");
                assertTrue(warning.isVisible() && warning.getText().contains("A outra pessoa poderá ver o monitor inteiro."));
                assertFalse(warning.getText().contains("quem entrar"));
                var audio = (CheckBox) dialog.lookup("#screenIncludeAudio");
                assertEquals("Incluir áudio do computador", audio.getText());
                assertFalse(audio.isSelected());
                audio.fire();
                ((Button) dialog.lookupButton(ButtonType.CANCEL)).fire();
                assertNull(media.shared);
                ((Button) panel.lookup("#screenShare")).fire();
                return null;
            });
            fx(() -> {
                var dialog = screenPicker();
                var audio = (CheckBox) dialog.lookup("#screenIncludeAudio");
                assertFalse(audio.isSelected());
                audio.fire();
                ((ComboBox<?>) dialog.lookup(".combo-box")).getSelectionModel().select(1);
                ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                assertEquals(new VoiceEngine.Screen(9, "Monitor 2"), media.shared);
                assertTrue(media.sharingAudio);
                voice.receive(new Event("callerror", commands.getFirst().id(), "Beto",
                        "Aviso de voz", null, null, null, null));
                media.states.accept("screenaudiofailed");
                media.states.accept("remotescreenstarted");
                return null;
            });
            var stage = fx(() -> {
                assertEquals("Parar compartilhamento", ((Button) panel.lookup("#screenShare")).getText());
                var status = ((Label) panel.lookup("#voiceStatus")).getText();
                assertTrue(status.contains("A transmissão de tela continua sem o áudio do computador."));
                assertTrue(status.contains("Aviso de voz"));
                assertFalse(media.listeningToScreen);
                ((Button) panel.lookup("#screenWatch")).fire();
                assertNotNull(media.viewer);
                var frame = new byte[4 * 4];
                for (int i = 0; i < frame.length; i += 4) { frame[i + 2] = -1; frame[i + 3] = -1; }
                media.viewer.accept(new VoiceEngine.Frame(2, 2, frame));
                return javafx.stage.Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(w -> "Wave Cove · Tela de Beto".equals(w.getTitle())).findFirst().orElseThrow();
            });
            awaitFx(() -> {
                var image = ((javafx.scene.image.ImageView) stage.getScene().lookup("#screenImage")).getImage();
                return image != null && image.getPixelReader().getArgb(1, 1) == 0xffff0000;
            });
            fx(() -> {
                ((ToggleButton) stage.getScene().lookup("#screenOriginal")).fire();
                assertEquals(2, ((javafx.scene.image.ImageView) stage.getScene().lookup("#screenImage")).getFitWidth());
                var listen = (ToggleButton) stage.getScene().lookup("#screenListenAudio");
                assertFalse(listen.isSelected());
                assertFalse(media.listeningToScreen);
                listen.fire();
                assertTrue(media.listeningToScreen);
                listen.fire();
                assertFalse(media.listeningToScreen);
                assertFalse(media.microphoneMuted);
                listen.fire();
                stage.close();
                assertFalse(media.listeningToScreen);
                ((Button) panel.lookup("#screenWatch")).fire();
                assertFalse(media.listeningToScreen);
                var reopened = javafx.stage.Window.getWindows().stream().filter(Stage.class::isInstance)
                        .map(Stage.class::cast).filter(windowStage -> stage.getTitle().equals(windowStage.getTitle()))
                        .findFirst().orElseThrow();
                ((ToggleButton) reopened.getScene().lookup("#screenListenAudio")).fire();
                assertTrue(media.listeningToScreen);
                ((Button) panel.lookup("#screenShare")).fire();
                assertTrue(media.stopped);
                media.states.accept("remotescreenstopped");
                return null;
            });
            fx(() -> {
                assertFalse(stage.isShowing());
                assertNull(media.viewer);
                assertFalse(media.listeningToScreen);
                assertFalse(javafx.stage.Window.getWindows().stream().filter(Stage.class::isInstance)
                        .map(Stage.class::cast).anyMatch(windowStage -> stage.getTitle().equals(windowStage.getTitle())));
                assertFalse(panel.lookup("#screenWatch").isVisible());
                assertEquals("Compartilhar tela", ((Button) panel.lookup("#screenShare")).getText());
                var status = ((Label) panel.lookup("#voiceStatus")).getText();
                assertFalse(status.contains("áudio do computador"));
                assertTrue(status.contains("Aviso de voz"));
                ((Button) panel.lookup("#screenShare")).fire();
                return null;
            });
            fx(() -> {
                var dialog = screenPicker();
                assertFalse(((CheckBox) dialog.lookup("#screenIncludeAudio")).isSelected());
                ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                assertEquals(new VoiceEngine.Screen(7, "Monitor 1"), media.shared);
                assertFalse(media.sharingAudio);
                return null;
            });
        } finally { fx(() -> { voice.connection(false, false); window.close(); return null; }); }
    }

    @Test void invitedMemberCanOpenTheSharedChannelAfterLogin() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("convites"), 0).start()) {
            var alice = new ChatApp("ws://localhost:" + host.port());
            var guest = new ChatApp("ws://localhost:" + host.port());
            Stage sender = loginForVoice(alice, "Marina");
            Stage receiver = loginForVoice(guest, "Convidada");
            try {
                sharedGroup(sender, "Convidada");
                fx(() -> { ((Button) receiver.getScene().lookup("#signOut")).fire(); return null; });
                fx(() -> {
                    assertTrue(((ListView<?>) sender.getScene().lookup("#groupMembers")).getItems().contains("Convidada"));
                    assertFalse(((Label) sender.getScene().lookup("#conversationInfo")).getText().contains("online"));
                    ((TextField) sender.getScene().lookup("#channelName")).setText("amigos");
                    ((Button) sender.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> "#amigos".equals(((Label) sender.getScene().lookup("#channelHeading")).getText())
                        && !sender.getScene().lookup("#copyInvite").isDisabled());
                fx(() -> {
                    ((Button) sender.getScene().lookup("#copyInvite")).fire();
                    var invite = javafx.scene.input.Clipboard.getSystemClipboard().getString();
                    assertTrue(invite.contains("Tripulação"));
                    assertTrue(invite.contains("#amigos"));
                    fillAccount(receiver, "Convidada", PASSWORD, false);
                    return null;
                });
                awaitFx(() -> receiver.getScene().lookup("#composer") instanceof TextArea field && !field.isDisabled());
                enterSharedGroup(receiver);
                fx(() -> {
                    ((ListView<String>) receiver.getScene().lookup("#channels")).getSelectionModel()
                            .select(channelId(receiver, "amigos"));
                    return null;
                });
                awaitFx(() -> receiver.getScene().lookup("#channelHeading") instanceof Label channel
                        && "#amigos".equals(channel.getText())
                        && ((ListView<?>) receiver.getScene().lookup("#groupMembers")).getItems().contains("Marina"));
            } finally { fx(() -> { guest.stop(); alice.stop(); receiver.close(); sender.close(); return null; }); }
        }
    }

    private static DialogPane screenPicker() {
        return javafx.stage.Window.getWindows().stream().map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(dialog -> "screenPicker".equals(dialog.getId())).findFirst().orElseThrow();
    }

    @Test void loginAndRegistrationKeepAnonymousRoomVisibleAtMinimumWindowSize() throws Exception {
        var app = new ChatApp();
        var stage = fx(() -> {
            var window = new Stage();
            app.start(window);
            window.setWidth(900);
            window.setHeight(720);
            return window;
        });
        try {
            fx(() -> {
                var scene = stage.getScene();
                for (String tab : List.of("#loginTab", "#registerTab")) {
                    ((ToggleButton) scene.lookup(tab)).fire();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    assertNull(scene.lookup("#serverOptions"));
                    assertNull(scene.lookup("#pasteInvite"));
                    var anonymous = (Button) scene.lookup("#openSecretRoom");
                    assertTrue(anonymous.isVisible());
                    var bounds = anonymous.localToScene(anonymous.getBoundsInLocal());
                    assertTrue(bounds.getMinY() >= 0 && bounds.getMaxY() <= scene.getHeight());
                    ((Button) scene.lookup("#join")).fire();
                    assertFalse(((Label) scene.lookup("#authError")).getText().isBlank());
                }
                snapshot(stage, "cadastro-minimo");
                return null;
            });
        } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
    }
    @Test void loginComposeAndReceiveThroughRealControls() throws Exception {
        var events = new CopyOnWriteArrayList<Event>();
        String greeting = "Olá, pessoal!\nQuem vai ao cais hoje?";
        try (var server = ChatServer.localAccounts(temporary.resolve("accounts.db"), 0).start(); var peer = new ChatConnection(events::add, state -> {});
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + server.port();
            var peerSession = accounts.authenticate(address, "Pessoa", PASSWORD, true).get(10, TimeUnit.SECONDS);
            saveExamplePhoto(server.port(), peerSession.token());
            peer.connect(address, peerSession.username(), peerSession.token());
            var app = new ChatApp(address);
            Stage stage = fx(() -> { var window = new Stage(); app.start(window); return window; });
            try {
                fx(() -> {
                    var scene = stage.getScene();
                    var background = (PixelBackdrop) scene.lookup("#pixelBackdrop");
                    assertEquals(PixelBackdrop.View.LOGIN, background.view());
                    assertNull(scene.lookup("#authMotion"));
                    assertEquals(WindowsTitleBar.animationsEnabled(), background.isRunning());
                    var card = (javafx.scene.layout.Region) scene.lookup(".card");
                    var gradient = assertInstanceOf(javafx.scene.paint.LinearGradient.class,
                            card.getBackground().getFills().getFirst().getFill());
                    assertTrue(gradient.getStops().stream().allMatch(stop -> stop.getColor().getOpacity() < 1));
                    snapshot(stage, "login");
                    ((ToggleButton) scene.lookup("#registerTab")).fire();
                    assertEquals(PixelBackdrop.View.REGISTER, background.view());
                    assertEquals(WindowsTitleBar.animationsEnabled(), background.isRunning());
                    snapshot(stage, "registration");
                    fillAccount(stage, "TesteUI", PASSWORD, true); return null;
                });
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!fx(() -> stage.getScene().lookup("#composer") instanceof TextArea c && !c.isDisabled()) && System.nanoTime() < end) Thread.sleep(50);
                String geral = sharedGroup(stage, "Pessoa");
                peer.joinChannel(geral);
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "joined".equals(e.type()) && geral.equals(e.channel())));
                fx(() -> {
                    var send = (Button) stage.getScene().lookup("#send");
                    assertNotNull(send); assertTrue(send.isDisabled());
                    var editor = (TextArea) stage.getScene().lookup("#composer");
                    editor.setText(greeting.replace("\n", ""));
                    editor.positionCaret("Olá, pessoal!".length());
                    pressEnter(editor, true);
                    assertEquals(greeting, editor.getText());
                    assertEquals("Olá, pessoal!\n".length(), editor.getCaretPosition());
                    assertFalse(send.isDisabled());
                    pressEnter(editor, false);
                    assertEquals("", editor.getText());
                    return null;
                });
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "message".equals(e.type()) && greeting.equals(e.text())));
                peer.send("Resposta recebida!");
                boolean received = false;
                while (!received && System.nanoTime() < end) {
                    received = fx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains("Resposta recebida!"));
                    Thread.sleep(30);
                }
                assertTrue(received);
                String toWithdraw = peer.send("Mensagem de retirada no outro canal");
                awaitFx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString()
                        .contains("Mensagem de retirada no outro canal"));
                fx(() -> {
                    ((TextArea) stage.getScene().lookup("#composer")).setText("Rascunho no geral");
                    ((TextField) stage.getScene().lookup("#channelName")).setText("porto");
                    ((Button) stage.getScene().lookup("#createChannel")).fire(); return null;
                });
                long channelEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!fx(() -> "#porto".equals(((Label) stage.getScene().lookup("#channelHeading")).getText())) && System.nanoTime() < channelEnd) Thread.sleep(30);
                fx(() -> {
                    assertEquals("#porto", ((Label) stage.getScene().lookup("#channelHeading")).getText());
                    assertFalse(((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains("Resposta recebida!"), "Trocar canal limpa histórico anterior");
                    return null;
                });
                String porto = fx(() -> channelId(stage, "porto"));
                String ref = events.stream().filter(e -> toWithdraw.equals(e.id()) && "message".equals(e.type()))
                        .map(Event::session).findFirst().orElseThrow();
                peer.deleteMessage(ref, geral);
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> ref.equals(e.id()) && "deleted".equals(e.type())));
                peer.joinChannel(porto);
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "joined".equals(e.type()) && porto.equals(e.channel())));
                peer.send("Bem-vindo a bordo. Vamos conversar? ⛵");
                boolean channelReceived = false;
                while (!channelReceived && System.nanoTime() < channelEnd) {
                    channelReceived = fx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains("Bem-vindo a bordo")); Thread.sleep(30);
                }
                assertTrue(channelReceived);
                fx(() -> { ((ListView<String>) stage.getScene().lookup("#channels")).getSelectionModel().select(geral); return null; });
                awaitFx(() -> "#geral".equals(((Label) stage.getScene().lookup("#channelHeading")).getText()));
                awaitFx(() -> !((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString()
                        .contains("Mensagem de retirada no outro canal"));
                fx(() -> {
                    assertEquals("Rascunho no geral", ((TextArea) stage.getScene().lookup("#composer")).getText());
                    assertTrue(((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains("Resposta recebida!"));
                    ((ListView<String>) stage.getScene().lookup("#channels")).getSelectionModel().select(porto); return null;
                });
                awaitFx(() -> "#porto".equals(((Label) stage.getScene().lookup("#channelHeading")).getText()));
                assertEquals(List.of(greeting), events.stream().filter(e -> "message".equals(e.type())
                        && "TesteUI".equals(e.name()) && geral.equals(e.channel())).map(Event::text).toList());
                fx(() -> {
                    var editor = (TextArea) stage.getScene().lookup("#composer");
                    editor.setText("Tudo certo por aqui. Mar tranquilo! 🌊");
                    editor.end();
                    editor.requestFocus();
                    snapshot(stage, "envio-no-canal");
                    ((Button) stage.getScene().lookup("#send")).fire();
                    return null;
                });
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "message".equals(e.type()) && "Tudo certo por aqui. Mar tranquilo! 🌊".equals(e.text())));
                String reply = "Ótimo! A gente se encontra perto do farol.";
                peer.send(reply);
                awaitFx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().stream()
                        .anyMatch(item -> item instanceof ChatApp.Line line && reply.equals(line.text())));
                awaitFx(() -> showsAvatar(stage, "#messages", "Pessoa", true)
                        && showsAvatar(stage, "#messages", "TesteUI", false));
                fx(() -> { snapshot(stage, "conversation"); stage.setWidth(900); stage.setHeight(720); return null; });
                fx(() -> { snapshot(stage, "conversation-small");
                    var button = (Button) stage.getScene().lookup("#send");
                    assertTrue(button.getWidth() >= button.prefWidth(-1) - 1, "Enviar deve caber inteiro na largura mínima"); return null; });
                Event removable = events.stream().filter(e -> "message".equals(e.type())
                        && "Tudo certo por aqui. Mar tranquilo! 🌊".equals(e.text())).findFirst().orElseThrow();
                chooseDelete(stage, "Cancelar");
                assertTrue(fx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains(removable.text())));
                chooseDelete(stage, "Apagar");
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "deleted".equals(e.type()) && removable.session().equals(e.id())));
                awaitFx(() -> !((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString().contains(removable.text()));
                // Feed deterministic server events to exercise the real virtualized list and recovery controls.
                fx(() -> {
                    var handler = ChatApp.class.getDeclaredMethod("onEvent", Event.class); handler.setAccessible(true);
                    for (int i = 0; i < 40; i++) handler.invoke(app, new Event("message", "scroll-" + i, "Pessoa", "Mensagem de leitura " + i, null, null, null, null, porto));
                    return null;
                });
                fx(() -> {
                    var list = (ListView<?>) stage.getScene().lookup("#messages"); list.applyCss(); list.layout();
                    var bar = list.lookupAll(".scroll-bar").stream().filter(n -> n instanceof ScrollBar b && b.getOrientation() == javafx.geometry.Orientation.VERTICAL).map(n -> (ScrollBar) n).findFirst().orElseThrow();
                    bar.setValue(bar.getMin()); return null;
                });
                fx(() -> {
                    var handler = ChatApp.class.getDeclaredMethod("onEvent", Event.class); handler.setAccessible(true);
                    handler.invoke(app, new Event("message", "scroll-new", "Pessoa", "Mensagem nova enquanto leio acima", null, null, null, null, porto));
                    assertTrue(stage.getScene().lookup("#newMessages").isVisible(), "Avisar sem arrastar a leitura");
                    ((Button) stage.getScene().lookup("#newMessages")).fire();
                    handler.invoke(app, new Event("pending", "recover-test", "TesteUI", "Texto recuperável", null, null, null, null, porto));
                    handler.invoke(app, new Event("error", "recover-test", null, "Não enviada", null, null, null, null, porto));
                    return null;
                });
                fx(() -> {
                    stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
                    ((TextArea) stage.getScene().lookup("#composer")).setText("Rascunho preservado");
                    var recover = stage.getScene().getRoot().lookupAll(".button").stream().filter(n -> n instanceof Button b && "Recuperar texto".equals(b.getText())).map(n -> (Button) n).findFirst().orElseThrow();
                    recover.fire();
                    assertEquals("Rascunho preservado", ((TextArea) stage.getScene().lookup("#composer")).getText());
                    assertEquals("Texto recuperável", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                    return null;
                });
                var backdrop = fx(() -> conversationBackdrop(stage, "#messages", PixelBackdrop.View.CHAT));
                assertNull(fx(() -> stage.getScene().lookup("#motionToggle")));
                boolean animate = WindowsTitleBar.animationsEnabled();
                assertEquals(animate, fx(backdrop::isRunning));
                if (animate) {
                    long before = fx(backdrop::frameCount);
                    awaitFx(() -> backdrop.frameCount() > before);
                }
                fx(() -> { stage.setIconified(true); return null; });
                assertFalse(fx(backdrop::isRunning), "Janela minimizada não deve renderizar frames");
                fx(() -> { stage.setIconified(false); return null; });
                assertEquals(animate, fx(backdrop::isRunning));
                fx(() -> {
                    stage.getScene().getRoot().lookupAll(".button").stream()
                        .filter(n -> n instanceof Button b && b.getText().equals("Sair da conta"))
                        .map(n -> (Button) n).findFirst().orElseThrow().fire();
                    assertEquals(PixelBackdrop.View.LOGIN, backdrop.view());
                    assertEquals(animate, backdrop.isRunning(), "Sair restaura a paisagem de abertura");
                    app.stop(); backdrop.setActive(true);
                    assertFalse(backdrop.isRunning(), "Timer fechado não deve reiniciar"); return null;
                });
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    private static MenuItem messageAction(Stage stage, String selector, String action) {
        stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
        ((Button) stage.getScene().lookup(selector)).fire();
        var menu = javafx.stage.Window.getWindows().stream()
                .filter(w -> w instanceof ContextMenu c && c.getOwnerWindow() == stage)
                .map(w -> (ContextMenu) w).findFirst().orElseThrow();
        var item = menu.getItems().stream().filter(entry -> action.equals(entry.getText())).findFirst().orElseThrow();
        menu.hide();
        return item;
    }

    @Test void findsReceivedMessagesByTextAndAuthorWithinTheCurrentChannel() throws Exception {
        var received = new CopyOnWriteArrayList<Event>();
        try (var host = ChatServer.localAccounts(temporary.resolve("search.db"), 0).start();
             var peer = new ChatConnection(received::add, state -> {});
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + host.port();
            var account = accounts.authenticate(address, "Veleiro", PASSWORD, true).get(10, TimeUnit.SECONDS);
            peer.connect(address, account.username(), account.token());
            ChatConnectionTest.await(() -> received.stream().anyMatch(event -> "welcome".equals(event.type())));
            var app = new ChatApp("ws://localhost:" + host.port());
            var stage = fx(() -> {
                var window = new Stage();
                app.start(window);
                window.setWidth(900);
                fillAccount(window, "Coral", PASSWORD, true);
                return window;
            });
            try {
                awaitFx(() -> stage.getScene().lookup("#composer") instanceof TextArea composer && !composer.isDisabled());
                String shared = sharedGroup(stage, "Veleiro");
                peer.joinChannel(shared);
                ChatConnectionTest.await(() -> received.stream().anyMatch(e -> "joined".equals(e.type()) && shared.equals(e.channel())));
                String first = peer.send("Conversa na praia");
                peer.send("Foto da PRAIA amanhã");
                var scene = stage.getScene();
                awaitFx(() -> ((ListView<?>) scene.lookup("#messages")).getItems().toString().contains("Foto da PRAIA amanhã"));
                fx(() -> {
                    var composer = (TextArea) scene.lookup("#composer");
                    composer.setText("Meu rascunho");
                    composer.requestFocus();
                    fireKey(composer, javafx.scene.input.KeyCode.F, true);
                    var search = (ChannelSearch) scene.lookup("#channelSearch");
                    assertTrue(search.isVisible());
                    var query = (TextField) scene.lookup("#searchQuery");
                    var count = (Label) scene.lookup("#searchCount");
                    query.setText("praia");
                    assertEquals("2 de 2", count.getText());
                    assertEquals("Foto da PRAIA amanhã", search.currentMatch().get().text());
                    snapshot(stage, "busca-no-canal");
                    ((Button) scene.lookup("#previousMatch")).fire();
                    assertEquals(first, search.currentMatch().get().id());
                    assertEquals("1 de 2", count.getText());
                    ((Button) scene.lookup("#nextMatch")).fire();
                    assertEquals("2 de 2", count.getText());
                    query.setText("@veleiRo");
                    assertEquals("2 de 2", count.getText());
                    query.setText("termo ausente");
                    assertEquals("Nenhum resultado", count.getText());
                    assertTrue(scene.lookup("#nextMatch").isDisabled());
                    fireKey(query, javafx.scene.input.KeyCode.ESCAPE, false);
                    assertFalse(search.isVisible());
                    assertEquals("Meu rascunho", composer.getText());
                    ((Button) scene.lookup("#findMessages")).fire();
                    query.setText("praia");
                    return null;
                });
                var reference = received.stream().filter(e -> first.equals(e.id()) && "message".equals(e.type()))
                        .map(Event::session).findFirst().orElseThrow();
                peer.deleteMessage(reference, shared);
                awaitFx(() -> "1 de 1".equals(((Label) scene.lookup("#searchCount")).getText()));
                fx(() -> {
                    ((TextField) scene.lookup("#channelName")).setText("ilha");
                    ((Button) scene.lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> "#ilha".equals(((Label) scene.lookup("#channelHeading")).getText()));
                fx(() -> {
                    assertFalse(scene.lookup("#channelSearch").isVisible());
                    ((Button) scene.lookup("#findMessages")).fire();
                    var query = (TextField) scene.lookup("#searchQuery");
                    assertTrue(query.getText().isEmpty());
                    query.setText("praia");
                    assertEquals("Nenhum resultado", ((Label) scene.lookup("#searchCount")).getText());
                    return null;
                });
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    private static void fireKey(javafx.scene.Node target, javafx.scene.input.KeyCode key, boolean control) {
        target.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", key,
                false, control, false, false));
    }

    private static void pressEnter(TextArea editor, boolean shift) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, shift, false, false, false));
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, "\r", "", KeyCode.UNDEFINED, shift, false, false, false));
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_RELEASED, "", "", KeyCode.ENTER, shift, false, false, false));
    }

    private static void chooseDelete(Stage stage, String decision) throws Exception {
        fx(() -> {
            var erase = messageAction(stage, ".own .message-actions", "Apagar mensagem…");
            Platform.runLater(erase::fire);
            return null;
        });
        fx(() -> {
            var dialog = javafx.stage.Window.getWindows().stream()
                    .filter(w -> w instanceof Stage modal && modal.getOwner() == stage)
                    .map(w -> (DialogPane) w.getScene().getRoot()).findFirst().orElseThrow();
            var selected = dialog.getButtonTypes().stream().filter(type -> decision.equals(type.getText())).findFirst().orElseThrow();
            ((Button) dialog.lookupButton(selected)).fire();
            return null;
        });
    }

    @Test void replyPreservesDraftAndChannelAndSendsReadableQuoteToPeer() throws Exception {
        var events = new CopyOnWriteArrayList<Event>();
        try (var host = ChatServer.localAccounts(temporary.resolve("accounts.db"), 0).start();
             var peer = new ChatConnection(events::add, state -> {});
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + host.port();
            var session = accounts.authenticate(address, "Marina", PASSWORD, true).get(10, TimeUnit.SECONDS);
            peer.connect(address, session.username(), session.token());
            var app = new ChatApp("ws://localhost:" + host.port());
            var stage = loginForVoice(app, "Teo");
            try {
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "welcome".equals(e.type())));
                String shared = sharedGroup(stage, "Marina");
                peer.joinChannel(shared);
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "joined".equals(e.type()) && shared.equals(e.channel())));
                String text = "O encontro na praia está marcado para as oito? 🌊\n"
                        + "Eu passo primeiro na padaria para buscar café e depois encontro vocês no calçadão.";
                String excerpt = "O encontro na praia está marcado para as oito? 🌊 Eu passo primeiro na padaria para buscar café e de…";
                String prefix = "> @Marina · " + excerpt + "\n\n";
                String body = "Vou chegar às oito.";
                peer.send(text);
                awaitFx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().stream()
                        .anyMatch(item -> item instanceof ChatApp.Line line && text.equals(line.text())));
                fx(() -> {
                    var field = (TextArea) stage.getScene().lookup("#composer");
                    messageAction(stage, ".message-actions", "Responder").fire();
                    assertSame(field, stage.getScene().getFocusOwner());
                    assertTrue(stage.getScene().lookup("#send").isDisabled(), "Só a citação não deve ser enviada");
                    field.setText(body);
                    ((Button) stage.getScene().lookup("#cancelReply")).fire();
                    assertEquals(body, field.getText());
                    assertFalse(stage.getScene().lookup("#replyPreview").isManaged());
                    messageAction(stage, ".message-actions", "Responder").fire();
                    assertEquals(body, field.getText());
                    field.setText("a".repeat(2000 - prefix.codePointCount(0, prefix.length())));
                    assertEquals("2000 / 2000", ((Label) stage.getScene().lookup("#messageCounter")).getText());
                    assertFalse(stage.getScene().lookup("#send").isDisabled());
                    field.appendText("b");
                    assertTrue(stage.getScene().lookup("#send").isDisabled());
                    field.setText(body);
                    ((TextField) stage.getScene().lookup("#channelName")).setText("porto");
                    ((Button) stage.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> "#porto".equals(((Label) stage.getScene().lookup("#channelHeading")).getText())
                        && !stage.getScene().lookup("#channels").isDisabled());
                fx(() -> {
                    assertFalse(stage.getScene().lookup("#replyPreview").isManaged());
                    assertEquals("", ((TextArea) stage.getScene().lookup("#composer")).getText());
                    ((ListView<String>) stage.getScene().lookup("#channels")).getSelectionModel().select(shared);
                    return null;
                });
                awaitFx(() -> "#geral".equals(((Label) stage.getScene().lookup("#channelHeading")).getText())
                        && !stage.getScene().lookup("#send").isDisabled());
                fx(() -> {
                    var field = (TextArea) stage.getScene().lookup("#composer");
                    assertEquals(body, field.getText());
                    assertTrue(stage.getScene().lookup("#replyPreview").isManaged());
                    snapshot(stage, "resposta-no-canal");
                    ((Button) stage.getScene().lookup("#send")).fire();
                    assertEquals("", field.getText());
                    assertFalse(stage.getScene().lookup("#replyPreview").isManaged());
                    return null;
                });
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "message".equals(e.type())
                        && "Teo".equals(e.name()) && (prefix + body).equals(e.text())));
                awaitFx(() -> stage.getScene().lookup(".own .message-actions") != null);
                fx(() -> {
                    assertEquals("@Marina", ((Label) stage.getScene().lookup(".own .quoted-author")).getText());
                    assertEquals(excerpt, ((Label) stage.getScene().lookup(".own .quoted-excerpt")).getText());
                    assertEquals(body, ((Label) stage.getScene().lookup(".own .message-text")).getText());
                    snapshot(stage, "citacao-na-conversa");
                    messageAction(stage, ".own .message-actions", "Copiar mensagem").fire();
                    assertEquals(prefix + body, javafx.scene.input.Clipboard.getSystemClipboard().getString());
                    messageAction(stage, ".own .message-actions", "Responder").fire();
                    ((TextArea) stage.getScene().lookup("#composer")).setText("Encontro vocês lá!");
                    ((Button) stage.getScene().lookup("#send")).fire();
                    return null;
                });
                ChatConnectionTest.await(() -> events.stream().anyMatch(e -> "message".equals(e.type())
                        && ("> @Teo · " + body + "\n\nEncontro vocês lá!").equals(e.text())));
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    @Test void ordinaryTextWithAQuoteOrAParagraphBreakStaysLiteral() {
        assertNull(ChatApp.parseReply("> Uma citação comum\n\nMeu texto"));
        assertNull(ChatApp.parseReply("> @Marina · exemplo\nsem linha em branco"));
        assertNull(ChatApp.parseReply("Nota\n> @Marina · exemplo\n\nOutro parágrafo"));
        assertNull(ChatApp.parseReply("> @Marina · " + "🌊".repeat(101) + "\n\nResposta"));
        assertNull(ChatApp.parseReply("> @Marina · exemplo\n\n  "));
    }

    private static void awaitFx(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        do {
            if (fx(condition)) return;
            Thread.sleep(30);
        } while (System.nanoTime() < deadline);
        assertTrue(fx(condition));
    }

    @Test void logoutClearsTheLocalAccountImmediatelyAndWarnsWhenOffline() throws Exception {
        ChatApp app;
        Stage stage;
        try (var host = ChatServer.localAccounts(temporary.resolve("logout.db"), 0).start()) {
            app = new ChatApp("ws://localhost:" + host.port());
            stage = loginForVoice(app, "TesteSaida");
        }
        try {
            fx(() -> {
                var scene = stage.getScene();
                ((Button) scene.lookup("#signOut")).fire();
                assertNull(scene.lookup("#composer"));
                assertFalse(scene.lookup("#join").isDisabled());
                assertTrue(((TextField) scene.lookup("#username")).getText().isEmpty());
                assertTrue(((PasswordField) scene.lookup("#password")).getText().isEmpty());
                return null;
            });
            awaitFx(() -> ((Label) stage.getScene().lookup("#authError")).getText()
                    .contains("O servidor não confirmou o encerramento da sessão."));
        } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
    }

    @Test void explicitLoginAfterFatalErrorDoesNotRestorePreviousChannelDraftOrHistory() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("accounts.db"), 0).start()) {
            var app = new ChatApp("ws://localhost:" + host.port());
            Stage stage = fx(() -> { var window = new Stage(); app.start(window); return window; });
            try {
                fx(() -> {
                    fillAccount(stage, "SessaoAntiga", PASSWORD, true);
                    return null;
                });
                awaitFx(() -> stage.getScene().lookup("#composer") instanceof TextArea composer && !composer.isDisabled());
                fx(() -> {
                    ((TextField) stage.getScene().lookup("#channelName")).setText("porto");
                    ((Button) stage.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> "#porto".equals(((Label) stage.getScene().lookup("#channelHeading")).getText())
                        && !((TextArea) stage.getScene().lookup("#composer")).isDisabled());
                fx(() -> {
                    ((TextArea) stage.getScene().lookup("#composer")).setText("Mensagem apenas da sessão antiga");
                    ((Button) stage.getScene().lookup("#send")).fire();
                    return null;
                });
                awaitFx(() -> ((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString()
                        .contains("Confirmada pelo servidor"));
                fx(() -> {
                    ((TextArea) stage.getScene().lookup("#composer")).setText("Rascunho privado da sessão antiga");
                    var handler = ChatApp.class.getDeclaredMethod("onEvent", Event.class);
                    handler.setAccessible(true);
                    handler.invoke(app, new Event("error", "rate", null, "Sessão encerrada pelo servidor", null, null, null, null, "porto"));
                    stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
                    fillAccount(stage, "SessaoNova", PASSWORD, true);
                    return null;
                });
                awaitFx(() -> stage.getScene().lookup("#composer") instanceof TextArea composer && !composer.isDisabled()
                        && "#geral".equals(((Label) stage.getScene().lookup("#channelHeading")).getText()));
                fx(() -> {
                    assertEquals(1, groupSelector(stage).getSelectionModel().getSelectedItem().channels().size());
                    ((TextField) stage.getScene().lookup("#channelName")).setText("porto");
                    ((Button) stage.getScene().lookup("#createChannel")).fire();
                    return null;
                });
                awaitFx(() -> "#porto".equals(((Label) stage.getScene().lookup("#channelHeading")).getText())
                        && !((TextArea) stage.getScene().lookup("#composer")).isDisabled());
                fx(() -> {
                    assertEquals("", ((TextArea) stage.getScene().lookup("#composer")).getText(),
                            "Uma nova entrada explícita não deve restaurar rascunhos da sessão encerrada");
                    assertFalse(((ListView<?>) stage.getScene().lookup("#messages")).getItems().toString()
                            .contains("Mensagem apenas da sessão antiga"), "O histórico anterior não deve reaparecer");
                    return null;
                });
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    @Test void returningAccountCanRetryWrongPasswordAndShareGroupInvite() throws Exception {
        try (var host = ChatServer.localAccounts(temporary.resolve("accounts.db"), 0).start();
             var accounts = new AccountAccess()) {
            String address = "ws://localhost:" + host.port();
            var first = accounts.authenticate(address, "Marinheiro", PASSWORD, true).get(10, TimeUnit.SECONDS);
            accounts.logout(address, first.token());
            var app = new ChatApp("ws://localhost:" + host.port());
            Stage stage = fx(() -> { var w = new Stage(); app.start(w); return w; });
            try {
                fx(() -> { fillAccount(stage, "marinheiro", "senha-incorreta", false); return null; });
                awaitFx(() -> stage.getScene().lookup("#join") instanceof Button b && !b.isDisabled());
                fx(() -> {
                    assertFalse(((Label) stage.getScene().lookup("#authError")).getText().isBlank());
                    assertTrue(((PasswordField) stage.getScene().lookup("#password")).getText().isEmpty());
                    fillAccount(stage, "marinheiro", PASSWORD, false);
                    return null;
                });
                awaitFx(() -> stage.getScene().lookup("#composer") instanceof TextArea composer && !composer.isDisabled());
                assertTrue(fx(() -> stage.getScene().lookup("#copyInvite").isDisabled()));
                sharedGroup(stage);
                fx(() -> {
                    ((Button) stage.getScene().lookup("#copyInvite")).fire();
                    String invite = javafx.scene.input.Clipboard.getSystemClipboard().getString();
                    assertFalse(invite.contains(PASSWORD)); assertFalse(invite.contains(first.token()));
                    assertEquals("@Marinheiro", ((Label) stage.getScene().lookup("#accountIdentity")).getText()); assertTrue(invite.contains("Tripulação"));
                    TextArea composer = (TextArea) stage.getScene().lookup("#composer");
                    assertTrue(((Button) stage.getScene().lookup("#send")).isDisabled());
                    composer.setText("🌊".repeat(2000));
                    assertFalse(((Button) stage.getScene().lookup("#send")).isDisabled());
                    composer.appendText("a"); assertTrue(((Button) stage.getScene().lookup("#send")).isDisabled());
                    return null;
                });
            } finally { fx(() -> { app.stop(); stage.close(); return null; }); }
        }
    }

    @Test void cancellingPendingSignupRevokesSessionThatArrivesLater() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var revoked = new CountDownLatch(1);
        String token = "session-returned-after-cancel";
        var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost", 0), 0);
        http.createContext("/accounts/register", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) return; }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                byte[] result = ("{\"username\":\"Marina\",\"token\":\"" + token + "\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(201, result.length);
                exchange.getResponseBody().write(result);
            }
        });
        http.createContext("/accounts/logout", exchange -> {
            try (exchange) {
                if (("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) revoked.countDown();
                exchange.sendResponseHeaders(204, -1);
            }
        });
        http.start();
        var app = new ChatApp("ws://localhost:" + http.getAddress().getPort());
        Stage stage = fx(() -> { var window = new Stage(); app.start(window); return window; });
        try {
            fx(() -> { fillAccount(stage, "Marina", PASSWORD, true); return null; });
            assertTrue(received.await(10, TimeUnit.SECONDS));
            fx(() -> {
                ((Button) stage.getScene().lookup("#cancelAuth")).fire();
                assertFalse(stage.getScene().lookup("#join").isDisabled());
                assertTrue(((PasswordField) stage.getScene().lookup("#password")).getText().isEmpty());
                return null;
            });
            release.countDown();
            assertTrue(revoked.await(10, TimeUnit.SECONDS));
            assertNull(fx(() -> stage.getScene().lookup("#composer")));
        } finally {
            release.countDown();
            fx(() -> { app.stop(); stage.close(); return null; });
            http.stop(0);
        }
    }
}
