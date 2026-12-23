(() => {
  const panel = document.querySelector('dialog');
  const video = panel.querySelector('video');
  const track = video.querySelector('track');
  const trigger = document.querySelector('#assistir');
  // O arquivo local precisa das legendas embutidas nos navegadores que isolam file://.
  if (typeof panel.showModal === 'function') trigger.addEventListener('click', e => {
    if (e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    panel.showModal();
    if (!video.hasAttribute('src')) {
      track.src = location.protocol === 'file:' ? 'data:text/vtt;charset=utf-8;base64,V0VCVlRUDQoNCjENCjAwOjAwOjAwLjUyMCAtLT4gMDA6MDA6MDMuNDMwDQpRdWUgdGFsIHVtYSBjb252ZXJzYSBhIGRvaXMsDQpzZW0gY3JpYXIgY29udGE/DQoNCjINCjAwOjAwOjA0LjEzMCAtLT4gMDA6MDA6MDcuMDgwDQpObyBXYXZlIENvdmUsIMOpIHPDsyBlc2NvbGhlcg0KU2FsYSBBbsO0bmltYS4NCg0KMw0KMDA6MDA6MDguMzQwIC0tPiAwMDowMDoxMC45NDANCkNyaWUgYSBzYWxhIGUgbWFuZGUgbyBjb252aXRlDQpwcmEgcXVlbSB2b2PDqiBxdWlzZXIuDQoNCjQNCjAwOjAwOjEyLjIyMCAtLT4gMDA6MDA6MTUuNDQwDQpOYSBTYWxhIGRhIENhY2hvZWlyYSwNCmZvdG9zLCB2w61kZW9zIGUgbWVuc2FnZW5zDQoNCjUNCjAwOjAwOjE1LjQ0MCAtLT4gMDA6MDA6MTcuNjUwDQp0w6ptIGNyaXB0b2dyYWZpYSBkZSBwb250YSBhIHBvbnRhLg0KDQo2DQowMDowMDoxOC4zNjAgLS0+IDAwOjAwOjE5LjY5MA0KU8OzIGVudHJlIHZvY8OqcyBkb2lzLg0KDQo3DQowMDowMDoyMy42NDAgLS0+IDAwOjAwOjI1Ljg5MA0KTyBoaXN0w7NyaWNvIGZpY2Egc8OzIG5hIHNlc3PDo28uDQoNCjgNCjAwOjAwOjI2LjE1MCAtLT4gMDA6MDA6MjkuNzAwDQpTZSBhbGd1w6ltIHNhaXIsIGEgb3V0cmEgcGVzc29hDQrDqSBhdmlzYWRhIG5hIGhvcmEuDQoNCjkNCjAwOjAwOjMwLjI0MCAtLT4gMDA6MDA6MzMuNDIwDQpFIHByYSByZXVuaXIgYSB0dXJtYT8NCsOJIHPDsyBjcmlhciB1bWEgY29udGEhDQoNCjEwDQowMDowMDozNC4yODAgLS0+IDAwOjAwOjM3LjAwMA0KTm8gc2V1IGdydXBvLA0KY2FkYSBhc3N1bnRvIGdhbmhhIHVtIGNhbmFsLg0KDQoxMQ0KMDA6MDA6MzcuNDAwIC0tPiAwMDowMDozOS4zMzANClVtIHByYSBpZGVpYXMsIG91dHJvIHByYSBkZXNpZ24uDQoNCjEyDQowMDowMDo0MC4wMjAgLS0+IDAwOjAwOjQyLjQwMA0KTm8gcHJpdmFkbywgYSBjb252ZXJzYSBmaWNhIHNhbHZhLg0KDQoxMw0KMDA6MDA6NDIuNzQwIC0tPiAwMDowMDo0NS4wNzANClF1ZXIgbWFuZGFyIHVtYSBmb3RvDQpwcmEgdmVyIHVtYSB2ZXogc8OzPw0KDQoxNA0KMDA6MDA6NDUuMjgwIC0tPiAwMDowMDo0Ny42MzANCsOJIHPDsyBlc2NvbGhlciB2aXN1YWxpemHDp8OjbyDDum5pY2EhDQoNCjE1DQowMDowMDo0OC41MDAgLS0+IDAwOjAwOjUwLjI0MA0KUXVlciBtb3N0cmFyIG8gc2V1IHByb2pldG8/DQoNCjE2DQowMDowMDo1MC4yNDAgLS0+IDAwOjAwOjUzLjM1MA0KQ29tcGFydGlsaGUgc3VhIHRlbGENCmR1cmFudGUgYSBjaGFtYWRhIGRlIHZveiENCg0KMTcNCjAwOjAwOjU0LjQ4MCAtLT4gMDA6MDA6NTUuNzgwDQpFIG8gZmltIGRlc3NhIGhpc3TDs3JpYT8NCg0KMTgNCjAwOjAwOjU2LjI4MCAtLT4gMDA6MDA6NTguNzQwDQpBY2Fib3UgZGUgY2hlZ2FyLi4uIG51bWEgZm90byENCg0KMTkNCjAwOjAxOjAwLjkzMCAtLT4gMDA6MDE6MDIuMzIwDQpXYXZlIENvdmUhDQoNCjIwDQowMDowMTowMi4zMjAgLS0+IDAwOjAxOjA0LjMzMA0KTm8gV2luZG93cyBlIG5vIG5hdmVnYWRvci4NCg0K' : 'media/legendas.vtt';
      video.src = trigger.href;
    }
    video.play().catch(() => {});
  });
  panel.querySelector('button').addEventListener('click', () => panel.close());
  panel.addEventListener('click', e => {
    if (e.target === panel) panel.close();
  });
  panel.addEventListener('close', () => { video.pause(); trigger.focus({preventScroll:true}); });
  const options = [...document.querySelectorAll('#opcoes details')];
  const img = document.querySelector('#tela');
  for (const option of options) {
    option.addEventListener('toggle', () => {
      if (!option.open) return;
      for (const other of options) if (other !== option) other.open = false;
      img.alt = option.dataset.alt;
      img.src = 'media/' + option.dataset.tela + '.png';
    });
  }
})();