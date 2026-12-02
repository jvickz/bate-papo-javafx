package br.com.batepapo.client;

import br.com.batepapo.protocol.Event;
import br.com.batepapo.protocol.VoiceConfig;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Each consenting pair in the channel has a separate WebRTC connection and microphone track. */
final class ConferencePanel extends HBox {
    private final Button action = new Button("Entrar na chamada");
    private final Button mute = new Button("Silenciar");
    private final Label status = new Label();
    private final Consumer<Event> send;
    private final Supplier<VoiceEngine> engines;
    private final Map<String, VoiceEngine> peers = new HashMap<>();
    private List<String> roster = List.of();
    private String channel, seat, notice;
    private VoiceConfig config;
    private boolean available, muted;

    ConferencePanel(Consumer<Event> send, Supplier<VoiceEngine> engines) {
        super(8);
        this.send = send;
        this.engines = engines;
        setId("channelCall");
        getStyleClass().add("voice-panel");
        setAlignment(Pos.CENTER_LEFT);
        action.setId("channelCallAction");
        action.setOnAction(e -> { if (seat == null) join(); else disconnect(); });
        mute.setId("channelCallMute");
        mute.setOnAction(e -> {
            muted = !muted;
            try { peers.values().forEach(engine -> engine.setMuted(muted)); }
            catch (RuntimeException | LinkageError failure) { fail("Não foi possível controlar o microfone."); }
            render();
        });
        status.setId("channelCallStatus");
        status.setWrapText(true);
        getChildren().addAll(action, mute, status);
        managedProperty().bind(visibleProperty());
        mute.managedProperty().bind(mute.visibleProperty());
        render();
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
        try { send.accept(event("confjoin", seat, null)); }
        catch (IllegalStateException ex) { reset(); notice = ex.getMessage(); }
        render();
    }

    void receive(Event event) {
        if (!Objects.equals(channel, event.channel())) return;
        if ("confroster".equals(event.type())) {
            roster = event.users() == null ? List.of() : List.copyOf(event.users());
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
                        var engine = peers.get(event.id());
                        if (engine != null) engine.signal(event.text());
                    }
                    case "confleft" -> {
                        var engine = peers.remove(event.id());
                        if (engine != null) engine.close();
                    }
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
            } catch (RuntimeException | LinkageError ex) { fail("Não foi possível iniciar o áudio da chamada."); }
        }
        render();
    }

    private void startPeer(Event peer) {
        boolean caller = "offer".equals(peer.text());
        if (!caller && !"answer".equals(peer.text())) return;
        String id = peer.id();
        var engine = engines.get();
        peers.put(id, engine);
        engine.start(new VoiceConfig(config.iceServers(), caller), signal -> Platform.runLater(() -> {
            if (peers.get(id) != engine) return;
            try { send.accept(event("confsignal", id, signal)); }
            catch (IllegalStateException ex) { fail("A conexão da chamada foi interrompida."); }
        }), state -> Platform.runLater(() -> {
            if (peers.get(id) != engine) return;
            if ("failed".equals(state) || "mediaunavailable".equals(state)) fail("Não foi possível conectar o áudio.");
            else if ("disconnected".equals(state)) {
                peers.remove(id);
                engine.close();
                render();
            }
        }));
        if (muted) engine.setMuted(true);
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
            catch (IllegalStateException ignored) { /* The socket also releases its seat on disconnect. */ }
        }
        reset();
        render();
    }

    private void reset() {
        seat = null;
        config = null;
        muted = false;
        for (var peer : peers.values()) peer.close();
        peers.clear();
        notice = null;
    }

    private void render() {
        setVisible(available);
        action.setDisable(!available || seat == null && roster.size() >= 6);
        action.setText(seat == null ? "Entrar na chamada" : "Sair da chamada");
        mute.setVisible(config != null);
        mute.setText(muted ? "Reativar microfone" : "Silenciar");
        status.setText(notice != null ? notice : seat != null && config == null ? "Entrando…"
                : roster.isEmpty() ? "Chamada de voz do canal" : "Na chamada: " + String.join(", ", roster));
    }
}
