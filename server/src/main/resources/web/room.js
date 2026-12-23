(() => {
  "use strict";

  const INVITE = /^WC1\.([0-9a-f]{32})\.([A-Za-z0-9_-]{43})$/;
  const clock = new Intl.DateTimeFormat("pt-BR", {hour: "2-digit", minute: "2-digit"});
  const mediaChunkSize = 8000;
  const mediaHistoryBytes = 32_000_000;
  const secure = location.protocol === "https:" || (location.protocol === "http:" &&
    ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname));
  let currentWindow = null;

  function stripInvitation() {
    const hash = location.hash;
    if (!hash.startsWith("#room=") && !hash.startsWith("#WC1.")) return null;
    history.replaceState(history.state, "", location.pathname + location.search);
    return hash.startsWith("#room=") ? hash.slice(6) : hash.slice(1);
  }

  function encode(bytes) {
    return btoa(String.fromCharCode(...bytes)).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
  }

  function decode(text) {
    return Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), ch => ch.charCodeAt(0));
  }

  function parseInvite(input) {
    let value = input.trim();
    if (value.startsWith("https://") || value.startsWith("http://")) {
      const url = new URL(value);
      if (url.origin !== location.origin) throw new Error("server");
      value = url.hash.startsWith("#room=") ? url.hash.slice(6) : url.hash.slice(1);
    }
    const found = INVITE.exec(value);
    if (!found) throw new Error("invalid");
    const key = decode(found[2]);
    if (key.length !== 32 || encode(key) !== found[2]) throw new Error("invalid");
    return {room: found[1], key};
  }

  function newInvitation() {
    const room = Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, "0")).join("");
    return {room, key: crypto.getRandomValues(new Uint8Array(32))};
  }

  let initialInvite = stripInvitation();
  const opener = document.getElementById("open-secret-room");

  function openWindow(prefill) {
    if (currentWindow) currentWindow.close();
    const chat = document.getElementById("chat-view");
    const account = !chat.hidden;
    if (account) window.WavecoveVoice?.leave();
    const previousView = account ? chat : document.getElementById("auth-view");
    const launcher = account ? document.getElementById("chat-secret-room") : opener;
    const dialog = document.createElement("main");
    dialog.id = "secret-room";
    dialog.setAttribute("aria-labelledby", "room-title");
    // Only fixed interface markup goes here. Invitations and messages never enter HTML.
    dialog.innerHTML = `
      <div class="room-shell">
        <header class="room-bar">
          <span class="room-emblem" aria-hidden="true"></span>
          <h2 id="room-title">Sala da Cachoeira</h2>
          <span id="room-status" role="status">Sem conta</span>
          <button type="button" id="room-close">Voltar</button>
        </header>
        <div class="room-scene">
          <div class="room-art" aria-hidden="true"></div>
          <section class="room-card" aria-labelledby="room-heading">
            <h3 id="room-heading" tabindex="-1"></h3>
            <p id="room-description"></p>
            <div id="room-lobby" class="room-actions">
              <button type="button" class="room-primary" id="room-create">Criar sala</button>
              <button type="button" class="room-secondary" id="room-join">Entrar com convite</button>
            </div>
            <form id="room-join-form" hidden>
              <label for="room-invite">Código ou link do convite</label>
              <input id="room-invite" type="password" placeholder="Cole o convite aqui" autocomplete="off"
                     autocapitalize="none" spellcheck="false" maxlength="2048" required>
              <div class="room-actions">
                <button id="room-enter" class="room-primary" type="submit">Entrar na sala</button>
                <button id="room-back" class="room-secondary" type="button">Voltar</button>
              </div>
            </form>
            <div id="room-share" class="room-actions" hidden>
              <button type="button" class="room-primary" id="room-copy-link">Copiar link</button>
              <button type="button" class="room-secondary" id="room-copy-code">Copiar código para o aplicativo</button>
              <label for="room-manual-copy" id="room-manual-label" hidden>Convite para copiar</label>
              <input id="room-manual-copy" type="text" readonly autocomplete="off" hidden>
            </div>
            <p id="room-notice" role="status"></p>
          </section>
          <ol id="room-messages" role="log" aria-label="Mensagens da sessão" aria-live="polite" aria-relevant="additions" tabindex="0" hidden></ol>
        </div>
        <form id="room-compose" hidden>
          <label class="sr-only" for="room-text">Mensagem privada</label>
          <input id="room-file" type="file" accept=".jpg,.jpeg,.png,.mp4" hidden>
          <div class="room-write"><button type="button" id="room-attach" class="room-secondary" aria-label="Anexar foto ou vídeo"
            title="Anexar foto JPG/PNG (5 MB) ou vídeo MP4 (15 MB)">Anexar</button>
          <textarea id="room-text" rows="2" placeholder="Escreva uma mensagem privada…" aria-describedby="room-count"></textarea>
          <button type="submit" id="room-send" class="room-primary">Enviar</button></div>
          <div class="room-compose-meta"><span id="room-count"></span></div>
          <p id="room-media-status" role="status"></p>
        </form>
        <footer class="room-foot"><div><strong id="room-policy">Sessão temporária</strong>
          <span>O servidor pode ver seu IP e os horários da conexão.</span>
          <p id="room-invite-note" role="status" hidden></p></div>
          <button id="room-leave" class="room-secondary" type="button" hidden>Encerrar sala</button>
        </footer>
      </div>`;
    const get = id => dialog.querySelector("#room-" + id);
    const card = dialog.querySelector(".room-card");
    const feed = get("messages");
    const editor = get("text");
    const mediaRows = new Map();
    let retainedBytes = 0;
    let active = null;
    const reach = {
      lobby: ["Sem conta", "Conversa privada", "Crie uma sala para duas pessoas com criptografia de ponta a ponta."],
      join: ["Sem conta", "Entrar com convite", "Use o convite de quem criou a sala neste servidor."],
      opening: ["Conectando…", "Abrindo a sala…", "Aguarde a conexão com o servidor."],
      waiting: ["1 de 2 na sala", "Convide alguém", "Envie o convite por um canal de confiança. Quem o receber poderá ocupar a segunda vaga."],
      handshake: ["Autenticando…", "Conferindo o convite", "Os dispositivos estão estabelecendo a conexão criptografada."],
      chat: ["2 de 2 na sala", "", ""]
    };

    function display(stage, note = "") {
      const [status, title, description] = reach[stage];
      dialog.dataset.stage = stage;
      get("status").textContent = status;
      get("heading").textContent = title;
      get("description").textContent = description;
      get("lobby").hidden = stage !== "lobby";
      get("join-form").hidden = stage !== "join";
      get("share").hidden = stage !== "waiting";
      card.hidden = stage === "chat";
      feed.hidden = stage !== "chat";
      get("compose").hidden = stage !== "chat";
      get("policy").textContent = stage === "chat" ? "Criptografia de ponta a ponta" : "Sessão temporária";
      get("leave").hidden = !active;
      get("notice").textContent = note;
      if (!active) {
        get("invite-note").textContent = "";
        get("invite-note").hidden = true;
      }
      get("create").disabled = get("join").disabled = !secure;
      if (!secure) get("notice").textContent = "Abra o site por HTTPS para usar a sala privada.";
    }

    function cleanup(leaving = false) {
      const previous = active;
      active = null; // Invalidate network and asynchronous engine callbacks before closing.
      if (previous) {
        clearTimeout(previous.timer);
        previous.key.fill(0);
        previous.outgoingMedia?.fill(0);
        previous.outgoingMedia = null;
        previous.engine?.close();
        previous.engine = null;
        const ws = previous.socket;
        // A proxy may not report a transport disconnect for many seconds.
        if (leaving && ws?.readyState === WebSocket.OPEN) {
          try { ws.send("LEAVE"); } catch { /* Already disconnected. */ }
        }
        if (ws && ws.readyState < WebSocket.CLOSING) ws.close();
      }
      get("invite").value = get("manual-copy").value = get("file").value = editor.value = "";
      get("manual-label").hidden = get("manual-copy").hidden = true;
      get("count").textContent = "";
      get("media-status").textContent = "";
      for (const row of mediaRows.keys()) removeLine(row);
      feed.replaceChildren();
    }

    function end(s, reason, leaving = false) {
      if (s !== active) return;
      cleanup(leaving);
      display("lobby", reason);
      get("create").focus();
    }

    function timeout(s, ms, reason) {
      clearTimeout(s.timer);
      s.timer = setTimeout(() => end(s, reason), ms);
    }

    function sendOutput(s) {
      if (active !== s || s.socket.readyState !== WebSocket.OPEN) throw new Error("socket");
      const data = s.engine.takeOutput();
      if (!data.length) return;
      if (s.socket.bufferedAmount > 65536) throw new Error("socket");
      // A WebSocket envelope (including base64) is capped at 16 KiB.
      const parts = Math.ceil(data.length / 12280);
      for (let i = 0; i < parts; i++) {
        const start = Math.floor(i * data.length / parts);
        const end = Math.floor((i + 1) * data.length / parts);
        s.socket.send("DATA." + encode(data.subarray(start, end)));
      }
    }

    function removeLine(row) {
      const media = mediaRows.get(row);
      if (media) {
        media.player.removeAttribute("src");
        if (media.player.tagName === "VIDEO") media.player.load();
        URL.revokeObjectURL(media.url);
        retainedBytes -= media.size;
        mediaRows.delete(row);
      }
      row.remove();
    }

    function showMedia(row, name, mime, data) {
      const size = data.byteLength ?? data.size;
      while (retainedBytes + size > mediaHistoryBytes) removeLine(mediaRows.keys().next().value);
      const url = URL.createObjectURL(data instanceof Blob ? data : new Blob([data], {type: mime}));
      const photo = mime.startsWith("image/");
      const player = document.createElement(photo ? "img" : "video");
      if (photo) {
        player.alt = "Foto " + name;
        player.loading = "lazy";
      } else {
        player.controls = true;
        player.playsInline = true;
        player.preload = "metadata";
        player.setAttribute("aria-label", "Vídeo " + name);
      }
      const playbackNotice = document.createElement("small");
      playbackNotice.hidden = true;
      playbackNotice.textContent = photo ? "Não foi possível exibir a foto neste navegador."
        : "Não foi possível reproduzir o vídeo neste navegador.";
      player.addEventListener("error", () => {
        player.hidden = true;
        playbackNotice.hidden = false;
      });
      player.className = "room-media";
      player.src = url;
      const save = document.createElement("a");
      save.className = "room-media-save";
      save.href = url;
      save.download = name;
      save.textContent = photo ? "Salvar foto" : "Salvar vídeo";
      mediaRows.set(row, {size, url, player});
      retainedBytes += size;
      return [player, playbackNotice, save];
    }

    function addLine(message, own) {
      const follow = own || feed.scrollHeight - feed.clientHeight - feed.scrollTop < 48;
      const row = document.createElement("li");
      row.className = own ? "room-line room-own" : "room-line";
      const bubble = document.createElement("div");
      const meta = document.createElement("small");
      const stamp = document.createElement("time");
      const now = new Date();
      stamp.dateTime = now.toISOString();
      stamp.textContent = clock.format(now);
      meta.append(own ? "Você · " : "Visitante · ", stamp);
      const body = document.createElement("p");
      body.textContent = typeof message === "string" ? message : message.name;
      bubble.append(meta, body);
      if (typeof message !== "string") bubble.append(...showMedia(row, message.name, message.mime, message.data));
      row.append(bubble);
      if (feed.children.length >= 500) removeLine(feed.firstElementChild);
      feed.append(row);
      if (follow) feed.scrollTop = feed.scrollHeight;
    }

    async function receive(s, frame) {
      if (active !== s) return;
      if (frame === "WAIT" && s.host && s.stage === "opening") {
        clearTimeout(s.timer);
        s.stage = "waiting";
        display(s.stage);
        get("copy-link").focus();
        return;
      }
      if ((frame === "READY" || frame === "READY.MEDIA") && (s.stage === "waiting" || s.stage === "opening")) {
        s.mediaSupported = frame === "READY.MEDIA";
        s.stage = "handshake";
        get("manual-copy").value = "";
        display(s.stage);
        timeout(s, 20000, "A conexão criptografada demorou para responder. Crie outro convite.");
        const engine = await s.module.createSecretEngine({host: s.host, room: s.room, key: s.key, media: s.mediaSupported});
        if (active !== s) { engine.close(); return; }
        s.key.fill(0);
        s.engine = engine;
      } else if (s.engine && /^DATA\.[A-Za-z0-9_-]{22,}$/.test(frame)) {
        s.engine.receive(decode(frame.slice(5)));
      } else {
        throw new Error("unexpected frame");
      }
      sendOutput(s);
      if (s.stage === "handshake" && s.engine.isReady()) {
        s.stage = "chat";
        clearTimeout(s.timer);
        display(s.stage);
        if (!s.mediaSupported) get("media-status").textContent = "Anexos indisponíveis nesta conexão.";
        updateComposer();
        editor.focus();
      }
      if (s.stage === "chat") {
        const messages = s.engine.takeMessages();
        const now = performance.now();
        if (now - s.receiveStart >= 1000) { s.receiveStart = now; s.received = 0; }
        s.received += messages.length;
        try {
          if (s.received > 32) throw new Error("message rate");
          for (const message of messages) addLine(message, false);
        } finally {
          for (const message of messages) if (typeof message !== "string") message.data.fill(0);
        }
      }
    }

    async function connect(host) {
      if (!secure || active) return;
      let material;
      try { material = host ? newInvitation() : parseInvite(get("invite").value); }
      catch (error) {
        get("notice").textContent = error.message === "server" ? "Use o convite no servidor em que a sala foi criada." : "Cole um código WC1 ou link de convite válido.";
        get("invite").focus();
        return;
      }
      const s = {host, ...material, socket: null, engine: null, stage: "opening", receiveStart: performance.now(), received: 0};
      active = s;
      get("invite").value = "";
      display(s.stage);
      get("leave").focus();
      timeout(s, 90000, "O servidor demorou para responder. Abra uma nova sala.");
      try {
        s.module = await import("./secret-engine.js");
        if (active !== s) return;
        const endpoint = new URL("/secret", location.origin);
        endpoint.protocol = location.protocol === "https:" ? "wss:" : "ws:";
        endpoint.searchParams.set("media", "1");
        endpoint.searchParams.set("leave", "1");
        const ws = new WebSocket(endpoint);
        s.socket = ws;
        ws.addEventListener("open", () => {
          if (active !== s || ws.readyState !== WebSocket.OPEN) return;
          ws.send((host ? "host." : "guest.") + s.room);
        }, {once: true});
        // READY may trigger asynchronous WASM initialization. Process following records in wire order.
        let sequence = Promise.resolve();
        let queued = 0;
        ws.addEventListener("message", ({data}) => {
          if (active !== s) return;
          if (data === "LEFT") {
            end(s, "A outra pessoa saiu. Sala encerrada.");
            return;
          }
          if (typeof data !== "string" || data.length > 16384 || ++queued > 48) {
            end(s, "A conexão enviou dados inválidos. Crie um novo convite.");
            return;
          }
          sequence = sequence.then(() => receive(s, data))
            .catch(() => end(s, "Não foi possível autenticar a conversa. Crie um novo convite."))
            .finally(() => queued--);
        });
        ws.addEventListener("close", () => end(s, s.stage === "chat" ? "A conversa foi encerrada." :
          "Sala indisponível. O convite pode ter expirado ou a sala já está ocupada."));
        ws.addEventListener("error", () => end(s, "Não foi possível conectar à sala. Confira sua conexão e o servidor."));
      } catch { end(s, "Não foi possível iniciar a sala criptografada neste navegador."); }
    }

    async function share(link) {
      const s = active;
      if (!s || !s.host || s.stage !== "waiting") return;
      const code = "WC1." + s.room + "." + encode(s.key);
      const value = link ? location.origin + "/#room=" + code : code;
      try {
        await navigator.clipboard.writeText(value);
        if (s === active && s.stage === "waiting") get("notice").textContent = link ? "Link copiado." : "Código copiado.";
      } catch {
        if (s !== active || s.stage !== "waiting") return;
        const field = get("manual-copy");
        field.hidden = get("manual-label").hidden = false;
        field.value = value;
        field.focus();
        field.select();
        get("notice").textContent = "Copie o convite selecionado.";
      }
    }

    function updateComposer() {
      const count = Array.from(editor.value).length;
      get("count").textContent = count + " / 2000";
      const valid = editor.value.trim() && count <= 2000 && !/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]/u.test(editor.value);
      const ready = active?.stage === "chat" && !active.sendingMedia;
      get("send").disabled = !ready || !valid;
      get("attach").disabled = !ready || !active.mediaSupported;
    }

    async function sendMedia(file) {
      const s = active;
      if (s?.stage !== "chat" || !s.mediaSupported || s.sendingMedia) return;
      const status = get("media-status");
      s.sendingMedia = true;
      updateComposer();
      status.textContent = "Preparando anexo…";
      let data, mime;
      try {
        try {
          const limit = s.module.secretMediaLimit(file.name);
          if (!file.size) throw new Error("Escolha um arquivo com conteúdo.");
          if (file.size > limit) throw new Error("O arquivo excede o limite de " + (limit / 1_000_000) + " MB.");
          data = new Uint8Array(await file.arrayBuffer());
          if (active !== s) return;
          s.outgoingMedia = data;
          mime = s.module.validateSecretMedia(file.name, data);
          if (mime.startsWith("image/")) {
            try {
              const decoded = await createImageBitmap(file);
              decoded.close();
            } catch {
              throw new Error("Não foi possível abrir a imagem escolhida.");
            }
          }
        } catch (error) {
          if (active === s) status.textContent = error.message || "Não foi possível ler o arquivo.";
          return;
        }
        if (active !== s) return;
        status.textContent = "Enviando anexo…";
        s.engine.startMedia(file.name, data.length);
        sendOutput(s);
        for (let offset = 0; offset < data.length; offset += mediaChunkSize) {
          // Account for base64 overhead and leave room in the relay budget for connection traffic.
          await new Promise(resolve => setTimeout(resolve, 24));
          const deadline = performance.now() + 30000;
          while (active === s && s.socket.bufferedAmount > 32768) {
            if (performance.now() >= deadline) throw new Error("socket");
            await new Promise(resolve => setTimeout(resolve, 100));
          }
          if (active !== s) return;
          s.engine.sendMediaChunk(data.subarray(offset, offset + mediaChunkSize));
          sendOutput(s);
        }
        addLine({name: file.name, mime, data}, true);
        status.textContent = "";
        editor.focus();
      } catch {
        end(s, "A conexão foi interrompida durante o envio do anexo.");
      } finally {
        data?.fill(0);
        s.outgoingMedia = null;
        s.sendingMedia = false;
        if (active === s) updateComposer();
      }
    }

    get("create").addEventListener("click", () => connect(true));
    function showJoin(code) {
      if (!secure) return;
      if (active) {
        const note = get("invite-note");
        note.hidden = false;
        note.textContent = "Encerre a sala atual e abra o link do novo convite novamente.";
        return;
      }
      display("join");
      get("invite").value = code.slice(0, 2048);
      (code ? get("enter") : get("invite")).focus();
    }
    get("join").addEventListener("click", () => showJoin(""));
    get("back").addEventListener("click", () => { get("invite").value = ""; display("lobby"); get("join").focus(); });
    get("copy-link").addEventListener("click", () => share(true));
    get("copy-code").addEventListener("click", () => share(false));
    get("join-form").addEventListener("submit", event => { event.preventDefault(); connect(false); });
    get("attach").addEventListener("click", () => get("file").click());
    get("file").addEventListener("change", event => {
      const file = event.target.files[0];
      event.target.value = "";
      if (file) sendMedia(file);
    });
    get("compose").addEventListener("submit", event => {
      event.preventDefault();
      const s = active;
      if (s?.stage !== "chat" || get("send").disabled) return;
      try {
        const text = editor.value;
        s.engine.send(text);
        sendOutput(s);
        addLine(text, true);
        editor.value = "";
        updateComposer();
        editor.focus();
      } catch { end(s, "A conexão foi interrompida. A entrega da mensagem ficou sem confirmação."); }
    });
    editor.addEventListener("input", updateComposer);
    editor.addEventListener("keydown", event => {
      if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        if (!get("send").disabled) get("compose").requestSubmit();
      }
    });
    const pause = () => dialog.classList.toggle("room-paused", document.hidden);
    document.addEventListener("visibilitychange", pause);
    const dismiss = () => {
      if (!dialog.isConnected) return;
      cleanup(true);
      document.removeEventListener("visibilitychange", pause);
      dialog.remove();
      previousView.hidden = false;
      currentWindow = null;
      if (!document.hidden) launcher.focus();
    };
    get("leave").addEventListener("click", () => { if (active) end(active, "Sala encerrada.", true); });
    get("close").addEventListener("click", dismiss);
    currentWindow = {close: dismiss, showJoin};
    previousView.hidden = true;
    document.body.append(dialog);
    display("lobby");
    if (prefill !== null && secure) showJoin(prefill);
    else if (secure) get("create").focus();
    else get("close").focus();
  }

  opener.addEventListener("click", () => openWindow(null));
  document.getElementById("chat-secret-room").addEventListener("click", () => openWindow(null));
  window.WavecoveRoom = Object.freeze({close: () => currentWindow?.close()});
  window.addEventListener("pagehide", () => currentWindow?.close());
  window.addEventListener("hashchange", () => {
    const invite = stripInvitation();
    if (invite === null) return;
    if (currentWindow) currentWindow.showJoin(invite);
    else openWindow(invite);
  });
  if (initialInvite !== null) {
    openWindow(initialInvite);
    initialInvite = null;
  }
})();
