(() => {
  "use strict";

  let view = null;
  let call = null;
  let roster = [];
  let notice = "";
  const links = new Map();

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
    const title = document.createElement("strong");
    title.textContent = "Chamada do canal";
    panel.append(title);
    const info = document.createElement("p");
    info.role = "status";
    info.textContent = notice || (roster.length ? roster.join(", ") : "Ninguém em chamada");
    panel.append(info);
    if (!call) {
      panel.append(button(roster.length ? "Participar da chamada" : "Iniciar chamada", join));
    } else {
      if (call.stream) panel.append(button(call.muted ? "Ativar microfone" : "Silenciar", () => {
        call.muted = !call.muted;
        for (const track of call.stream.getAudioTracks()) track.enabled = !call.muted;
        draw();
      }));
      panel.append(button("Sair da chamada", () => leave(true)));
      if ([...links.values()].some(link => link.blocked)) panel.append(button("Ouvir chamada", async () => {
        for (const link of links.values()) {
          try { await link.audio.play(); link.blocked = false; } catch { link.blocked = true; }
        }
        draw();
      }));
    }
    mount.replaceChildren(panel);
  }

  function closeLink(id) {
    const link = links.get(id);
    if (!link) return;
    links.delete(id);
    link.pc.close();
    link.audio.pause();
    link.audio.srcObject = null;
  }

  function leave(notify, message = "") {
    const old = call;
    call = null;
    if (old) {
      clearTimeout(old.timer);
      old.stream?.getTracks().forEach(track => track.stop());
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
      current.send({type: "confjoin", id: current.id, channel: current.channel});
    } catch {
      if (current === call) leave(false, "Verifique o microfone e a permissão do navegador.");
    }
  }

  function signal(link, payload) {
    if (links.get(link.id) === link && call)
      call.send({type: "confsignal", id: link.id, channel: call.channel, text: JSON.stringify(payload)});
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

  function addPeer(event) {
    if (!call?.ice || links.has(event.id)) return;
    const pc = new RTCPeerConnection({iceServers: call.ice});
    const audio = new Audio();
    audio.autoplay = true;
    const link = {pc, audio, id: event.id, name: event.name, polite: event.text === "answer", pending: [], operations: Promise.resolve()};
    links.set(event.id, link);
    pc.onicecandidate = ({candidate}) => {
      if (candidate) signal(link, candidate.toJSON());
    };
    pc.ontrack = ({track}) => {
      audio.srcObject = new MediaStream([track]);
      audio.play().catch(() => { if (links.has(link.id)) { link.blocked = true; draw(); } });
    };
    pc.onconnectionstatechange = () => {
      if (pc.connectionState === "failed" && links.get(link.id) === link) {
        notice = "Falha na conexão com " + link.name + ".";
        closeLink(link.id);
        draw();
      }
    };
    for (const track of call.stream.getAudioTracks()) pc.addTrack(track, call.stream);
    if (event.text === "offer") enqueue(link, async () => {
      await pc.setLocalDescription(await pc.createOffer());
      signal(link, pc.localDescription.toJSON());
    });
  }

  async function applySignal(link, data) {
    const pc = link.pc;
    if ("candidate" in data) {
      if (!data.candidate || link.ignoreOffer) return;
      if (pc.remoteDescription) await pc.addIceCandidate(data);
      else if (link.pending.length < 128) link.pending.push(data);
      return;
    }
    if (!["offer", "answer"].includes(data.type) || typeof data.sdp !== "string" ||
        /^m=(?!audio )/m.test(data.sdp)) throw Error("Oferta de voz inválida");
    link.ignoreOffer = data.type === "offer" && pc.signalingState !== "stable" && !link.polite;
    if (link.ignoreOffer) return;
    await pc.setRemoteDescription(data);
    for (const candidate of link.pending.splice(0)) await pc.addIceCandidate(candidate);
    if (data.type === "offer") {
      await pc.setLocalDescription(await pc.createAnswer());
      signal(link, pc.localDescription.toJSON());
    }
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
      if (event.type === "confroster") { roster = event.users || []; draw(); return; }
      if (!call) return;
      if (event.type === "confready" && event.id === call.id) {
        clearTimeout(call.timer);
        call.ice = JSON.parse(event.text).iceServers;
        notice = "";
        draw();
      } else if (event.type === "confpeer") {
        try { addPeer(event); } catch { leave(true, "O navegador não conseguiu iniciar o áudio."); }
      } else if (event.type === "confleft") closeLink(event.id);
      else if (event.type === "confsignal" && links.has(event.id)) {
        const link = links.get(event.id);
        enqueue(link, () => applySignal(link, JSON.parse(event.text)));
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
