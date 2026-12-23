// Cenário da tela de entrada do Wave Cove, adaptado para a apresentação.
(() => {
  const canvas = document.querySelector('#farol');
  const control = document.querySelector('#pausa');
  const context = canvas.getContext('2d', {alpha:false});
  if (!context) return;
  const pref = matchMedia('(prefers-reduced-motion: reduce)');
  const sin = Math.sin, cos = Math.cos, round = Math.round;
  const sky = [17,34,64], dusk = [89,81,127], horizonColor = [248,157,124],
    sea = [47,92,118], sun = [255,218,151];
  let phase = 1.19;
  const rock = "#354657", iron = "#344453", brick = "#b65e50", roof = "#78434a";
  const wall = "#e6d4ba", wallShade = "#aeb0a5", light = "#fff3bc";
  

  function blend(a, b, t) {
    return "rgb(" + a.map((value, i) => Math.trunc(value + (b[i] - value) * t)).join(",") + ")";
  }

  function rect(color, x, y, width, height) {
    context.fillStyle = color;
    context.fillRect(x, y, width, height);
  }

  function lighthouse(x, base) {
    const lantern = base - 39;
    const sweep = Math.sin(phase * .65);
    context.globalAlpha = .12 + .10 * Math.abs(sweep);
    context.fillStyle = light;
    context.beginPath();
    context.moveTo(x, lantern);
    context.lineTo(x + 52 * sweep, lantern - 4);
    context.lineTo(x + 52 * sweep, lantern + 3);
    context.closePath();
    context.fill();
    context.globalAlpha = 1;
    for (let row = 0; row < 34; row++) {
      const half = 3 + Math.floor(row / 12);
      const stripe = (row >= 8 && row < 14) || (row >= 23 && row < 29);
      rect(stripe ? brick : wall, x - half, base - 34 + row, half * 2 + 1, 1);
      rect(stripe ? roof : wallShade, x + half - 1, base - 34 + row, 2, 1);
    }
    rect(iron, x - 5, base - 35, 11, 2);
    rect(iron, x - 3, lantern - 2, 7, 6);
    rect(light, x - 2, lantern - 1, 2, 4);
    rect(light, x + 1, lantern - 1, 2, 4);
    rect(roof, x - 5, lantern - 3, 11, 1);
    rect(brick, x - 3, lantern - 5, 7, 2);
    rect(roof, x - 1, lantern - 6, 3, 1);
    rect(iron, x, lantern - 8, 1, 2);
    rect(iron, x - 1, base - 4, 3, 4);
    rect(iron, x, base - 17, 2, 3);
    rect(wallShade, x + 10, base - 5, 10, 6);
    rect(roof, x + 8, base - 6, 14, 2);
    rect(brick, x + 10, base - 8, 10, 2);
    rect(iron, x + 15, base - 3, 2, 4);
  }


  function draw(){
    const w = canvas.width, h = canvas.height;
    const phone = w / h < 1.7 && canvas.clientWidth <= 760;
    const H = round(h * (phone ? .595 : .565));
    const sunX = round(w * (phone ? .38 : .66)), Y = H - 19;
    const tower = round(w * (phone ? .766 : .846));
    const rnd = i => (sin(i*99.17)*9421.133)%1 + 1;
    for (let y=0;y<H;y+=2) {
      const p = y/H;
      rect(p<.53 ? blend(sky,dusk,p/.53) : blend(dusk,horizonColor,(p-.53)/.47),0,y,w,2);
    }
    for(let i=1;i<=62;i++){
      const x = round((rnd(i)%1)*w), y=round((rnd(i+64)%1)*H*.69);
      context.globalAlpha=.45+.28*sin(i+phase*.84);
      rect('#FFF6DF',x,y,1,1);
      if(i%11===0){rect('#ffdfac',x-1,y,3,1);rect('#ffdfac',x,y-1,1,3)}
    }
    context.globalAlpha = 1;
    const glow = context.createRadialGradient(sunX,Y,9,sunX,Y,52);
    glow.addColorStop(0,'#ffbd6f59');glow.addColorStop(1,'#ffd49100');
    context.fillStyle=glow;context.fillRect(0,0,w,H);
    for(let y=-13;y<=13;y++){
      const r = Math.floor(Math.sqrt(13*13-y*y)+.43);
      rect(blend([255,238,186],sun,.5+y/26),sunX-r,Y+y,r*2+1,1);
    }
    for(let i=0;i<13;i++){
      const x = round((53*i+phase*(.36+.1*(i%3)))%(w+36))-32;
      const y = round(H*(.22+(i*17%51)*.012));
      context.globalAlpha = .12+.09*(i%3);
      rect('#ffcdb5',x,y,14+i,1);rect('#ffcdb5',x+4,y-1,4+i,1);
    }
    context.globalAlpha=1;
    for(let i=0;i<3;i++){
      const x = sunX - 19 + i*8 + round(2*sin(phase*.4));
      const y = Y - 20 + (i===1 ? 3:0) + round(sin(phase+i));
      rect('#353957',x,y,2,1);rect('#353957',x+2,y+1,1,1);rect('#353957',x+3,y,2,1);
    }
    for(let x=0;x<w;x+=2){
      const d=x-sunX;
      let m=round(9+3*sin(d*.08)+2.6*cos(d*.21)+2.8*sin(.38*d))*Math.min(1,.23+Math.abs(d)*.028);
      m=round(m);
      rect('#7b6480',x,H-m,2,m+1);
      m=round(2.8+1.6*sin(d*.164)+1.2*sin(d*.39)+Math.min(5,Math.abs(d)*.05));
      rect('#474e6e',x,H-m,2,m+1);
    }
    for(let y=H;y<h;y+=2)rect(blend(sea,[12,30,54],(y-H)/(h-H)),0,y,w,2);
    for(let i=0;i<145;i++){
      const y=round(H+1+(h-H)*(rnd(i+192)%1));
      const x=round((rnd(i+901)%1)*w+1.8*sin(phase+i));
      rect(blend([33,70,93],[148,196,199],.22+.17*sin(i+phase)),x,y,1+i%8,1);
    }
    for(let i=0;i<28;i++){
      const x=sunX+round(sin(i*8+phase*.7)*(2+i*.55)),len=3+(i*7)%8;
      rect(blend([62,89,108],sun,.98-i*.032),x-round(len/2),H+1+i*2,len,1);
    }
    const base = H + 6;
    for(let x=tower-30;x<w;x+=2){
      const dx=x-tower;
      const top=base+round(dx < -13 ? (-dx-13)*.59+2 : dx>17 ? 2-(dx-17)*.27+sin(dx*.28) : 1+sin(dx*.18));
      const bottom=base+round(14+dx*.12+1.6*sin(dx*.47));
      rect('#182e43',x,top,2,bottom-top);
      rect('#314459',x,top,2,round((bottom-top)*.52));
      rect(x%6<3?'#7c887a':'#93946e',x,top,2,1);
      if(dx>20 && dx%6===0){
        const scale=5+round(13*(rnd(x)%1));
        for(let k=0;k<scale;k++){
          const d=round(k*.21*Math.min(1,.6+((k+1)%4)*.19));
          rect('#253a48',x-d,top-scale+k,2*d+1,1);
        }
      }
    }
    lighthouse(tower,base);
    const boat = round(w*(phone ? .55 : .766)+2*sin(phase*.32)), y=H+round((h-H)*.408+sin(phase*.9));
    rect('#bda782',boat,y-16,1,16);
    for(let j=1;j<14;j++){
      const a=round(j*.54);
      rect('#e5dabf',boat-a-1,y-16+j,a,1);
      if(j>3)rect('#caa794',boat+1,y-16+j,a-1,1);
    }
    rect('#ffb573',boat+1,y-16,3,1);
    for(let j=0;j<3;j++)rect(j===0?'#c98969':'#1b2939',boat-10+j*2,y+j,21-j*4,1);
    for(let i=0;i<5;i++)rect('#4e7187',boat+round(5*sin(i+phase))-4,y+4+i*2,9-i,1);
  }
  let running = !pref.matches, visible = true;
  function resize(){
    const r=canvas.getBoundingClientRect(), mobile=canvas.clientWidth<=760;
    canvas.height=mobile?150:Math.min(205,Math.max(152,round(r.height/4.4)));
    canvas.width=round(canvas.height*r.width/r.height);
    draw();
  }
  function change(value){
    running=value;
    const label = running?'Pausar animação':'Reproduzir animação';
    control.setAttribute('aria-label',label);control.title=label;
    control.querySelector('path').setAttribute('d',running?'M8 5v14M16 5v14':'M7 5 18 12 7 19Z');
  }
  new ResizeObserver(resize).observe(canvas);
  new IntersectionObserver(([entry])=>visible=entry.isIntersecting).observe(canvas);
  control.hidden=false;control.addEventListener('click',()=>change(!running));
  pref.addEventListener('change',()=>change(!pref.matches));
  change(running);resize();
  setInterval(()=>{if(running && visible && !document.hidden && !document.querySelector('dialog[open]')){phase+=.098;draw()}},100);
})();