(() => {
  "use strict";

  const el = id => document.getElementById(id);
  const username = el("auth-username");
  const password = el("auth-password");
  const editor = el("message-input");
  const feed = el("messages");
  const history = new Map();
  const drafts = new Map();
  const timeFormat = new Intl.DateTimeFormat("pt-BR", {hour: "2-digit", minute: "2-digit"});
  const namePattern = /^[A-Za-z0-9_]{3,24}$/;
  const compact = window.matchMedia("(max-width: 760px)");
  const secure = location.protocol === "https:" || (location.protocol === "http:" &&
    ["localhost", "127.0.0.1", "[::1]"].includes(location.hostname));

  let registering = false;
  let loginRequest = null;
  let authVersion = 0;
  let session = null;
  let photos = null;
  let socket = null;
  let resume = null;
  let state = "offline";
  let channel = "";
  let groups = [];
  let groupVersion = 0;
  let groupBusy = false;
  let opening = false;
  let initialCatalog = false;
  let change = null;
  let sending = null;
  let responseTimer;
  let watchdog;
  let presence = null;

  function currentGroup() {
    return groups.find(group => group.channels.some(item => item.id === channel));
  }

  function channelById(id) {
    for (const group of groups) {
      const item = group.channels.find(item => item.id === id);
      if (item) return item;
    }
  }

  function nameOfChannel(id) { return channelById(id)?.name || ""; }

  async function groupRequest(owner, path = "/groups", body, method = body ? "POST" : "GET", signal) {
    const response = await fetch(path, {
      method, credentials: "omit", redirect: "error", cache: "no-store",
      headers: {Authorization: "Bearer " + owner.token, "X-Wavecove-Channel-Types": "1",
        ...(body ? {"Content-Type": "application/json"} : {})},
      body: body ? JSON.stringify(body) : undefined, signal: signal ?? AbortSignal.timeout(30000)
    });
    const data = await response.json();
    if (response.status === 401 && session === owner) resetAccount("Sua sessão expirou. Entre novamente.");
    if (!response.ok) throw new Error(data.error || "Não foi possível acessar o grupo.");
    return data;
  }

  function paintPresence() {
    for (const badge of el("group-members").querySelectorAll(".member-presence")) {
      const name = badge.dataset.user.toLowerCase();
      const online = presence?.members?.has(name) ? presence.online?.has(name) : undefined;
      const label = online === undefined ? "Disponibilidade desconhecida" : online ? "Online" : "Offline";
      badge.dataset.online = String(online);
      badge.setAttribute("aria-label", label);
      badge.title = label;
    }
  }

  function followPresence() {
    const id = state === "online" && session ? currentGroup()?.id : null;
    if (presence && presence.id === id && presence.owner === session) { paintPresence(); return; }
    if (presence) { presence.controller.abort(); clearTimeout(presence.timer); }
    presence = null;
    paintPresence();
    if (!id) return;
    const watch = {id, owner: session, controller: new AbortController()};
    presence = watch;
    async function poll() {
      const members = new Set((currentGroup()?.members || []).map(name => name.toLowerCase()));
      try {
        const data = await groupRequest(watch.owner, "/groups/" + id + "/presence", undefined, "GET",
          AbortSignal.any([watch.controller.signal, AbortSignal.timeout(8000)]));
        if (presence !== watch) return;
        watch.members = members;
        watch.online = new Set(data.online.map(name => name.toLowerCase()));
      } catch {
        if (presence !== watch) return;
        watch.online = null;
      }
      paintPresence();
      watch.timer = setTimeout(poll, 8000);
    }
    void poll();
  }

  function syncNameField(input, id, name) {
    if (input.dataset.target !== id || input.value === input.defaultValue) input.value = name;
    input.defaultValue = name;
    input.dataset.target = id;
  }

  async function loadGroups(owner) {
    const version = ++groupVersion;
    const list = await groupRequest(owner);
    if (session !== owner || version !== groupVersion) return;
    groups = list;
    showGroups();
  }

  function showGroups() {
    const selected = currentGroup();
    hideGroupTooltip();
    const focusedGroup = document.activeElement?.dataset.group;
    el("group-list").replaceChildren(...groups.map(group => {
      const li = document.createElement("li");
      const button = node("button", "group-choice", "");
      button.type = "button";
      button.dataset.group = group.id;
      if (group === selected) button.setAttribute("aria-current", "page");
      button.append(photos.group(group), node("span", "group-label", group.name));
      li.append(button);
      return li;
    }));
    el("group-members").replaceChildren(...(selected?.members || []).map(name => {
      const li = document.createElement("li");
      const portrait = node("span", "member-portrait", "");
      const badge = node("span", "member-presence", "");
      badge.dataset.user = name;
      badge.setAttribute("role", "img");
      portrait.append(photos.profile(name), badge);
      li.append(portrait, node("span", "", "@" + name));
      return li;
    }));
    followPresence();
    const owns = selected && selected.owner.toLowerCase() === session?.name.toLowerCase();
    el("member-form").hidden = !owns || selected.personal;
    el("channel-form").closest("details").hidden = !owns;
    el("group-settings").hidden = el("channel-settings").hidden = !owns;
    syncNameField(el("group-new-name"), selected?.id || "", selected?.name || "");
    syncNameField(el("channel-new-name"), channel || "", nameOfChannel(channel));
    el("group-photo-remove").hidden = !selected || !photos?.hasGroup(selected.id);
    el("channel-context").textContent = selected ? selected.name + (selected.personal ? " · Grupo pessoal" : " · Grupo privado") : "";
    const voice = channelById(channel)?.type === "voice";
    el("channel-title").textContent = channel ? (voice ? "Voz · " : "#") + nameOfChannel(channel) : "Canais";
    editor.placeholder = "Mensagem em #" + nameOfChannel(channel);
    el("channel-voice").classList.toggle("voice-room", voice);
    el("channel-voice").hidden = !voice;
    el("text-feed").hidden = el("text-compose").hidden = voice;
    showChannels();
    refreshControls();
    if (focusedGroup) [...el("group-list").querySelectorAll("button")].find(button => button.dataset.group === focusedGroup)?.focus();
  }

  function setMode(create) {
    registering = create;
    el("auth-view").dataset.mode = create ? "register" : "login";
    username.placeholder = create ? "3–24 letras, números ou _" : "Seu nome de usuário";
    for (const [id, active] of [["login-tab", !create], ["register-tab", create]]) {
      el(id).setAttribute("aria-selected", String(active));
      el(id).tabIndex = active ? 0 : -1;
    }
    el("auth-title").textContent = create ? "Crie sua conta" : "Entre na sua conta";
    password.autocomplete = create ? "new-password" : "current-password";
    el("auth-submit-label").textContent = create ? "Criar conta" : "Entrar";
    el("auth-help").hidden = !create;
    el("auth-error").textContent = secure ? "" : "Use uma conexão segura para entrar no Wave Cove.";
    el("auth-submit").disabled = !secure;
  }

  function showPassword(show) {
    password.type = show ? "text" : "password";
    const button = el("password-toggle");
    button.setAttribute("aria-pressed", String(show));
    button.setAttribute("aria-label", show ? "Ocultar senha" : "Mostrar senha");
    button.title = button.getAttribute("aria-label");
  }

  function busyAuth(busy) {
    for (const id of ["auth-submit", "login-tab", "register-tab", "auth-username", "auth-password", "open-secret-room"]) {
      el(id).disabled = busy;
    }
    el("auth-submit").disabled = busy || !secure;
    el("auth-form").setAttribute("aria-busy", String(busy));
    el("auth-submit-label").textContent = busy ? (registering ? "Criando conta…" : "Entrando…") :
      (registering ? "Criar conta" : "Entrar");
  }

  async function revoke(token) {
    for (let attempt = 0; attempt < 2; attempt++) {
      if (attempt) await new Promise(resolve => setTimeout(resolve, 350));
      try {
        const response = await fetch("/accounts/logout", {
          method: "POST", headers: {Authorization: "Bearer " + token},
          credentials: "omit", redirect: "error", cache: "no-store", keepalive: true,
          signal: AbortSignal.timeout(3000)
        });
        if (response.status === 204) return true;
        if (response.status !== 408 && response.status < 500) return false;
      } catch {
        // Logout affects only the original session, even after a new sign-in.
      }
    }
    return false;
  }

  async function authenticate(event) {
    event.preventDefault();
    if (loginRequest || session || !secure) return;
    authVersion++;
    const name = username.value.trim();
    const length = Array.from(password.value).length;
    if (!namePattern.test(name) || !password.value.trim() || length < 12 || length > 128) {
      el("auth-error").textContent = !namePattern.test(name) ?
        "Use de 3 a 24 letras sem acento, números ou sublinhado no usuário." : "Use uma senha de 12 a 128 caracteres.";
      (!namePattern.test(name) ? username : password).focus();
      return;
    }
    el("auth-error").textContent = "";
    const request = new AbortController();
    loginRequest = request;
    const timeout = setTimeout(() => request.abort(), 90000);
    busyAuth(true);
    try {
      const result = await fetch(registering ? "/accounts/register" : "/accounts/login", {
        method: "POST", headers: {"Content-Type": "application/json", Accept: "application/json"},
        body: JSON.stringify({username: name, password: password.value}), credentials: "omit",
        cache: "no-store", redirect: "error", signal: request.signal
      });
      const data = await result.json().catch(() => ({}));
      if (!result.ok) {
        if (request === loginRequest) {
          const accountErrors = {
            400: "Confira o nome de usuário e a senha.",
            401: "Usuário ou senha incorretos.",
            409: "Esse usuário já está cadastrado.",
            429: "Muitas tentativas. Aguarde um minuto e tente novamente."
          };
          el("auth-error").textContent = accountErrors[result.status] || "O acesso às contas está indisponível. Tente novamente em instantes.";
        }
        return;
      }
      if (typeof data.username !== "string" || !namePattern.test(data.username) || data.username.toLowerCase() !== name.toLowerCase() ||
          typeof data.token !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(data.token)) throw new Error();
      if (request !== loginRequest) { revoke(data.token); return; }
      session = {name: data.username, token: data.token};
      photos = window.WavecoveAvatars.cache(data.token, path => {
        const group = currentGroup();
        if (group && path === window.WavecoveAvatars.groupPath(group.id)) el("group-photo-remove").hidden = !photos.hasGroup(group.id);
      });
      password.value = "";
      showPassword(false);
      el("self-name").textContent = "@" + session.name;
      el("self-name").title = "Seu ID do Wave Cove";
      el("self-initial").textContent = session.name[0].toUpperCase();
      el("auth-view").hidden = true;
      el("chat-view").hidden = false;
      document.body.classList.add("in-chat");
      connect();
    } catch {
      if (request === loginRequest) el("auth-error").textContent = "Não foi possível concluir o acesso. Tente novamente.";
    } finally {
      clearTimeout(timeout);
      if (request === loginRequest) { loginRequest = null; busyAuth(false); }
    }
  }

  function setState(next) {
    state = next;
    const status = el("connection-status");
    status.dataset.state = next;
    status.textContent = {online: "Conectado", connecting: "Conectando…", offline: "Desconectado"}[next];
    el("retry-button").hidden = next !== "offline" || !session;
    refreshControls();
  }

  function refreshControls() {
    const online = state === "online" && !change;
    const usable = online && !sending && !groupBusy;
    for (const button of el("group-list").querySelectorAll("button")) button.disabled = !usable;
    el("group-photo-pick").disabled = el("group-photo-remove").disabled = !usable;
    for (const form of [el("group-form"), el("member-form"), el("group-rename-form"), el("channel-rename-form")]) {
      for (const control of form.elements) control.disabled = !usable;
    }
    el("channel-type").disabled = el("channel-create").disabled = !usable;
    el("channel-name").disabled = !usable;
    for (const button of el("channels").querySelectorAll("button")) button.disabled = !usable;
    const length = Array.from(editor.value).length;
    el("message-count").textContent = length + " / 2000";
    el("send-button").disabled = !usable || el("text-compose").hidden || !editor.value.trim() || length > 2000;
    // Keep the submitted draft intact until the server echoes or rejects it.
    editor.readOnly = !usable;
  }

  function clearResponse() {
    clearTimeout(responseTimer);
    change = null;
    sending = null;
  }

  function disconnect(reason) {
    const ws = socket;
    socket = null;
    if (ws && ws.readyState < WebSocket.CLOSING) ws.close();
    clearTimeout(watchdog);
    if (sending) reason += " A entrega da última mensagem ficou sem confirmação.";
    clearResponse();
    setState("offline");
    followPresence();
    window.WavecoveVoice?.reset();
    el("chat-notice").textContent = reason;
  }

  function resetAccount(feedback = "", explicit = false) {
    const version = ++authVersion;
    if (loginRequest) loginRequest.abort();
    loginRequest = null;
    const old = session;
    session = null;
    photos?.close();
    photos = null;
    window.WavecoveRoom?.close();
    window.WavecoveDirect?.close();
    disconnect("");
    if (old) revoke(old.token).then(confirmed => {
      if (explicit && !confirmed && version === authVersion && !el("auth-error").textContent) {
        el("auth-error").textContent = "Você saiu deste dispositivo. O servidor não confirmou o encerramento da sessão.";
      }
    });
    resume = null;
    history.clear();
    drafts.clear();
    groups = [];
    groupVersion++;
    opening = groupBusy = false;
    channel = "";
    el("group-name").value = el("member-name").value = "";
    el("group-status").textContent = el("member-status").textContent = "";
    el("group-photo-file").value = el("group-photo-status").textContent = "";
    el("group-settings").open = el("channel-settings").open = false;
    el("group-rename-status").textContent = el("channel-rename-status").textContent = "";
    editor.value = "";
    el("channel-name").value = "";
    el("self-name").textContent = "";
    el("self-initial").textContent = "";
    renderChannel();
    el("chat-view").hidden = true;
    el("auth-view").hidden = false;
    document.body.classList.remove("in-chat");
    username.value = password.value = "";
    showPassword(false);
    busyAuth(false);
    setMode(false);
    if (feedback) el("auth-error").textContent = feedback;
    username.focus();
  }

  async function connect() {
    if (!session || socket || opening) return;
    const owner = session;
    opening = true;
    setState("connecting");
    el("chat-notice").textContent = "";
    try {
      await loadGroups(owner);
      if (session !== owner) return;
      if (!currentGroup()) channel = groups[0]?.channels[0]?.id;
      if (!channel) throw new Error();
      renderChannel();
    } catch {
      if (session === owner) disconnect("Não foi possível carregar seus grupos. Tente reconectar.");
      return;
    } finally {
      if (session === owner) opening = false;
    }
    const endpoint = new URL("/chat", location.href);
    endpoint.protocol = location.protocol === "https:" ? "wss:" : "ws:";
    let ws;
    try { ws = new WebSocket(endpoint); }
    catch { disconnect("Não foi possível abrir a conexão. Tente reconectar."); return; }
    socket = ws;
    initialCatalog = true;
    function deadline(ms) {
      clearTimeout(watchdog);
      watchdog = setTimeout(() => {
        if (ws === socket) disconnect("O servidor demorou para responder. Tente reconectar.");
      }, ms);
    }
    deadline(90000);
    ws.addEventListener("open", () => {
      if (socket !== ws) return;
      transmit({type: "hello", id: "channels-v1", name: session.name, token: session.token,
        session: resume, channel, users: ["direct-live-v1", "delete-v1", "conference-v1"]});
    });
    ws.addEventListener("message", event => {
      if (socket !== ws) return;
      deadline(55000);
      try {
        if (typeof event.data !== "string" || event.data.length > 16384) throw new Error();
        receive(JSON.parse(event.data));
      } catch {
        disconnect("O servidor enviou uma resposta inválida. Tente reconectar.");
      }
    });
    ws.addEventListener("close", () => {
      if (socket === ws) disconnect("A conexão foi interrompida. Clique em Reconectar para voltar.");
    });
    ws.addEventListener("error", () => {
      if (socket === ws) disconnect("Não foi possível manter a conexão. Confira sua rede e tente reconectar.");
    });
  }

  function transmit(event) {
    if (socket && socket.readyState === WebSocket.OPEN) {
      try { socket.send(JSON.stringify(event)); return; } catch { /* Socket closed between events. */ }
    }
    disconnect("A conexão foi interrompida. Tente reconectar.");
  }

  function receive(event) {
    if (event.type === "ping") { transmit({type: "pong"}); return; }
    if (event.type === "error") {
      const text = event.text || "O servidor não conseguiu concluir a solicitação.";
      if (event.id === "auth" || event.id === "name") { resetAccount(text); return; }
      if (event.id === "rate" || event.id === "full") { disconnect(text); return; }
      if (event.id === change?.id || event.id === sending?.id) {
        clearResponse();
        refreshControls();
      }
      el("chat-notice").textContent = text;
      return;
    }
    if (event.type === "welcome" && state === "connecting") {
      resume = event.session;
      channel = event.channel;
      renderChannel();
      setState("online");
      openConversation();
      window.WavecoveDirect?.changed?.();
      return;
    }
    if (state !== "online") return;
    if (event.type === "directchanged") {
      window.WavecoveDirect?.changed?.(event.name, Number(event.id), event.direct);
      return;
    }
    if (event.type.startsWith("conf")) {
      if (channelById(channel)?.type === "voice") window.WavecoveVoice?.receive(event);
      return;
    }
    // The initial WS catalog can include invitations received between GET /groups and hello.
    let catalogChanged = false;
    if (event.type === "channels" && initialCatalog && Array.isArray(event.users)) {
      initialCatalog = false;
      const known = new Set(groups.flatMap(group => group.channels.map(item => item.id)));
      catalogChanged = known.size !== event.users.length || event.users.some(id => !known.has(id));
    }
    if (event.type === "groupschanged" || catalogChanged) {
      if (event.type === "groupschanged" && event.id) photos.refreshGroup(event.id);
      const owner = session;
      loadGroups(owner).catch(() => {
        if (session === owner) el("group-status").textContent = "Não foi possível atualizar os grupos.";
      });
      return;
    }
    if (event.type === "joined" && change && event.id === change.id && event.channel === change.channel) {
      window.WavecoveVoice?.reset();
      clearResponse();
      channel = event.channel;
      el("group-photo-status").textContent = "";
      el("group-settings").open = el("channel-settings").open = false;
      el("group-rename-status").textContent = el("channel-rename-status").textContent = "";
      el("chat-notice").textContent = "";
      el("member-status").textContent = el("member-name").value = "";
      renderChannel();
      if (compact.matches) el("channel-drawer").open = false;
      openConversation();
      return;
    }
    if (event.channel !== channel) return;
    if (channelById(channel)?.type === "voice") return;
    switch (event.type) {
      case "message":
        if (typeof event.name !== "string" || typeof event.text !== "string") return;
        if (sending && event.name === session.name && event.id === sending.id) {
          if (editor.value === sending.text) {
            editor.value = "";
            drafts.delete(channel);
          }
          clearResponse();
          refreshControls();
        }
        addMessage({name: event.name, text: event.text, time: event.time, reference: event.session});
        break;
      case "retained":
        if (Array.isArray(event.users)) {
          const retained = new Set(event.users);
          removeMessages(row => row.reference && !retained.has(row.reference));
        }
        break;
      case "deleted":
        if (typeof event.id === "string") removeMessages(row => row.reference === event.id);
        break;
    }
  }

  function removeMessages(predicate) {
    const rows = history.get(channel) || [];
    const kept = rows.filter(row => !predicate(row));
    if (kept.length !== rows.length) { history.set(channel, kept); showHistory(); }
  }

  function node(tag, className, text) {
    const element = document.createElement(tag);
    element.className = className;
    element.textContent = text;
    return element;
  }

  function messageNode(row) {
    const item = node("li", "message" + (row.name === session.name ? " own" : ""), "");
    const avatar = node("span", "message-avatar", row.name.charAt(0).toUpperCase());
    avatar.setAttribute("aria-hidden", "true");
    const content = node("div", "message-content", "");
    const author = node("strong", "message-author", row.name);
    const time = node("time", "message-time", "");
    const date = new Date(row.time);
    if (Number.isFinite(date.getTime())) {
      time.dateTime = date.toISOString();
      time.textContent = timeFormat.format(date);
      time.title = date.toLocaleString("pt-BR");
    }
    content.append(author, time, node("p", "message-body", row.text));
    item.append(avatar, content);
    return item;
  }

  function addMessage(row) {
    const rows = history.get(channel) || [];
    const follow = feed.scrollTop + feed.clientHeight >= feed.scrollHeight - 48 || row.name === session.name;
    rows.push(row);
    history.set(channel, rows);
    feed.append(messageNode(row));
    if (rows.length > 500) { rows.shift(); feed.firstElementChild.remove(); }
    el("empty-chat").hidden = true;
    if (follow) feed.scrollTop = feed.scrollHeight;
  }

  function showHistory() {
    const rows = history.get(channel) || [];
    feed.replaceChildren(...rows.map(messageNode));
    el("empty-chat").hidden = rows.length !== 0;
    feed.scrollTop = feed.scrollHeight;
  }

  function showChannels() {
    const channels = el("channels");
    channels.replaceChildren(...(currentGroup()?.channels || []).map(({id, name, type}) => {
      const item = document.createElement("li");
      const button = node("button", id === channel ? "active" : "", (type === "voice" ? "Voz · " : "# ") + name);
      button.type = "button";
      button.dataset.channel = id;
      if (channel === id) button.setAttribute("aria-current", "true");
      button.disabled = state !== "online" || !!change || !!sending;
      item.append(button);
      return item;
    }));
  }

  function openConversation() {
    followPresence();
    if (channelById(channel)?.type === "voice") window.WavecoveVoice.configure({
      send: transmit, username: session.name, channel, mount: el("channel-voice"),
      avatar: photos.profile, refreshAvatar: photos.refreshProfile
    });
    else window.WavecoveVoice.reset();
    if (!el("channel-workspace").hidden && !el("chat-view").hidden) {
      (el("text-compose").hidden ? el("channel-voice").querySelector("button") : editor)?.focus();
    }
  }

  function renderChannel() {
    showGroups();
    editor.value = drafts.get(channel) || "";
    showHistory();
    refreshControls();
  }

  function requestChange(id) {
    if (state !== "online" || change || sending || channel === id || !nameOfChannel(id)) return;
    change = {type: "join", id: crypto.randomUUID(), channel: id};
    el("chat-notice").textContent = "Abrindo #" + nameOfChannel(id) + "…";
    refreshControls();
    responseTimer = setTimeout(() => disconnect("A troca de canal ficou sem confirmação. Tente reconectar."), 15000);
    transmit(change);
  }

  function submitMessage(event) {
    event.preventDefault();
    if (el("send-button").disabled) return;
    const text = editor.value;
    if (/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]/u.test(text)) {
      el("chat-notice").textContent = "A mensagem contém um caractere de controle inválido.";
      return;
    }
    sending = {type: "message", id: crypto.randomUUID(), text, channel};
    el("chat-notice").textContent = "";
    refreshControls();
    responseTimer = setTimeout(() => disconnect("O servidor demorou para responder."), 15000);
    transmit(sending);
  }

  el("auth-form").addEventListener("submit", authenticate);
  for (const [id, create] of [["login-tab", false], ["register-tab", true]]) {
    el(id).addEventListener("click", () => { if (registering !== create) { password.value = ""; showPassword(false); setMode(create); } });
    el(id).addEventListener("keydown", event => {
      const selection = {ArrowLeft: !create, ArrowRight: !create, Home: false, End: true}[event.key];
      if (selection === undefined) return;
      event.preventDefault();
      const tab = el(selection ? "register-tab" : "login-tab");
      tab.click();
      tab.focus();
    });
  }
  el("password-toggle").addEventListener("click", () => showPassword(password.type === "password"));
  el("logout-button").addEventListener("click", () => resetAccount("", true));
  function openDirect(event) {
    const owner = session;
    if (!owner) return;
    window.WavecoveVoice?.leave();
    const launcher = event.currentTarget;
    window.WavecoveDirect.open({
      username: owner.name, token: owner.token,
      onBack: () => launcher.focus(),
      onExpired: () => { if (owner === session) resetAccount("Sua sessão expirou. Entre novamente."); }
    });
  }
  el("open-dms").addEventListener("click", openDirect);
  el("add-friend").addEventListener("click", openDirect);
  el("retry-button").addEventListener("click", connect);
  el("channels").addEventListener("click", event => {
    const button = event.target.closest("button[data-channel]");
    if (button) requestChange(button.dataset.channel);
  });
  el("group-list").addEventListener("click", event => {
    const id = event.target.closest("button[data-group]")?.dataset.group;
    const group = groups.find(item => item.id === id);
    if (group && group !== currentGroup() && group.channels.length) requestChange(group.channels[0].id);
  });

  function hideGroupTooltip() {
    el("group-tooltip").hidden = true;
    el("group-list").querySelector("[aria-describedby]")?.removeAttribute("aria-describedby");
  }
  function showGroupTooltip(event) {
    const button = event.target.closest("button[data-group]");
    if (!button || button.disabled) return;
    hideGroupTooltip();
    const tooltip = el("group-tooltip");
    tooltip.textContent = button.querySelector(".group-label").textContent;
    tooltip.hidden = false;
    button.setAttribute("aria-describedby", tooltip.id);
    const rect = button.getBoundingClientRect();
    tooltip.style.left = Math.max(8, Math.min(rect.left, innerWidth - tooltip.offsetWidth - 8)) + "px";
    tooltip.style.top = (rect.bottom + tooltip.offsetHeight + 8 < innerHeight
      ? rect.bottom + 3 : Math.max(4, rect.top - tooltip.offsetHeight - 3)) + "px";
  }
  el("group-list").addEventListener("pointerover", showGroupTooltip);
  el("group-list").addEventListener("focusin", showGroupTooltip);
  el("group-list").addEventListener("pointerout", event => {
    if (event.target.closest("button")?.contains(event.relatedTarget)) return;
    const focused = el("group-list").querySelector("button:focus-visible");
    if (focused) showGroupTooltip({target: focused});
    else hideGroupTooltip();
  });
  el("group-list").addEventListener("focusout", hideGroupTooltip);
  el("group-list").addEventListener("keydown", event => { if (event.key === "Escape") hideGroupTooltip(); });
  document.querySelector(".channel-rail").addEventListener("scroll", hideGroupTooltip, {passive: true});
  window.addEventListener("resize", hideGroupTooltip);

  async function rename(event) {
    event.preventDefault();
    const owner = session, group = currentGroup();
    if (!owner || !group || state !== "online" || groupBusy || change || sending ||
        group.owner.toLowerCase() !== owner.name.toLowerCase()) return;
    const groupName = event.currentTarget === el("group-rename-form");
    const input = el(groupName ? "group-new-name" : "channel-new-name");
    const name = input.value.trim();
    const status = el(groupName ? "group-rename-status" : "channel-rename-status");
    if (!name || Array.from(name).length > 48) {
      status.textContent = "Use de 1 a 48 caracteres no nome.";
      input.focus();
      return;
    }
    groupBusy = true;
    status.textContent = "";
    refreshControls();
    try {
      const path = "/groups/" + group.id + (groupName ? "" : "/channels/" + channel);
      const updated = await groupRequest(owner, path, {name}, "PATCH");
      if (owner !== session) return;
      ++groupVersion;
      const current = groups.find(item => item.id === group.id);
      if (groupName) current.name = updated.name;
      else current.channels.find(item => item.id === updated.id).name = updated.name;
      input.value = updated.name;
      showGroups();
      status.textContent = groupName ? "Nome do grupo atualizado." : "Nome do canal atualizado.";
      await loadGroups(owner);
    } catch (error) {
      if (owner === session) status.textContent = error instanceof TypeError || error.name === "TimeoutError"
        ? "Falha na conexão. Confira o nome antes de tentar novamente." : error.message;
    } finally {
      if (owner === session) { groupBusy = false; refreshControls(); }
    }
  }
  el("group-rename-form").addEventListener("submit", rename);
  el("channel-rename-form").addEventListener("submit", rename);

  async function editPhoto(file) {
    const owner = session;
    const group = currentGroup();
    if (!owner || !group || groupBusy || state !== "online" || change || sending ||
        group.owner.toLowerCase() !== owner.name.toLowerCase()) return;
    groupBusy = true;
    refreshControls();
    const status = el("group-photo-status");
    status.textContent = file ? "Salvando foto…" : "Removendo foto…";
    try {
      const body = file ? await window.WavecoveAvatars.prepare(file) : undefined;
      if (session !== owner) return;
      const headers = {Authorization: "Bearer " + owner.token};
      if (body) headers["Content-Type"] = "image/png";
      const response = await fetch(window.WavecoveAvatars.groupPath(group.id), {method: body ? "PUT" : "DELETE",
        body, headers, credentials: "omit", redirect: "error", cache: "no-store", signal: AbortSignal.timeout(30000)});
      if (session !== owner) return;
      if (response.status === 401) { resetAccount("Sua sessão expirou. Entre novamente."); return; }
      if (!response.ok) throw Error("Não foi possível atualizar a foto do grupo.");
      photos.refreshGroup(group.id);
      status.textContent = body ? "Foto atualizada." : "Foto removida.";
    } catch (error) {
      if (session === owner) status.textContent = error instanceof TypeError || error.name === "TimeoutError"
        ? "Falha na conexão. Tente novamente." : error.message;
    } finally {
      if (session === owner) { groupBusy = false; refreshControls(); }
    }
  }
  el("group-photo-pick").addEventListener("click", () => el("group-photo-file").click());
  el("group-photo-file").addEventListener("change", event => {
    const file = event.target.files[0];
    event.target.value = "";
    if (file) void editPhoto(file);
  });
  el("group-photo-remove").addEventListener("click", () => void editPhoto(null));

  async function editGroup(event) {
    event.preventDefault();
    if (!session || groupBusy || state !== "online" || change || sending) return;
    const owner = session;
    const form = event.currentTarget;
    const creatingGroup = form === el("group-form");
    const addingMember = form === el("member-form");
    const group = currentGroup();
    if (!creatingGroup && !group) return;
    const input = form.querySelector("input");
    const name = input.value.trim();
    const status = el(addingMember ? "member-status" : "group-status");
    if (addingMember ? !namePattern.test(name.replace(/^@/, "")) : !name || Array.from(name).length > 48) {
      status.textContent = addingMember ? "Digite o ID de uma conta existente." : "Use de 1 a 48 caracteres no nome.";
      input.focus();
      return;
    }
    groupBusy = true;
    refreshControls();
    status.textContent = "";
    try {
      const path = creatingGroup ? "/groups" : "/groups/" + group.id + (addingMember ? "/members" : "/channels");
      const body = addingMember ? {username: name.replace(/^@/, "")} : {name};
      if (form === el("channel-form")) body.type = el("channel-type").value;
      const data = await groupRequest(owner, path, body);
      if (owner !== session) return;
      // A preceding catalog request may finish after this write.
      ++groupVersion;
      if (addingMember || creatingGroup) {
        const existing = groups.findIndex(item => item.id === data.id);
        if (existing === -1) groups.push(data);
        else groups[existing] = data;
      } else {
        const updated = groups.find(item => item.id === group.id);
        if (updated && !updated.channels.some(item => item.id === data.id)) updated.channels.push(data);
      }
      input.value = "";
      if (form === el("channel-form")) el("channel-type").value = "text";
      showGroups();
      if (addingMember) status.textContent = "@" + name.replace(/^@/, "") + " faz parte do grupo.";
      else {
        form.closest("details").open = false;
        requestChange(creatingGroup ? data.channels[0].id : data.id);
      }
      // Include changes other members made while this request was in flight.
      await loadGroups(owner);
    } catch (error) {
      if (owner === session) status.textContent = error instanceof TypeError || error.name === "TimeoutError" ?
        "Falha na conexão. Confira seus grupos antes de tentar novamente." : error.message;
    } finally {
      if (owner === session) { groupBusy = false; refreshControls(); }
    }
  }
  for (const id of ["group-form", "channel-form", "member-form"]) el(id).addEventListener("submit", editGroup);
  editor.addEventListener("input", () => {
    if (editor.value) drafts.set(channel, editor.value);
    else drafts.delete(channel);
    refreshControls();
  });
  editor.addEventListener("keydown", event => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
      event.preventDefault();
      if (!el("send-button").disabled) el("composer-form").requestSubmit();
    }
  });
  el("composer-form").addEventListener("submit", submitMessage);
  window.addEventListener("pagehide", () => { if (session || loginRequest) resetAccount(); });
  function fitDrawers() {
    el("channel-drawer").open = !compact.matches;
  }
  compact.addEventListener("change", fitDrawers);
  fitDrawers();
  setMode(false);
  refreshControls();
})();
