package br.com.batepapo.client;

import br.com.batepapo.protocol.Protocol;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import javafx.stage.Window;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** One cache per signed-in account. Only avatars attached to a scene refresh. */
final class ProfileAvatars implements AutoCloseable {
    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final long FRESH_NANOS = Duration.ofMinutes(1).toNanos();
    private static final long IDLE_NANOS = Duration.ofMinutes(3).toNanos();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI origin;
    private final String username;
    private final String token;
    private final Map<String, Entry> entries = new HashMap<>();
    private final Timeline refresh;
    private AvatarEditor editor;
    private boolean closed;

    record Photo(String name, String readPath, String writePath, boolean group) {
        static Photo profile(String name) {
            return new Photo(name, "/profiles/" + name.toLowerCase(Locale.ROOT) + "/avatar", "/profile/avatar", false);
        }

        static Photo group(DirectAccess.Group group) {
            String path = "/groups/" + Protocol.validateChannel(group.id()) + "/avatar";
            return new Photo(group.name(), path, path, true);
        }
    }

    private static final class Entry {
        final ObjectProperty<Image> image = new SimpleObjectProperty<>();
        long checked;
        long revision;
        int visible;
        String tag;
        CompletableFuture<Image> pending;
    }

    ProfileAvatars(String address, String username, String token) {
        var ws = Protocol.serverUri(address);
        try {
            origin = new URI(ws.getScheme().equals("wss") ? "https" : "http", null, ws.getHost(), ws.getPort(), "/", null, null);
        } catch (URISyntaxException ex) { throw new IllegalArgumentException("Endereço do servidor inválido.", ex); }
        this.username = username;
        this.token = token;
        refresh = new Timeline(new KeyFrame(javafx.util.Duration.seconds(15), e -> refreshVisible()));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
    }

    Node view(String name) {
        return view(name, 28);
    }

    Node view(String name, int size) {
        if (!DirectAccess.validUser(name)) return picture(name, size, new SimpleObjectProperty<>());
        return view(Photo.profile(name), size);
    }

    Node groupIcon(DirectAccess.Group group, int size) {
        var icon = view(Photo.group(group), size);
        icon.getStyleClass().add("group-icon");
        return icon;
    }

    private Node view(Photo target, int size) {
        var image = new SimpleObjectProperty<Image>();
        var avatar = picture(target.name(), size, image);
        String key = target.readPath();
        avatar.sceneProperty().addListener((o, oldScene, nextScene) -> {
            if (oldScene != null) {
                image.unbind();
                image.set(null);
                var old = entries.get(key);
                if (old != null) old.visible--;
            }
            if (!closed && nextScene != null) {
                var entry = entries.computeIfAbsent(key, unused -> new Entry());
                entry.visible++;
                image.bind(entry.image);
                load(key, entry, false);
            }
        });
        return avatar;
    }

    HBox messageRow(String author, Region bubble) {
        var avatar = view(author);
        boolean own = username.equalsIgnoreCase(author);
        var row = own ? new HBox(8, bubble, avatar) : new HBox(8, avatar, bubble);
        row.setAlignment(own ? Pos.BOTTOM_RIGHT : Pos.BOTTOM_LEFT);
        return row;
    }

    static StackPane picture(String name, int size, ObjectProperty<Image> image) {
        String initial = name == null || name.isBlank() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
        var letter = new Label(initial);
        letter.getStyleClass().add("profile-avatar-initial");
        letter.visibleProperty().bind(image.isNull());
        var photo = new ImageView();
        photo.getStyleClass().add("profile-avatar-photo");
        photo.setFitWidth(size);
        photo.setFitHeight(size);
        photo.setSmooth(true);
        photo.setClip(new Circle(size / 2.0, size / 2.0, size / 2.0));
        photo.imageProperty().bind(image);
        var avatar = new StackPane(letter, photo);
        avatar.getStyleClass().add("profile-avatar");
        avatar.setMinSize(size, size);
        avatar.setPrefSize(size, size);
        avatar.setMaxSize(size, size);
        avatar.setAccessibleRole(AccessibleRole.IMAGE_VIEW);
        avatar.setAccessibleText("Avatar de " + name);
        avatar.setMouseTransparent(true);
        return avatar;
    }

    private void refreshVisible() {
        long now = System.nanoTime();
        entries.entrySet().removeIf(pair -> pair.getValue().visible == 0 && pair.getValue().pending == null
                && now - pair.getValue().checked >= IDLE_NANOS);
        entries.forEach((name, entry) -> { if (entry.visible > 0) load(name, entry, false); });
    }

