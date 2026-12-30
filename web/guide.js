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
  function ticket(x, y, color = '#2fd14a') {
    box(x - 12, y - 7, 24, 14, 3, color, 2);
    text('★', x, y + 0.5, 9, '#fff3c4');
  }
  function amount(x, y, value, color) {
    box(x, y, 70, 19, 7, '#676767', 2);
    ticket(x + 6, y + 10, color);
    text(value, x + 64, y + 10.5, 12, '#fff', 'right', 2.6);
  }
  function gamePage(name, value, color, extra) {
    g.fillStyle = '#fff';
    g.fillRect(X, Y, PW, PH);
    text(name, X + PW / 2 + 22, Y + 26, 16, '#fff', 'center', 4);
    amount(X + 10, Y + 16, value, color);
    for (let i = 0; i < 12; i++) {
      box(X + 14 + (i % 4) * 39, Y + 52 + Math.floor(i / 4) * 42, 32, 32, 8, ['#ffe58a', '#ffc9c9', '#bfe6ff', '#e0c2ff'][(i * 3) % 4], 2);
      if (extra > i / 12) text('✓', X + 30 + (i % 4) * 39, Y + 69 + Math.floor(i / 4) * 42, 22, '#1fc23c', 'center', 4);
    }
    button('소환 x5', X + 40, Y + 262, 96, 36, BLUE);
  }
  function checklist(items, count) {
    const x = X + PW - 84,
      y = Y + 108;
    box(x, y, 80, 112, 9, '#3d4c63f2', 2);
    text(`재화 스캔 ${count}/${items.length}`, x + 40, y + 12, 10.5, '#fff', 'center', 2.4);
    items.forEach((name, i) => text((i < count ? '✓ ' : '· ') + name, x + 8, y + 28 + i * 14, 10.5, i < count ? '#8df0a4' : '#fff', 'left'));
    button('끝내기', x + 8, y + 84, 64, 23, BLUE, 0, 10.5);
  }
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
    { key: 'points', name: '점수', w: 34 },
    { key: 'ticket', name: '티켓', w: 34 },
    { key: 'egg', name: '껍질', w: 34 },
  ];
  const SCAN = ['스킬', '펫', '탈것', '합성'];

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
        ['초록색 ● 점수 전송 중이 보이면 끝입니다. 점수가 모두에게 전달됩니다.', (p) => {
          phone(() => {
            war(46353673 + p * 90000, 50165517 + p * 60000);
            pill('점수 전송 중', GREEN);
          });
          for (const [x, i] of [[27, 0], [273, 1]]) {
            for (let k = 0; k < 3; k++) {
              const q = (p * 2.5 + k / 3) % 1;
              g.globalAlpha = 1 - q;
              g.beginPath();
              g.arc(mix(i ? 246 : 54, i ? 262 : 38, q), 190, 3.5, 0, 7);
              g.fillStyle = '#1fc23c';
              g.fill();
              g.globalAlpha = 1;
            }
            box(x - 13, 168, 26, 44, 6, INK, 0);
            box(x - 10, 172, 20, 36, 3, '#dff3ff', 0);
            box(x - 8, 182, 16, 6, 2, '#0d83ee', 0);
            box(x - 1, 182, 9, 6, 2, '#d43c48', 0);
          }
        }],
      ],
    },
    {
      name: '점수 받기',
      note: '창 크기와 투명도는 설정의 수신 창 모양에서 바꿉니다.',
      steps: [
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
      note: '점수 송신과 동시에 쓸 수 없습니다. 읽은 숫자는 앱에서 고칠 수 있습니다.',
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
        ['게임에서 스킬, 펫, 기술 트리, 탈것 화면을 한 번씩 엽니다. 읽으면 ✓가 붙습니다.', (p) => {
          const i = Math.min(2, Math.floor(p * 3)),
            q = p * 3 - i;
          phone(() => {
            gamePage(['스킬', '펫', '탈것'][i], ['26.1k', '207', '18.6k'][i], ['#2fd14a', '#f4f1e6', '#f2a33c'][i], 0);
            if (q > 0.35 && q < 0.75) box(X + 5, Y + 12, 80, 28, 9, null, 3.5, GOLD);
            checklist(SCAN, i + (q > 0.6 ? 1 : 0));
          });
        }],
        ['합성 화면에서는 합칠 것을 모두 선택합니다.', (p) => {
          phone(() => {
            gamePage('합성', '123', '#ffc98a', part(p, 0.1, 0.65));
            checklist(SCAN, p > 0.78 ? 4 : 3);
          });
          if (p < 0.7) finger(X + 30 + (Math.floor(part(p, 0.1, 0.65) * 11.9) % 4) * 39, Y + 74 + Math.floor(part(p, 0.1, 0.65) * 2.99) * 42, 0.6);
        }],
        ['끝내기를 누르면 예상 점수가 나옵니다.', (p) => {
          phone(() =>
            app('재화 스캔', 1, () => {
              box(X + 12, Y + 52, PW - 24, 208, 10, '#fff');
              text('예상 전쟁 점수', X + PW / 2, Y + 71, 12, MUTED);
              text(comma(600025 * part(p, 0.05, 0.5)), X + PW / 2, Y + 98, 27);
              [
                ['스킬 티켓', '26,100'],
                ['태엽', '18,600'],
                ['합칠 펫과 알', '123'],
                ['녹색 물약', '29'],
              ].forEach(([n, v], i) => {
                text(n, X + 24, Y + 134 + i * 31, 12, INK, 'left');
                box(X + 96, Y + 122 + i * 31, 56, 24, 6, '#f1f4f7', 1.5);
                text(v, X + 148, Y + 134.5 + i * 31, 12, INK, 'right');
              });
            }),
          );
        }],
      ],
    },
    {
      name: '재화표',
      note: '닉네임은 처음 등록한 기기에서만 고칠 수 있습니다. 휴대폰을 바꿨다면 간부에게 잠금 해제를 부탁하세요.',
      steps: [
        ['재화 스캔에서 닉네임을 적고 재화표에 올리기를 누릅니다.', (p) => {
          const t = tap(p, 214, 214, 0.35, 0.65),
            name = 'NDD'.slice(0, Math.floor(part(p, 0.05, 0.3) * 3.4));
          phone(() =>
            app('재화 스캔', 1, () => {
              box(X + 12, Y + 84, PW - 24, 146, 10, '#fff');
              text('닉네임', X + 24, Y + 104, 12, MUTED, 'left');
              box(X + 24, Y + 116, PW - 48, 30, 8, '#f1f4f7', 2);
              text(name + (p < 0.33 && (p * 20) % 2 > 1 ? '|' : ''), X + 34, Y + 131.5, 15, INK, 'left');
              button(t.done ? '올렸습니다!' : '재화표에 올리기', X + 24, Y + 164, PW - 48, 40, t.done ? '#7183a0' : BLUE, t.down);
            }),
          );
          t.draw();
        }],
        ['재화표 탭에서 모두의 재화를 봅니다. 열 이름을 누르면 정렬됩니다.', (p) => {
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
