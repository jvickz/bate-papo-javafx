// The bow and gunwales establish the viewpoint from inside the boat.
(() => {
  "use strict";

  const grain = Array.from({length: 96}, (_, i) => ((i * 199 + i * i * 37 + 29) % 311) / 311);

  function draw(g, w, h, phase) {
    const horizon = Math.floor(h * .58);
    const block = (color, x, y, width, height) => {
      g.fillStyle = color;
      g.fillRect(Math.floor(x), Math.floor(y), Math.max(1, Math.round(width)), Math.max(1, Math.round(height)));
    };
    const shape = (color, points, dx = 0, dy = 0) => {
      g.fillStyle = color;
      g.beginPath();
      for (const [x, y] of points) g.lineTo(Math.round(w * x + dx), Math.round(h * y + dy));
      g.closePath();
      g.fill();
    };
    const gradient = (top, bottom, stops) => {
      const fill = g.createLinearGradient(0, top, 0, bottom);
      for (const [position, color] of stops) fill.addColorStop(position, color);
      return fill;
    };

    block("#101620", 0, 0, w, h);
    const drift = 1.025 + Math.sin(phase * .31) * .015;
    g.save();
    g.translate(w * (.5 * (1 - drift) + Math.sin(phase * .28) * .004), horizon * (1 - drift));
    g.scale(drift, drift);
    // Nested rock silhouettes leave a narrow, cool opening at the end of the waterway.
    shape("#202733", [[0,0],[1,0],[1,.47],[.9,.55],[.73,.61],[.27,.61],[.12,.56],[0,.49]]);
    shape("#151e29", [[.11,.46],[.19,.24],[.25,.24],[.31,.13],[.46,.08],[.56,.12],[.63,.08],
      [.72,.16],[.77,.27],[.81,.29],[.9,.49],[.83,.58],[.18,.59]]);
    shape("#0d1822", [[.21,.57],[.28,.36],[.36,.32],[.39,.23],[.49,.21],[.55,.24],[.62,.21],
      [.68,.28],[.69,.34],[.76,.4],[.79,.57]]);
    shape(gradient(h * .35, horizon, [[0,"#111923"],[.78,"#122c34"],[1,"#1c373d"]]),
      [[.35,.58],[.4,.43],[.45,.41],[.46,.36],[.52,.34],[.57,.38],[.6,.42],[.64,.44],[.68,.58]]);
    shape("#101b24", [[.449,.58],[.477,.49],[.507,.475],[.536,.48],[.562,.522],[.578,.58]]);
    shape("#23303a", [[0,.19],[.11,.13],[.18,.21],[.2,.34],[.159,.46],[.165,.53],[.26,.58],
      [.2,.62],[.075,.68],[0,.67]]);
    shape("#262c37", [[1,.14],[.91,.12],[.82,.21],[.81,.32],[.86,.4],[.855,.5],[.79,.54],
      [.72,.58],[.82,.62],[.925,.66],[1,.64]]);
    shape("#151c25", [[0,0],[.38,0],[.29,.115],[.209,.134],[.158,.225],[.094,.25],[.072,.359],[0,.45]]);
    shape("#151a23", [[1,0],[.64,0],[.73,.09],[.829,.133],[.855,.197],[.92,.23],[.951,.37],[1,.43]]);
    shape("#0a1017", [[0,0],[1,0],[1,.15],[.934,.12],[.907,.16],[.874,.107],[.812,.09],
      [.78,.071],[.735,.077],[.689,.045],[.63,.054],[.58,.086],[.49,.067],[.433,.042],[.363,.07],
      [.297,.058],[.27,.09],[.209,.10],[.176,.157],[.146,.114],[.112,.175],[.085,.159],[.063,.21],[0,.17]]);
    shape("#2c333e", [[0,.321],[.063,.285],[.105,.23],[.157,.221],[.132,.28],[.078,.326],[.046,.37],[0,.387]]);
    shape("#303541", [[1,.287],[.955,.251],[.925,.252],[.867,.211],[.881,.254],[.927,.296],[.969,.322],[1,.364]]);
    shape("#151b23", [[0,.51],[.075,.44],[.118,.453],[.139,.49],[.132,.544],[.185,.572],[.127,.599],[0,.619]]);
    shape("#191e26", [[1,.475],[.944,.441],[.89,.455],[.868,.492],[.9,.551],[.824,.573],[.94,.624],[1,.602]]);

    const torchA = [w * .147, h * .39];
    const torchB = [w * .852, h * .449];
    const torches = [torchA, torchB];
    for (const [i, [x, y]] of torches.entries()) {
      const flutter = .88 + .055 * Math.sin(phase * 8 + i * 2) + .04 * Math.cos(phase * 13 + i);
      const radius = Math.min(w * .19, h * .29) * flutter;
      const glow = g.createRadialGradient(Math.floor(x), Math.floor(y), 1, x, y, Math.max(2, radius));
      glow.addColorStop(0, "#ea8b4266");
      glow.addColorStop(.47, "#b455292e");
      glow.addColorStop(1, "#a04a2600");
      block(glow, x - radius, y - radius, radius * 2, radius * 2);
    }
    for (let i = 0; i < 73; i++) {
      const side = i % 2;
      const depth = grain[i];
      const x = side ? .745 + depth * .255 : depth * .246;
      const y = .18 + grain[(i * 5 + 19) % 96] * (.404 - depth * .08);
      const [flameX, flameY] = torches[side];
      const warm = Math.abs(x * w - flameX) < w * .085 && Math.abs(y * h - flameY) < h * .145;
      const color = warm ? (i % 3 ? "#9e624332" : "#c185543b") : (i % 3 ? "#73819820" : "#050b1260");
      block(color, w * x, h * y, 2 + i % 9, 1 + (i % 8 === 0 ? 1 : 0));
      if (i % 7 === 0) block(color, w * x - 2, h * y + 1, 4 + i % 4, 1);
    }

    block(gradient(horizon, h, [[0,"#112c34"],[.4,"#0c222d"],[1,"#071622"]]), 0, horizon, w, h - horizon);
    shape("#0a1219", [[0,.569],[.073,.566],[.134,.578],[.193,.572],[.248,.596],[.226,.61],
      [.152,.61],[.109,.637],[.038,.65],[0,.667]]);
    shape("#0a121a", [[1,.567],[.95,.557],[.887,.577],[.821,.571],[.76,.594],[.789,.606],
      [.859,.62],[.905,.64],[1,.654]]);
    for (let i = 0; i < 80; i++) {
      const depth = grain[i] ** 1.26;
      const y = horizon + depth * (h - horizon);
      const x = w * grain[(i * 3 + 37) % 96] + Math.sin(phase * .68 + i) * (2 + 8 * depth);
      const crest = i % 5 === 0;
      block(crest ? "#31505a9a" : "#28465262", x, y, (4 + i % 9) * (.48 + depth * 1.4), crest && depth > .56 ? 2 : 1);
    }
    torches.forEach(([x, y], i) => {
      const shift = Math.round(Math.sin(phase * 10 + i * 3));
      const height = Math.max(6, Math.floor(Math.min(w, h) * .044));
      const width = Math.max(3, Math.round(height * .55));
      block("#0c1119", x - width, y + height - 1, width * 2, 2);
      block("#583827", x - 1, y + 2, 3, height + 3);
      block("#986241", x + 1, y + 3, 1, height);
      block("#c5642e", x - width / 2, y - 3, width, 6);
      block("#e6873d", x - width / 2 + shift, y - 4, width - 1, 6);
      block("#f7a64a", x - 1 + shift, y - height * .82, 3, height);
      block("#ffd38a", x - 1, y - 2, 3, 5);
      block("#ffedbc", x, y, 1, 2);
      for (let spark = 0; spark < 3; spark++) {
        const drift = (phase * (1.4 + spark * .1) + .37 * spark + i * .29) % 1;
        g.globalAlpha = .75 * (1 - drift);
        block("#ffc477", x + Math.sin(spark + drift * 3) * drift * 8, y - height - drift * 17, 1, 1);
      }
      g.globalAlpha = 1;
      for (let r = 0; r < 15; r++) {
        const depth = r / 19;
        const length = (2 + r % 4 + r * .6) * (1 + grain[r + i] * .35);
        const ripple = Math.sin(r * 1.9 + phase * (1.7 + i * .3));
        const shimmer = .48 + .42 * Math.sin(phase * 2.9 + r * 2.31) ** 2;
        g.globalAlpha = (1 - depth) * shimmer;
        block(r % 4 === 0 ? "#b06f42" : "#935132",
          x - length / 2 + ripple * (2 + r * .5), horizon + 4 + depth * (h - horizon), length, r % 5 ? 1 : 2);
      }
      g.globalAlpha = 1;
    });
    g.restore();

    const sway = Math.sin(phase * .64) * w * .009;
    const bob = Math.round(Math.sin(phase * 1.12) * h * .012);
    const hull = (color, points) => shape(color, points, sway, bob);
    hull("#090f16", [[.125,1.06],[.263,.918],[.37,.828],[.457,.756],[.486,.713],[.508,.714],
      [.544,.765],[.633,.832],[.733,.913],[.865,1.06]]);
    hull("#3a2927", [[.155,1.06],[.272,.926],[.382,.831],[.471,.756],[.498,.721],
      [.531,.768],[.621,.834],[.724,.927],[.838,1.06]]);
    hull("#231c23", [[.242,1.06],[.323,.947],[.411,.851],[.499,.766],[.586,.851],[.67,.948],[.756,1.06]]);
    hull("#46302a", [[.268,1.035],[.336,.949],[.418,.859],[.501,.786],[.58,.861],[.662,.951],[.721,1.035]]);
    for (const [y, left, right] of [[.831,.463,.539],[.868,.423,.579],[.912,.379,.622],[.96,.334,.671],[1.011,.293,.715]]) {
      hull("#241b21", [[left,y],[right,y],[right+.014,y+.014],[left-.012,y+.014]]);
      hull("#644435", [[left-.012,y+.014],[right+.014,y+.014],[right+.019,y+.02],[left-.018,y+.02]]);
    }
    hull("#896044", [[.164,1.049],[.276,.923],[.38,.831],[.47,.752],[.495,.724],[.491,.745],[.455,.777],
      [.392,.844],[.292,.938],[.2,1.049]]);
    hull("#694634", [[.84,1.05],[.718,.918],[.619,.83],[.529,.757],[.503,.726],[.509,.749],[.548,.789],
      [.607,.846],[.706,.939],[.801,1.05]]);
    hull("#aa7850", [[.482,.75],[.495,.718],[.505,.719],[.52,.752],[.506,.743],[.492,.742]]);
    hull("#181a21", [[.56,.913],[.751,.946],[.818,.969],[.836,.986],[.783,.983],[.74,.969],[.555,.928]]);
    hull("#6d4941", [[.56,.904],[.75,.938],[.812,.961],[.827,.976],[.786,.969],[.741,.951],[.555,.915]]);
    hull("#96705a", [[.57,.905],[.75,.937],[.77,.947],[.57,.911]]);
  }

  window.WavecoveCaveScene = Object.freeze({draw});
})();