    private CompletableFuture<Image> load(String path, Entry entry, boolean force) {
        if (entry.pending != null) return entry.pending;
        if (!force && entry.checked != 0 && System.nanoTime() - entry.checked < FRESH_NANOS)
            return CompletableFuture.completedFuture(entry.image.get());
        var builder = request(path).GET();
        if (entry.tag != null) builder.header("If-None-Match", entry.tag);
        long revision = entry.revision;
        entry.pending = send(builder).handleAsync((result, failure) -> {
            if (closed || revision != entry.revision) return entry.image.get();
            entry.checked = System.nanoTime();
            entry.pending = null;
            if (failure != null) throw new CompletionException(failure);
            switch (result.statusCode()) {
                case 200 -> {
                    String type = result.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
                    if (!type.equalsIgnoreCase("image/png")) throw invalidPhoto();
                    entry.image.set(decode(result.body()));
                    entry.tag = result.headers().firstValue("ETag").filter(v -> v.length() <= 128).orElse(null);
                }
                case 204 -> { entry.image.set(null); entry.tag = null; }
                case 304 -> { if (entry.tag == null) throw invalidPhoto(); }
                default -> throw responseError(result.statusCode());
            }
            return entry.image.get();
        }, Platform::runLater);
        return entry.pending;
    }

    void showEditor(Window owner) { showEditor(Photo.profile(username), owner); }

    void showGroupEditor(DirectAccess.Group group, Window owner) {
        if (group != null && username.equalsIgnoreCase(group.owner())) showEditor(Photo.group(group), owner);
    }

    void refreshGroup(String id) {
        if (closed || id == null || !id.matches("[a-z0-9][a-z0-9-]{1,23}")) return;
        String path = "/groups/" + id + "/avatar";
        var entry = entries.get(path);
        if (entry == null) return;
        entry.revision++;
        entry.checked = 0;
        entry.pending = null;
        if (entry.visible > 0) load(path, entry, true);
    }

    private void showEditor(Photo photo, Window owner) {
        if (closed) return;
        if (editor != null && editor.showing()) { editor.focus(); return; }
        editor = new AvatarEditor(this, photo, owner);
        editor.show();
    }

    CompletableFuture<Image> currentPhoto(Photo photo) {
        String key = photo.readPath();
        return load(key, entries.computeIfAbsent(key, unused -> new Entry()), true);
    }

    CompletableFuture<Void> save(Photo photo, byte[] png) {
        var builder = request(photo.writePath());
        if (png == null) builder.DELETE();
        else builder.header("Content-Type", "image/png").PUT(HttpRequest.BodyPublishers.ofByteArray(png));
        return send(builder).thenAcceptAsync(response -> {
            if (closed) return;
            if (response.statusCode() != 204) throw responseError(response.statusCode());
            var entry = entries.computeIfAbsent(photo.readPath(), unused -> new Entry());
            entry.revision++;
            entry.pending = null;
            entry.tag = null;
            entry.checked = System.nanoTime();
            entry.image.set(png == null ? null : decode(png));
        }, Platform::runLater);
    }

    static Image decode(byte[] png) {
        if (png.length < 33 || png.length > AvatarPhoto.PNG_LIMIT) throw invalidPhoto();
        var header = ByteBuffer.wrap(png);
        if (header.getLong() != 0x89504e470d0a1a0aL || header.getInt() != 13 || header.getInt() != 0x49484452
                || header.getInt() != AvatarPhoto.SIZE || header.getInt() != AvatarPhoto.SIZE) throw invalidPhoto();
        var image = new Image(new ByteArrayInputStream(png));
        if (image.isError() || image.getWidth() != AvatarPhoto.SIZE || image.getHeight() != AvatarPhoto.SIZE) throw invalidPhoto();
        return image;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(origin.resolve(path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token).header("Accept", "image/png");
    }

    private CompletableFuture<HttpResponse<byte[]>> send(HttpRequest.Builder builder) {
        var pending = http.sendAsync(builder.build(), ignored -> new LimitedBody(AvatarPhoto.PNG_LIMIT));
        return pending.copy().orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).handle((response, failure) -> {
            if (failure == null) return response;
            pending.cancel(true);
            throw new IllegalStateException("Não foi possível acessar a foto. Confira sua conexão e tente novamente.", failure);
        });
    }

    private static IllegalStateException responseError(int status) {
        return new IllegalStateException(switch (status) {
            case 403 -> "Você não tem permissão para alterar essa imagem.";
            case 401 -> "Sua sessão expirou. Entre novamente na conta.";
            case 404, 405, 501 -> "A imagem está indisponível neste servidor.";
            case 400, 413, 415, 422 -> "O servidor recusou a foto. Escolha outra imagem JPG ou PNG.";
            case 429 -> "Muitas solicitações. Aguarde um momento e tente novamente.";
            default -> "Não foi possível acessar a imagem. Tente novamente.";
        });
    }

    private static IllegalStateException invalidPhoto() {
        return new IllegalStateException("A imagem recebida é inválida.");
    }

    @Override public void close() {
        closed = true;
        refresh.stop();
        if (editor != null) editor.close();
        http.shutdownNow();
        entries.values().forEach(entry -> entry.image.set(null));
        entries.clear();
    }
}
