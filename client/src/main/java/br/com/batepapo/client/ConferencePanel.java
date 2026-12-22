package br.com.batepapo.client;

import br.com.batepapo.protocol.Event;
import br.com.batepapo.protocol.VoiceConfig;
import javafx.application.Platform;
import javafx.animation.AnimationTimer;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Each pair owns its WebRTC session; source selection belongs to the channel call. */
final class ConferencePanel extends VBox {
    private static final class Peer {
        final String id, name;
        final VoiceEngine engine;
        final boolean screenCapable;
        boolean connected, receiving;

        Peer(Event event, VoiceEngine engine, boolean screenCapable) {
            id = event.id();
            name = event.name();
            this.engine = engine;
            this.screenCapable = screenCapable;
        }
    }

    private final Button action = new Button("Entrar na chamada");
    private final Button mute = new Button("Silenciar");
    private final Button share = new Button("Compartilhar tela");
    private final Label status = new Label();
    private final Label audience = new Label();
    private List<String> arrivals = List.of();
    private final FlowPane tiles = new FlowPane(8, 6);
    private List<String> displayedNames = List.of();
    private boolean compactTiles;
    private ProfileAvatars avatars;
    private String username;
    private final FlowPane viewers = new FlowPane(6, 6);
    private final Consumer<Event> send;
    private final Supplier<VoiceEngine> engines;
    private final Map<String, Peer> peers = new LinkedHashMap<>();
    private List<String> roster = List.of();
    private String channel, seat, notice;
    private VoiceConfig config;
    private boolean available, muted, choosing, includeAudio, voiceChannel;
    private ChoiceDialog<VoiceEngine.Screen> chooser;
    private final VBox preview = new VBox(5);
    private Peer watched;
    private VoiceEngine.ScreenPreview source;
    private final VBox localPreview = new VBox(4);
    private ScreenFrames localFrames;
    private AnimationTimer localPlayback;
    private AnimationTimer playback;
    private ScreenFrames frames;
    private ScreenImage image;
    private VoiceEngine.Screen screen;
    private long choiceVersion;

    ConferencePanel(Consumer<Event> send, Supplier<VoiceEngine> engines) {
        super(6);
        this.send = send;
        this.engines = engines;
        setId("channelCall");
        getStyleClass().addAll("voice-panel", "conference-dashboard");
        setAlignment(Pos.CENTER_LEFT);
        action.setId("channelCallAction");
        action.setOnAction(e -> { if (seat == null) join(); else disconnect(); });
        mute.setId("channelCallMute");
        mute.setOnAction(e -> {
            muted = !muted;
            try { peers.values().forEach(peer -> peer.engine.setMuted(muted)); }
            catch (RuntimeException | LinkageError failure) { fail("Não foi possível controlar o microfone."); }
            render();
        });
        share.setId("channelShareScreen");
        share.setOnAction(e -> { if (screen != null) stopSharing(); else chooseScreen(); });
        status.setId("channelCallStatus");
        status.setWrapText(true);
        audience.setId("channelShareStatus");
        audience.setWrapText(true);
        audience.managedProperty().bind(audience.visibleProperty());
        tiles.setId("callTiles");
        tiles.setAccessibleText("Pessoas nesta chamada");
        var actions = new FlowPane(7, 6, action, mute, share);
        actions.getStyleClass().add("conference-actions");
        preview.setVisible(false);
        localPreview.setVisible(false);
        getChildren().addAll(status, audience, actions, tiles, viewers, preview, localPreview);
        for (var node : List.of(this, mute, share, viewers, preview, localPreview, tiles)) node.managedProperty().bind(node.visibleProperty());
        render();
    }

    void setProfiles(ProfileAvatars avatars, String username) {
        this.avatars = avatars;
        this.username = username;
        tiles.getChildren().clear();
        displayedNames = List.of();
        renderTiles();
    }

    void voiceChannel(boolean voiceChannel) {
        this.voiceChannel = voiceChannel;
        renderTiles();
    }

