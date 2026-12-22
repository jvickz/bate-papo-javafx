package br.com.wavecove.client;

import br.com.wavecove.protocol.Attachment;
import br.com.wavecove.protocol.DirectChat;
import br.com.wavecove.protocol.Protocol;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

final class DirectAccess implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI origin;
    private final String username;
    private final String token;
    private record InboxSnapshot(String tag, List<DirectChat.Thread> rows) {}
    private volatile InboxSnapshot inboxSnapshot;
    record PersonMatch(DirectChat.Person person, boolean canAdd) {}

    DirectAccess(String address, String username, String token) {
        var ws = Protocol.serverUri(address);
        try {
            origin = new URI(ws.getScheme().equals("wss") ? "https" : "http",
                    null, ws.getHost(), ws.getPort(), "/", null, null);
        } catch (URISyntaxException ex) { throw new IllegalArgumentException("Endereço do servidor inválido.", ex); }
        this.username = username;
        this.token = token;
    }

    static boolean validUser(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{3,24}");
    }

    record Channel(String id, String name, String type) {
        Channel { type = type == null ? "text" : type; }
        boolean voice() { return "voice".equals(type); }
    }
    record Group(String id, String name, String owner, boolean personal, List<Channel> channels, List<String> members) {
        @Override public String toString() { return name; }
    }

    CompletableFuture<List<Group>> groups() {
        return request("/groups", null, 2 * 1024 * 1024).thenApply(bytes -> List.of(decode(bytes, Group[].class)));
    }

    CompletableFuture<Group> createGroup(String name) {
        return request("/groups", java.util.Map.of("name", name), 65536).thenApply(bytes -> decode(bytes, Group.class));
    }

    CompletableFuture<Channel> createChannel(String group, String name) {
        return createChannel(group, name, "text");
    }

    CompletableFuture<Channel> createChannel(String group, String name, String type) {
        return request("/groups/" + Protocol.validateChannel(group) + "/channels", java.util.Map.of("name", name, "type", type), 4096)
                .thenApply(bytes -> decode(bytes, Channel.class));
    }

    record Presence(List<String> online) {}

    CompletableFuture<Presence> presence(String group) {
        return request("/groups/" + Protocol.validateChannel(group) + "/presence", null, 65536)
                .thenApply(bytes -> decode(bytes, Presence.class));
    }

    CompletableFuture<Group> renameGroup(String group, String name) {
        return rename("/groups/" + Protocol.validateChannel(group), name, Group.class);
    }

    CompletableFuture<Channel> renameChannel(String group, String channel, String name) {
        return rename("/groups/" + Protocol.validateChannel(group) + "/channels/" + Protocol.validateChannel(channel),
                name, Channel.class);
    }

    private <T> CompletableFuture<T> rename(String path, String name, Class<T> result) {
        try {
            var body = HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(java.util.Map.of("name", name)));
            return exchange(path, body, "application/json", 65536, null, "PATCH").thenApply(response -> decode(response.body(), result));
        } catch (IOException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    CompletableFuture<Group> addMember(String group, String user) {
        return request("/groups/" + Protocol.validateChannel(group) + "/members", java.util.Map.of("username", user), 65536)
                .thenApply(bytes -> decode(bytes, Group.class));
    }

    CompletableFuture<PersonMatch> findPerson(String name) {
        return request(peerPath("people", name), null, 4096)
                .thenApply(data -> new PersonMatch(checkPerson(decode(data, DirectChat.Person.class)), true))
                .exceptionallyCompose(failure -> {
                    var error = failure instanceof CompletionException ? failure.getCause() : failure;
                    if (!(error instanceof RequestFailure request) || !request.missingRoute)
                        return CompletableFuture.failedFuture(error);
                    return messages(name, null).thenApply(rows -> {
                        if (rows.isEmpty()) return new PersonMatch(new DirectChat.Person(name), false);
                        var message = rows.getFirst();
                        String canonical = username.equalsIgnoreCase(message.sender()) ? message.recipient() : message.sender();
                        return new PersonMatch(new DirectChat.Person(canonical), false);
                    });
                });
    }

    CompletableFuture<List<DirectChat.Person>> friends() {
        return request("/direct/friends", null, 2 * 1024 * 1024).thenApply(data ->
                List.of(decode(data, DirectChat.Person[].class)).stream().map(this::checkPerson).toList());
    }

    CompletableFuture<DirectChat.Person> addFriend(String name) {
        return request(peerPath("friends", name), java.util.Map.of(), 4096)
                .thenApply(data -> checkPerson(decode(data, DirectChat.Person.class)));
    }

    private DirectChat.Person checkPerson(DirectChat.Person person) {
        if (!validUser(person.username()) || username.equalsIgnoreCase(person.username())) throw invalidResponse();
        return person;
    }

    CompletableFuture<List<DirectChat.Thread>> threads() {
        var snapshot = inboxSnapshot;
        var tag = snapshot == null ? null : snapshot.tag();
        return request("/direct/threads", null, 8 * 1024 * 1024, tag).thenApply(response -> {
            if (response.statusCode() == 304) return snapshot.rows();
            var rows = List.of(decode(response.body(), DirectChat.Thread[].class));
            var names = new HashSet<String>();
            for (var row : rows) {
                if (!validUser(row.peer()) || row.peer().equalsIgnoreCase(username) || row.preview() == null
                        || !names.add(row.peer().toLowerCase(Locale.ROOT))) throw invalidResponse();
                checkTime(row.time());
            }
            var nextTag = response.headers().firstValue("ETag").filter(value -> !value.isBlank() && value.length() <= 512);
            inboxSnapshot = nextTag.map(value -> new InboxSnapshot(value, rows)).orElse(null);
            return rows;
        });
    }

    CompletableFuture<List<DirectChat.Message>> messages(String peer, Long before) {
        return messages(peer, before, null);
    }

    CompletableFuture<List<DirectChat.Message>> messagesAfter(String peer, long after) {
        return messages(peer, null, after);
    }

    private CompletableFuture<List<DirectChat.Message>> messages(String peer, Long before, Long after) {
        String query = before != null ? "?before=" + before : after != null ? "?after=" + after : "";
        return request(peerPath("messages", peer) + query, null, 2 * 1024 * 1024)
                .thenApply(bytes -> {
                    var rows = List.of(decode(bytes, DirectChat.Message[].class));
                    if (rows.size() > DirectChat.PAGE_SIZE) throw invalidResponse();
                    long last = after == null ? 0 : after;
                    for (var row : rows) {
                        checkMessage(row, peer);
                        if (row.id() <= last || before != null && row.id() >= before) throw invalidResponse();
                        last = row.id();
                    }
                    return rows;
                });
    }

    CompletableFuture<DirectChat.Message> send(String peer, UUID id, String text) {
        return sendWithReceipt(peer, id, text).thenApply(DirectChat.Delivery::message);
    }

    CompletableFuture<DirectChat.Delivery> sendWithReceipt(String peer, UUID id, String text) {
        var body = new DirectChat.Send(id.toString(), Protocol.validateText(text));
        return request(peerPath("messages", peer), body, 32 * 1024, null).thenApply(response -> {
            var row = decode(response.body(), DirectChat.Message.class);
            checkMessage(row, peer);
            if (!username.equalsIgnoreCase(row.sender()) || !text.equals(row.text())) throw invalidResponse();
            long previous = -1;
            try { previous = response.headers().firstValueAsLong(DirectChat.PREVIOUS_ID_HEADER).orElse(-1); }
            catch (NumberFormatException ignored) { /* Recover from authoritative history. */ }
            return new DirectChat.Delivery(row, previous);
        });
    }

    CompletableFuture<DirectChat.Message> sendImage(String peer, UUID id, Path file, Attachment type, boolean once) {
        String path = peerPath("images", peer) + "/" + id + "?once=" + once;
        return CompletableFuture.supplyAsync(() -> {
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = input.readNBytes(type.limit() + 1);
                if (bytes.length == 0 || bytes.length > type.limit())
                    throw new IllegalArgumentException("Escolha uma imagem JPG ou PNG de até 5 MB.");
                return bytes;
            } catch (IOException e) {
                throw new CompletionException(new IllegalArgumentException("Não foi possível ler a imagem escolhida.", e));
            }
        }).thenCompose(bytes -> exchange(path, HttpRequest.BodyPublishers.ofByteArray(bytes), type.mime(), 4096, null))
                .thenApply(response -> {
                    var message = decode(response.body(), DirectChat.Message.class);
                    checkMessage(message, peer);
                    if (!username.equalsIgnoreCase(message.sender()) || message.image() == null
                            || message.image().viewOnce() != once || !message.image().mime().equals(type.mime()))
                        throw invalidResponse();
                    return message;
                });
    }

    CompletableFuture<byte[]> image(DirectChat.Message message) {
        var image = message.image();
        return exchange("/direct/images/" + message.id(), image.viewOnce() ? HttpRequest.BodyPublishers.noBody() : null,
                null, Attachment.PNG.limit(), null).thenApply(response -> {
            if (!image.mime().equalsIgnoreCase(response.headers().firstValue("Content-Type").orElse("")))
                throw invalidResponse();
            return response.body();
        });
    }

    CompletableFuture<Void> read(String peer, long through) {
        return request(peerPath("read", peer), new DirectChat.Read(through), 4096).thenApply(bytes -> null);
    }

    private String peerPath(String action, String peer) {
        if (!validUser(peer) || peer.equalsIgnoreCase(username))
            throw new IllegalArgumentException("Digite o nome de outra conta do Wave Cove.");
        return "/direct/" + action + "/" + peer;
    }

    private CompletableFuture<byte[]> request(String path, Object payload, int limit) {
        return request(path, payload, limit, null).thenApply(HttpResponse::body);
    }

    private CompletableFuture<HttpResponse<byte[]>> request(String path, Object payload, int limit, String tag) {
        try {
            return exchange(path, payload == null ? null : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)),
                    payload == null ? null : "application/json", limit, tag);
        } catch (IOException ex) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Não foi possível preparar a solicitação.", ex));
        }
    }

    private CompletableFuture<HttpResponse<byte[]>> exchange(String path, HttpRequest.BodyPublisher payload,
                                                               String contentType, int limit, String tag) {
        return exchange(path, payload, contentType, limit, tag, payload == null ? "GET" : "POST");
    }

    private CompletableFuture<HttpResponse<byte[]>> exchange(String path, HttpRequest.BodyPublisher payload,
                                                               String contentType, int limit, String tag, String method) {
        try {
            var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(25))
                    .header("Authorization", "Bearer " + token);
            if (path.startsWith("/groups")) request.header("X-Wavecove-Channel-Types", "1");
            if (path.startsWith("/direct/messages/")) request.header(DirectChat.IMAGE_HISTORY_HEADER, "1");
            if (tag != null) request.header("If-None-Match", tag);
            if (contentType != null) request.header("Content-Type", contentType);
            if (payload != null) request.method(method, payload);
            var pending = http.sendAsync(request.build(), ignored -> new LimitedBody(limit));
            return pending.copy().orTimeout(25, TimeUnit.SECONDS).handle((response, failure) -> {
                if (failure != null) {
                    pending.cancel(true);
                    throw new IllegalStateException("Não foi possível consultar o servidor. Confira a conexão e tente novamente.");
                }
                int status = response.statusCode();
                if (status == 200 || status == 201 || status == 204 || status == 304 && tag != null) return response;
                if (path.startsWith("/groups")) {
                    String message = switch (status) {
                        case 400 -> "Confira o nome informado.";
                        case 401 -> "Entre novamente na sua conta.";
                        case 403 -> "Somente quem criou o grupo pode fazer isso.";
                        case 404 -> "Grupo ou conta indisponível.";
                        case 409 -> "Confira se o canal já existe ou se o limite do grupo foi atingido.";
                        case 429 -> "Muitas solicitações. Aguarde um momento.";
                        default -> "Não foi possível acessar os grupos.";
                    };
                    throw new IllegalStateException(message);
                }
                boolean missingRoute = status == 404 && !response.headers().firstValue("Content-Type").orElse("")
                        .startsWith("application/json");
                throw new RequestFailure(status, path.equals("/direct/threads"), missingRoute);
            });
        } catch (IllegalArgumentException ex) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Não foi possível preparar a solicitação.", ex));
        }
    }

    private static <T> T decode(byte[] bytes, Class<T> type) {
        try {
            var result = JSON.readValue(bytes, type);
            if (result != null) return result;
        } catch (IOException ex) { throw invalidResponse(); }
        throw invalidResponse();
    }

    void checkMessage(DirectChat.Message row, String peer) {
        if (row.id() <= 0 || !(username.equalsIgnoreCase(row.sender()) && peer.equalsIgnoreCase(row.recipient())
                || peer.equalsIgnoreCase(row.sender()) && username.equalsIgnoreCase(row.recipient()))) throw invalidResponse();
        try { Protocol.validateText(row.text()); } catch (IllegalArgumentException ex) { throw invalidResponse(); }
        var image = row.image();
        if (image != null && (!(Attachment.PNG.mime().equals(image.mime()) || Attachment.JPEG.mime().equals(image.mime()))
                || image.opened() && !image.viewOnce())) throw invalidResponse();
        checkTime(row.time());
    }

    private static void checkTime(String time) {
        try { Instant.parse(time); } catch (RuntimeException ex) { throw invalidResponse(); }
    }

    private static IllegalStateException invalidResponse() {
        return new IllegalStateException("O servidor retornou uma conversa inválida. Tente novamente.");
    }

    static final class RequestFailure extends IllegalStateException {
        final int status;
        final boolean missingRoute;
        RequestFailure(int status, boolean inbox, boolean missingRoute) {
            super(switch (status) {
                case 400 -> "Confira o destinatário e o conteúdo da mensagem.";
                case 401, 403 -> "Sua sessão expirou. Entre novamente na sua conta.";
                case 404 -> inbox ? "Este servidor ainda não oferece conversas privadas." : "Conta não encontrada neste servidor.";
                case 405, 501 -> "Este servidor ainda não oferece conversas privadas.";
                case 409 -> "Este envio entrou em conflito com outro. Confira o histórico antes de tentar novamente.";
                case 410 -> "Esta imagem já foi visualizada.";
                case 413 -> "A imagem pode ter até 5 MB.";
                case 415 -> "Use uma imagem JPG ou PNG válida, de até 8 megapixels.";
                case 429 -> "Muitas solicitações. Aguarde um momento.";
                default -> "As conversas privadas estão indisponíveis. Tente novamente.";
            });
            this.status = status;
            this.missingRoute = missingRoute;
        }
    }

    @Override public void close() { http.shutdownNow(); }
}
