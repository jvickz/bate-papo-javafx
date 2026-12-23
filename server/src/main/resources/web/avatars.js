(() => {
  "use strict";

  function cache(token, changed) {
    const entries = new Map();
    const queue = new Set();
    const lifetime = new AbortController();
    let busy = 0;

    function paint(slot, url) {
      const img = slot.firstElementChild;
      if (!url) { img?.remove(); return; }
      if (img?.src === url) return;
      const photo = document.createElement("img");
      photo.alt = "";
      photo.addEventListener("error", () => photo.remove(), {once: true});
      photo.src = url;
      slot.replaceChildren(photo);
    }

    async function read(entry) {
      entry.loading = true;
      busy++;
      try {
        const headers = {Authorization: "Bearer " + token};
        if (entry.etag) headers["If-None-Match"] = entry.etag;
        const response = await fetch(entry.path, {headers, credentials: "omit", cache: "no-store", redirect: "error",
          signal: AbortSignal.any([lifetime.signal, AbortSignal.timeout(15000)])});
        if (response.status === 304) return;
        let photo = null;
        if (response.status === 200 && response.headers.get("Content-Type")?.split(";")[0] === "image/png") {
          photo = await response.blob();
          if (photo.size > 65536) return;
        } else if (![204, 403, 404].includes(response.status)) return;
        if (lifetime.signal.aborted || entries.get(entry.path) !== entry) return;
        const previous = entry.url;
        entry.url = photo ? URL.createObjectURL(photo) : "";
        entry.etag = photo ? response.headers.get("ETag") : null;
        for (const slot of document.querySelectorAll(".wave-avatar")) {
          if (slot.dataset.path === entry.path) paint(slot, entry.url);
        }
        if (previous) URL.revokeObjectURL(previous);
        changed(entry.path);
      } catch { /* Keep the current photo or initials until the next refresh. */ }
      finally {
        busy--;
        entry.loading = false;
        entry.checked = Date.now();
        if (entry.repeat && !lifetime.signal.aborted) queue.add(entry);
        entry.repeat = false;
        pump();
      }
    }

    function pump() {
      while (busy < 3 && queue.size && !lifetime.signal.aborted) {
        const entry = queue.values().next().value;
        queue.delete(entry);
        void read(entry);
      }
    }

    function refresh(path, force = false) {
      const entry = entries.get(path);
      if (!entry || lifetime.signal.aborted) return;
      if (entry.loading) { if (force) entry.repeat = true; return; }
      if (!force && Date.now() - entry.checked < 30000) return;
      queue.add(entry);
      pump();
    }

    function picture(path, name) {
      const slot = document.createElement("span");
      slot.className = "wave-avatar";
      slot.setAttribute("aria-hidden", "true");
      slot.dataset.path = path;
      const words = name.trim().split(/\s+/u);
      slot.dataset.initials = [words[0], ...(words.length > 1 ? [words.at(-1)] : [])]
        .map(word => Array.from(word)[0]).join("").toLocaleUpperCase("pt-BR");
      if (!entries.has(path)) entries.set(path, {path, checked: 0, url: ""});
      paint(slot, entries.get(path).url);
      refresh(path);
      return slot;
    }

    function refreshVisible() {
      if (document.hidden) return;
      const slots = [...document.querySelectorAll(".wave-avatar")];
      const attached = new Set(slots.map(slot => slot.dataset.path));
      const visible = new Set(slots.filter(slot => slot.offsetWidth).map(slot => slot.dataset.path));
      for (const [path, entry] of entries) {
        if (visible.has(path)) refresh(path);
        else if (!attached.has(path) && !entry.loading && !queue.has(entry) && Date.now() - entry.checked > 60000) {
          if (entry.url) URL.revokeObjectURL(entry.url);
          entries.delete(path);
        }
      }
    }
    const timer = setInterval(refreshVisible, 30000);
    document.addEventListener("visibilitychange", refreshVisible, {signal: lifetime.signal});
    return {
      profile: name => picture("/profiles/" + encodeURIComponent(name) + "/avatar", name),
      refreshProfile: name => refresh("/profiles/" + encodeURIComponent(name) + "/avatar", true),
      group: group => picture(groupPath(group.id), group.name),
      hasGroup: id => !!entries.get(groupPath(id))?.url,
      refreshGroup: id => refresh(groupPath(id), true),
      close() {
        lifetime.abort();
        clearInterval(timer);
        queue.clear();
        for (const entry of entries.values()) if (entry.url) URL.revokeObjectURL(entry.url);
        entries.clear();
        token = "";
      }
    };
  }

  function groupPath(id) { return "/groups/" + encodeURIComponent(id) + "/avatar"; }

  async function prepare(file) {
    if (file.size > 8 * 1024 * 1024) throw Error("Escolha uma imagem de até 8 MB.");
    const signature = new Uint8Array(await file.slice(0, 8).arrayBuffer());
    const png = [137,80,78,71,13,10,26,10].every((v, i) => signature[i] === v);
    const jpeg = signature[0] === 255 && signature[1] === 216 && signature[2] === 255;
    if (!png && !jpeg) throw Error("Escolha uma imagem JPG ou PNG.");
    const url = URL.createObjectURL(file.slice(0, file.size, png ? "image/png" : "image/jpeg"));
    try {
      const image = new Image();
      await new Promise((resolve, reject) => {
        image.onload = resolve;
        image.onerror = () => reject(Error("Não foi possível abrir essa imagem."));
        image.src = url;
      });
      const w = image.naturalWidth, h = image.naturalHeight;
      if (Math.max(w, h) > 16384 || w * h > 32000000) throw Error("Escolha uma imagem de até 32 megapixels e 16.384 pixels por lado.");
      const side = Math.min(w, h);
      const canvas = document.createElement("canvas");
      canvas.width = canvas.height = 96;
      const context = canvas.getContext("2d");
      context.imageSmoothingQuality = "high";
      context.drawImage(image, (w - side) / 2, (h - side) / 2, side, side, 0, 0, 96, 96);
      const blob = await new Promise(resolve => canvas.toBlob(resolve, "image/png"));
      if (!blob || blob.size > 65536) throw Error("Não foi possível preparar a imagem.");
      return blob;
    } finally { URL.revokeObjectURL(url); }
  }

  window.WavecoveAvatars = Object.freeze({cache, groupPath, prepare});
})();