    private void renderTiles() {
        var names = seat != null && config != null && avatars != null ? roster : List.<String>of();
        boolean compact = !voiceChannel || watched != null || screen != null;
        tiles.setVisible(!names.isEmpty());
        if (names.equals(displayedNames) && compactTiles == compact) return;
        displayedNames = names;
        compactTiles = compact;
        tiles.getChildren().clear();
        for (String name : names) {
            boolean self = name.equalsIgnoreCase(username);
            var label = new Label(self ? name + " · você" : name);
            label.getStyleClass().add("call-name");
            label.setAlignment(Pos.CENTER);
            label.setMaxWidth(compact ? 76 : 106);
            var tile = new VBox(compact ? 3 : 5, avatars.view(name, compact ? 32 : 54), label);
            tile.setId("callTile-" + name);
            tile.getStyleClass().add("call-tile");
            if (self) tile.getStyleClass().add("self");
            tile.setAlignment(Pos.CENTER);
            tile.setPrefWidth(compact ? 82 : 114);
            tile.setAccessibleText(self ? name + ", você" : name);
            Tooltip.install(tile, new Tooltip(tile.getAccessibleText()));
            tiles.getChildren().add(tile);
        }
    }

    void context(String channel, boolean available) {
        if (!Objects.equals(channel, this.channel) || !available && this.available) {
            disconnect();
            roster = List.of();
            notice = null;
        }
        this.channel = channel;
        this.available = available;
        render();
    }

    private void join() {
        if (!available || seat != null) return;
        seat = UUID.randomUUID().toString();
        notice = null;
        try { send.accept(event("confjoin", seat, VoiceConfig.SCREEN_CAPABILITY)); }
        catch (IllegalStateException ex) { reset(); notice = ex.getMessage(); }
        render();
    }

    void receive(Event event) {
        if (!Objects.equals(channel, event.channel())) return;
        if ("confroster".equals(event.type())) {
            if (seat == null) return;
            var next = event.users() == null ? List.<String>of() : List.copyOf(event.users());
            if ((screen != null || choosing) && !roster.equals(next)) {
                arrivals = next.stream().filter(name -> !name.equalsIgnoreCase(username) && !roster.contains(name)).toList();
            }
            roster = next;
        } else if (seat != null) {
            try {
                switch (event.type()) {
                    case "confready" -> {
                        if (seat.equals(event.id())) config = VoiceConfig.decode(event.text());
                    }
                    case "confpeer" -> {
                        if (config != null && event.id() != null && !peers.containsKey(event.id()) && peers.size() < 5)
                            startPeer(event);
                    }
                    case "confsignal" -> {
                        var peer = peers.get(event.id());
                        if (peer != null) peer.engine.signal(event.text());
                    }
                    case "confleft" -> removePeer(event.id());
                    case "conferror", "confended" -> {
                        if (seat.equals(event.id())) {
                            reset();
                            notice = event.text();
                        } else if (peers.containsKey(event.id())) {
                            fail(event.text());
                        }
                    }
                    default -> { return; }
                }
            } catch (RuntimeException | LinkageError ex) { fail("Não foi possível iniciar a mídia da chamada."); }
        }
        render();
    }

    private void startPeer(Event event) {
        if (!Set.of("offer", "answer", "offer-screen", "answer-screen").contains(Objects.toString(event.text(), ""))) return;
        boolean caller = event.text().startsWith("offer");
        var peer = new Peer(event, engines.get(), event.text().endsWith("-screen"));
        peers.put(peer.id, peer);
        peer.engine.enableScreenSharing(peer.screenCapable);
        peer.engine.start(new VoiceConfig(config.iceServers(), caller), signal -> Platform.runLater(() -> {
            if (peers.get(peer.id) != peer) return;
            try { send.accept(event("confsignal", peer.id, signal)); }
            catch (IllegalStateException ex) { fail("A conexão da chamada foi interrompida."); }
        }), state -> Platform.runLater(() -> engineState(peer, state)));
        if (muted) peer.engine.setMuted(true);
    }

    private void engineState(Peer peer, String state) {
        if (peers.get(peer.id) != peer) return;
        switch (state) {
            case "connected" -> {
                if (peer.connected) return;
                peer.connected = true;
                if (screen != null && peer.screenCapable) startSharing(peer);
            }
            case "failed", "mediaunavailable" -> fail("Não foi possível conectar o áudio.");
            case "disconnected" -> removePeer(peer.id);
            case "screenfailed" -> {
                if (screen != null) {
                    notice = "Não foi possível enviar a tela para " + peer.name + ".";
                }
            }
            case "screenaudiofailed" -> {
                if (screen != null && includeAudio) notice = "O áudio da tela está indisponível para " + peer.name + ".";
            }
            case "remotescreenstarted" -> peer.receiving = peer.screenCapable;
            case "remotescreenstopped" -> {
                peer.receiving = false;
                if (peer == watched) closeViewer();
            }
            default -> { return; }
        }
        render();
    }

