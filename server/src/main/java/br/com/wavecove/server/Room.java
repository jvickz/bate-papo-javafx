package br.com.wavecove.server;

import br.com.wavecove.protocol.*;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** All membership changes and broadcasts are ordered by this room's monitor. */
final class Room {
    interface Transport { void send(String json); void close(); }
    private static final int MAX_CONNECTIONS = 64;
    private static final int MAX_CHANNELS = 20;
    private static final String DEFAULT_CHANNEL = "geral";
    private static final String CHANNELS_CAPABILITY = "channels-v1";
    private static final String VOICE_CAPABILITY = "voice-v1";
    private static final long ONE_SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final long INVITE_TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private static final long INVITE_INTERVAL = TimeUnit.SECONDS.toNanos(3);
    private static final long PROVISION_TIMEOUT = TimeUnit.SECONDS.toNanos(15);
    private static final long NEGOTIATION_TIMEOUT = TimeUnit.SECONDS.toNanos(45);
    private static final long CREDENTIAL_LIFETIME = TimeUnit.MINUTES.toNanos(55);
    private static final int MAX_SIGNAL_BYTES = 10 * 1024;
    private static final int SIGNAL_BYTES_PER_SECOND = 64 * 1024;
    private static final int FRAMES_PER_SECOND = 30;
    private static final int VOICE_FRAMES_PER_SECOND = 128;
    private static final int SIGNALS_PER_SECOND = 48;
    private static final int RECENT_CALL_IDS = 1024;
    private static final long ATTACHMENT_TTL = TimeUnit.MINUTES.toNanos(30);
    private static final long UPLOAD_INTERVAL = TimeUnit.SECONDS.toNanos(3);
    private static final int ATTACHMENT_BUDGET = 60_000_000;
    private static final int MAX_ATTACHMENTS = 150;
    private static final ObjectMapper SIGNAL_JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8)
                    .maxStringLength(MAX_SIGNAL_BYTES).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final byte[] accessCode;
    private final AccountSessions accountSessions;
    private final GroupStore groups;
    private final ChannelCall<Member> conferences;
    private final TurnCredentialsProvider turn;
    private final LongSupplier clock;
    private final Map<UUID, Call> calls = new LinkedHashMap<>();
    private final LinkedHashSet<UUID> recentCalls = new LinkedHashSet<>();
    private final Set<String> channels = new LinkedHashSet<>(List.of(DEFAULT_CHANNEL));
    private final Map<String, Member> members = new LinkedHashMap<>();
    private final Map<String, StoredAttachment> attachments = new LinkedHashMap<>();
    private record Published(String owner, String attachmentId) {}
    private final Map<String, LinkedHashMap<String, Published>> published = new HashMap<>();
    private final SecureRandom references = new SecureRandom();
    private int attachmentBytes;
    private final Deque<Event> broadcasts = new ArrayDeque<>();
    private boolean broadcasting;
    private boolean shuttingDown;

    private static final class Member {
        final Transport transport;
        final long connected;
        long seen, ping, window, nextInvite, nextConference;
        int frames, commands, messages, signals, signalBytes;
        String name, resume, channel;
        String accountToken;
        final LinkedHashMap<String, String> channelTypes = new LinkedHashMap<>();
        String attachmentSession;
        long channelRevision, nextUpload;
        boolean supportsChannels, supportsVoice, supportsConference;
        boolean supportsScreen;
        boolean supportsDelete, supportsDirect;
        Call call;
        final LinkedHashSet<String> ids = new LinkedHashSet<>();

        Member(Transport transport, long now) {
            this.transport = transport;
            nextUpload = now;
            connected = seen = ping = window = nextInvite = nextConference = now;
        }
    }

    private enum CallPhase { RINGING, PROVISIONING, NEGOTIATING, CONNECTED }

    private static final class Call {
        final UUID id;
        final Member caller;
        Member callee;
        final String channel, target;
        CallPhase phase = CallPhase.RINGING;
        long deadline, credentialDeadline;
        boolean callerConnected, calleeConnected;

        Call(UUID id, Member caller, Member callee, String target, long now) {
            this.id = id;
            this.caller = caller;
            this.callee = callee;
            this.target = target;
            channel = caller.channel;
            deadline = now + INVITE_TIMEOUT;
        }

        Member other(Member member) { return member == caller ? callee : caller; }
        String peerName(Member member) { return member == caller ? target : caller.name; }
    }

    Room(String token) { this(token, null, System::nanoTime); }

    Room(String token, TurnCredentialsProvider turn, LongSupplier clock) {
        this(token, turn, clock, null);
    }

    Room(String token, TurnCredentialsProvider turn, LongSupplier clock, AccountSessions sessions) {
        this(token, turn, clock, sessions, null);
    }

    Room(String token, TurnCredentialsProvider turn, LongSupplier clock, AccountSessions sessions, GroupStore groups) {
        accountSessions = sessions;
        this.groups = groups;
        conferences = new ChannelCall<>(this, turn, m -> m.name, m -> m.channel, this::send);
        if (sessions == null) {
            if (token == null || token.length() < 24 || token.length() > 128 || token.isBlank())
                throw new IllegalArgumentException("CHAT_ACCESS_TOKEN deve ter entre 24 e 128 caracteres aleatórios.");
            accessCode = token.getBytes(StandardCharsets.UTF_8);
        } else accessCode = null;
        this.turn = turn;
        this.clock = clock;
    }

    synchronized void open(String id, Transport transport) {
        if (shuttingDown) { transport.close(); return; }
        if (members.size() >= MAX_CONNECTIONS) {
            transport.send(Protocol.encode(new Event("error", "full", null, "Sala cheia. Tente novamente em instantes.", null, null, null, null)));
            transport.close(); return;
        }
        members.put(id, new Member(transport, clock.getAsLong()));
    }

    void receive(String id, String json) {
        Runnable pending;
        synchronized (this) {
            pending = receiveLocked(id, json);
        }
        if (pending != null) pending.run();
    }

    private Runnable receiveLocked(String id, String json) {
        Member member = members.get(id);
        if (member == null || shuttingDown) return null;
        long now = clock.getAsLong();
        if (now - member.window >= ONE_SECOND) {
            member.window = now;
            member.frames = member.commands = member.messages = member.signals = member.signalBytes = 0;
        }
        int frameLimit = member.supportsVoice || member.supportsConference ? VOICE_FRAMES_PER_SECOND : FRAMES_PER_SECOND;
        if (++member.frames > frameLimit) {
            frameLimitReached(id, member);
            return null;
        }
        Event event;
        try { event = Protocol.decode(json); }
        catch (IllegalArgumentException ex) {
            if (allowCommand(id, member)) error(member, "invalid", ex.getMessage());
            return null;
        }
        if (!event.type().equals("callsignal") && !event.type().equals("confsignal") && !allowCommand(id, member)) return null;
        member.seen = now;
        if (member.name == null) {
            if (groups != null && event.type().equals("hello")) {
                String owner = accountSessions.owner(event.token());
                if (owner != null && owner.equalsIgnoreCase(event.name()))
                    return () -> loadChannels(id, member, owner, event, true);
            }
            authenticate(id, member, event);
            return null;
        }
        if (member.accountToken != null && !member.name.equals(accountSessions.owner(member.accountToken))) {
            error(member, "auth", "Sua sessão expirou. Entre novamente.");
            kick(id);
            return null;
        }
        switch (event.type()) {
            case "pong" -> { }
            case "message" -> message(member, event);
            case "delete" -> deleteMessage(member, event);
            case "create", "join" -> {
                if (groups != null && "join".equals(event.type()) && member.supportsChannels
                        && validId(event.id()) && requestedChannel(event.channel()) != null
                        && !member.channelTypes.containsKey(requestedChannel(event.channel()))) {
                    return () -> loadChannels(id, member, member.name, event, false);
                }
                changeChannel(id, member, event);
            }
            case "callinvite", "callaccept", "callreject", "callend", "callsignal", "callconnected" -> {
                var call = voiceCommand(member, event, now);
                if (call != null) return () -> prepareCall(call);
            }
            case "confjoin", "confleave", "confsignal" -> {
                if (!isVoiceChannel(member) || !member.supportsConference || member.call != null || !member.channel.equals(event.channel())) {
                    send(member, new Event("conferror", event.id(), null, "Chamada indisponível neste canal.", null, null, null, null, member.channel));
                    return null;
                }
                if (event.type().equals("confjoin")) {
                    if (now - member.nextConference < 0) {
                        send(member, new Event("conferror", event.id(), null, "Aguarde um instante antes de entrar novamente.", null, null, null, null, member.channel));
                        return null;
                    }
                    member.nextConference = now + INVITE_INTERVAL;
                }
                if (event.type().equals("confsignal")) {
                    int bytes = event.text() == null ? 0 : event.text().getBytes(StandardCharsets.UTF_8).length;
                    if (++member.signals > VOICE_FRAMES_PER_SECOND || bytes > MAX_SIGNAL_BYTES
                            || bytes > 256 * 1024 - member.signalBytes || !validSignal(event.text(), conferences.screenPair(member, event.id()))) {
                        send(member, new Event("conferror", event.id(), null, "Dados da chamada inválidos ou em excesso.", null, null, null, null, member.channel));
                        return null;
                    }
                    member.signalBytes += bytes;
                }
                conferences.command(member, event);
            }
            default -> error(member, "invalid", "Evento não permitido.");
        }
        return null;
    }

    // Fetch durable membership outside the room monitor. Recheck socket identity and the bearer after I/O.
    private void loadChannels(String id, Member member, String owner, Event event, boolean signingIn) {
        final Map<String, String> channels;
        try { channels = groups.channelTypes(owner); }
        catch (java.sql.SQLException ex) {
            synchronized (this) {
                if (members.get(id) != member) return;
                error(member, signingIn ? "unavailable" : event.id(), "Grupos indisponíveis. Tente novamente.");
                if (signingIn) kick(id);
            }
            return;
        }
        synchronized (this) {
            if (members.get(id) != member || signingIn != (member.name == null)) return;
            if (!owner.equals(accountSessions.owner(signingIn ? event.token() : member.accountToken))) {
                error(member, "auth", "Sua sessão expirou. Entre novamente.");
                kick(id);
                return;
            }
            member.channelTypes.putAll(channels);
            if (signingIn) authenticate(id, member, event);
            else changeChannel(id, member, event);
        }
    }

    synchronized void directChanged(DirectChat.Delivery delivery) {
        var saved = delivery.message();
        // Unicast only after commit. Never use channel history or a channel broadcast for private data.
        for (var member : members.values()) {
            if (!saved.recipient().equals(member.name) || !member.name.equals(accountSessions.owner(member.accountToken)))
                continue;
            boolean live = member.supportsDirect && delivery.previousId() >= 0 && saved.image() == null;
            send(member, new Event("directchanged", Long.toString(saved.id()), saved.sender(),
                    null, null, null, null, null, null, live ? delivery : null));
            return;
        }
    }

    synchronized void groupsChanged(GroupStore.Group group) {
        for (var member : List.copyOf(members.values())) {
            if (member.name == null || !group.members().contains(member.name) || !member.supportsChannels) continue;
            for (var channel : group.channels()) member.channelTypes.put(channel.id(), channel.type());
            send(member, catalog(member));
            send(member, new Event("groupschanged", group.id(), null, null, null, null, null, null));
        }
    }

    synchronized List<String> onlineAccounts(Set<String> groupMembers) {
        return members.values().stream()
                .filter(m -> m.name != null && groupMembers.contains(m.name) && m.name.equals(accountSessions.owner(m.accountToken)))
                .map(m -> m.name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private static boolean isVoiceChannel(Member member) {
        return "voice".equals(member.channelTypes.get(member.channel));
    }

    private boolean allowCommand(String id, Member member) {
        if ((!member.supportsVoice && !member.supportsConference) || ++member.commands <= FRAMES_PER_SECOND) return true;
        frameLimitReached(id, member);
        return false;
    }

    private void frameLimitReached(String id, Member member) {
        error(member, "rate", "Muitas solicitações. Conecte novamente.");
        kick(id);
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-zA-Z0-9_-]{1,64}");
    }

    private void message(Member member, Event event) {
        String messageId = event.id();
        if (!validId(messageId)) { error(member, "invalid", "Identificador de mensagem inválido."); return; }
        if (isVoiceChannel(member)) { error(member, messageId, "Envie a mensagem em um canal de texto."); return; }
        if (++member.messages > 5) { error(member, messageId, "Aguarde um segundo antes de enviar mais mensagens."); return; }
        if (member.supportsChannels && !member.channel.equals(event.channel())) {
            error(member, messageId, "O canal da mensagem não corresponde ao canal atual."); return;
        }
        try { Protocol.validateText(event.text()); }
        catch (IllegalArgumentException ex) { error(member, messageId, ex.getMessage()); return; }
        if (!member.ids.add(messageId)) { error(member, messageId, "Mensagem repetida; não foi reenviada."); return; }
        if (member.ids.size() > 256) member.ids.removeFirst();
        String reference = remember(member, null);
        broadcast(new Event("message", messageId, member.name, event.text(), null, reference, null, Instant.now().toString(), member.channel));
    }

    /** Client-supplied message IDs correlate sends, but cannot authorize deletion or distinguish retries. */
    private String remember(Member member, String attachmentId) {
        if (!member.supportsDelete) return null;
        byte[] random = new byte[16];
        references.nextBytes(random);
        String ref = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        var messages = published.computeIfAbsent(member.channel, ignored -> new LinkedHashMap<>());
        messages.put(ref, new Published(member.name, attachmentId));
        if (messages.size() > Protocol.CHANNEL_HISTORY_LIMIT) messages.pollFirstEntry();
        return ref;
    }

    private void sendRetained(Member member) {
        if (!member.supportsDelete) return;
        var messages = published.get(member.channel);
        var refs = messages == null ? List.<String>of() : List.copyOf(messages.keySet());
        send(member, new Event("retained", null, null, null, null, null, refs, null, member.channel));
    }

    private void deleteMessage(Member member, Event event) {
        String ref = event.id();
        var messages = published.get(member.channel);
        Published target = messages == null ? null : messages.get(ref);
        if (!member.supportsDelete || !member.channel.equals(event.channel()) || target == null
                || !member.name.equals(target.owner()) || !member.name.equals(accountSessions.owner(member.accountToken))) {
            send(member, Event.of("deleteerror", "Só é possível apagar seus envios recentes no canal atual."));
            return;
        }
        messages.remove(ref);
        if (target.attachmentId() != null) {
            var removed = attachments.remove(target.attachmentId());
            if (removed != null) attachmentBytes -= removed.data().length;
        }
        broadcast(new Event("deleted", ref, null, null, null, null, null, null, member.channel));
    }

    record UploadPermit(String session, long channelRevision) {}
    record StoredAttachment(String channel, Attachment type, byte[] data, long expires) {}

    private Member attachmentMember(String session) {
        if (!Attachment.validId(session)) return null;
        return members.values().stream().filter(member -> session.equals(member.attachmentSession))
                .findFirst().orElse(null);
    }

    synchronized UploadPermit beginUpload(String session, String channel) {
        Member member = attachmentMember(session);
        long now = clock.getAsLong();
        if (member == null || isVoiceChannel(member) || !member.channel.equals(channel) || now - member.nextUpload < 0) return null;
        member.nextUpload = now + UPLOAD_INTERVAL;
        return new UploadPermit(session, member.channelRevision);
    }

    synchronized boolean publishAttachment(UploadPermit permit, String filename, Attachment type, byte[] data) {
        Member member = attachmentMember(permit.session());
        if (member == null || member.channelRevision != permit.channelRevision()) return false;
        long now = clock.getAsLong();
        expireAttachments(now);
        if (attachments.size() >= MAX_ATTACHMENTS || data.length > ATTACHMENT_BUDGET - attachmentBytes) return false;
        String id = UUID.randomUUID().toString();
        attachments.put(id, new StoredAttachment(member.channel, type, data, now + ATTACHMENT_TTL));
        attachmentBytes += data.length;
        broadcast(new Event("attachment", id, member.name, filename, null, remember(member, id), null,
                Instant.now().toString(), member.channel));
        return true;
    }

    synchronized StoredAttachment attachment(String session, String id) {
        Member member = attachmentMember(session);
        if (member == null) return null;
        StoredAttachment item = attachments.get(id);
        return item != null && clock.getAsLong() - item.expires() < 0 && member.channel.equals(item.channel()) ? item : null;
    }

    private void expireAttachments(long now) {
        attachments.values().removeIf(item -> {
            if (now - item.expires() < 0) return false;
            attachmentBytes -= item.data().length;
            return true;
        });
    }

    private void authenticate(String id, Member member, Event event) {
        final String name;
        if (accountSessions != null) {
            name = accountSessions.owner(event.token());
            if (!event.type().equals("hello") || name == null || !name.equalsIgnoreCase(event.name())) {
                error(member, "auth", "Sessão inválida ou expirada. Entre na sua conta novamente."); kick(id); return;
            }
            member.accountToken = event.token();
        } else {
            if (!event.type().equals("hello") || event.token() == null || event.token().length() > 128 ||
                    !MessageDigest.isEqual(accessCode, event.token().getBytes(StandardCharsets.UTF_8))) {
                error(member, "auth", "Código de acesso incorreto."); kick(id); return;
            }
            try { name = Protocol.validateName(event.name()); }
            catch (IllegalArgumentException ex) { error(member, "name", ex.getMessage()); kick(id); return; }
        }
        String previousChannel = null;
        var existing = members.entrySet().stream().filter(e -> name.equalsIgnoreCase(e.getValue().name)).findFirst();
        if (existing.isPresent()) {
            Member old = existing.get().getValue();
            if (event.session() == null || !old.resume.equals(event.session())) {
                error(member, "name", accountSessions == null ? "Este apelido já está em uso. Escolha outro."
                        : "Sua conta já está conectada. Saia na outra janela para entrar aqui."); kick(id); return;
            }
            previousChannel = old.channel;
            member.resume = old.resume;
            member.nextInvite = old.nextInvite;
            members.remove(existing.get().getKey());
            conferences.leave(old);
            leaveCall(old, "A sessão de um participante foi substituída.", true);
            old.transport.close();
        } else member.resume = UUID.randomUUID().toString();

        member.supportsChannels = CHANNELS_CAPABILITY.equals(event.id());
        member.supportsDelete = accountSessions != null && member.supportsChannels && event.users() != null
                && event.users().contains(Protocol.DELETE_CAPABILITY);
        member.supportsDirect = accountSessions != null && event.users() != null
                && event.users().contains(DirectChat.LIVE_CAPABILITY);
        member.supportsVoice = member.supportsChannels && VOICE_CAPABILITY.equals(event.text());
        member.supportsConference = member.supportsVoice || member.supportsChannels && event.users() != null
                && event.users().contains("conference-v1");
        member.supportsScreen = member.supportsVoice && event.users() != null
                && event.users().contains(VoiceConfig.SCREEN_CAPABILITY);
        member.channel = groups == null ? DEFAULT_CHANNEL : member.channelTypes.firstEntry().getKey();
        String welcomeText = "Você entrou na sala.";
        if (member.supportsChannels && event.channel() != null) {
            String requested = requestedChannel(event.channel());
            if (requested != null && channelVisible(member, requested)) member.channel = requested;
            else welcomeText = groups == null ? "O canal solicitado não está disponível. Você entrou em geral."
                    : "O canal solicitado não está disponível. Você entrou no seu espaço pessoal.";
        }
        member.name = name;
        send(member, new Event("welcome", null, name, welcomeText, null, member.resume, null, Instant.now().toString(),
                member.supportsChannels ? member.channel : null));
        if (previousChannel != null && !previousChannel.equals(member.channel))
            announce(previousChannel, name + " saiu da sala.");
        if (members.get(id) != member) return;
        sendRetained(member);
        if (member.supportsChannels) send(member, catalog(member));
        if (members.get(id) == member && member.supportsVoice) {
            send(member, new Event("voice", turn == null ? "unavailable" : "ready", null,
                    turn == null ? "O servidor ainda não está configurado para chamadas de voz." : "Chamadas de voz disponíveis.",
                    null, null, null, null));
        }
        if (members.get(id) == member && member.supportsChannels && event.users() != null
                && event.users().contains(Attachment.CAPABILITY)) {
            member.attachmentSession = UUID.randomUUID().toString();
            send(member, new Event("attachments", null, null, null, null, member.attachmentSession, null, null));
        }
        if (members.get(id) == member) announce(member.channel, name + " entrou na sala.");
    }

    private static String requestedChannel(String value) {
        try { return Protocol.validateChannel(value); }
        catch (IllegalArgumentException ex) { return null; }
    }

    private void changeChannel(String id, Member member, Event event) {
        if (!member.supportsChannels) { error(member, "invalid", "Evento não permitido."); return; }
        String requestId = event.id();
        if (!validId(requestId)) { error(member, "invalid", "Identificador de solicitação inválido."); return; }
        String channel;
        try { channel = Protocol.validateChannel(event.channel()); }
        catch (IllegalArgumentException ex) { error(member, requestId, ex.getMessage()); return; }

        boolean create = event.type().equals("create");
        if (create) {
            if (groups != null) { error(member, requestId, "Crie canais pelo menu do grupo."); return; }
            if (channels.contains(channel)) { error(member, requestId, "Este canal já existe."); return; }
            if (channels.size() >= MAX_CHANNELS) { error(member, requestId, "O servidor atingiu o limite de canais."); return; }
            channels.add(channel);
        } else if (!channelVisible(member, channel)) {
            error(member, requestId, groups == null ? "Este canal não existe." : "Você não tem acesso a este canal."); return;
        }

        String previousChannel = member.channel;
        member.channelRevision++;
        if (!previousChannel.equals(channel)) conferences.leave(member);
        member.channel = channel;
        if (!previousChannel.equals(channel))
            leaveCall(member, "Um participante mudou de canal.", false);
        if (members.get(id) != member) return;
        send(member, new Event("joined", requestId, null, null, null, null, null, null, channel));
        sendRetained(member);
        if (previousChannel.equals(channel)) {
            presence(channel);
            return;
        }
        announce(previousChannel, member.name + " saiu da sala.");
        if (members.get(id) == member && channel.equals(member.channel))
            announce(channel, member.name + " entrou na sala.");
        if (create) broadcast(catalog(member));
    }

    private Call voiceCommand(Member member, Event event, long now) {
        if (!member.supportsVoice) {
            error(member, "invalid", "Evento não permitido.");
            return null;
        }
        UUID id = callId(event.id());
        if (id == null) {
            error(member, "invalid", "Identificador de chamada inválido.");
            return null;
        }
        if (event.channel() != null && !member.channel.equals(event.channel())) {
            callError(member, id, null, "A chamada não corresponde ao canal atual.");
            return null;
        }
        if (event.type().equals("callinvite")) {
            invite(member, id, event.name(), now);
            return null;
        }

        Call call = member.call;
        if (call == null || !call.id.equals(id)) {
            callError(member, id, null, "Esta chamada não está ativa.");
            return null;
        }
        if (expireCall(call, now)) return null;
        Member other = call.other(member);
        String peerName = call.peerName(member);
        if (!call.channel.equals(member.channel) || (other != null && !call.channel.equals(other.channel))
                || (event.name() != null && !peerName.equalsIgnoreCase(event.name()))) {
            callError(member, id, peerName, "Destinatário da chamada inválido.");
            return null;
        }

        switch (event.type()) {
            case "callaccept", "callreject" -> {
                if (member != call.callee || call.phase != CallPhase.RINGING) {
                    callError(member, id, peerName, "O convite já não está aguardando resposta.");
                } else if (event.type().equals("callreject")) {
                    endCall(call, "Convite recusado.", null);
                } else {
                    call.phase = CallPhase.PROVISIONING;
                    call.deadline = now + PROVISION_TIMEOUT;
                    call.credentialDeadline = now + CREDENTIAL_LIFETIME;
                    return call;
                }
            }
            case "callend" -> endCall(call, "Chamada encerrada.", null);
            case "callsignal" -> forwardSignal(call, member, event.text());
            case "callconnected" -> {
                if (call.phase == CallPhase.NEGOTIATING) {
                    if (member == call.caller) call.callerConnected = true;
                    else call.calleeConnected = true;
                    if (call.callerConnected && call.calleeConnected) {
                        call.phase = CallPhase.CONNECTED;
                        call.deadline = call.credentialDeadline;
                    }
                } else if (call.phase != CallPhase.CONNECTED) {
                    callError(member, id, peerName, "A chamada ainda não está em conexão.");
                }
            }
        }
        return null;
    }

    private static UUID callId(String text) {
        if (text == null || text.length() != 36) return null;
        try {
            var id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? id : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void invite(Member caller, UUID id, String target, long now) {
        String name;
        try { name = Protocol.validateName(target); }
        catch (IllegalArgumentException ex) {
            callError(caller, id, null, "Selecione alguém do canal para ligar.");
            return;
        }
        if (turn == null) {
            callError(caller, id, name, "Chamadas de voz indisponíveis neste servidor.");
            return;
        }

        Member callee = members.values().stream()
                .filter(member -> caller.channel.equals(member.channel) && name.equalsIgnoreCase(member.name))
                .findFirst().orElse(null);
        if (accountSessions != null) {
            // Ring until the same deadline whether the recipient is absent, busy or waiting to answer.
            if (callee == caller || (callee != null && (!callee.supportsVoice || callee.call != null || conferences.contains(callee))))
                callee = null;
        } else if (callee == null || callee == caller || !callee.supportsVoice) {
            callError(caller, id, name, "Este participante não está disponível para chamadas de voz.");
            return;
        }
        if (caller.call != null || conferences.contains(caller) || (callee != null && (callee.call != null || conferences.contains(callee)))) {
            callError(caller, id, name, "Já existe uma chamada em andamento.");
            return;
        }
        if (now - caller.nextInvite < 0) {
            callError(caller, id, name, "Aguarde um instante antes de ligar novamente.");
            return;
        }
        if (calls.containsKey(id) || !recentCalls.add(id)) {
            callError(caller, id, name, "Identificador de chamada já usado.");
            return;
        }
        if (recentCalls.size() > RECENT_CALL_IDS) recentCalls.removeFirst();

        caller.nextInvite = now + INVITE_INTERVAL;
        var call = new Call(id, caller, callee, name, now);
        calls.put(id, call);
        caller.call = call;
        if (callee != null) callee.call = call;
        sendCall(caller, call, "callringing", null);
        if (calls.get(id) == call && call.callee != null) sendCall(call.callee, call, "callincoming", null);
    }

    private void prepareCall(Call call) {
        try {
            // Use a distinct short-lived credential for each peer. No provider I/O under the room monitor.
            turn.issue().thenCombine(turn.issue(), Credentials::new)
                    .whenComplete((credentials, failure) -> finishPreparation(call, credentials, failure));
        } catch (RuntimeException failure) {
            finishPreparation(call, null, failure);
        }
    }

    private record Credentials(List<VoiceConfig.IceServer> caller, List<VoiceConfig.IceServer> callee) {}

    private synchronized void finishPreparation(Call call, Credentials credentials, Throwable failure) {
        if (calls.get(call.id) != call || call.phase != CallPhase.PROVISIONING) return;
        long now = clock.getAsLong();
        if (expireCall(call, now)) return;

        String callerConfig, calleeConfig;
        try {
            if (failure != null || credentials.caller().isEmpty() || credentials.callee().isEmpty())
                throw new IllegalArgumentException();
            callerConfig = new VoiceConfig(credentials.caller(), true).encode();
            calleeConfig = new VoiceConfig(credentials.callee(), false).encode();
        } catch (RuntimeException ignored) {
            endCall(call, "Serviço de voz indisponível. Tente novamente mais tarde.", null);
            return;
        }
        call.phase = CallPhase.NEGOTIATING;
        call.deadline = now + NEGOTIATION_TIMEOUT;
        sendCall(call.callee, call, "callready", calleeConfig);
        if (calls.get(call.id) == call) sendCall(call.caller, call, "callready", callerConfig);
    }

    private void forwardSignal(Call call, Member member, String text) {
        Member other = call.other(member);
        if (call.phase != CallPhase.NEGOTIATING && call.phase != CallPhase.CONNECTED) {
            callError(member, call.id, call.peerName(member), "A chamada ainda não está em conexão.");
            return;
        }
        if (++member.signals > SIGNALS_PER_SECOND) {
            callError(member, call.id, other.name, "Muitos dados de voz. Aguarde um instante.");
            return;
        }
        int bytes = text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_SIGNAL_BYTES || !validSignal(text, call.caller.supportsScreen && call.callee.supportsScreen)) {
            callError(member, call.id, other.name, "Dados de conexão inválidos.");
            return;
        }
        if (bytes > SIGNAL_BYTES_PER_SECOND - member.signalBytes) {
            callError(member, call.id, other.name, "Muitos dados de voz. Aguarde um instante.");
            return;
        }
        member.signalBytes += bytes;
        sendCall(other, call, "callsignal", text);
    }

    private static boolean validSignal(String text, boolean screen) {
        if (text == null || text.isBlank()) return false;
        try {
            var value = SIGNAL_JSON.readTree(text);
            return value.isObject() && (screen || (!value.has("screen") && !value.has("screenSdp")));
        }
        catch (Exception ignored) { return false; }
    }

    private boolean expireCall(Call call, long now) {
        if (now - call.deadline < 0) return false;
        String reason = switch (call.phase) {
            case RINGING -> "O convite não foi atendido.";
            case PROVISIONING -> "Serviço de voz indisponível. Tente novamente mais tarde.";
            case NEGOTIATING -> "A conexão de voz demorou demais.";
            case CONNECTED -> "A chamada atingiu o limite de 55 minutos.";
        };
        endCall(call, reason, null);
        return true;
    }

    private void leaveCall(Member member, String reason, boolean disconnected) {
        var call = member.call;
        if (accountSessions != null && call != null && member == call.callee && call.phase == CallPhase.RINGING) {
            member.call = null;
            call.callee = null;
            if (!disconnected) sendCall(member, call, "callended", reason);
        } else endCall(call, reason, disconnected ? member : null);
    }

    private void endCall(Call call, String reason, Member disconnected) {
        if (call == null || !calls.remove(call.id, call)) return;
        call.caller.call = null;
        if (call.callee != null) call.callee.call = null;
        if (call.caller != disconnected) sendCall(call.caller, call, "callended", reason);
        if (call.callee != null && call.callee != disconnected) sendCall(call.callee, call, "callended", reason);
    }

    private void sendCall(Member recipient, Call call, String type, String text) {
        var capabilities = "callready".equals(type) && call.caller.supportsScreen && call.callee.supportsScreen
                ? List.of(VoiceConfig.SCREEN_CAPABILITY) : null;
        send(recipient, new Event(type, call.id.toString(), call.peerName(recipient), text,
                null, null, capabilities, null, call.channel));
    }

    private void callError(Member member, UUID id, String peer, String text) {
        send(member, new Event("callerror", id.toString(), peer, text, null, null, null, null, member.channel));
    }

    private boolean channelVisible(Member member, String channel) {
        return groups == null ? channels.contains(channel) : member.channelTypes.containsKey(channel);
    }

    private Event catalog(Member member) {
        return new Event("channels", null, null, null, null, null,
                groups == null ? List.copyOf(channels) : List.copyOf(member.channelTypes.keySet()), null);
    }

    private void send(Member member, Event event) {
        member.transport.send(Protocol.encode(event));
    }

    private void error(Member member, String id, String text) {
        send(member, new Event("error", id, null, text, null, null, null, null));
    }

    private void broadcast(Event event) {
        broadcasts.addLast(event);
        if (broadcasting) return;

        // A write can trigger a synchronous disconnect. Finish this broadcast before its updates.
        broadcasting = true;
        try {
            while (!broadcasts.isEmpty()) deliver(broadcasts.removeFirst());
        } finally {
            broadcasting = false;
        }
    }

    private void deliver(Event event) {
        String channel = event.channel();
        String currentJson = Protocol.encode(event);
        boolean hasReference = event.session() != null && (event.type().equals("message") || event.type().equals("attachment"));
        String previousJson = hasReference
                ? Protocol.encode(new Event(event.type(), event.id(), event.name(), event.text(),
                        event.token(), null, event.users(), event.time(), channel)) : currentJson;
        String legacyJson = (DEFAULT_CHANNEL.equals(channel) || groups != null)
                ? Protocol.encode(new Event(event.type(), event.id(), event.name(), event.text(),
                        event.token(), hasReference ? null : event.session(), event.users(), event.time()))
                : null;
        for (var entry : List.copyOf(members.entrySet())) {
            Member member = entry.getValue();
            if (member.name == null || members.get(entry.getKey()) != member) continue;
            if (channel != null && !channel.equals(member.channel)) continue;
            if (event.type().equals("attachment") && member.attachmentSession == null) continue;
            if (event.type().equals("deleted") && !member.supportsDelete) continue;
            if (member.supportsChannels) member.transport.send(member.supportsDelete ? currentJson : previousJson);
            else if (legacyJson != null) member.transport.send(legacyJson);
        }
    }

    private void presence(String channel) {
        if (accountSessions != null) return;
        var names = members.values().stream().filter(member -> channel.equals(member.channel))
                .map(member -> member.name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        broadcast(new Event("presence", null, null, null, null, null, names, null, channel));
    }

    private void announce(String channel, String text) {
        if (accountSessions != null) return;
        broadcast(new Event("system", null, null, text, null, null, null, null, channel));
        presence(channel);
    }

    synchronized void remove(String id) {
        var removed = members.remove(id);
        if (removed != null && removed.name != null) {
            conferences.leave(removed);
            leaveCall(removed, "Um participante perdeu a conexão.", true);
            if (!shuttingDown) announce(removed.channel, removed.name + " saiu da sala.");
        }
    }

    private void kick(String id) { var m = members.get(id); remove(id); if (m != null) m.transport.close(); }

    synchronized void revokeAccountSession(String token) {
        accountSessions.revoke(token);
        for (var entry : List.copyOf(members.entrySet())) {
            if (token.equals(entry.getValue().accountToken)) kick(entry.getKey());
        }
    }

    synchronized void tick() {
        long now = clock.getAsLong();
        expireAttachments(now);
        for (Call call : List.copyOf(calls.values())) expireCall(call, now);
        for (var entry : List.copyOf(members.entrySet())) {
            var m = entry.getValue();
            if (m.accountToken != null && accountSessions.owner(m.accountToken) == null) {
                error(m, "auth", "Sua sessão expirou. Entre na sua conta novamente.");
                kick(entry.getKey()); continue;
            }
            if ((m.name == null && now - m.connected > 10_000_000_000L) || now - m.seen > 45_000_000_000L) { kick(entry.getKey()); continue; }
            if (m.name != null && now - m.ping > 15_000_000_000L) {
                m.ping = now; send(m, Event.of("ping", null));
            }
        }
    }

    synchronized void shutdown() {
        shuttingDown = true;
        var closing = List.copyOf(members.values());
        members.clear();
        broadcasts.clear();
        attachments.clear();
        published.clear();
        attachmentBytes = 0;
        for (Call call : List.copyOf(calls.values())) endCall(call, "Servidor encerrando.", null);
        for (var m : closing) {
            conferences.leave(m);
            m.transport.close();
        }
    }
}
