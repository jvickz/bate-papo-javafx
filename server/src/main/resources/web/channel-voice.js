(() => {
  "use strict";

  let view = null;
  let call = null;
  let roster = [];
  let notice = "";
  const links = new Map();
  const screenProtocol = typeof CompressionStream === "function" && typeof DecompressionStream === "function";
  const maxSignal = 10 * 1024, maxExpanded = 64 * 1024;

  async function unpackSignal(text) {
    if (text.length > maxSignal) throw Error("Sinal de mídia muito grande");
    const value = JSON.parse(text);
    if (typeof value.screenSdp !== "string") return value;
    const bytes = Uint8Array.from(atob(value.screenSdp), ch => ch.charCodeAt(0));
    const reader = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("deflate")).getReader();
    const chunks = [];
    let total = 0;
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.length;
      if (total > maxExpanded) { await reader.cancel(); throw Error("Descrição excessiva"); }
      chunks.push(part.value);
    }
    return JSON.parse(await new Blob(chunks).text());
  }

  function button(text, action) {
    const node = document.createElement("button");
    node.type = "button";
    node.className = "quiet-button";
    node.textContent = text;
    node.addEventListener("click", action);
    return node;
  }

  function draw() {
    if (!view?.mount) return;
    const mount = view.mount;
    const panel = document.createElement("section");
    panel.className = "conference-controls";
    panel.setAttribute("aria-label", "Chamada do canal");
    const top = document.createElement("header");
    top.className = "conference-heading";
    const title = document.createElement("h2");
    title.textContent = "Chamada do canal";
    top.append(title);
    const joined = Boolean(call?.ice);
    if (joined) {
      const names = [...new Set([view.username, ...roster])];
      const count = document.createElement("span");
      count.className = "conference-count";
      count.textContent = names.length + (names.length === 1 ? " pessoa" : " pessoas");
      top.append(count);
      const tiles = document.createElement("ul");
      tiles.className = "conference-people";
      tiles.setAttribute("aria-label", "Pessoas na chamada");
      for (const name of names) {
        const tile = document.createElement("li");
        tile.dataset.peer = name;
        const label = document.createElement("strong");
        label.textContent = "@" + name;
        tile.append(view.avatar(name), label);
        if (name === view.username) {
          const own = document.createElement("span");
          own.className = "conference-self";
          own.textContent = call.muted ? "Você · microfone silenciado" : "Você";
          tile.append(own);
        }
        tiles.append(tile);
      }
      panel.append(tiles);
    }
    panel.prepend(top);
    const info = document.createElement("p");
    info.role = "status";
    info.textContent = notice;
    if (info.textContent) panel.append(info);
    const actions = document.createElement("div");
    actions.className = "conference-actions";
    if (!call) {
      actions.append(button("Entrar na chamada", join));
    } else {
      if (call.stream) actions.append(button(call.muted ? "Ativar microfone" : "Silenciar", () => {
        call.muted = !call.muted;
        for (const track of call.stream.getAudioTracks()) track.enabled = !call.muted;
        draw();
      }));
      actions.append(button("Sair da chamada", () => leave(true)));
      if (call.ice && screenProtocol && navigator.mediaDevices?.getDisplayMedia) {
        const control = button(call.screen ? "Parar compartilhamento" : "Compartilhar tela",
          () => call?.screen ? stopScreen(call) : confirmShare());
        control.disabled = call.picking;
        if (call.screen) {
          const audience = document.createElement("p");
          audience.className = "conference-audience";
          audience.role = call.arrivals ? "alert" : "status";
          audience.textContent = call.arrivals || "Você está compartilhando a tela. Quem entrar na chamada também poderá vê-la.";
          panel.append(audience);
          control.classList.add("conference-stop");
          actions.prepend(control);
        } else actions.append(control);
      }
      if ([...links.values()].some(link => link.blocked)) actions.append(button("Ouvir chamada", async () => {
        for (const link of links.values()) {
          try { await link.audio.play(); link.blocked = false; } catch { link.blocked = true; }
        }
        draw();
      }));
    }
    panel.append(actions);
    const previous = mount.querySelector(".conference-controls");
    if (previous) previous.replaceWith(panel);
    else mount.prepend(panel);
    let gallery = mount.querySelector(".conference-screens");
    if (!gallery) {
      gallery = document.createElement("div");
      gallery.className = "conference-screens";
      mount.append(gallery);
    }
    const screens = new Map();
    if (call?.screen) screens.set(view.username, call.screen);
    for (const link of links.values()) {
      if (link.sharing && link.media.getVideoTracks().length) screens.set(link.name, link.media);
    }
    for (const item of [...gallery.children]) {
      const video = item.querySelector("video");
      if (screens.get(item.dataset.owner) === video.srcObject) screens.delete(item.dataset.owner);
      else { video.srcObject = null; item.remove(); }
    }
    for (const [name, stream] of screens) {
      const item = document.createElement("figure");
      item.dataset.owner = name;
      const label = document.createElement("figcaption");
      label.textContent = name === view.username ? "Sua tela" : "Tela de @" + name;
      const video = document.createElement("video");
      video.autoplay = video.muted = video.playsInline = video.controls = true;
      video.setAttribute("aria-label", label.textContent);
      video.srcObject = stream;
      item.append(label, video);
      gallery.append(item);
    }
    gallery.hidden = !gallery.childElementCount;
  }

  function closeLink(id) {
    const link = links.get(id);
    if (!link) return;
    links.delete(id);
    clearTimeout(link.recovery);
    link.pc.close();
    link.audio.pause();
    link.audio.srcObject = null;
    link.media.getTracks().forEach(track => track.stop());
  }

  function leave(notify, message = "") {
    const old = call;
    call = null;
    roster = [];
    if (old) {
      clearTimeout(old.timer);
      clearTimeout(old.refreshTimer);
      old.confirmation?.close();
      old.stream?.getTracks().forEach(track => track.stop());
      old.screen?.getTracks().forEach(track => track.stop());
      for (const id of [...links.keys()]) closeLink(id);
      if (notify && old.sent) old.send({type: "confleave", id: old.id, channel: old.channel});
    }
    notice = message;
    draw();
  }

  async function join() {
    if (call || !view) return;
    const current = {id: crypto.randomUUID(), channel: view.channel, send: view.send, muted: false};
    call = current;
    notice = "Aguardando microfone…";
    draw();
    try {
      const stream = await navigator.mediaDevices.getUserMedia({audio: true});
      if (current !== call) { stream.getTracks().forEach(track => track.stop()); return; }
      current.stream = stream;
      current.sent = true;
      notice = "Entrando na chamada…";
      current.timer = setTimeout(() => {
        if (current === call) leave(true, "O servidor demorou para responder.");
      }, 20000);
      draw();
      current.send({type: "confjoin", id: current.id, channel: current.channel, text: screenProtocol ? "screen-v1" : undefined});
    } catch {
      if (current === call) leave(false, "Verifique o microfone e a permissão do navegador.");
    }
  }

  function signal(link, payload) {
    if (links.get(link.id) === link && call)
      call.send({type: "confsignal", id: link.id, channel: call.channel, text: JSON.stringify(payload)});
  }

  async function sendDescription(link) {
    const description = link.pc.localDescription.toJSON();
    const json = JSON.stringify(description);
    if (!link.screen || json.length < 4096) { signal(link, description); return; }
    const blob = new Blob([json]);
    if (blob.size > maxExpanded) throw Error("Descrição excessiva");
    const compressed = await new Response(blob.stream().pipeThrough(new CompressionStream("deflate"))).arrayBuffer();
    const packed = {screenSdp: btoa(String.fromCharCode(...new Uint8Array(compressed)))};
    if (JSON.stringify(packed).length > maxSignal) throw Error("Descrição excessiva");
    signal(link, packed);
  }

  // A stationary tab can otherwise leave the receiver waiting for a dropped
  // first update. Request regular refreshes only while a new sender warms up.
  const displayRate = {ideal: 30};

  function refreshOnStart(current, track) {
    if (!track.applyConstraints || current.screen?.getVideoTracks()[0] !== track) return;
    clearTimeout(current.refreshTimer);
    track.applyConstraints({frameRate: {...displayRate, min: 24}}).catch(() => {});
    current.refreshTimer = setTimeout(() => {
      if (current.screen?.getVideoTracks()[0] === track && track.readyState === "live")
        track.applyConstraints({frameRate: displayRate}).catch(() => {});
    }, 3000);
  }

  async function preserveResolution(sender) {
    try {
      const parameters = sender.getParameters();
      // Keep small text readable. Let the encoder reduce frame rate under pressure.
      parameters.degradationPreference = "maintain-resolution";
      await sender.setParameters(parameters);
    } catch {
      // Optional tuning must never drop the peer or its audio.
    }
  }

  async function updateScreen(link) {
    if (!link.screen || !link.started || !call) return;
    const stream = call.screen;
    const track = stream?.getVideoTracks()[0] || null;
    if (link.videoSender) await link.videoSender.replaceTrack(track);
    else if (track) link.videoSender = link.pc.addTrack(track, stream);
    if (track && call && !link.announced) {
      refreshOnStart(call, track);
      await preserveResolution(link.videoSender);
    }
    if (link.announced !== !!track) {
      link.announced = !!track;
      signal(link, {screen: track ? "started" : "stopped"});
    }
  }

  function stopScreen(current) {
    if (!current?.screen) return;
    clearTimeout(current.refreshTimer);
    current.screen.getTracks().forEach(track => track.stop());
    current.screen = null;
    current.arrivals = "";
    for (const link of links.values()) enqueue(link, () => updateScreen(link));
    draw();
  }

  function confirmShare() {
    const current = call;
    if (!current?.ice || current.picking || current.screen || current.confirmation) return;
    const dialog = document.createElement("dialog");
    current.confirmation = dialog;
    dialog.className = "conference-confirm";
    dialog.setAttribute("aria-labelledby", "conference-confirm-title");
    dialog.setAttribute("aria-describedby", "conference-confirm-text");
    const title = document.createElement("h2");
    title.id = "conference-confirm-title";
    title.textContent = "Compartilhar tela na chamada do grupo";
    const text = document.createElement("p");
    text.id = "conference-confirm-text";
    text.textContent = "Todos na chamada, inclusive quem entrar depois, poderão ver o que você compartilhar. Se escolher o monitor inteiro, oculte notificações e janelas privadas.";
    const actions = document.createElement("div");
    const cancel = button("Cancelar", () => dialog.close());
    const choose = button("Escolher tela", () => {
      dialog.close();
      if (call === current) share();
    });
    choose.className = "primary";
    actions.append(cancel, choose);
    dialog.append(title, text, actions);
    dialog.addEventListener("close", () => {
      current.confirmation = null;
      dialog.remove();
    }, {once: true});
    view.mount.append(dialog);
    dialog.showModal();
  }

  async function share() {
    const current = call;
    if (!current?.ice || current.picking || current.screen) return;
    current.picking = true;
    current.arrivals = "";
    draw();
    try {
      const stream = await navigator.mediaDevices.getDisplayMedia({
        video: {frameRate: displayRate}, audio: false
      });
      const track = stream.getVideoTracks()[0];
      if (call !== current || !track || track.readyState === "ended") {
        stream.getTracks().forEach(item => item.stop());
        return;
      }
      if ("contentHint" in track) track.contentHint = "detail";
      current.screen = stream;
      notice = "";
      track.addEventListener("ended", () => { if (call === current && current.screen === stream) stopScreen(current); }, {once: true});
      for (const link of links.values()) enqueue(link, () => updateScreen(link));
    } catch (error) {
      if (current === call && error.name !== "NotAllowedError") notice = "Não foi possível compartilhar essa tela.";
    } finally {
      current.picking = false;
      if (current === call) draw();
    }
  }

  function enqueue(link, work) {
    link.operations = link.operations.then(async () => {
      if (links.get(link.id) === link) await work();
    }).catch(() => {
      if (links.get(link.id) === link) {
        closeLink(link.id);
        notice = "Falha no áudio de " + link.name + ". Saia e entre novamente para reconectar.";
        draw();
      }
    });
  }

  function checkConnection(link) {
    if (links.get(link.id) !== link) return;
    const pc = link.pc;
    if (pc.connectionState === "connected") {
      clearTimeout(link.recovery);
      link.recovery = null;
      link.restarts = 0;
      return;
    }
    if (link.recovery || !link.started || !pc.remoteDescription || pc.connectionState === "closed") return;

    // Let the offerer retry first. The answerer also recovers with older clients.
    const grace = pc.connectionState === "disconnected" ? 1500 : 4000;
    const delay = link.restarts ? 5000 : grace + (link.polite ? 2500 : 0);
    link.recovery = setTimeout(() => {
      link.recovery = null;
      if (links.get(link.id) !== link || pc.connectionState === "connected") return;
      if (link.restarts >= 2) {
        notice = "Falha na conexão com " + link.name + ". Saia e entre novamente para reconectar.";
        closeLink(link.id);
        draw();
        return;
      }
      link.restarts++;
      // Restart only the transport. Preserve the microphone and any active share.
      pc.restartIce();
      checkConnection(link);
    }, delay);
  }

  function addPeer(event) {
    if (!call?.ice || links.has(event.id)) return;
    const pc = new RTCPeerConnection({iceServers: call.ice});
    const audio = new Audio();
    audio.autoplay = true;
    if (!["offer", "answer", "offer-screen", "answer-screen"].includes(event.text)) { pc.close(); return; }
    const link = {pc, audio, id: event.id, name: event.name, polite: event.text.startsWith("answer"),
      screen: event.text.endsWith("-screen"), started: event.text.startsWith("offer"), announced: false,
      media: new MediaStream(), pending: [], operations: Promise.resolve(), recovery: null, restarts: 0};
    links.set(event.id, link);
    pc.onicecandidate = ({candidate}) => {
      // A compressed description must reach the remote peer before its ICE candidates.
      if (candidate) enqueue(link, () => signal(link, candidate.toJSON()));
    };
    pc.ontrack = ({track, streams, receiver}) => {
      if (link.screen && (track.kind === "video" || streams.some(stream => stream.id === "wavecove-screen"))) {
        if (track.kind === "video" && receiver && "jitterBufferTarget" in receiver) {
          try { receiver.jitterBufferTarget = 0; } catch { /* Keep adaptive buffering. */ }
        }
        for (const old of link.media.getTracks().filter(item => item.kind === track.kind)) link.media.removeTrack(old);
        link.media.addTrack(track);
        track.onended = () => { link.media.removeTrack(track); draw(); };
        draw();
        return;
      }
      if (track.kind !== "audio") return;
      audio.srcObject = new MediaStream([track]);
      audio.play().catch(() => { if (links.has(link.id)) { link.blocked = true; draw(); } });
    };
    pc.onconnectionstatechange = () => checkConnection(link);
    pc.onnegotiationneeded = () => enqueue(link, async () => {
      if (!link.started || pc.signalingState !== "stable") return;
      await pc.setLocalDescription(await pc.createOffer());
      await sendDescription(link);
    });
    for (const track of call.stream.getAudioTracks()) pc.addTrack(track, call.stream);
    if (call.screen) enqueue(link, () => updateScreen(link));
  }

  async function applySignal(link, data) {
    const pc = link.pc;
    if (link.screen && ["started", "stopped"].includes(data.screen)) {
      link.sharing = data.screen === "started";
      draw();
      return;
    }
    if ("candidate" in data) {
      if (!data.candidate || link.ignoreOffer) return;
      if (pc.remoteDescription) await pc.addIceCandidate(data);
      else if (link.pending.length < 128) link.pending.push(data);
      return;
    }
    if (!["offer", "answer"].includes(data.type) || typeof data.sdp !== "string" ||
        (link.screen ? /^m=(?!(?:audio|video) )/m : /^m=(?!audio )/m).test(data.sdp)) throw Error("Oferta de mídia inválida");
    link.ignoreOffer = data.type === "offer" && pc.signalingState !== "stable" && !link.polite;
    if (link.ignoreOffer) return;
    await pc.setRemoteDescription(data);
    for (const candidate of link.pending.splice(0)) await pc.addIceCandidate(candidate);
    if (data.type === "offer") {
      await pc.setLocalDescription(await pc.createAnswer());
      await sendDescription(link);
      if (!link.started) {
        link.started = true;
        await updateScreen(link);
      }
    }
    checkConnection(link);
  }

  window.WavecoveVoice = {
    configure(next) {
      if (!next?.channel || !next.mount) { this.reset(); return; }
      if (view && (view.channel !== next.channel || view.username !== next.username)) this.reset();
      view = next;
      draw();
    },
    receive(event) {
      if (!view || view.channel !== event.channel) return;
      if (event.type === "confroster" && call) {
        const previous = roster;
        roster = event.users || [];
        if (call.screen || call.picking) {
          const added = roster.filter(name => name !== view.username && !previous.includes(name));
          if (added.length) {
            call.arrivals = added.map(name => "@" + name).join(", ") + (added.length === 1
              ? " entrou na chamada e pode ver sua tela." : " entraram na chamada e podem ver sua tela.");
          } else if (previous.some(name => !roster.includes(name))) call.arrivals = "";
        }
        draw();
        for (const name of roster) if (!previous.includes(name)) view.refreshAvatar(name);
        return;
      }
      if (!call) return;
      if (event.type === "confready" && event.id === call.id) {
        clearTimeout(call.timer);
        call.ice = JSON.parse(event.text).iceServers;
        notice = "";
        draw();
      } else if (event.type === "confpeer") {
        try { addPeer(event); } catch { leave(true, "O navegador não conseguiu iniciar o áudio."); }
      } else if (event.type === "confleft") { closeLink(event.id); draw(); }
      else if (event.type === "confsignal" && links.has(event.id)) {
        const link = links.get(event.id);
        enqueue(link, async () => applySignal(link, link.screen ? await unpackSignal(event.text) : JSON.parse(event.text)));
      } else if (["conferror", "confended"].includes(event.type) && event.id === call.id)
        leave(false, event.text);
    },
    leave() { leave(true); },
    reset() {
      const mount = view?.mount;
      view = null;
      roster = [];
      leave(false);
      mount?.replaceChildren();
    }
  };
})();
