// Shared canvas lifecycle for the public sea and the private cave.
(() => {
  "use strict";

  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  const pixels = [
    ".....................aaaa",
    ".....................aaaaaaaa",
    ".....................lllllll",
    ".....................llll",
    ".....................mn",
    "....................tmn",
    "....................tmn",
    "...................tsmn",
    "..................tssmn",
    ".................tss.mn",
    "................tsss.mn.z",
    "................tccs.mn.z",
    "...............tccss.mn.vz",
    "..............tccsss.mn.vvz",
    ".............tccssss.mn.vvvz",
    "............tccsssss.mn.vvvvz",
    "...........tccssssss.mn.wwwwvz",
    "...........tccsiiiii.mn.wwwwvvz",
    "..........tccsiiiiii.mn.wwwwvvvz",
    ".........tccsiiiiiii.mn.wwwwvvvvz",
    "........tccsiiiiiiii.mn.wwwwvvvvvz",
    ".......tccsiiiiiiiii.mn.wwwwvvvvvvz",
    "......tccsiiiiiiiiii.mn.wwwwxxxxxxxz",
    "......tccsiiiiiiiiii.mn.wwwwxxxxxxxxz",
    ".....ttttttttttttttt.mn.wwwwxxxxxxxxxz",
    "...................ooon.zzzzzzzzzzzzzzz",
    ".................ooooooooooooooo",
    ".m.......nnnnnnnnnndaadlllldaaddnnnnn.....mm",
    ".mmmmmmmmmm.........dddaaaadddd.......nnnnn",
    "oolllllllllllllllllllllllllllllllllllllllooo",
    "...ddoooooooooooooooooooooooooooooooooodd",
    "....ddrrrrrrrdddddddddrrrrrrrrrrrddddddd",
    ".....rddddddddddrrrrrrrrrrrrrrrrrrrrrr",
    ".......rrhhhhhhhhhhhhhhhhhhhhhhhhhrr",
    "..........hhhhhhhhhhhhhhhhhhhhhhh",
    ".............hhhhhhhhhhhhhhhh"
  ];
  const colors = {
    a: "#edb66c", l: "#ffdda1", m: "#ab8667", n: "#695958", t: "#f4ebce", c: "#e8dec1", s: "#d8d0b6", i: "#b7bbae",
    v: "#849f9e", w: "#b4c5b6", x: "#66888c", z: "#9ab9b0", o: "#ac7859", d: "#764e45", r: "#593d3e", h: "#322d38"
  };
  const boat = document.createElement("canvas");
  boat.width = Math.max(...pixels.map(row => row.length));
  boat.height = pixels.length;
  const sprite = boat.getContext("2d");
  for (const [y, row] of pixels.entries()) {
    for (const [x, pixel] of Array.from(row).entries()) {
      if (!colors[pixel]) continue;
      sprite.fillStyle = colors[pixel];
      sprite.fillRect(x, y, 1, 1);
    }
  }

  function drawOcean(g, w, h, phase) {
    const horizon = Math.round(h * .61);
    const moonX = Math.round(w * .77), moonY = Math.round(h * .32);
    const block = (color, x, y, width, height) => {
      g.fillStyle = color;
      g.fillRect(Math.round(x), Math.round(y), width, height);
    };
    const ridge = (color, edge) => {
      g.fillStyle = color;
      g.beginPath();
      for (const [x, offset] of edge) g.lineTo(Math.round(x * w), Math.round(horizon - offset * h));
      g.closePath();
      g.fill();
    };
    const sky = g.createLinearGradient(0, 0, 0, horizon);
    sky.addColorStop(0, "#091424");
    sky.addColorStop(.54, "#142437");
    sky.addColorStop(.86, "#263e50");
    sky.addColorStop(1, "#374e58");
    block(sky, 0, 0, w, horizon);
    const haze = g.createRadialGradient(moonX, moonY, 1, moonX, moonY, Math.max(2, Math.min(w, h) * .25));
    haze.addColorStop(0, "#98d2d235");
    haze.addColorStop(1, "#659eb400");
    block(haze, 0, 0, w, horizon);
    for (let i = 0; i < 53; i++) {
      const x = ((i * .61803398875 + .13) % 1) * w;
      const y = ((i * .37157008664 + .19) % 1) * horizon * .89;
      const bright = i % 11 === 0;
      g.globalAlpha = bright ? .5 + .29 * Math.sin(i + phase * .8) ** 2 : .34 + (i % 4) * .08;
      block(bright ? "#b4cdd0" : "#829eaf", x, y, 1, 1);
      if (bright && w >= 330) {
        g.globalAlpha *= .4;
        block("#b4cdd0", x - 1, y, 3, 1);
        block("#b4cdd0", x, y - 1, 1, 3);
      }
    }
    g.globalAlpha = 1;
    const crescent = [[-1,1],[-3,2],[-4,2],[-5,3],[-5,3],[-4,2],[-4,4],[-4,5],[-3,7],[-2,6],[0,3]];
    crescent.forEach(([x, length], row) => block(row > 6 ? "#b7d9d4" : "#c3dcd7",
      moonX + x, moonY + row - 5, length, 1));

    for (let i = 0; i < 9; i++) {
      const y = horizon - 3 - i * Math.max(2, Math.floor(h * .012));
      const x = w * ((.36 + i * .382) % .9) + Math.sin(phase * .12 + i) * 4;
      block(i % 2 ? "#829a9f20" : "#8a9ba92a", x, y, Math.round(w * (.065 + (i % 4) * .032)), 1);
    }
    ridge("#283c4e", [[0,0],[0,.096],[.055,.118],[.12,.147],[.146,.137],[.18,.151],
      [.244,.091],[.29,.081],[.33,.05],[.37,.048],[.43,.011],[.49,0]]);
    ridge("#233849", [[.59,0],[.681,.034],[.729,.052],[.76,.053],[.8,.079],[.852,.083],
      [.908,.129],[.957,.131],[1,.153],[1,0]]);
    ridge("#142937", [[0,0],[0,.109],[.051,.097],[.083,.107],[.12,.087],[.15,.086],
      [.184,.049],[.219,.049],[.28,.019],[.366,0]]);
    ridge("#192f3c", [[.76,0],[.835,.025],[.904,.027],[.932,.053],[.966,.053],[1,.071],[1,0]]);
    block("#253a47", w * .203, horizon - h * .05 - 8, 3, 8);
    block("#bc9c6a", w * .203, horizon - h * .05 - 8, 3, 1);

    const sea = g.createLinearGradient(0, horizon, 0, h);
    sea.addColorStop(0, "#284655");
    sea.addColorStop(.37, "#163746");
    sea.addColorStop(1, "#0b2330");
    block(sea, 0, horizon, w, h - horizon);
    block("#617c832e", 0, horizon, w, 1);
    for (let i = 0; i < 88; i++) {
      const depth = ((i * .417 + .06) % 1) ** 1.3;
      const x = ((i * .618 + .12) % 1) * w + (2 + 8 * depth) * Math.sin(phase * .47 + i);
      const y = horizon + depth * (h - horizon);
      const length = Math.round((4 + i % 12) * (.5 + depth * 1.35));
      block(i % 5 === 0 ? "#47717e7e" : "#3d68765b", x, y, length, 1);
      if (depth > .58 && i % 3 === 0) block("#091e2c80", x + 2, y + 1, length + 2, 1);
    }
    for (let i = 0; i < 16; i++) {
      const length = 4 + i;
      const x = moonX - length / 2 + Math.sin(i * 2.18 + phase * .7) * (2 + i * .52);
      g.globalAlpha = .46 + .38 * Math.sin(phase + i) ** 2;
      block(i % 4 ? "#4a748088" : "#68969eba", x, horizon + 2 + i * (h - horizon) * .033, length, 1);
    }
    g.globalAlpha = 1;
    const scale = w >= 540 && h >= 250 ? 2 : 1;
    const x = Math.round(Math.min(w - (boat.width + 8) * scale,
      w * .8 - scale * 22) + Math.sin(phase * .25) * 4);
    const waterline = Math.round(h * .847);
    const y = waterline + Math.round(Math.sin(phase * .85) * 2) - (boat.height - 1) * scale;
    block("#57818b78", x - 3 * scale, waterline, 13 * scale, 1);
    block("#52777f88", x + 31 * scale, waterline + scale, 16 * scale, 1);
    g.globalAlpha = .76;
    g.drawImage(boat, x, y, boat.width * scale, boat.height * scale);
    g.globalAlpha = .26 + .12 * Math.sin(phase * 2) ** 2;
    block("#e9bc72", x + 17 * scale, waterline + 3 * scale, 8 * scale, 1);
    block("#ac905c", x + 20 * scale, waterline + 6 * scale, 4 * scale, 1);
    g.globalAlpha = 1;
  }

  function mount(canvas, container, scene = "ocean") {
    const g = canvas.getContext("2d", {alpha: false});
    if (!g) return () => {};
    canvas.dataset.scene = scene;
    const render = scene === "cave" ? window.WavecoveCaveScene.draw : drawOcean;
    const lifecycle = new AbortController();
    const listeners = {signal: lifecycle.signal};
    let phase = 0, previous = null, frame = 0;

    function draw() {
      if (!canvas.clientWidth || !canvas.clientHeight) return;
      const w = Math.max(1, Math.round(canvas.clientWidth / 2));
      const h = Math.max(1, Math.round(canvas.clientHeight / 2));
      if (canvas.width !== w) canvas.width = w;
      if (canvas.height !== h) canvas.height = h;
      g.imageSmoothingEnabled = false;
      render(g, w, h, phase);
    }

    function tick(now) {
      if (previous === null || now - previous >= 50) {
        phase += previous === null ? 0 : Math.min(.1, (now - previous) / 1000);
        previous = now;
        draw();
      }
      frame = requestAnimationFrame(tick);
    }

    function update() {
      cancelAnimationFrame(frame);
      previous = null;
      if (container.closest("[hidden]") || document.hidden || !canvas.clientWidth) return;
      draw();
      const dialogs = [...document.querySelectorAll("dialog[open]")];
      if (!reduced.matches && (!dialogs.length || dialogs.at(-1) === container)) frame = requestAnimationFrame(tick);
    }

    const dimensions = new ResizeObserver(update);
    dimensions.observe(canvas);
    const visibility = new MutationObserver(update);
    visibility.observe(container, {attributes: true, attributeFilter: ["hidden", "open"]});
    visibility.observe(document.body, {childList: true});
    reduced.addEventListener("change", update, listeners);
    document.addEventListener("visibilitychange", update, listeners);
    document.addEventListener("toggle", event => {
      if (event.target instanceof HTMLDialogElement) update();
    }, {...listeners, capture: true});
    update();
    return () => {
      cancelAnimationFrame(frame);
      lifecycle.abort();
      dimensions.disconnect();
      visibility.disconnect();
    };
  }

  window.WavecoveConversationScene = Object.freeze({mount});
  mount(document.getElementById("conversation-scene"), document.getElementById("channel-workspace"));
})();