    private void removePeer(String id) {
        var peer = peers.remove(id);
        if (peer == null) return;
        closePeer(peer);
    }

    private void closePeer(Peer peer) {
        if (peer == watched) closeViewer();
        peer.engine.close();
    }

    private void chooseScreen() {
        if (choosing || screen != null || seat == null) return;
        if (config == null) return;
        choosing = true;
        long attempt = ++choiceVersion;
        notice = null;
        render();
        try {
            var captureEngine = engines.get();
            source = captureEngine.createScreenPreview();
            boolean supportsAudio = captureEngine.supportsScreenAudio();
            source.screens().whenComplete((screens, error) -> Platform.runLater(() -> {
                if (attempt != choiceVersion) return;
                if (error != null || screens == null || screens.isEmpty()) {
                    stopSharing();
                    notice = "Nenhum monitor disponível.";
                    render();
                    return;
                }
                chooser = ScreenPicker.create(getScene().getWindow(), "Compartilhar tela na chamada do grupo",
                        "Todos na chamada, inclusive quem entrar depois, poderão ver o monitor inteiro.",
                        screens, supportsAudio, (selected, audio) -> {
                            if (attempt != choiceVersion) return;
                            chooser = null;
                            choosing = false;
                            if (selected != null && screens.contains(selected)) startPreview(selected, audio, attempt);
                            else stopSharing();
                            render();
                        });
                chooser.show();
            }));
        } catch (RuntimeException | LinkageError error) {
            stopSharing();
            notice = "Não foi possível listar os monitores.";
            render();
        }
    }

    private void startPreview(VoiceEngine.Screen selected, boolean audio, long attempt) {
        choosing = true;
        localFrames = new ScreenFrames();
        var frames = localFrames;
        try {
            source.start(selected, frames::offer, () -> Platform.runLater(() -> previewFailed(attempt)))
                    .whenComplete((ignored, error) -> Platform.runLater(() -> {
                        if (attempt != choiceVersion) return;
                        if (error != null) { previewFailed(attempt); return; }
                        screen = selected;
                        includeAudio = audio;
                        choosing = false;
                        var image = new ScreenImage("localScreenImage", "você");
                        image.fitWidthProperty().bind(widthProperty().subtract(32));
                        image.fitHeightProperty().bind(getScene().heightProperty().multiply(.28));
                        localPreview.getChildren().setAll(new Label("Sua tela · " + selected.name()), image);
                        localPreview.setVisible(true);
                        localPlayback = new AnimationTimer() {
                            @Override public void handle(long now) {
                                try (var frame = frames.take()) { if (frame != null) image.display(frame); }
                            }
                        };
                        localPlayback.start();
                        for (var peer : peers.values()) if (peer.connected && peer.screenCapable) startSharing(peer);
                        render();
                    }));
        } catch (RuntimeException | LinkageError error) { previewFailed(attempt); }
    }

    private void previewFailed(long attempt) {
        if (attempt != choiceVersion) return;
        stopSharing();
        notice = "Não foi possível capturar o monitor. Escolha a tela novamente.";
        render();
    }

    private void startSharing(Peer peer) {
        try { peer.engine.startScreen(screen, includeAudio && peer.engine.supportsScreenAudio()); }
        catch (RuntimeException | LinkageError ex) { engineState(peer, "screenfailed"); }
    }

    private void stopSharing() {
        ++choiceVersion;
        choosing = false;
        arrivals = List.of();
        if (chooser != null) { chooser.close(); chooser = null; }
        if (source != null) { source.close(); source = null; }
        if (localPlayback != null) { localPlayback.stop(); localPlayback = null; }
        if (localFrames != null) { localFrames.close(); localFrames = null; }
        localPreview.setVisible(false);
        localPreview.getChildren().clear();
        if (screen != null) {
            screen = null;
            includeAudio = false;
            for (var peer : peers.values()) if (peer.screenCapable && peer.connected) peer.engine.stopScreen();
        }
        render();
    }

