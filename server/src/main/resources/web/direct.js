(() => {
  "use strict";

  const namePattern = /^[A-Za-z0-9_]{3,24}$/;
  const timeFormat = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "short" });
  const pageSize = 50;
  let dispose = null, notify = null;

  function node(tag, text, className) {
    const element = document.createElement(tag);
    if (text !== undefined) element.textContent = text;
    if (className) element.className = className;
    return element;
  }

  function open({ username, token, onExpired, onBack }) {
    if (dispose) dispose();
    const lifetime = new AbortController();
    const dialog = document.createElement("main");
    dialog.className = "dm-dialog";
    dialog.setAttribute("aria-labelledby", "dm-title");
    // Only static markup is used here. Account names and messages are inserted as text.
    dialog.innerHTML = `
      <header class="dm-header"><div><h2 id="dm-title">Mensagens privadas</h2>
        <p class="dm-account-id"></p></div>
        <button class="dm-close" type="button">Voltar ao canal</button></header>
      <div class="dm-layout">
        <aside class="dm-sidebar" aria-label="Caixa de entrada">
          <form class="dm-open-form"><label for="dm-peer">Adicionar amigo</label>
            <div><input id="dm-peer" placeholder="@usuario" autocomplete="off" autocapitalize="none" maxlength="25" spellcheck="false" required>
            <button type="submit">Buscar</button></div></form>
          <p class="dm-search-status" role="status"></p>
          <div class="dm-person" hidden></div>
          <section class="dm-friends" hidden aria-label="Amigos">
            <h3>Amigos</h3><ul aria-label="Amigos adicionados"></ul>
          </section>
          <p class="dm-list-status" role="status"></p>
          <ul class="dm-threads" aria-label="Conversas"></ul>
        </aside>
        <section class="dm-thread" aria-labelledby="dm-heading">
          <div class="dm-thread-header"><h3 id="dm-heading" tabindex="-1">Escolha uma conversa</h3>
            <button type="button" class="dm-latest" hidden>Ir às recentes</button></div>
          <button type="button" class="dm-older" hidden>Mensagens anteriores</button>
          <div class="dm-feed">
            <canvas class="conversation-scene" aria-hidden="true"></canvas>
            <ol class="dm-history" tabindex="0" aria-label="Histórico da conversa"></ol>
          </div>
          <p class="dm-status" role="status"></p>
          <form class="dm-compose" hidden><label for="dm-text">Mensagem privada</label>
            <div class="dm-image-tools">
              <button type="button" class="dm-attach">Anexar imagem</button>
              <input type="file" class="dm-file" accept="image/png,image/jpeg" hidden>
              <label class="dm-once-label" title="A foto fica guardada até a primeira abertura. Ainda é possível capturar a tela." hidden><input type="checkbox" class="dm-once"> Visualização única</label>
            </div>
            <div class="dm-selected-image" hidden>
              <span></span><button type="button" class="dm-remove-image">Remover</button>
            </div>
            <div><textarea id="dm-text" rows="2" placeholder="Escreva uma mensagem…"></textarea>
            <button type="submit">Enviar</button></div></form>
        </section>
      </div>`;
    const find = selector => dialog.querySelector(selector);
    const recipient = find("#dm-peer");
    const list = find(".dm-threads");
    const history = find(".dm-history");
    const heading = find("#dm-heading");
    const notice = find(".dm-status");
    const listNotice = find(".dm-list-status");
    const older = find(".dm-older");
    const latest = find(".dm-latest");
    const composer = find(".dm-compose");
    const editor = find("#dm-text");
    const sendButton = composer.querySelector("button[type=submit]");
    const searchForm = find(".dm-open-form");
    const searchButton = searchForm.querySelector("button");
    const searchStatus = find(".dm-search-status");
    const person = find(".dm-person");
    const friendsPanel = find(".dm-friends");
    const friends = friendsPanel.querySelector("ul");
    const fileInput = find(".dm-file");
    const attach = find(".dm-attach");
    const once = find(".dm-once");
    const selectedImage = find(".dm-selected-image");
    const removeImage = find(".dm-remove-image");
    const drafts = new Map();
    const opened = new Set();
    let viewer = null;
    let stopScenery = null;
    let friendNames = [];
    let found = null, searchVersion = 0;
    let peer = "", generation = 0, page = [], browsing = false, pageBusy = false;
    let ready = false, readThrough = 0, readInFlight = false;
    let catalog = [], catalogBusy = false, catalogPending = false;
    let pendingId = 0, refreshAfterSend = false;
    let etag = "";
    find(".dm-account-id").textContent = "Seu ID: @" + username;

    function active(version) {
      return !lifetime.signal.aborted && version === generation;
    }

    async function request(path, body, headers = {}) {
      const timeout = AbortSignal.timeout(30000);
      const file = body instanceof File;
      const response = await fetch(path, {
        method: body ? "POST" : "GET",
        mode: "same-origin", credentials: "omit", redirect: "error", cache: "no-store",
        headers: { Authorization: "Bearer " + token, ...(body && !file ? { "Content-Type": "application/json" } : {}), ...headers },
        body: file ? body : body ? JSON.stringify(body) : undefined,
        signal: AbortSignal.any([lifetime.signal, timeout])
      });
      if (response.status === 401 && !lifetime.signal.aborted) {
        close();
        onExpired?.();
      }
      if (!response.ok && response.status !== 304) {
        const details = await response.json().catch(() => null);
        const failure = new Error(details?.error || "Não foi possível acessar as mensagens privadas.");
        failure.status = response.status;
        throw failure;
      }
      return response;
    }

    function report(error, destination) {
      if (lifetime.signal.aborted) return;
      destination.textContent = error instanceof TypeError || error.name === "TimeoutError"
        ? "Falha na conexão. Tente novamente." : error.message;
    }

    function controls() {
      const draft = drafts.get(peer.toLowerCase());
      const image = draft?.image;
      const count = Array.from(editor.value).length;
      composer.hidden = !ready;
      sendButton.disabled = !ready || !!draft?.sending || !image && (!editor.value.trim() || count > 2000);
      sendButton.textContent = draft?.sending ? "Enviando…" : image ? "Enviar imagem" : "Enviar";
      attach.disabled = once.disabled = removeImage.disabled = !!draft?.sending;
      editor.disabled = !!image;
      once.checked = image?.once || false;
      once.closest("label").hidden = selectedImage.hidden = !image;
      selectedImage.querySelector("span").textContent = image?.file.name || "";
      editor.setCustomValidity(!image && count > 2000 ? "Use até 2.000 caracteres." : "");
      if (!image && count > 2000) notice.textContent = "Use até 2.000 caracteres.";
      else if (notice.textContent === "Use até 2.000 caracteres.") notice.textContent = "";
    }

    function renderPerson() {
      person.hidden = !found;
      person.replaceChildren();
      if (!found) return;
      const name = found.username;
      const add = node("button", "Adicionar");
      add.type = "button";
      const saved = friendNames.some(friend => friend.username.toLowerCase() === name.toLowerCase());
      add.disabled = saved;
      if (saved) add.textContent = "Adicionado";
      add.addEventListener("click", async () => {
        add.disabled = true;
        try {
          const response = await request(path("friends", name), {});
          const friend = await response.json();
          if (lifetime.signal.aborted) return;
          friendNames = friendNames.filter(item => item.username !== friend.username).concat(friend);
          renderFriends();
          if (found?.username === name) searchStatus.textContent = "Amigo adicionado.";
        } catch (error) {
          if (found?.username === name) report(error, searchStatus);
          add.disabled = false;
        }
      });
      const start = node("button", "Conversar");
      start.type = "button";
      start.addEventListener("click", () => choose(name));
      person.append(node("strong", "@" + name), add, start);
    }

    function renderFriends() {
      friendsPanel.hidden = !friendNames.length;
      const items = [...friendNames].sort((a, b) => a.username.localeCompare(b.username));
      friends.replaceChildren(...items.map(({username: name}) => {
        const button = node("button", "@" + name);
        button.type = "button";
        button.addEventListener("click", () => choose(name));
        const li = node("li");
        li.append(button);
        return li;
      }));
      renderPerson();
    }

    async function loadFriends() {
      try {
        const response = await request("/direct/friends");
        const rows = await response.json();
        if (lifetime.signal.aborted) return;
        const known = new Map([...rows, ...friendNames].map(row => [row.username.toLowerCase(), row]));
        friendNames = [...known.values()];
        renderFriends();
      } catch (error) { report(error, searchStatus); }
    }

    async function search(event) {
      event.preventDefault();
      const name = recipient.value.trim().replace(/^@/, "");
      const version = ++searchVersion;
      found = null;
      renderPerson();
      if (!namePattern.test(name) || name.toLowerCase() === username.toLowerCase()) {
        searchStatus.textContent = "Digite o ID de outra conta.";
        return;
      }
      searchStatus.textContent = "Buscando…";
      searchButton.disabled = true;
      try {
        const response = await request(path("people", name));
        const match = await response.json();
        if (version !== searchVersion || lifetime.signal.aborted) return;
        found = match;
        searchStatus.textContent = "";
        renderPerson();
      } catch (error) {
        if (version === searchVersion) report(error, searchStatus);
      } finally {
        if (version === searchVersion) searchButton.disabled = false;
      }
    }

    function renderThreads() {
      const focusPeer = list.contains(document.activeElement) ? document.activeElement.dataset.peer : "";
      const fragment = document.createDocumentFragment();
      for (const item of catalog) {
        const button = node("button");
        button.type = "button";
        button.dataset.peer = item.peer;
        button.setAttribute("aria-current", String(item.peer.toLowerCase() === peer.toLowerCase()));
        button.append(node("strong", "@" + item.peer));
        if (item.unread) button.append(node("span", "Nova", "dm-unread"));
        button.append(node("small", item.preview));
        const li = node("li");
        li.append(button);
        fragment.append(li);
      }
      list.replaceChildren(fragment);
      if (focusPeer) [...list.querySelectorAll("button")].find(b => b.dataset.peer === focusPeer)?.focus();
    }

    function refreshIfBehind(id) {
      if (!peer || !Number.isSafeInteger(id) || id <= (page.at(-1)?.id || 0)) return;
      if (pageBusy) pendingId = Math.max(pendingId, id);
      else if (!browsing && atBottom()) void loadPage(false);
      else latest.hidden = false;
    }

    async function refreshCatalog() {
      if (lifetime.signal.aborted || document.hidden) return;
      if (catalogBusy) { catalogPending = true; return; }
      catalogBusy = true;
      try {
        const response = await request("/direct/threads", null, etag ? { "If-None-Match": etag } : {});
        if (response.status !== 304) {
          const rows = await response.json();
          if (lifetime.signal.aborted) return;
          etag = response.headers.get("ETag") || "";
          catalog = rows;
          renderThreads();
        }
        listNotice.textContent = catalog.length ? "" : "Nenhuma conversa ainda.";
        const row = catalog.find(t => t.peer.toLowerCase() === peer.toLowerCase());
        if (row) refreshIfBehind(row.latestId);
      } catch (error) { report(error, listNotice); }
      finally {
        catalogBusy = false;
        if (catalogPending) {
          catalogPending = false;
          void refreshCatalog();
        }
      }
    }

    function path(kind, name = peer) {
      return "/direct/" + kind + "/" + encodeURIComponent(name);
    }

    function atBottom() {
      return history.scrollHeight - history.scrollTop - history.clientHeight < 30;
    }

    function imageAction(message, mine) {
      const {image, id} = message;
      const consumed = image.opened || opened.has(id);
      if (image.viewOnce && (consumed || mine)) {
        return node("p", consumed ? "Imagem já visualizada" : message.text);
      }
      const button = node("button", image.viewOnce ? "Abrir imagem uma vez" : "Ver imagem", "dm-view-image");
      button.type = "button";
      button.dataset.imageId = String(id);
      button.addEventListener("click", () => void viewImage(message));
      return button;
    }

    function recordOpened(id) {
      opened.add(id);
      history.querySelector('[data-image-id="' + id + '"]')?.replaceWith(node("p", "Imagem já visualizada"));
    }

    async function viewImage({id, image}) {
      if (viewer) return;
      const version = generation;
      const modal = node("dialog", undefined, "dm-image-viewer");
      viewer = modal;
      const title = node("h3", image.viewOnce ? "Imagem de visualização única" : "Imagem");
      title.id = "dm-image-title";
      modal.setAttribute("aria-labelledby", title.id);
      const done = node("button", "Fechar imagem");
      done.type = "button";
      const status = node("p", "Abrindo imagem…");
      status.setAttribute("role", "status");
      const toolbar = node("div");
      toolbar.append(title, done);
      modal.append(toolbar, status);
      let url = null;
      done.addEventListener("click", () => modal.close());
      modal.addEventListener("close", () => {
        if (url) URL.revokeObjectURL(url);
        modal.remove();
        if (viewer === modal) viewer = null;
      }, {once: true});
      dialog.append(modal);
      if (image.viewOnce) {
        done.textContent = "Cancelar";
        status.classList.add("dm-once-warning");
        status.textContent = "Só dá para abrir esta foto uma vez. Se a conexão cair depois de confirmar, você pode perder a foto antes de vê-la.";
        const confirm = node("button", "Confirmar abertura", "dm-once-confirm");
        confirm.type = "button";
        modal.append(confirm);
        const accepted = new Promise(resolve => {
          confirm.addEventListener("click", () => resolve(true), {once: true});
          modal.addEventListener("close", () => resolve(false), {once: true});
        });
        modal.showModal();
        if (!await accepted || !active(version) || !modal.open) return;
        confirm.remove();
        done.textContent = "Fechar imagem";
        done.focus();
        status.textContent = "Abrindo imagem…";
      } else modal.showModal();
      try {
        const response = await request(path("images", id), image.viewOnce ? {} : null);
        if (image.viewOnce) recordOpened(id);
        const data = await response.blob();
        if (!active(version) || !modal.open) return;
        const preview = node("img");
        preview.alt = "Imagem enviada na conversa";
        url = URL.createObjectURL(data);
        preview.addEventListener("error", () => { status.textContent = "Não foi possível exibir a imagem."; }, {once: true});
        preview.src = url;
        status.textContent = "";
        modal.append(preview);
      } catch (error) {
        if (image.viewOnce && error.status === 410) recordOpened(id);
        if (modal.open) report(error, status);
      }
    }

    async function markRead() {
      const version = generation;
      const through = page.at(-1)?.id;
      if (!ready || readInFlight || browsing || !through || through <= readThrough ||
          document.hidden || !document.hasFocus() || !atBottom()) return;
      readInFlight = true;
      try {
        await request(path("read"), { through });
        if (!active(version)) return;
        readThrough = through;
        const row = catalog.find(t => t.peer.toLowerCase() === peer.toLowerCase());
        if (row?.unread && row.latestId <= through) { row.unread = false; renderThreads(); }
      } catch (error) { if (active(version)) report(error, notice); }
      finally {
        if (active(version)) {
          readInFlight = false;
          if (readThrough === through && page.at(-1)?.id > through) void markRead();
        }
      }
    }

    function messageLine(m) {
      const mine = m.sender.toLowerCase() === username.toLowerCase();
      const line = node("li", undefined, mine ? "dm-line dm-mine" : "dm-line");
      const meta = node("div", undefined, "dm-meta");
      const stamp = node("time", timeFormat.format(new Date(m.time)));
      stamp.dateTime = m.time;
      meta.append(node("strong", mine ? "Você" : "@" + m.sender), stamp);
      line.append(meta, m.image ? imageAction(m, mine) : node("p", m.text));
      return line;
    }

    // Fall back to history on a gap, a concurrent page load, or an old server.
    // IDs span every conversation, so only the server knows this pair's last ID.
    function appendCommitted(m, previousId, mine) {
      if (!ready || pageBusy || browsing || !m || m.image || !Number.isSafeInteger(m.id) || m.id <= 0 ||
          typeof m.text !== "string" || typeof m.time !== "string" || !Number.isFinite(Date.parse(m.time)) ||
          typeof m.sender !== "string" || typeof m.recipient !== "string" ||
          m.sender.toLowerCase() !== (mine ? username : peer).toLowerCase() ||
          m.recipient.toLowerCase() !== (mine ? peer : username).toLowerCase()) return false;
      const last = page.at(-1)?.id || 0;
      if (m.id <= last) return true;
      if (previousId !== last || !mine && !atBottom()) return false;
      page.push(m);
      history.append(messageLine(m));
      if (page.length > pageSize) {
        page.shift();
        history.firstElementChild.remove();
        older.hidden = false;
      }
      latest.hidden = true;
      notice.textContent = mine ? "" : "Novas mensagens recebidas.";
      history.scrollTop = history.scrollHeight;
      void markRead();
      return true;
    }

    async function loadPage(previous) {
      if (pageBusy || !peer) return;
      const version = generation;
      pageBusy = true;
      older.disabled = latest.disabled = true;
      try {
        const query = previous ? "?before=" + page[0].id : "";
        const response = await request(path("messages") + query, null, {"X-Wavecove-Direct-Images": "1"});
        const rows = await response.json();
        if (!active(version)) return;
        ready = true;
        if (previous && !rows.length) { older.hidden = true; return; }
        const wasReady = !composer.hidden;
        const latestSeen = page.at(-1)?.id || 0;
        browsing = previous;
        page = rows;
        const fragment = document.createDocumentFragment();
        for (const m of rows) fragment.append(messageLine(m));
        history.replaceChildren(fragment);
        older.hidden = rows.length < pageSize;
        latest.hidden = !previous;
        notice.textContent = rows.length ? "" : "Envie a primeira mensagem.";
        if (!previous && wasReady && rows.some(m => m.id > latestSeen && m.sender.toLowerCase() !== username.toLowerCase())) {
          notice.textContent = "Novas mensagens recebidas.";
        }
        controls();
        history.scrollTop = previous ? 0 : history.scrollHeight;
        void markRead();
      } catch (error) { if (active(version)) report(error, notice); }
      finally {
        if (active(version)) {
          pageBusy = false;
          older.disabled = latest.disabled = false;
          const next = pendingId;
          pendingId = 0;
          if (refreshAfterSend) {
            refreshAfterSend = false;
            void loadPage(false);
          } else refreshIfBehind(next);
        }
      }
    }

    function choose(name) {
      name = name.trim().replace(/^@/, "");
      if (!namePattern.test(name) || name.toLowerCase() === username.toLowerCase()) {
        listNotice.textContent = "Digite o nome de outra conta, com 3 a 24 letras, números ou _.";
        recipient.focus();
        return;
      }
      ++generation;
      peer = name;
      page = [];
      pageBusy = ready = browsing = readInFlight = refreshAfterSend = false;
      pendingId = 0;
      readThrough = 0;
      recipient.value = "";
      ++searchVersion;
      searchButton.disabled = false;
      found = null;
      searchStatus.textContent = "";
      renderPerson();
      history.replaceChildren();
      heading.textContent = "@" + name;
      notice.textContent = "Carregando conversa…";
      editor.value = drafts.get(name.toLowerCase())?.text || "";
      older.hidden = latest.hidden = true;
      renderThreads();
      controls();
      heading.focus();
      void loadPage(false);
    }

    editor.addEventListener("input", () => {
      const key = peer.toLowerCase();
      const draft = drafts.get(key) || {};
      draft.text = editor.value;
      drafts.set(key, draft);
      controls();
    });

    attach.addEventListener("click", () => fileInput.click());
    fileInput.addEventListener("change", () => {
      const file = fileInput.files[0];
      fileInput.value = "";
      if (!file || !ready) return;
      const mime = /\.png$/i.test(file.name) ? "image/png" : /\.jpe?g$/i.test(file.name) ? "image/jpeg" : "";
      if (!mime || file.size === 0 || file.size > 5_000_000) {
        notice.textContent = "Escolha uma imagem JPG ou PNG de até 5 MB.";
        return;
      }
      const key = peer.toLowerCase();
      const draft = drafts.get(key) || {text: editor.value};
      draft.image = {file, mime, once: false, id: crypto.randomUUID()};
      drafts.set(key, draft);
      notice.textContent = "";
      controls();
    });
    once.addEventListener("change", () => {
      const image = drafts.get(peer.toLowerCase())?.image;
      if (image) { image.once = once.checked; image.id = crypto.randomUUID(); }
    });
    removeImage.addEventListener("click", () => {
      delete drafts.get(peer.toLowerCase()).image;
      controls();
      editor.focus();
    });

    composer.addEventListener("submit", async event => {
      event.preventDefault();
      if (sendButton.disabled) return;
      const destination = peer;
      const key = peer.toLowerCase();
      const draft = drafts.get(key);
      const image = draft.image;
      const body = editor.value;
      // Keep the same id after an ambiguous response, so retrying cannot duplicate a saved message.
      if (!image && draft.lastText !== body) { draft.lastText = body; draft.id = crypto.randomUUID(); }
      draft.sending = true;
      controls();
      try {
        let saved = null, previousId = -1;
        if (image) {
          await request(path("images", destination) + "/" + image.id + "?once=" + image.once,
            image.file, {"Content-Type": image.mime});
        } else {
          const response = await request(path("messages", destination), { clientId: draft.id, text: body });
          const cursor = response.headers.get("X-Wavecove-Previous-Id");
          if (cursor !== null) {
            previousId = Number(cursor);
            saved = await response.json();
          }
        }
        if (lifetime.signal.aborted) return;
        if (image) delete draft.image;
        else {
          if (draft.text === body) draft.text = "";
          draft.lastText = draft.id = undefined;
        }
        if (key === peer.toLowerCase()) {
          editor.value = draft.text;
          if (pageBusy) refreshAfterSend = true;
          else if (!appendCommitted(saved, previousId, true)) await loadPage(false);
          if (key === peer.toLowerCase()) editor.focus();
        }
        void refreshCatalog();
      } catch (error) {
        if (key === peer.toLowerCase()) report(error, notice);
      } finally {
        draft.sending = false;
        if (!lifetime.signal.aborted) controls();
      }
    });
    editor.addEventListener("keydown", event => {
      if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        if (!sendButton.disabled) composer.requestSubmit();
      }
    });
    searchForm.addEventListener("submit", search);
    recipient.addEventListener("input", () => {
      ++searchVersion;
      searchButton.disabled = false;
      found = null;
      searchStatus.textContent = "";
      renderPerson();
    });
    list.addEventListener("click", event => {
      const button = event.target.closest("button");
      if (button) choose(button.dataset.peer);
    });
    older.addEventListener("click", () => void loadPage(true));
    latest.addEventListener("click", () => void loadPage(false));
    history.addEventListener("scroll", () => void markRead());
    window.addEventListener("focus", markRead, { signal: lifetime.signal });
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) { void refreshCatalog(); void markRead(); }
    }, { signal: lifetime.signal });
    const poll = setInterval(refreshCatalog, 7000);
    function close() {
      if (lifetime.signal.aborted) return;
      lifetime.abort();
      stopScenery?.();
      clearInterval(poll);
      token = "";
      drafts.clear();
      if (viewer?.open) viewer.close();
      dialog.remove();
      document.getElementById("channel-workspace").hidden = false;
      document.getElementById("open-dms").hidden = document.getElementById("add-friend").hidden = false;
      dispose = notify = null;
      onBack?.();
    }
    dispose = close;
    notify = (sender, id, delivery) => {
      if (document.hidden) return; // visibilitychange catches up when the tab returns.
      if (typeof sender === "string" && sender.toLowerCase() === peer.toLowerCase()) {
        if (delivery?.message?.id !== id || !appendCommitted(delivery?.message, delivery?.previousId, false))
          refreshIfBehind(id);
      }
      void refreshCatalog();
    };
    find(".dm-close").addEventListener("click", close);
    document.getElementById("channel-workspace").hidden = true;
    document.getElementById("open-dms").hidden = document.getElementById("add-friend").hidden = true;
    document.getElementById("chat-view").append(dialog);
    stopScenery = window.WavecoveConversationScene?.mount(find(".conversation-scene"), dialog, "cave");
    recipient.focus();
    void refreshCatalog();
    void loadFriends();
  }

  window.WavecoveDirect = Object.freeze({ open, close: () => dispose?.(), changed: (sender, id, delivery) => notify?.(sender, id, delivery) });
})();
