(() => {
  'use strict';
  const $ = (id) => document.getElementById(id),
    phone = document.body.classList.contains('iphone'),
    tokenKey = phone ? 'forgewar.iphone.guest' : 'forgewar.guest',
    adminKey = 'forgewar.admin';
  // Never inherit admin credentials in a frame. Keep its guest token in memory.
  const embedded = window.self !== window.top;
  function savedToken() {
    if (embedded) return '';
    try {
      return (!phone && sessionStorage.getItem(adminKey)) || localStorage.getItem(tokenKey) || '';
    } catch {
      return '';
    }
  }
  let joining = 0,
    retryTimer = 0,
    token = savedToken(),
    me = null,
    ws = null,
    offset = 0,
    rtt = 0,
    pingTimer = 0,
    chart = [],
    onlineSamples = [],
    onlineView = null,
    lastScoreId = '',
    lastCommandId = '',
    lastWar = null,
    cachedEndToEndId = '',
    cachedEndToEnd = null,
    toastTimer = 0,
    alertEnabled = false,
    audio = null,
    lastState = null,
    hasRenderedInitialState = false;
  const number = (n) =>
    Number.isFinite(Number(n)) ? Math.max(0, Math.round(Number(n))).toLocaleString('en-US') : '—';
  function toast(text) {
    const e = $('toast');
    e.textContent = text;
    e.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => e.classList.remove('show'), 2500);
  }
  function setConn(ok, text) {
    if (!ok) {
      $('activeCount').textContent = '—';
      $('teamOnline').textContent = '—';
    }
    const c = document.querySelector('.connection'),
      lost = document.querySelector('.connection-error');
    if (c) {
      $('connDot').className = 'dot ' + (ok ? 'online' : 'offline');
      $('connText').textContent = text;
      c.classList.remove('hidden');
    }
    if (lost) {
      lost.classList.toggle('hidden', ok || text === '연결 중');
      if (!ok && text !== '연결 중') lost.lastChild.textContent = text;
    }
  }
  function errorText(e) {
    return e?.detail || e?.message || '요청을 완료하지 못했습니다.';
  }
  async function api(path, body) {
    const res = await fetch(path, {
      method: body ? 'POST' : 'GET',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: 'Bearer ' + token } : {}),
      },
      ...(body ? { body: JSON.stringify(body) } : {}),
    });
    let data = {};
    try {
      data = await res.json();
    } catch {}
    if (!res.ok) throw Error(errorText(data));
    return data;
  }
  function forget() {
    const previous = token;
    token = '';
    if (embedded) return;
    try {
      if (!phone && sessionStorage.getItem(adminKey) === previous) sessionStorage.removeItem(adminKey);
      else if (localStorage.getItem(tokenKey) === previous) localStorage.removeItem(tokenKey);
      token = localStorage.getItem(tokenKey) || '';
    } catch {}
  }
  async function enter() {
    if (joining) return;
    joining = 1;
    clearTimeout(retryTimer);
    try {
      if (!token) {
        me = await api('/api/guest', {});
        token = me.token;
        if (!embedded) {
          try {
            localStorage.setItem(tokenKey, token);
          } catch {}
        }
      }
      account();
      connect();
    } catch {
      setConn(false, '연결 끊김');
      retryTimer = setTimeout(enter, 2500);
    } finally {
      joining = 0;
    }
  }
  function account() {
    const admin = !phone && !embedded && me?.role === 'admin';
    $('adminLink').classList.toggle('hidden', !admin);
    $('logoutBtn').classList.toggle('hidden', !admin);
  }
  function disconnect() {
    clearInterval(pingTimer);
    if (ws) {
      ws.onclose = null;
      ws.close();
      ws = null;
    }
  }
  function connect() {
    disconnect();
    if (!token) return;
    setConn(false, '연결 중');
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    ws = new WebSocket(`${proto}//${location.host}/ws`);
    ws.onopen = () => {
      ws.send(JSON.stringify({ type: 'auth', token, tx: false, rx: true }));
      ping();
      clearInterval(pingTimer);
      pingTimer = setInterval(() => {
        if (ws?.readyState === 1) ping();
      }, 2000);
    };
    ws.onmessage = (e) => {
      let m;
      try {
        m = JSON.parse(e.data);
      } catch {
        return;
      }
      if (m.type === 'hello') {
        me = { ...me, name: m.name, role: m.role };
        account();
        if (Array.isArray(m.history)) {
          chart = m.history.slice(-90).map(([at, left, right]) => ({ at, left, right }));
          drawChart();
        }
        if (Array.isArray(m.onlineHistory)) {
          onlineSamples = normalizeOnline(m.onlineHistory);
          renderOnlineSummary();
          drawOnlineChart();
        }
        return;
      }
      if (m.type === 'pong') {
        const now = Date.now();
        rtt = Math.max(0, now - m.at);
        offset = m.serverAt - (m.at + now) / 2;
        return;
      }
      if (m.type === 'role') {
        me.role = m.role;
        account();
        return;
      }
      if (m.type === 'error') {
        toast(m.reason || '연결 오류');
        return;
      }
      if (m.type === 'state') renderState(m);
    };
    ws.onclose = (e) => {
      setConn(false, e.code === 4401 ? '연결 중' : '연결 끊김');
      ws = null;
      if (e.code === 4401) {
        forget();
        me = null;
        clearTimeout(retryTimer);
        retryTimer = setTimeout(enter, 500);
        return;
      }
      if (token)
        setTimeout(() => {
          if (
            token &&
            (!ws || ws.readyState === WebSocket.CLOSED || ws.readyState === WebSocket.CLOSING)
          )
            connect();
        }, 1500);
    };
    ws.onerror = () => setConn(false, '연결 오류');
  }
  function ping() {
    if (ws?.readyState === 1)
      ws.send(
        JSON.stringify({ type: 'ping', at: Date.now(), rtt: Number.isFinite(rtt) ? rtt : 0 }),
      );
  }
  function renderState(s) {
    lastState = s;
    const now = Date.now() + offset;
    renderCommand(s.command, now);
    setConn(true, '연결됨');
    if (lastWar !== null && lastWar !== s.war) {
      chart = [];
      onlineSamples = [];
      lastScoreId = '';
      cachedEndToEndId = '';
      cachedEndToEnd = null;
      drawChart();
      drawOnlineChart();
    }
    lastWar = s.war;
    $('activeCount').textContent = number(s.active || 0);
    $('teamOnline').textContent = Number.isInteger(s.teamOnline) ? number(s.teamOnline) : '—';
    const scoreKey = s.score ? (s.score.id ?? s.score.at ?? '') : '';
    if (!s.score) {
      cachedEndToEndId = '';
      cachedEndToEnd = null;
    } else if (scoreKey && scoreKey !== cachedEndToEndId) {
      cachedEndToEndId = scoreKey;
      cachedEndToEnd =
        !hasRenderedInitialState || !s.live || s.serverAt - s.score.at > 1000
          ? s.score.delayMs
          : Number.isFinite(s.score.capturedAt)
            ? Math.max(0, Math.round(now - s.score.capturedAt))
            : null;
    }
    const endToEnd = cachedEndToEnd;
    $('compactLatency').textContent =
      '지연 ' + (endToEnd !== null ? number(endToEnd) : '—') + ' ms';
    const stale = !s.live;
    if (s.score) {
      const left = Number(s.score.left),
        right = Number(s.score.right),
        diff = left - right;
      $('scoreLeft').textContent = scoreFormat(left);
      $('scoreRight').textContent = scoreFormat(right);
      $('scoreGap').textContent = scoreFormat(Math.abs(diff));
      $('scoreGap').dataset.lead = diff > 0 ? 'us' : diff < 0 ? 'them' : '';
      $('barLeft').style.width = barShare(left, right) + '%';
      $('barLeft').parentElement.dataset.lead = diff > 0 ? 'us' : diff < 0 ? 'them' : '';
      $('scoreAge').textContent = (stale ? '마지막 점수 ' : '점수 ') + ago(s.score.at, now);
      if (s.score.id && s.score.id !== lastScoreId) {
        lastScoreId = s.score.id;
        const last = chart.at(-1);
        if (!last || last.at !== s.score.at || last.left !== left || last.right !== right) {
          chart.push({ at: s.score.at, left, right });
          if (chart.length > 90) chart = chart.slice(-90);
          drawChart();
        }
        sendRender('score', s.score.id);
      }
    } else {
      $('scoreLeft').textContent = '—';
      $('scoreRight').textContent = '—';
      $('scoreGap').textContent = '—';
      $('scoreGap').dataset.lead = '';
      $('barLeft').style.width = '50%';
      $('barLeft').parentElement.dataset.lead = '';
      $('scoreAge').textContent = '점수 —';
    }
    $('chartEmpty').classList.toggle('hidden', chart.length > 0);
    $('chartCount').textContent = chart.length ? `${chart.length}개` : '기록 없음';
    updateOnlineState(s);
    hasRenderedInitialState = true;
  }
  // The bar leans further than the real share so that a narrow lead is visible. The numbers stay exact.
  function barShare(left, right) {
    const sum = left + right,
      diff = left - right;
    if (!(sum > 0) || !diff) return 50;
    return 50 + Math.sign(diff) * Math.min(36, 6 + 50 * Math.sqrt(Math.abs(diff) / sum));
  }
  function scoreFormat(n) {
    if (!Number.isFinite(n)) return '—';
    if (innerWidth >= 190) return number(n);
    if (innerWidth >= 150) return String(Math.trunc(n));
    const a = Math.abs(n);
    return a >= 1e9
      ? (n / 1e9).toFixed(1) + 'B'
      : a >= 1e6
        ? (n / 1e6).toFixed(1) + 'M'
        : a >= 1e3
          ? (n / 1e3).toFixed(1) + 'K'
          : number(n);
  }
  function normalizeOnline(rows) {
    return rows
      .filter(
        (x) =>
          Array.isArray(x) &&
          x.length >= 3 &&
          x.slice(0, 3).every((v) => Number.isFinite(Number(v))),
      )
      .map(([at, online, total]) => ({
        at: Number(at),
        online: Number(online),
        total: Number(total),
      }))
      .sort((a, b) => a.at - b.at)
      .slice(-60);
  }
  function ageLabel(t) {
    if (!Number.isFinite(Number(t)) || Number(t) <= 0) return '조사 결과 없음';
    const sec = Math.max(0, Math.floor((Date.now() + offset - Number(t)) / 1000));
    return sec < 2
      ? '방금'
      : sec < 60
        ? `${sec}초 전`
        : sec < 3600
          ? `${Math.floor(sec / 60)}분 전`
          : sec < 86400
            ? `${Math.floor(sec / 3600)}시간 전`
            : `${Math.floor(sec / 86400)}일 전`;
  }
  function updateOnlineState(s) {
    $('enemyOnline').textContent = s.online
      ? `${number(s.online.online)}/${number(s.online.total)}`
      : '—';
    if (
      s.online &&
      Number.isFinite(Number(s.online.at)) &&
      Number.isFinite(Number(s.online.online)) &&
      Number.isFinite(Number(s.online.total))
    ) {
      const sample = {
        at: Number(s.online.at),
        online: Number(s.online.online),
        total: Number(s.online.total),
      };
      if (
        !onlineSamples.some(
          (x) => x.at === sample.at && x.online === sample.online && x.total === sample.total,
        )
      ) {
        onlineSamples.push(sample);
        onlineSamples = onlineSamples.slice(-60);
      }
    }
    const latest = s.online
      ? {
          at: Number(s.online.at),
          online: Number(s.online.online),
          total: Number(s.online.total),
          seen: Number(s.online.seen ?? s.online.total),
        }
      : onlineSamples.at(-1) || null;
    onlineView = { latest, surveying: !!s.surveying, current: !!s.online };
    renderOnlineSummary();
    drawOnlineChart();
  }
  function renderOnlineSummary() {
    const o = lastState?.online,
      seen = o ? Number(o.seen ?? o.total) : 0;
    $('enemySeen').textContent = o
      ? `${seen < o.total ? number(seen) + '명' : '전원'} 확인 · ${ageLabel(o.at)}`
      : '아직 확인 안 함';
    const count = $('onlineCount'),
      status = $('onlineStatus'),
      age = $('onlineAge');
    if (!count) return;
    const v = onlineView;
    if (!v?.latest) {
      count.textContent = '— / —';
      status.textContent = v?.surveying ? '조사 중' : '미조사';
      status.className = 'online-status ' + (v?.surveying ? 'surveying' : '');
      age.textContent = v?.surveying
        ? '적 현황을 확인하고 있습니다.'
        : '앱에서 점수 전송을 켜고 적 명단을 스크롤하면 표시됩니다.';
      return;
    }
    count.textContent = `${number(v.latest.online)} / ${number(v.latest.total)}`;
    status.textContent = v.surveying
      ? '갱신 조사 중'
      : v.current
        ? v.latest.seen < v.latest.total
          ? `${number(v.latest.seen)}명 확인`
          : '전원 확인'
        : '이전 결과';
    status.className =
      'online-status ' + (v.surveying ? 'surveying' : v.current ? '' : 'online-old');
    age.textContent = `마지막 확인 · ${ageLabel(v.latest.at)}`;
    const list = $('onlineHistoryText');
    if (list)
      list.innerHTML = onlineSamples
        .slice(-10)
        .reverse()
        .map(
          (x) =>
            `<li>${new Date(x.at).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' })} · 적 ${number(x.online)} / ${number(x.total)}명${x === onlineSamples.at(-1) && !v.current ? ' · 이전 결과' : ''}</li>`,
        )
        .join('');
    $('onlineChartEmpty').classList.toggle('hidden', onlineSamples.length > 0);
  }
  // Keep labels readable at phone/desktop sizes and avoid collisions in tiny overlays.
  function chartPalette() {
    const white = typeof document !== 'undefined' && document.body.classList.contains('iphone');
    return white ? {grid:'#dce3ed',label:'#475569',time:'#475569',dot:'#ffffff',left:'#1456d9',right:'#c92543',latest:'#167347'}
      : {grid:'#414141',label:'#e1e1e1',time:'#d0d0d0',dot:'#101010',left:'#60e4eb',right:'#ff616b',latest:'#b5f782'};
  }
  function chartStyle(w, h, score) {
    const tiny = w < 190 || h < 68, small = w < 320 || h < 100;
    const font = tiny ? 9 : small ? 11 : 12;
    return { font, tiny, small, stroke: tiny ? 1.7 : small ? 2.5 : 3,
      p: { l: score ? (tiny ? 34 : small ? 42 : 50) : (tiny ? 20 : 30),
        r: tiny ? 6 : 10, t: tiny ? 7 : 12, b: tiny ? 8 : font + 14 } };
  }
  function chartGrid(ctx, w, style, ticks, yFor, format) {
    const { p, font } = style;
    ctx.font = '600 ' + font + 'px system-ui,sans-serif';
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    ctx.lineWidth = 1;
    ctx.setLineDash([]);
    for (const v of ticks) {
      const y = yFor(v);
      ctx.strokeStyle = chartPalette().grid;
      ctx.beginPath(); ctx.moveTo(p.l, y); ctx.lineTo(w - p.r, y); ctx.stroke();
      ctx.fillStyle = chartPalette().label;
      ctx.fillText(format(v), p.l - 6, y);
    }
  }
  function chartTimeLabels(ctx, w, h, style, first, last) {
    if (style.tiny || !Number.isFinite(first) || !Number.isFinite(last)) return;
    const format = (at) => new Date(at).toLocaleTimeString('ko-KR', {
      hour: '2-digit', minute: '2-digit', hour12: false
    });
    ctx.font = '600 ' + style.font + 'px system-ui,sans-serif';
    ctx.textBaseline = 'bottom';
    ctx.fillStyle = chartPalette().time;
    ctx.textAlign = 'left'; ctx.fillText(format(first), style.p.l, h - 2);
    if (first === last) return;
    ctx.textAlign = 'right'; ctx.fillText(format(last), w - style.p.r, h - 2);
  }
  function chartDot(ctx, x, y, radius, color) {
    ctx.beginPath(); ctx.arc(x, y, radius, 0, Math.PI * 2);
    ctx.fillStyle = color; ctx.fill();
    ctx.strokeStyle = chartPalette().dot; ctx.lineWidth = 1.5; ctx.stroke();
  }
  function drawOnlineChart() {
    const c = $('onlineChart');
    if (!c || !$('onlinePanel').open) return;
    const ctx = c.getContext('2d'), r = c.getBoundingClientRect(),
      dpr = Math.min(devicePixelRatio || 1, 3);
    if (!r.width || !r.height) return;
    c.width = Math.round(r.width * dpr);
    c.height = Math.round(r.height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    const w = r.width, h = r.height, style = chartStyle(w, h, false), p = style.p;
    ctx.clearRect(0, 0, w, h);
    const data = onlineSamples.slice(-60);
    if (!data.length || w <= p.l + p.r || h <= p.t + p.b) return;
    const top = Math.max(1, ...data.map(x => x.online)),
      step = Math.max(1, Math.ceil(top / (style.tiny ? 2 : 3))),
      ymax = step * Math.ceil(top / step),
      ticks = Array.from({length: ymax / step + 1}, (_, i) => ymax - i * step),
      x0 = data[0].at, x1 = data.at(-1).at, span = Math.max(1, x1 - x0),
      xx = t => p.l + (w-p.l-p.r) * (x1 === x0 ? .5 : (t-x0)/span),
      yy = n => p.t + (h-p.t-p.b) * (1 - n/ymax);
    chartGrid(ctx, w, style, ticks, yy, String);
    ctx.lineJoin = 'round'; ctx.lineCap = 'round';
    for (let i = 1; i < data.length; i++) {
      const a = data[i-1], b = data[i], current = i === data.length-1 && onlineView?.current;
      ctx.beginPath(); ctx.moveTo(xx(a.at), yy(a.online)); ctx.lineTo(xx(b.at), yy(b.online));
      ctx.strokeStyle = current ? chartPalette().latest : chartPalette().left;
      ctx.lineWidth = style.stroke;
      ctx.setLineDash(b.at-a.at > 120000 ? [5, 5] : []);
      ctx.stroke();
    }
    ctx.setLineDash([]);
    data.forEach((d,i) => {
      const latest = i === data.length-1;
      chartDot(ctx, xx(d.at), yy(d.online), latest ? (style.tiny ? 3 : 5) : (style.tiny ? 2 : 3),
        latest && onlineView?.current ? chartPalette().latest : chartPalette().left);
    });
    chartTimeLabels(ctx, w, h, style, x0, x1);
  }
  function ago(t, now) {
    if (!t) return '—';
    const sec = Math.max(0, Math.floor((now - t) / 1000));
    return sec < 2 ? '방금' : sec < 60 ? sec + '초' : Math.floor(sec / 60) + '분';
  }
  function renderCommand(c, now) {
    const banner = $('commandBanner');
    if (!c) {
      banner.className = 'command-banner command-none';
      $('commandText').textContent = '명령 대기';
      $('commandMeta').textContent = '';
      return;
    }
    const fire = c.action === 'fire';
    banner.className = 'command-banner ' + (fire ? 'command-fire' : 'command-hold');
    $('commandText').textContent = fire ? '발사' : '발사 대기';
    $('commandMeta').textContent =
      (c.by || '간부') +
      ' · ' +
      new Date(c.at).toLocaleTimeString('ko-KR', {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
      }) +
      ' · ' +
      ago(c.at, now) +
      ' 전';
    if (c.id && c.id !== lastCommandId) {
      const notify = hasRenderedInitialState;
      lastCommandId = c.id;
      sendRender('command', c.id);
      if (notify && alertEnabled) {
        try {
          audio?.play();
        } catch {}
      }
      if (notify && navigator.vibrate) navigator.vibrate(fire ? [70, 40, 120] : [50]);
    }
    hasRenderedInitialState = true;
  }
  function sendRender(kind, id) {
    requestAnimationFrame(() => {
      if (ws?.readyState === 1)
        ws.send(
          JSON.stringify({
            type: 'render',
            kind,
            id,
            at: Math.round(Date.now() + offset),
            client: 'web',
          }),
        );
    });
  }
  function drawChart() {
    const c = $('scoreChart'), ctx = c?.getContext('2d');
    if (!ctx) return;
    const rect = c.getBoundingClientRect(), dpr = Math.min(devicePixelRatio || 1, 3);
    if (!rect.width || !rect.height) return;
    c.width = Math.round(rect.width * dpr);
    c.height = Math.round(rect.height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    const w = rect.width, h = rect.height, style = chartStyle(w, h, true), pad = style.p;
    ctx.clearRect(0, 0, w, h);
    if (!chart.length || w <= pad.l + pad.r || h <= pad.t + pad.b) return;
    const vals = chart.flatMap(v => [v.left, v.right]), lo = Math.min(...vals), hi = Math.max(...vals),
      range = Math.max(1, hi - lo), min = Math.max(0, lo - range*.12), max = hi + range*.12;
    const y = v => pad.t + (h-pad.t-pad.b) * (max-v) / Math.max(1,max-min);
    const count = style.tiny ? 2 : 3;
    chartGrid(ctx,w,style,Array.from({length:count},(_,i)=>max-(max-min)*i/(count-1)),y,shortNumber);
    const first = chart[0].at, last = chart.at(-1).at, span = last-first;
    const x = (i) => pad.l + (w-pad.l-pad.r) * (span > 0 ? (chart[i].at-first)/span : chart.length < 2 ? .5 : i/(chart.length-1));
    for (const [key, color] of [['left',chartPalette().left],['right',chartPalette().right]]) {
      const trail = chart.map((v,i)=>[x(i),y(v[key])]);
      ctx.lineJoin='round'; ctx.lineCap='round'; ctx.setLineDash([]);
      ctx.beginPath(); trail.forEach(([x,y],i)=>i?ctx.lineTo(x,y):ctx.moveTo(x,y));
      ctx.strokeStyle=color; ctx.lineWidth=style.stroke; ctx.stroke();
      const [lx,ly]=trail.at(-1); chartDot(ctx,lx,ly,style.tiny?3:4.5,color);
    }
    chartTimeLabels(ctx,w,h,style,first,last);
  }
  function shortNumber(v) {
    const n = Math.round(v);
    return Math.abs(n) >= 1e9
      ? (n / 1e9).toFixed(1) + 'B'
      : Math.abs(n) >= 1e6
      ? (n / 1e6).toFixed(1) + 'M'
      : Math.abs(n) >= 1e3
        ? (n / 1e3).toFixed(1) + 'K'
        : String(n);
  }
  // Uses the server clock, so every screen shows the same time even when a device clock is off.
  function tickClock() {
    const t = new Date(Date.now() + offset),
      pad = (n, size = 2) => String(n).padStart(size, '0');
    $('clockHour').textContent = pad(t.getHours()) + ':';
    $('clockRest').textContent =
      pad(t.getMinutes()) + ':' + pad(t.getSeconds()) + '.' + pad(t.getMilliseconds(), 3);
    requestAnimationFrame(tickClock);
  }
  function sizeOnlineDetails() {
    const panel = $('onlinePanel'),
      trend = $('scoreTrend');
    if (panel) panel.open = innerWidth > 360;
    if (trend) trend.open = true;
    drawOnlineChart();
    drawChart();
  }
  $('onlinePanel').addEventListener('toggle', drawOnlineChart);
  $('scoreTrend').addEventListener('toggle', drawChart);
  window.addEventListener('resize', () => {
    drawChart();
    sizeOnlineDetails();
  });
  tickClock();
  setInterval(renderOnlineSummary, 1000);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && token && (!ws || (phone && ws.readyState !== 1))) connect();
  });
  $('logoutBtn').addEventListener('click', async () => {
    disconnect();
    try {
      await api('/api/logout', {});
    } catch {}
    forget();
    me = null;
    enter();
  });
  let installer = null;
  addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    installer = e;
    $('installBtn').classList.remove('hidden');
  });
  addEventListener('appinstalled', () => $('installBtn').classList.add('hidden'));
  $('installBtn').addEventListener('click', async () => {
    const x = installer;
    installer = null;
    $('installBtn').classList.add('hidden');
    if (x) await x.prompt();
  });
  const small = matchMedia('(max-width:300px),(max-height:420px)');
  function compact() {
    document.body.classList.toggle('compact', small.matches);
    if (small.matches) {
      $('scoreTrend').open = true;
      $('onlinePanel').open = true;
    }
    requestAnimationFrame(() => {
      drawChart();
      drawOnlineChart();
    });
  }
  small.addEventListener('change', compact);
  addEventListener('resize', compact);
  $('reloadBtn').addEventListener('click', () => location.reload());
  $('menuBtn').addEventListener('click', () => {
    const menu = $('quickMenu'),
      expanded = $('menuBtn').getAttribute('aria-expanded') === 'true';
    menu.classList.toggle('hidden', expanded);
    $('menuBtn').setAttribute('aria-expanded', String(!expanded));
  });
  document.addEventListener('click', (e) => {
    if (!e.target.closest('.quick-actions')) {
      $('quickMenu').classList.add('hidden');
      $('menuBtn').setAttribute('aria-expanded', 'false');
    }
  });
  $('soundBtn').addEventListener('click', () => {
    alertEnabled = !alertEnabled;
    if (alertEnabled) {
      audio = new Audio('/static/alert.mp3');
      audio.preload = 'auto';
      audio
        .play()
        .then(() => {
          audio.pause();
          audio.currentTime = 0;
        })
        .catch(() => {});
      $('soundBtn').classList.add('active');
      $('soundBtn').setAttribute('aria-label', '명령 알림음 끄기');
      toast('명령 알림음 켬');
    } else {
      $('soundBtn').classList.remove('active');
      $('soundBtn').setAttribute('aria-label', '명령 알림음 켜기');
      toast('명령 알림음 끔');
    }
  });
  sizeOnlineDetails();
  compact();
  setInterval(() => {
    renderOnlineSummary();
    if (lastState?.score)
      $('scoreAge').textContent =
        (lastState.live ? '' : '이전 ') +
        ago(lastState.lastSeen || lastState.score.at, Date.now() + offset);
  }, 1000);
  enter();
})();