    private void watch(Peer peer) {
        if (!peer.receiving || peers.get(peer.id) != peer) return;
        if (peer == watched) return;
        closeViewer();
        watched = peer;
        renderTiles();
        frames = new ScreenFrames();
        image = new ScreenImage("channelScreenImage", peer.name);
        image.fitWidthProperty().bind(widthProperty().subtract(32));
        image.fitHeightProperty().bind(getScene().heightProperty().multiply(voiceChannel ? .4 : .22));
        var caption = new Label("Tela de " + peer.name);
        var listen = new ToggleButton("Ouvir áudio da tela");
        listen.setId("channelScreenListen");
        listen.setOnAction(e -> peer.engine.listenToScreenAudio(listen.isSelected()));
        var close = new Button("Fechar tela");
        close.setId("closeChannelScreen");
        close.setOnAction(e -> closeViewer());
        preview.getChildren().setAll(new FlowPane(8, 4, caption, listen, close), image);
        preview.setVisible(true);
        peer.engine.onScreenFrame(frames::offer);
        playback = new AnimationTimer() {
            @Override public void handle(long now) {
                try (var frame = frames.take()) { if (frame != null) image.display(frame); }
            }
        };
        playback.start();
        render();
    }

    private void closeViewer() {
        if (watched == null) return;
        playback.stop();
        watched.engine.onScreenFrame(null);
        watched.engine.listenToScreenAudio(false);
        frames.close();
        image.fitWidthProperty().unbind();
        image.fitHeightProperty().unbind();
        image.clear();
        preview.getChildren().clear();
        preview.setVisible(false);
        watched = null;
        image = null;
        frames = null;
        playback = null;
        render();
    }

    private Event event(String type, String id, String signal) {
        return new Event(type, id, null, signal, null, null, null, null, channel);
    }

    private void fail(String text) {
        disconnect();
        notice = text;
        render();
    }

    void disconnect() {
        if (seat != null) {
            try { send.accept(event("confleave", seat, null)); }
            catch (IllegalStateException ignored) { /* The socket releases its seat on disconnect. */ }
        }
        reset();
        render();
    }

    private void reset() {
        seat = null;
        roster = List.of();
        config = null;
        muted = false;
        stopSharing();
        peers.values().forEach(this::closePeer);
        peers.clear();
        notice = null;
    }

    private void render() {
        setVisible(available);
        action.setDisable(!available);
        action.setText(seat == null ? "Entrar na chamada" : "Sair da chamada");
        mute.setVisible(config != null);
        mute.setText(muted ? "Reativar microfone" : "Silenciar");
        share.setVisible(config != null);
        share.setDisable(choosing);
        share.setText(screen == null ? "Compartilhar tela" : "Parar compartilhamento");
        share.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("sharing"), screen != null);
        audience.setVisible(screen != null);
        String message = screen == null ? "" : arrivals.isEmpty()
                ? "Você está compartilhando o monitor com a chamada. Quem entrar também poderá vê-lo."
                : String.join(", ", arrivals) + (arrivals.size() == 1
                ? " entrou na chamada e pode ver sua tela." : " entraram na chamada e podem ver sua tela.");
        if (!message.equals(audience.getText())) {
            audience.setText(message);
            audience.notifyAccessibleAttributeChanged(javafx.scene.AccessibleAttribute.TEXT);
        }
        action.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("joined"), config != null);
        String heading = config == null ? "Chamada de voz do canal" : roster.size() == 1
                ? "1 pessoa na chamada" : roster.size() + " pessoas na chamada";
        status.setText(notice != null ? notice : seat != null && config == null ? "Entrando…" : heading);
        renderTiles();
        viewers.getChildren().clear();
        peers.values().stream().filter(peer -> peer.receiving && peer != watched).forEach(peer -> {
            var watch = new Button("Ver tela de " + peer.name);
            watch.setId("watchScreen-" + peer.name);
            watch.setOnAction(e -> watch(peer));
            viewers.getChildren().add(watch);
        });
        viewers.setVisible(!viewers.getChildren().isEmpty());
    }
}
