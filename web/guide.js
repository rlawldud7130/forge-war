(() => {
  'use strict';
  // Every picture is drawn here. No game art or captures are used.
  const $ = (id) => document.getElementById(id),
    W = 300,
    H = 380,
    STEP = 3400,
    INK = '#0b0f14',
    TEAL = '#1fa3ad',
    SLATE = '#3d4c63',
    BLUE = '#00a2ff',
    RED = '#fa595f',
    GOLD = '#ffc21a',
    GREEN = '#4ade80',
    MUTED = '#5b6675',
    canvas = $('stage'),
    g = canvas.getContext('2d');
  const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v)),
    // Progress of one part of a step, eased.
    part = (p, from, to) => {
      const x = clamp((p - from) / (to - from));
      return x * x * (3 - 2 * x);
    },
    mix = (a, b, x) => a + (b - a) * x,
    comma = (n) => Math.round(n).toLocaleString('en-US');

  function box(x, y, w, h, r, fill, line = 2.5, stroke = INK) {
    g.beginPath();
    g.roundRect(x, y, w, h, Math.min(r, w / 2, h / 2));
    if (fill) {
      g.fillStyle = fill;
      g.fill();
    }
    if (line) {
      g.lineWidth = line;
      g.strokeStyle = stroke;
      g.stroke();
    }
  }
  function text(value, x, y, size = 13, color = INK, align = 'center', outline = 0) {
    g.font = `${size}px Jua, sans-serif`;
    g.textAlign = align;
    g.textBaseline = 'middle';
    if (outline) {
      g.lineJoin = 'round';
      g.lineWidth = outline;
      g.strokeStyle = INK;
      g.strokeText(value, x, y);
    }
    g.fillStyle = color;
    g.fillText(value, x, y);
  }
  const DARK = { [BLUE]: '#0067ad', [RED]: '#b13037', '#7183a0': '#4c5b75', [GOLD]: '#b07f00' };
  function button(label, x, y, w, h = 32, color = BLUE, down = 0, size = 13) {
    box(x, y, w, h, 9, DARK[color] || '#444');
    box(x + 1.3, y + 1.3 + down * 2, w - 2.6, h - 6.5, 8, color, 0);
    text(label, x + w / 2, y + h / 2 - 1 + down * 2, size, '#fff', 'center', 3);
  }
  function finger(x, y, down = 0) {
    if (down > 0.05) {
      g.globalAlpha = 0.35 * down;
      g.beginPath();
      g.arc(x, y, 8 + 14 * down, 0, 7);
      g.fillStyle = GOLD;
      g.fill();
      g.globalAlpha = 1;
    }
    g.save();
    g.translate(x, y);
    g.scale(1 - 0.1 * down, 1 - 0.1 * down);
    g.rotate(-0.25);
    box(-6, -2, 13, 34, 7, '#ffd9b0');
    box(-3.4, 1, 7.6, 8, 4, '#fff1e2', 0);
    box(-12, 21, 27, 24, 10, '#ffd9b0');
    box(-4.6, 17, 10.4, 12, 3, '#ffd9b0', 0);
    g.restore();
  }
  /** Moves in, presses at `hit` and reports how far the button is down. */
  function tap(p, x, y, from = 0.05, hit = 0.42) {
    const go = part(p, from, hit - 0.04),
      down = part(p, hit - 0.04, hit) * (1 - part(p, hit + 0.06, hit + 0.14)),
      away = part(p, hit + 0.25, hit + 0.5);
    return {
      down,
      done: p > hit + 0.05,
      draw: () => away < 1 && finger(mix(mix(245, x, go), 270, away), mix(mix(345, y, go), 400, away), down),
    };
  }

  // ---- screens. All of them live inside the phone: x 62..238, y 22..358.
  const X = 62,
    Y = 22,
    PW = 176,
    PH = 336;
  function phone(draw, shake = 0) {
    g.save();
    g.translate(shake, 0);
    box(X - 8, Y - 10, PW + 16, PH + 20, 24, INK, 0);
    g.save();
    g.beginPath();
    g.roundRect(X, Y, PW, PH, 17);
    g.clip();
    draw();
    g.restore();
    box(X + PW / 2 - 16, Y - 6.5, 32, 3.5, 2, '#3a424d', 0);
    g.restore();
  }
  function app(title, tab, body) {
    g.fillStyle = TEAL;
    g.fillRect(X, Y, PW, PH);
    g.fillStyle = SLATE;
    g.fillRect(X, Y, PW, 34);
    g.fillRect(X, Y + PH - 40, PW, 40);
    g.fillStyle = INK;
    g.fillRect(X, Y + 34, PW, 2.5);
    g.fillRect(X, Y + PH - 42, PW, 2.5);
    text(title, X + 12, Y + 18, 16, '#fff', 'left', 3.5);
    body();
    ['점수', '스캔', '재화표', '설정'].forEach((label, i) => {
      if (i === tab) box(X + 4 + i * 42, Y + PH - 35, 42, 29, 8, BLUE, 2);
      text(label, X + 25 + i * 42, Y + PH - 20, 12, '#fff', 'center', 2.6);
    });
  }
  function warButtons(on = {}, press = {}) {
    [
      ['tx', '점수 송신 시작', '점수 송신 중지'],
      ['rx', '점수 수신 시작', '점수 수신 중지'],
      ['lock', '잠금화면 점수판 켜기', '잠금화면 점수판 끄기'],
    ].forEach(([key, start, stop], i) =>
      button(on[key] ? stop : start, X + 12, Y + 98 + i * 44, PW - 24, 36, on[key] ? RED : BLUE, press[key] || 0),
    );
  }
  function appWar(status, color, on, press) {
    app('전쟁 점수', 0, () => {
      box(X + 12, Y + 48, PW - 24, 38, 10, '#fff');
      text('연결 상태', X + 22, Y + 59, 9.5, MUTED, 'left');
      text(status, X + 22, Y + 73, 13, color, 'left');
      warButtons(on, press);
    });
  }
  function hills(shift = 0) {
    g.fillStyle = '#8fd0f0';
    g.fillRect(X, Y, PW, PH);
    g.fillStyle = '#c8ecff';
    for (const [x, y, r] of [
      [30, 120, 13],
      [44, 114, 17],
      [60, 121, 12],
      [128, 142, 12],
      [142, 137, 15],
    ]) {
      g.beginPath();
      g.arc(X + ((x + shift) % 200), Y + y, r, 0, 7);
      g.fill();
    }
    g.fillStyle = '#6cbf5f';
    g.beginPath();
    g.moveTo(X, Y + 210);
    g.quadraticCurveTo(X + 50, Y + 165, X + 100, Y + 205);
    g.quadraticCurveTo(X + 140, Y + 180, X + PW, Y + 200);
    g.lineTo(X + PW, Y + PH);
    g.lineTo(X, Y + PH);
    g.fill();
  }
  function castle(x, y, color) {
    box(x, y, 40, 34, 3, color);
    for (let i = 0; i < 3; i++) box(x + 1 + i * 14, y - 9, 10, 11, 2, color);
    box(x + 14, y + 14, 12, 20, 6, INK, 0);
  }
  function war(a, b) {
    hills();
    castle(X + 18, Y + 196, '#6db4ff');
    castle(X + 118, Y + 196, '#ff8d8d');
    text('전쟁', X + PW / 2, Y + 52, 16, '#fff', 'center', 4);
    box(X + 10, Y + 68, 78, 24, 6, '#1777d1');
    box(X + 88, Y + 68, 78, 24, 6, '#d43c48');
    text(comma(a), X + 49, Y + 80.5, 12.5, '#fff', 'center', 3);
    text(comma(b), X + 127, Y + 80.5, 12.5, '#fff', 'center', 3);
  }
  function pill(value, color) {
    g.font = '11px Jua';
    const w = g.measureText('● ' + value).width + 14;
    box(X + 5, Y + 8, w, 21, 6, '#09111e', 1.5);
    text('● ' + value, X + 12, Y + 19, 11, color, 'left');
  }
  function board(x, y, a, b, order = '', scale = 1) {
    const w = 104 * scale,
      color = order === '발사!' ? '#e01b2d' : order ? '#ffc400' : '#09111e',
      ink = order === '발사 대기' ? INK : '#fff',
      h = (order ? 66 : 46) * scale;
    box(x, y, w, h, 8, color, 2);
    let top = y + 6 * scale;
    if (order) {
      text(order, x + w / 2, top + 9 * scale, 16 * scale, ink);
      top += 21 * scale;
    }
    const half = (w - 12 * scale) * (a > b ? 0.62 : 0.38);
    box(x + 6 * scale, top, w - 12 * scale, 19 * scale, 4, '#d43c48', 0);
    box(x + 6 * scale, top, half, 19 * scale, 4, '#0d83ee', 0);
    text(comma(a / 1000) + 'k', x + 11 * scale, top + 10 * scale, 10.5 * scale, '#fff', 'left', 2);
    text(comma(b / 1000) + 'k', x + w - 11 * scale, top + 10 * scale, 10.5 * scale, '#fff', 'right', 2);
    text('적 온라인 21/50', x + w / 2, top + 28 * scale, 9.5 * scale, ink);
  }
  function roster(scroll, done) {
    war(46353, 50165);
    g.fillStyle = '#000a';
    g.fillRect(X, Y, PW, PH);
    box(X + 14, Y + 58, PW - 28, 246, 10, '#eef1f5');
    g.save();
    g.beginPath();
    g.roundRect(X + 16, Y + 60, PW - 32, 242, 9);
    g.clip();
    for (let i = 0; i < 26; i++) {
      const y = Y + 96 + i * 34 - scroll;
      if (y < Y + 50 || y > Y + 304) continue;
      const online = [1, 2, 5, 8, 9, 13, 17, 18, 22].includes(i);
      box(X + 21, y, PW - 42, 29, 7, '#fff', 1.5);
      box(X + 26, y + 5, 19, 19, 5, ['#ffd48a', '#a8d8ff', '#d9b8ff'][i % 3], 1.5);
      box(X + 52, y + 7, 40 + ((i * 17) % 26), 5, 2, '#8d99a8', 0);
      text(online ? '온라인' : '3시간 전', X + 52, y + 20, 9, online ? '#14803a' : '#9aa4b1', 'left');
    }
    g.fillStyle = SLATE;
    g.fillRect(X + 14, Y + 58, PW - 28, 32);
    g.restore();
    text('적 길드 · 50/50', X + PW / 2, Y + 75, 13, '#fff', 'center', 3);
    if (done !== undefined) {
      box(X + 5, Y + 8, 142, 34, 6, '#09111e', 1.5);
      text('● 점수 전송 중', X + 12, Y + 18, 10.5, GREEN, 'left');
      text(done >= 50 ? '적 21명 · 모두 확인 · 공유됨' : `적 ${Math.round(done * 0.42)}명 · ${done}/50명 확인`, X + 12, Y + 32, 10.5, '#fff', 'left');
    }
  }
  /** A smaller phone with its center at cx, cy. */
  function small(cx, cy, scale, draw) {
    g.save();
    g.translate(cx, cy);
    g.scale(scale, scale);
    g.translate(-150, -190);
    phone(draw);
    g.restore();
  }
  function server(x, y, busy) {
    box(x - 40, y - 34, 80, 68, 11, SLATE, 3);
    for (let i = 0; i < 3; i++) {
      box(x - 32, y - 26 + i * 18, 64, 14, 4, '#27324a', 1.5);
      g.beginPath();
      g.arc(x - 24, y - 19 + i * 18, 2.8, 0, 7);
      g.fillStyle = (busy * 9 + i) % 3 < 1.5 ? GREEN : '#2b7a48';
      g.fill();
      box(x - 14, y - 20.5 + i * 18, 38, 3, 1.5, '#7183a0', 0);
    }
    text('서버', x, y + 47, 14);
  }
  /** Numbers travelling from one place to another. */
  function flow(p, x0, y0, x1, y1, color) {
    g.setLineDash([3, 6]);
    g.beginPath();
    g.moveTo(x0, y0);
    g.lineTo(x1, y1);
    g.lineWidth = 2.5;
    g.strokeStyle = '#9db4bd';
    g.stroke();
    g.setLineDash([]);
    for (let k = 0; k < 3; k++) {
      const q = (p * 2.4 + k / 3) % 1;
      g.globalAlpha = Math.min(1, q * 5, (1 - q) * 5);
      box(mix(x0, x1, q) - 12, mix(y0, y1, q) - 6.5, 24, 13, 6, color, 2);
      text('46M', mix(x0, x1, q), mix(y0, y1, q) + 0.5, 8.5, '#fff');
      g.globalAlpha = 1;
    }
  }
  const sending = (p) => () => {
    war(46353673 + p * 90000, 50165517 + p * 60000);
    pill('점수 전송 중', GREEN);
  };

  // ---- the game's layout in plain shapes: where things are, not what they look like.
  const PALE = '#d7d7d7',
    TILES = ['#ffe58a', '#ffc9c9', '#bfe6ff', '#e0c2ff', '#c8efc0'];
  function amount(x, y, value, color, w = 38) {
    box(x + 4, y, w, 9, 4, '#676767', 1.5);
    g.beginPath();
    g.arc(x + 4, y + 4.5, 5.5, 0, 7);
    g.fillStyle = color;
    g.fill();
    g.lineWidth = 1.5;
    g.strokeStyle = INK;
    g.stroke();
    text(value, x + w + 1, y + 5, 7.5, '#fff', 'right', 1.8);
  }
  function dock() {
    g.fillStyle = SLATE;
    g.fillRect(X, Y + PH - 32, PW, 32);
    g.fillStyle = INK;
    g.fillRect(X, Y + PH - 33, PW, 1.5);
    for (let i = 0; i < 5; i++) box(X + 9 + i * 35, Y + PH - 25, 18, 18, 6, ['#c9d3e0', '#a86f45', '#5aa9e6', GOLD, '#ff9d9d'][i], 1.8);
  }
  function home() {
    g.fillStyle = TEAL;
    g.fillRect(X, Y, PW, PH);
    g.strokeStyle = '#17818a';
    g.lineWidth = 1;
    for (const [x, y, w] of [[60, 62, 34], [8, 74, 16], [118, 60, 18], [4, 170, 30], [140, 168, 18], [84, 172, 14]]) g.strokeRect(X + x, Y + y, w, w * 0.8);
    g.fillStyle = '#0d5c64';
    g.fillRect(X, Y + 102, PW, 1.5);
    g.fillRect(X, Y + 152, PW, 1.5);
    box(X + 24, Y + 18, 53, 15, 3, '#064145', 1.8);
    box(X + 7, Y + 15, 19, 19, 4, '#fff', 1.8);
    box(X + 12, Y + 19, 9, 9, 5, '#ffd9b0', 1.2);
    text('NDD', X + 31, Y + 22.5, 7, '#fff', 'left', 1.6);
    text('12t', X + 36, Y + 29, 6.5, GOLD, 'left', 1.6);
    amount(X + 92, Y + 21, '17.6m', GOLD, 34);
    amount(X + 132, Y + 21, '321', '#ff7da8', 34);
    text('8-12', X + PW / 2, Y + 47, 11, '#fff', 'center', 3);
    box(X + 36, Y + 122, 18, 24, 7, '#7c5cd6', 1.8);
    box(X + 122, Y + 122, 18, 24, 7, '#4fd0e0', 1.8);
    g.fillStyle = '#f1f1f1';
    g.fillRect(X, Y + 192, PW, PH);
    g.fillStyle = INK;
    g.fillRect(X, Y + 191, PW, 1.5);
    for (let i = 0; i < 8; i++) box(X + 9 + (i % 5) * 32.5, Y + 199 + Math.floor(i / 5) * 33, i === 7 ? 60 : 28, 28, 4, i === 7 ? '#c26be8' : '#ff9d1f', 1.8);
    box(X + 64, Y + 270, 44, 28, 6, '#ffb03a', 2);
    button('Lv 34', X + 113, Y + 272, 32, 24, BLUE, 0, 8);
    dock();
  }
  function tabbed(on) {
    g.fillStyle = PALE;
    g.fillRect(X, Y + PH - 62, PW, 30);
    box(X + 10, Y + PH - 54, PW - 20, 14, 4, SLATE, 1.8);
    ['스킬', '펫', '기술 트리'].forEach((label, i) => {
      if (i === on) box(X + 10 + i * 52, Y + PH - 56, 52, 17, 4, BLUE, 1.8);
      text(label, X + 36 + i * 52, Y + PH - 47, i === on ? 8.5 : 7.5, '#fff', 'center', 1.8);
    });
    box(X + 8, Y + PH - 82, 13, 12, 3, RED, 1.8);
    dock();
    box(X + PW / 2 - 12, Y + PH - 29, 24, 24, 12, RED, 1.8);
    text('✕', X + PW / 2, Y + PH - 16, 11, '#fff', 'center', 2);
  }
  function summon(label, price, y, color) {
    box(X + 58, y, 60, 29, 5, '#0067ad', 1.8);
    box(X + 59, y + 1, 58, 24, 4, BLUE, 0);
    text(label, X + 88, y + 8, 9, '#fff', 'center', 2);
    box(X + 72, y + 15, 9, 6, 2, color, 1.2);
    text(price, X + 95, y + 18.5, 9, '#fff', 'center', 2);
  }
  function page(name) {
    g.fillStyle = '#fff';
    g.fillRect(X, Y, PW, PH);
    text(name, X + PW / 2, Y + 27, 11, '#fff', 'center', 3);
  }
  function skills() {
    page('스킬');
    amount(X + 6, Y + 22, '26.1k', '#2fd14a');
    for (let i = 0; i < 18; i++) {
      const x = X + 22 + (i % 5) * 33,
        y = Y + 62 + Math.floor(i / 5) * 38;
      box(x - 11, y - 11, 22, 22, 11, TILES[(i * 2) % 5], 1.8);
      box(x - 13, y + 14, 26, 5.5, 2.5, '#27324a', 1.2);
      box(x - 13, y + 14, 8 + ((i * 7) % 17), 5.5, 2.5, '#fff', 1.2);
    }
    box(X + 14, Y + 206, PW - 28, 19, 4, SLATE, 1.8);
    summon('소환 x5', '160', Y + 238, '#2fd14a');
    tabbed(0);
  }
  function tiles(count, y0, w, checked = 0) {
    for (let i = 0; i < count; i++) {
      const x = X + 13 + (i % 5) * 31.5,
        y = y0 + Math.floor(i / 5) * w;
      box(x, y, 23, 23, 4, TILES[(i * 3) % 5], 1.8);
      text('Lv.1', x + 11.5, y + 17, 6.5, '#fff', 'center', 1.8);
      if (i < checked) text('✓', x + 11.5, y + 9, 13, '#1fc23c', 'center', 3);
    }
  }
  function pets() {
    page('펫');
    amount(X + 6, Y + 22, '207', '#f4f1e6');
    tiles(15, Y + 48, 32);
    box(X + 14, Y + 150, PW - 28, 19, 4, SLATE, 1.8);
    summon('소환 x1', '100', Y + 177, '#f4f1e6');
    g.fillStyle = '#5b6b8f';
    g.fillRect(X, Y + 214, PW, 62);
    for (let i = 0; i < 3; i++) box(X + 32 + i * 36, Y + 236, 26, 20, 7, '#7fc9d6', 1.8);
    tabbed(1);
  }
  function tech() {
    page('기술 트리');
    amount(X + 6, Y + 22, '91.9k', RED);
    amount(X + 6, Y + 39, '29', '#2fd14a');
    ['대장간', '힘', '스킬, 펫 & 기술', '클랜'].forEach((name, i) => {
      const x = X + 12 + (i % 2) * 81,
        y = Y + 58 + Math.floor(i / 2) * 70;
      box(x, y, 71, 60, 4, '#fff', 1.8);
      box(x, y, 71, 12, 4, SLATE, 1.8);
      text(name, x + 35.5, y + 6.5, 7, '#fff', 'center', 1.5);
      box(x + 24, y + 19, 23, 23, 7, ['#c9d3e0', '#8fb7ff', '#9be0b0', GOLD][i], 1.8);
      text(['69%', '37%', '25%', '0%'][i], x + 35.5, y + 51, 7.5);
    });
    tabbed(2);
  }
  /** A white window over the darkened page behind it. */
  function popup(behind, y, h, shade = '#000a') {
    behind();
    g.fillStyle = shade;
    g.fillRect(X, Y, PW, PH);
    box(X + 7, y, PW - 14, h, 6, '#fff', 1.8);
    box(X + PW / 2 - 11, y + h - 11, 22, 22, 11, RED, 1.8);
    text('✕', X + PW / 2, y + h, 10, '#fff', 'center', 2);
  }
  function mounts() {
    popup(home, Y + 72, 218);
    text('탈것', X + PW / 2, Y + 86, 11, '#fff', 'center', 3);
    amount(X + 68, Y + 95, '18.6k', '#f2a33c', 34);
    box(X + 16, Y + 112, 22, 22, 4, '#e0c2ff', 1.8);
    summon('소환 x1', '42', Y + 238, '#f2a33c');
  }
  function merge(progress) {
    const count = Math.round(20 * progress);
    popup(pets, Y + 44, 256, '#000c');
    box(X + 13, Y + 50, PW - 26, 72, 5, '#dcdcdc', 1.8);
    box(X + 19, Y + 56, 22, 22, 4, '#ffe58a', 1.8);
    box(X + 19, Y + 85, PW - 38, 9, 3, '#27324a', 1.5);
    box(X + 19, Y + 85, (PW - 38) * (0.35 + 0.5 * progress), 9, 3, '#1777d1', 1.5);
    text(Math.round(123 * progress) + ' 선택됨', X + 20, Y + 109, 9, INK, 'left');
    button('업그레이드', X + 116, Y + 100, 40, 18, BLUE, 0, 7);
    tiles(20, Y + 136, 32, count);
  }
  function bonuses(group, scroll) {
    popup(tech, Y + 68, 214);
    text('총 보너스', X + PW / 2, Y + 82, 11, '#fff', 'center', 3);
    const rows = group
      ? ['패시브 피해 +8%', '펫 보너스 피해 +8%', '펫 보너스 체력 +8%', '기술 비용 -24%', '일반 알 속도 +50%', '희귀한 알 속도 +30%', '서사시 알 속도 +30%', '전설 알 속도 +30%', '스킬 소환 비용 -20%', '신화 알 속도 +30%', '추가 알 소환 기회 +30%', '물약 보너스 +22%']
      : ['무기 보너스 +24%', '반지 보너스 +24%', '벨트 보너스 +24%', '탈것 피해 +16%', '탈것 체력 +14%', '무기 최대 레벨 +22', '장갑 최대 레벨 +18', '갑옷 최대 레벨 +14', '신발 최대 레벨 +14', '벨트 최대 레벨 +14', '탈것 소환 비용 -15%', '추가 탈것 소환 기회 +30%'];
    g.save();
    g.beginPath();
    g.rect(X + 10, Y + 92, PW - 20, 168);
    g.clip();
    rows.forEach((row, i) => {
      const wanted = /소환/.test(row),
        y = Y + 106 + i * 19 - scroll * 74;
      if (wanted && scroll > 0.95) box(X + 24, y - 8, PW - 48, 16, 5, '#fff3bf', 1.8, GOLD);
      text(row, X + PW / 2, y, 9);
    });
    g.restore();
  }
  const SCAN = ['닉네임', '스킬', '펫', '기술 트리', '탈것 소환', '펫 합성', '탈것 합성', '추가 탈것', '추가 알', '스킬 소환'];
  /** The app's own progress window. Over a bonus list it shrinks and waits at the top. */
  function checklist(count, top) {
    const x = X + PW - 62,
      y = top ? Y + 4 : Y + 112,
      from = top ? 7 : 0,
      names = SCAN.slice(from);
    box(x, y, 60, top ? 47 : 134, 6, '#3d4c63f2', 1.8);
    text(`재화 스캔 ${count}/${SCAN.length}`, x + 30, y + 8.5, 7.8, '#fff', 'center', 1.8);
    names.forEach((name, i) =>
      text((i + from < count ? '✓ ' : '· ') + name, x + 6, y + 19.5 + i * 9.6, 7.6, i + from < count ? '#8df0a4' : '#fff', 'left'),
    );
    if (!top) button('끝내기', x + 6, y + 114, 48, 16, BLUE, 0, 8);
  }
  const mark = (x, y, w, h, p) => p > 0.3 && p < 0.85 && box(X + x, Y + y, w, h, 6, null, 3, GOLD);

  function table(rows, columns, options = {}) {
    app('재화표', 2, () => {
      const x = X + 8,
        y = Y + 78;
      box(x, y, PW - 16, 172, 9, '#fff');
      g.save();
      g.beginPath();
      g.roundRect(x + 1.2, y + 1.2, PW - 18.4, 169.6, 8);
      g.clip();
      g.fillStyle = SLATE;
      g.fillRect(x, y, PW - 16, 30);
      text('닉네임', x + 8, y + 16, 11, '#fff', 'left');
      let cx = x + 58;
      for (const c of columns) {
        const w = c.w * (c.gone ? 1 - c.gone : 1);
        g.globalAlpha = c.gone ? 1 - c.gone : 1;
        text(c.name, cx + w / 2 - (options.drop ? 6 : 0), y + 16, 11, c.on ? GOLD : '#fff');
        if (options.drop && w > 30) {
          box(cx + w - 15, y + 9, 13, 13, 7, RED, 1.5);
          text('✕', cx + w - 8.5, y + 16, 8, '#fff');
        }
        rows.forEach((r, i) => text(r[c.key], cx + w / 2, y + 47 + (r.at ?? i) * 28, 11));
        g.globalAlpha = 1;
        cx += w;
      }
      rows.forEach((r, i) => {
        const ry = y + 47 + (r.at ?? i) * 28;
        text(r.name, x + 8, ry, 11, r.me ? '#0067ad' : INK, 'left');
      });
      for (let i = 1; i < 5; i++) {
        g.fillStyle = '#d9dee5';
        g.fillRect(x + 2, y + 32 + i * 28, PW - 20, 1.5);
      }
      g.restore();
      if (options.over) options.over(x, y);
    });
  }
  function orders(x, y, press) {
    box(x, y, 156, 48, 8, '#111827ee', 2);
    text('간부 지시', x + 8, y + 10, 10, '#fff', 'left');
    [
      ['평시', '#475569', '#fff'],
      ['발사 대기', '#ffc107', INK],
      ['발사', '#dc2626', '#fff'],
    ].forEach(([label, color, ink], i) => {
      box(x + 5 + i * 49.5, y + 19 + (press === i ? 2 : 0), 47, 24, 5, color, 1.5);
      text(label, x + 28.5 + i * 49.5, y + 31.5 + (press === i ? 2 : 0), 10.5, ink);
    });
  }
  function lock(a, b, order, pop) {
    const sky = g.createLinearGradient(0, Y, 0, Y + PH);
    sky.addColorStop(0, '#14213d');
    sky.addColorStop(1, '#3c5a80');
    g.fillStyle = sky;
    g.fillRect(X, Y, PW, PH);
    text('10:54', X + PW / 2, Y + 66, 42, '#fff');
    text('12월 30일 수요일', X + PW / 2, Y + 98, 12, '#dbe6f5');
    if (!pop) return;
    g.globalAlpha = pop;
    const y = Y + 128 + (1 - pop) * 20;
    box(X + 10, y, PW - 20, 92, 14, '#f6f8fb', 0);
    text(order || '평시', X + 22, y + 17, 14, order ? '#c81e2b' : INK, 'left');
    text('적 온라인 21/50', X + PW - 22, y + 17, 10.5, MUTED, 'right');
    box(X + 22, y + 32, PW - 44, 10, 5, '#d43c48', 0);
    box(X + 22, y + 32, (PW - 44) * 0.62, 10, 5, '#0d83ee', 0);
    text(comma(a), X + 22, y + 57, 12, '#0067ad', 'left');
    text('격차 +' + comma(a - b), X + PW / 2, y + 76, 11.5, MUTED);
    text(comma(b), X + PW - 22, y + 57, 12, '#b3141f', 'right');
    g.globalAlpha = 1;
  }

  const PEOPLE = [
    { name: 'NDD', points: '600k', ticket: '26.1k', egg: '7', me: true },
    { name: '망치왕', points: '413k', ticket: '41.0k', egg: '210' },
    { name: '대장장이', points: '618k', ticket: '8.0k', egg: '1.2k' },
    { name: '불꽃', points: '159k', ticket: '12.5k', egg: '40' },
  ];
  const HEADS = [
    { key: 'points', name: '합계', w: 34 },
    { key: 'ticket', name: '티켓', w: 34 },
    { key: 'egg', name: '껍질', w: 34 },
  ];

  const topics = [
    {
      name: '점수 보내기',
      note: '송신 중에 화면을 잠그면 멈춥니다. 상태 창이 게임의 점수를 가리지 않게 옮겨 주세요.',
      steps: [
        ['앱에서 점수 송신을 켜고 화면 공유를 허용합니다.', (p) => {
          const t = tap(p, 214, 146);
          phone(() => appWar(t.done ? '점수 화면 대기' : '대기', t.done ? '#8a5a00' : MUTED, { tx: t.done }, { tx: t.down }));
          t.draw();
        }],
        ['게임에서 전쟁 화면을 엽니다.', (p) => {
          const slide = part(p, 0.05, 0.4);
          phone(() => {
            appWar('점수 화면 대기', '#8a5a00', { tx: true });
            g.save();
            g.translate((1 - slide) * PW, 0);
            war(46353673, 50165517);
            pill('점수 화면 대기', '#ffd24d');
            g.restore();
          });
        }],
        ['초록색 ● 점수 전송 중이 보이면 끝입니다. 여러 명이 보내도 점수는 서버 한 곳에 모입니다.', (p) => {
          server(150, 66, p);
          flow(p, 82, 172, 124, 112, '#0d83ee');
          flow(p + 0.17, 218, 172, 176, 112, '#0d83ee');
          small(78, 268, 0.5, sending(p));
          small(222, 268, 0.5, sending(p));
        }],
      ],
    },
    {
      name: '점수 받기',
      note: '다른 사람이 점수를 보내고 있어야 받을 수 있습니다. 아무도 보내지 않으면 점수가 뜨지 않습니다. 창 크기와 투명도는 설정의 수신 창 모양에서 바꿉니다.',
      steps: [
        ['다른 사람이 점수를 보내면 서버가 받아서 나눠 줍니다. 보내는 사람이 한 명은 있어야 합니다.', (p) => {
          server(150, 66, p);
          flow(p, 82, 164, 124, 112, '#0d83ee');
          flow(p + 0.5, 176, 112, 218, 164, '#1fa04a');
          small(78, 260, 0.5, sending(p));
          small(222, 260, 0.5, () => {
            hills(p * 30);
            board(X + 14, Y + 60, 46353673 + p * 90000, 50165517 + p * 60000, '', 1.42);
          });
          text('보내는 사람', 78, 361, 12.5);
          text('받는 사람', 222, 361, 12.5);
        }],
        ['앱에서 점수 수신을 켭니다.', (p) => {
          const t = tap(p, 214, 190);
          phone(() => {
            appWar(t.done ? '연결됨' : '대기', t.done ? '#14803a' : MUTED, { rx: t.done }, { rx: t.down });
            if (t.done) board(X + 66, Y + 6, 46353673, 45165517);
          });
          t.draw();
        }],
        ['다른 앱 위에 점수 창이 뜹니다. 끌어서 편한 곳으로 옮기세요.', (p) => {
          const go = part(p, 0.2, 0.7),
            x = mix(X + 66, X + 14, go),
            y = mix(Y + 6, Y + 232, go);
          phone(() => {
            hills(p * 30);
            board(x, y, 46353673 + p * 60000, 45165517);
          });
          finger(x + 52, y + 26, part(p, 0.1, 0.2) * (1 - part(p, 0.72, 0.82)));
        }],
        ['간부가 지시하면 창 전체가 노란색이나 빨간색으로 바뀝니다.', (p) => {
          const order = p < 0.2 ? '' : p < 0.6 ? '발사 대기' : '발사!';
          phone(() => {
            hills(30);
            board(X + 14, Y + 180, 46413673, 45165517, order, 1.42);
          });
        }],
      ],
    },
    {
      name: '적 온라인 세기',
      note: '점수 송신이 켜져 있어야 합니다. 80% 이상 확인하고 닫아도 공유됩니다. 우리 길드 명단은 세지 않습니다.',
      steps: [
        ['점수를 보내는 상태에서 적 길드 명단을 엽니다.', (p) => {
          const t = tap(p, X + 138, Y + 212);
          phone(() => {
            if (t.done) roster(0, 6);
            else {
              war(46353673, 50165517);
              pill('점수 전송 중', GREEN);
            }
          });
          t.draw();
        }],
        ['끝까지 천천히 스크롤합니다. 버튼은 없고 자동으로 셉니다.', (p) => {
          const s = part(p, 0.05, 0.95) * 640,
            swipe = (p * 4) % 1;
          phone(() => roster(s, Math.round(6 + part(p, 0.05, 0.95) * 42)));
          finger(X + 128, mix(Y + 268, Y + 140, part(swipe, 0.1, 0.8)), swipe < 0.85 ? 0.7 : 0);
        }],
        ['모두 확인하면 바로 공유됩니다.', (p) => {
          phone(() => roster(640, 50));
          const s = part(p, 0.05, 0.25);
          g.save();
          g.translate(150, 215);
          g.scale(s, s);
          box(-62, -26, 124, 52, 14, '#1fc23c');
          text('공유 완료!', 0, 1, 20, '#fff', 'center', 4);
          g.restore();
        }],
      ],
    },
    {
      name: '재화 스캔',
      note: '점수 송신과 동시에 쓸 수 없습니다. 읽은 숫자와 닉네임은 앱에서 고칠 수 있습니다.',
      steps: [
        ['재화 스캔에서 스캔 시작을 누르고 화면 공유를 허용합니다.', (p) => {
          const t = tap(p, 214, 124);
          phone(() => {
            app('재화 스캔', 1, () => {
              button(t.done ? '스캔 끝내기' : '스캔 시작', X + 12, Y + 72, PW - 24, 38, t.done ? RED : BLUE, t.down);
              box(X + 12, Y + 124, PW - 24, 120, 10, '#fff');
              text('예상 전쟁 점수', X + PW / 2, Y + 142, 11, MUTED);
              text('—', X + PW / 2, Y + 166, 22);
              ['스킬 티켓', '태엽'].forEach((n, i) => {
                text(n, X + 24, Y + 197 + i * 26, 11.5, INK, 'left');
                box(X + 96, Y + 187 + i * 26, 56, 20, 6, '#f1f4f7', 1.5);
              });
            });
          });
          t.draw();
        }],
        ['게임 메인 화면을 열면 닉네임을 자동으로 읽습니다.', (p) => {
          phone(() => {
            home();
            mark(4, 12, 76, 25, p);
            checklist(p > 0.6 ? 1 : 0);
          });
        }],
        ['스킬, 펫, 기술 트리, 탈것 소환 화면을 한 번씩 엽니다. 읽으면 ✓가 붙습니다.', (p) => {
          const i = Math.min(3, Math.floor(p * 4)),
            q = p * 4 - i;
          phone(() => {
            [skills, pets, tech, mounts][i]();
            if (i === 3) mark(63, 91, 46, 17, q);
            else mark(2, i === 2 ? 35 : 18, 48, 17, q);
            if (i !== 2) mark(55, [235, 174, 0, 235][i], 66, 35, q);
            checklist(1 + i + (q > 0.55 ? 1 : 0));
          });
        }],
        ['펫 합성과 탈것 합성 화면에서는 합칠 것을 모두 선택합니다.', (p) => {
          const go = part(p, 0.1, 0.65),
            i = Math.min(19, Math.floor(go * 20));
          phone(() => {
            merge(go);
            mark(16, 101, 52, 16, part(p, 0.66, 1));
            checklist(p > 0.8 ? 6 : 5);
          });
          if (p < 0.7) finger(X + 26 + (i % 5) * 31.5, Y + 152 + Math.floor(i / 5) * 32, 0.6);
        }],
        ['기술 트리에서 힘, 그리고 스킬, 펫 & 기술의 총 보너스를 아래로 내립니다. 진행 창은 저절로 위로 비켜납니다.', (p) => {
          const i = p < 0.5 ? 0 : 1,
            q = p * 2 - i,
            go = part(q, 0.1, 0.6);
          phone(() => {
            bonuses(i, go);
            checklist((i ? 8 : 7) + (q > 0.75 ? i + 1 : 0), true);
          });
          if (q < 0.65) finger(X + 52, mix(Y + 230, Y + 130, go), 0.7);
        }],
        ['끝내기를 누르면 읽은 숫자가 재화표에 자동으로 저장됩니다. 전에 올린 숫자는 새 숫자로 바뀝니다.', (p) => {
          const t = tap(p, X + PW - 32, Y + 236, 0.02, 0.24);
          phone(() => {
            if (!t.done) {
              home();
              checklist(10);
              return;
            }
            app('재화 스캔', 1, () => {
              box(X + 10, Y + 46, PW - 20, 142, 10, '#fff');
              text('예상 전쟁 점수 합계', X + PW / 2, Y + 62, 11, MUTED);
              text(comma(600025 * part(p, 0.3, 0.6)), X + PW / 2, Y + 86, 25);
              [101875, 344400, 255625, 344400, 153750].forEach((n, i) => {
                text(i + 1 + '일차', X + 27 + i * 30.5, Y + 108, 8.5, MUTED);
                text(Math.round(n / 1000) + 'k', X + 27 + i * 30.5, Y + 121, 10);
              });
              text('스킬 티켓', X + 22, Y + 145, 11, INK, 'left');
              text('26,100', X + PW - 22, Y + 145, 11, INK, 'right');
              text('태엽', X + 22, Y + 168, 11, INK, 'left');
              text('18,600', X + PW - 22, Y + 168, 11, INK, 'right');
              const pop = part(p, 0.55, 0.7);
              if (pop) box(X + 10, Y + 204 + (1 - pop) * 14, PW - 20, 52, 10, '#1fc23c');
              if (pop) text('NDD', X + PW / 2, Y + 220 + (1 - pop) * 14, 13, '#fff', 'center', 3);
              if (pop) text('재화표에 저장했습니다', X + PW / 2, Y + 240 + (1 - pop) * 14, 13, '#fff', 'center', 3);
            });
          });
          t.draw();
        }],
      ],
    },
    {
      name: '재화표',
      note: '닉네임은 처음 등록한 기기에서만 고칠 수 있습니다. 휴대폰을 바꿨다면 간부에게 잠금 해제를 부탁하세요.',
      steps: [
        ['재화표 탭에서 모두의 재화와 일차별 점수를 봅니다. 열 이름을 누르면 정렬됩니다.', (p) => {
          const t = tap(p, X + 83, Y + 100),
            m = part(p, 0.47, 0.72),
            to = [1, 2, 0, 3];
          phone(() => table(PEOPLE.map((r, i) => ({ ...r, at: mix(i, to[i], m) })), HEADS.map((c, i) => ({ ...c, on: i === 0 && t.done }))));
          t.draw();
        }],
        ['간부로 로그인하면 열 이름 옆 ✕로 열을 삭제할 수 있습니다. 되돌릴 수도 있습니다.', (p) => {
          const t = tap(p, X + 160, Y + 98),
            gone = part(p, 0.5, 0.72),
            order = [PEOPLE[2], PEOPLE[0], PEOPLE[1], PEOPLE[3]];
          phone(() => table(order, HEADS.map((c, i) => (i === 2 ? { ...c, gone } : c)), {
            drop: true,
            over: (x, y) => {
              if (gone < 1) return;
              box(x + 14, y + 186, 132, 22, 11, '#ffe9a8', 2);
              text('껍질 되돌리기', x + 80, y + 197.5, 11.5);
            },
          }));
          t.draw();
        }],
      ],
    },
    {
      name: '잠금화면 점수판',
      note: '알림과 배터리 제한 해제를 물으면 모두 허용하세요. 점수를 보내는 휴대폰은 잠그면 안 됩니다.',
      steps: [
        ['앱에서 잠금화면 점수판을 켜고 알림을 허용합니다.', (p) => {
          const t = tap(p, 214, 234);
          phone(() => appWar(t.done ? '연결됨' : '대기', t.done ? '#14803a' : MUTED, { lock: t.done }, { lock: t.down }));
          t.draw();
        }],
        ['화면을 잠가도 점수와 격차가 보입니다.', (p) => {
          phone(() => {
            lock(46353673 + p * 50000, 45165517, '', part(p, 0.25, 0.5));
            const black = 1 - part(p, 0.05, 0.25);
            g.globalAlpha = black;
            g.fillStyle = '#000';
            g.fillRect(X, Y, PW, PH);
            g.globalAlpha = 1;
          });
        }],
        ['새 지시가 오면 진동합니다. 발사와 발사 대기는 진동이 다릅니다.', (p) => {
          const buzz = p > 0.3 && p < 0.62;
          phone(() => lock(46403673, 45165517, p > 0.3 ? '발사!' : '', 1), buzz ? Math.sin(p * 330) * 3.5 : 0);
          if (buzz)
            for (const side of [-1, 1])
              for (let i = 0; i < 2; i++) {
                g.beginPath();
                g.arc(150 + side * 88, 190, 14 + i * 10, side < 0 ? Math.PI * 0.75 : -Math.PI * 0.25, side < 0 ? Math.PI * 1.25 : Math.PI * 0.25);
                g.lineWidth = 4;
                g.strokeStyle = RED;
                g.stroke();
              }
        }],
      ],
    },
    {
      name: '간부 지시',
      note: '지시는 평시를 누를 때까지 모두의 화면에 남습니다. 간부 코드는 다른 사람에게 보여 주지 마세요.',
      steps: [
        ['설정에서 간부 로그인을 누르고 간부 코드를 넣습니다.', (p) => {
          const t = tap(p, 214, 128);
          phone(() =>
            app('설정', 3, () => {
              box(X + 12, Y + 52, PW - 24, 84, 10, '#fff');
              text('간부', X + 24, Y + 70, 14, INK, 'left');
              button(t.done ? '간부 로그아웃' : '간부 로그인', X + 24, Y + 84, PW - 48, 38, t.done ? RED : BLUE, t.down);
            }),
          );
          t.draw();
        }],
        ['점수 송신을 켜면 지시 버튼이 나타납니다. 발사를 누르면 모두의 창이 빨갛게 바뀝니다.', (p) => {
          const t = tap(p, X + 137, Y + 288);
          phone(() => {
            war(46353673, 45165517);
            pill('점수 전송 중', GREEN);
            board(X + 36, Y + 120, 46353673, 45165517, t.done ? '발사!' : '');
            orders(X + 10, Y + 256, t.down > 0.3 ? 2 : -1);
          });
          t.draw();
        }],
        ['끝나면 평시를 눌러 원래대로 돌립니다.', (p) => {
          const t = tap(p, X + 38, Y + 288);
          phone(() => {
            war(46353673, 45165517);
            pill('점수 전송 중', GREEN);
            board(X + 36, Y + 120, 46353673, 45165517, t.done ? '' : '발사!');
            orders(X + 10, Y + 256, t.down > 0.3 ? 0 : -1);
          });
          t.draw();
        }],
      ],
    },
  ];

  let topic = topics[0],
    clock = 0,
    last = 0,
    shown = -1,
    // Without motion each step shows its finished picture, and the list moves between them.
    paused = matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (paused) clock = STEP * 0.8;

  function draw() {
    const step = Math.floor(clock / STEP) % topic.steps.length;
    g.setTransform(canvas.width / W, 0, 0, canvas.height / H, 0, 0);
    g.clearRect(0, 0, W, H);
    box(4, 4, W - 8, H - 8, 18, '#dcecef', 0);
    topic.steps[step][1]((clock % STEP) / STEP);
    if (step === shown) return;
    shown = step;
    [...$('steps').children].forEach((li, i) => li.firstChild.toggleAttribute('aria-current', i === step));
    canvas.setAttribute('aria-label', topic.steps[step][0]);
  }
  function tick(now) {
    if (!paused && !document.hidden) {
      clock = (clock + Math.min(100, now - last)) % (STEP * topic.steps.length);
      draw();
    }
    last = now;
    requestAnimationFrame(tick);
  }
  function choose(next) {
    topic = next;
    clock = paused ? STEP * 0.8 : 0;
    shown = -1;
    $('title').textContent = topic.name;
    $('note').textContent = topic.note;
    $('steps').replaceChildren(
      ...topic.steps.map(([label], i) => {
        const li = document.createElement('li'),
          b = document.createElement('button'),
          n = document.createElement('b'),
          s = document.createElement('span');
        b.type = 'button';
        n.textContent = i + 1;
        s.textContent = label;
        b.append(n, s);
        b.onclick = () => {
          clock = STEP * (i + (paused ? 0.8 : 0));
          draw();
        };
        li.append(b);
        return li;
      }),
    );
    for (const [i, b] of [...$('topics').children].entries()) b.setAttribute('aria-selected', topics[i] === topic);
    draw();
  }
  function size() {
    const scale = Math.min(3, devicePixelRatio || 1);
    canvas.width = Math.round(canvas.clientWidth * scale);
    canvas.height = Math.round((canvas.clientWidth * H * scale) / W);
    draw();
  }
  for (const one of topics) {
    const b = document.createElement('button');
    b.type = 'button';
    b.setAttribute('role', 'tab');
    b.textContent = one.name;
    b.onclick = () => choose(one);
    $('topics').append(b);
  }
  const label = () => ($('pause').textContent = paused ? '재생' : '멈춤');
  $('pause').onclick = () => {
    paused = !paused;
    label();
  };
  label();
  document.documentElement.classList.toggle('in-app', Boolean(window.ForgeApp));
  choose(topic);
  size();
  addEventListener('resize', size);
  document.fonts?.load('16px Jua', '가A1').then(draw);
  // For checking single pictures in tests.
  window.guideAt = (i, step, p) => {
    paused = true;
    choose(topics[i]);
    clock = STEP * (step + p);
    draw();
  };
  requestAnimationFrame(tick);
})();
