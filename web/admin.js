(() => {
  'use strict';
  const $ = (id) => document.getElementById(id),
    tokenKey = 'forgewar.admin',
    pendingKey = 'forgewar.pendingOfficerCode';
  let token = sessionStorage.getItem(tokenKey) || '',
    timer = 0,
    adminOnline = [],
    adminOnlineCurrent = null,
    adminSurveying = false,
    adminOffset = 0,
    adminWar = null;
  const roleText = { admin: '관리자', officer: '간부', member: '길드원' };
  function toast(msg) {
    const e = $('toast');
    e.textContent = msg;
    e.classList.add('show');
    clearTimeout(timer);
    timer = setTimeout(() => e.classList.remove('show'), 2400);
  }
  function date(ms) {
    return ms
      ? new Date(ms).toLocaleString('ko-KR', {
          month: 'numeric',
          day: 'numeric',
          hour: '2-digit',
          minute: '2-digit',
          second: '2-digit',
        })
      : '—';
  }
  function dur(s) {
    s = Math.max(0, Math.floor(Number(s) || 0));
    const d = Math.floor(s / 86400),
      h = Math.floor((s % 86400) / 3600),
      m = Math.floor((s % 3600) / 60);
    return d ? `${d}일 ${h}시간` : `${h}시간 ${m}분`;
  }
  function bytes(n) {
    n = Number(n) || 0;
    return n > 1048576
      ? (n / 1048576).toFixed(1) + ' MB/s'
      : n > 1024
        ? (n / 1024).toFixed(1) + ' KB/s'
        : Math.round(n) + ' B/s';
  }
  function safe(v) {
    return String(v ?? '').replace(
      /[&<>"']/g,
      (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c],
    );
  }
  function num(v) {
    return Number.isFinite(Number(v)) ? Math.round(Number(v)).toLocaleString('en-US') : '—';
  }
  async function api(path, body) {
    const r = await fetch(path, {
      method: body ? 'POST' : 'GET',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: 'Bearer ' + token } : {}),
      },
      ...(body ? { body: JSON.stringify(body) } : {}),
    });
    let x = {};
    try {
      x = await r.json();
    } catch {}
    if (!r.ok) {
      if (r.status === 401 && token) signedOut();
      throw Error(x.detail || '요청에 실패했습니다.');
    }
    return x;
  }
  function err(msg) {
    const e = $('adminError');
    e.textContent = msg;
    e.classList.remove('hidden');
  }
  function healthy(v) {
    return v
      ? '<span class="status-chip ok"><i></i>정상</span>'
      : '<span class="status-chip off"><i></i>대기</span>';
  }
  function authView(on) {
    $('authPanel').classList.toggle('hidden', !on);
    $('adminMain').classList.toggle('hidden', on);
    $('adminLogout').classList.toggle('hidden', on);
  }
  function signedOut() {
    token = '';
    sessionStorage.removeItem(tokenKey);
    authView(true);
  }
  async function load() {
    authView(!token);
    if (!token) return;
    try {
      const d = await api('/api/admin');
      $('adminError').classList.add('hidden');
      const s = d.state || {};
      $('adminIdentity').textContent = '관리';
      $('aActive').textContent = num(s.active || 0);
      $('aTotal').textContent = num(s.total || 0);
      const sys = d.system || {};
      $('aCpu').textContent = Math.round(sys.cpu || 0) + '%';
      $('aRam').textContent = Math.round(sys.ram || 0) + '%';
      $('aCpuMeter').style.width = Math.min(100, sys.cpu || 0) + '%';
      $('aRamMeter').style.width = Math.min(100, sys.ram || 0) + '%';
      $('aUptime').textContent = dur(sys.uptime);
      $('aNet').textContent = bytes(sys.netOut || 0);
      $('aWar').textContent = s.war ? '#' + s.war : '—';
      $('primaryBadge').textContent = s.primary ? '우선 ' + safe(s.primary) : '우선 없음';
      renderSenders(d.senders || []);
      renderUsers(d.users || []);
      fillConfig(d.config || {});
      renderCommands(d.commands || []);
      renderErrors(d.errors || []);
      renderWars(d.wars || []);
      renderMetrics(d.metrics || {});
      renderPending(d.pending);
      adminOffset = Number(s.serverAt) ? Number(s.serverAt) - Date.now() : 0;
      renderOnline(s, d.onlineHistory || []);
    } catch (e) {
      err(e.message);
    }
  }
  function renderSenders(list) {
    $('sendersBody').innerHTML = list.length
      ? list
          .map(
            (x) =>
              `<tr><td>${safe(x.name)}</td><td>${healthy(x.healthy)}</td><td>${Math.round(x.rtt || 0)} ms</td><td>${Math.round(x.ocrMs || 0)} ms</td><td>${Math.round(x.delayMs || 0)} ms</td><td>${Math.round((x.confidence || 0) * 100)}%</td></tr>`,
          )
          .join('')
      : '<tr><td colspan="6" class="table-empty">송신자 없음</td></tr>';
  }
  function renderUsers(list) {
    list = list.filter((x) => x.role !== 'member');
    const el = $('usersBody');
    el.innerHTML = list.length
      ? list
          .map((x) => {
            const identity = safe(x.id);
            const display = safe(x.name || '이름 없음');
            if (x.role === 'admin')
              return `<tr><td>${display}</td><td>관리자</td><td><span class="role-admin">본인</span></td></tr>`;
            if (x.role === 'officer')
              return `<tr><td>${display}</td><td>간부</td><td><div class="role-actions"><button class="small-action" data-id="${identity}" data-name="${display}" data-action="reissue" type="button">재발급</button><button class="small-action" data-id="${identity}" data-name="${display}" data-action="revoke" type="button">해제</button></div></td></tr>`;
            return `<tr><td>${display}</td><td>길드원</td><td><button class="small-action" data-id="${identity}" data-name="${display}" data-action="grant" type="button">간부 지정</button></td></tr>`;
          })
          .join('')
      : '<tr><td colspan="3" class="table-empty">등록된 사용자 없음</td></tr>';
    el.querySelectorAll('button[data-id]').forEach((b) =>
      b.addEventListener('click', () =>
        manageOfficer(b.dataset.id, b.dataset.name, b.dataset.action),
      ),
    );
  }
  async function manageOfficer(id, name, action) {
    if (sessionStorage.getItem(pendingKey)) {
      restoreOfficerCode();
      return;
    }
    if (action === 'revoke') {
      if (
        !confirm(`${name}님의 간부 권한을 해제할까요? 해제 후 기존 접속 세션은 종료될 수 있습니다.`)
      )
        return;
      try {
        await api('/api/admin/role', { name: id, role: 'member' });
        toast(`${name}님의 간부 권한을 해제했습니다. 다시 로그인해야 합니다.`);
        load();
      } catch (e) {
        toast(e.message);
      }
      return;
    }
    if (
      action === 'reissue' &&
      !confirm(`${name}님의 간부 접속 코드를 새로 발급할까요? 기존 코드는 사용할 수 없게 됩니다.`)
    )
      return;
    try {
      const r = await api('/api/admin/role', { name: id, role: 'officer' });
      if (!r.code) throw Error('서버가 새 접속 코드를 반환하지 않았습니다.');
      const item = { name, code: String(r.code), issuedAt: Date.now() };
      sessionStorage.setItem(pendingKey, JSON.stringify(item));
      showOfficerCode(item);
      load();
    } catch (e) {
      toast(e.message);
    }
  }
  function showOfficerCode(item) {
    $('officerCodeInfo').textContent =
      `${item.name}님에게 전달할 코드입니다. 새로 고침 후에도 복사하기 전까지 이 창에서 확인할 수 있습니다.`;
    $('officerCode').value = item.code;
    const d = $('officerCodeDialog');
    if (!d.open) d.showModal();
  }
  function restoreOfficerCode() {
    try {
      const x = JSON.parse(sessionStorage.getItem(pendingKey) || 'null');
      if (x?.code) showOfficerCode(x);
    } catch {
      sessionStorage.removeItem(pendingKey);
    }
  }
  $('copyOfficerCode').addEventListener('click', async () => {
    const value = $('officerCode').value;
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      sessionStorage.removeItem(pendingKey);
      toast('간부 코드를 복사했습니다.');
    } catch {
      $('officerCode').focus();
      $('officerCode').select();
      toast('코드를 선택했습니다. 복사해 전달하세요.');
    }
  });
  $('closeOfficerCode').addEventListener('click', () => $('officerCodeDialog').close());
  $('officerCodeDialog').addEventListener('cancel', () => {});
  function renderOnline(s, history) {
    if (adminWar !== null && s.war !== adminWar) adminOnline = [];
    adminWar = s.war;
    if (Array.isArray(history) && history.length)
      adminOnline = history
        .filter((x) => Array.isArray(x) && x.length >= 3)
        .map(([at, online, total]) => ({
          at: Number(at),
          online: Number(online),
          total: Number(total),
        }))
        .filter(
          (x) => Number.isFinite(x.at) && Number.isFinite(x.online) && Number.isFinite(x.total),
        )
        .slice(-60);
    adminSurveying = !!s.surveying;
    adminOnlineCurrent =
      s.online && Number.isFinite(Number(s.online.at)) && (!s.online.war || s.online.war === s.war)
        ? {
            at: Number(s.online.at),
            online: Number(s.online.online),
            total: Number(s.online.total),
          }
        : null;
    if (adminOnlineCurrent && !adminOnline.some((x) => x.at === adminOnlineCurrent.at))
      adminOnline.push(adminOnlineCurrent);
    const last = adminOnlineCurrent || adminOnline.at(-1) || null;
    $('adminOnlineCount').textContent = last ? `${num(last.online)} / ${num(last.total)}` : '— / —';
    $('adminOnlineStatus').textContent = adminSurveying
      ? '갱신 중'
      : adminOnlineCurrent
        ? '최근 조사'
        : last
          ? '이전 결과'
          : '미조사';
    $('adminOnlineStatus').className =
      'online-status ' + (!adminOnlineCurrent && last ? 'online-old' : '');
    $('adminOnlineAge').textContent = last
      ? `마지막 조사 · ${ageOnline(last.at)}`
      : adminSurveying
        ? '조사 중'
        : '조사 결과 없음';
    $('adminOnlineChartCount').textContent = `${adminOnline.length}개`;
    $('adminOnlineChartEmpty').classList.toggle('hidden', adminOnline.length > 0);
    $('adminOnlineHistoryText').innerHTML = adminOnline
      .slice(-10)
      .reverse()
      .map(
        (x) =>
          `<li>${new Date(x.at).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' })} · 적 ${num(x.online)} / ${num(x.total)}${x === last && !adminOnlineCurrent ? ' · 이전' : ''}</li>`,
      )
      .join('');
    drawAdminOnline();
  }
  function ageOnline(at) {
    const sec = Math.max(0, Math.floor((Date.now() + adminOffset - at) / 1000));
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
  function drawAdminOnline() {
    const c = $('adminOnlineChart');
    if (!c || !$('adminOnlinePanel').open) return;
    const ctx = c.getContext('2d'),
      r = c.getBoundingClientRect(),
      dpr = Math.min(devicePixelRatio || 1, 2);
    if (!r.width || !r.height) return;
    c.width = Math.round(r.width * dpr);
    c.height = Math.round(r.height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    const w = r.width,
      h = r.height,
      p = { l: 21, r: 4, t: 4, b: 15 },
      data = adminOnline.slice(-60);
    ctx.clearRect(0, 0, w, h);
    if (!data.length) return;
    const ymax = Math.max(1, ...data.map((x) => x.online)),
      x0 = data[0].at,
      x1 = data.at(-1).at,
      span = Math.max(1, x1 - x0),
      xx = (t) => p.l + (w - p.l - p.r) * (data.length < 2 ? 0.5 : (t - x0) / span),
      yy = (n) => p.t + (h - p.t - p.b) * (1 - n / ymax);
    ctx.font = '8px monospace';
    ctx.textBaseline = 'middle';
    for (let i = 0; i < 3; i++) {
      const val = ymax * (1 - i / 2),
        y = yy(val);
      ctx.strokeStyle = '#ffffff0e';
      ctx.beginPath();
      ctx.moveTo(p.l, y);
      ctx.lineTo(w - p.r, y);
      ctx.stroke();
      ctx.fillStyle = '#718394';
      ctx.textAlign = 'left';
      ctx.fillText(String(Math.round(val)), 1, y);
    }
    for (let i = 1; i < data.length; i++) {
      ctx.beginPath();
      ctx.moveTo(xx(data[i - 1].at), yy(data[i - 1].online));
      ctx.lineTo(xx(data[i].at), yy(data[i].online));
      ctx.strokeStyle = data[i] === data.at(-1) && adminOnlineCurrent ? '#a8ed70' : '#63b5ff';
      ctx.lineWidth = 1.5;
      ctx.setLineDash(data[i].at - data[i - 1].at > 120000 ? [3, 3] : []);
      ctx.stroke();
    }
    ctx.setLineDash([]);
    data.forEach((x, i) => {
      ctx.beginPath();
      ctx.arc(xx(x.at), yy(x.online), i === data.length - 1 ? 2.5 : 1.5, 0, Math.PI * 2);
      ctx.fillStyle = i === data.length - 1 && !adminOnlineCurrent ? '#63b5ff' : '#a8ed70';
      ctx.fill();
    });
    ctx.fillStyle = '#718394';
    ctx.font = '7px monospace';
    ctx.textAlign = 'left';
    ctx.fillText(
      new Date(x0).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' }),
      p.l,
      h - 6,
    );
    ctx.textAlign = 'right';
    ctx.fillText(
      new Date(x1).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' }),
      w - p.r,
      h - 6,
    );
  }
  function sizeAdminOnline() {
    const d = $('adminOnlinePanel');
    if (d) {
      d.open = innerWidth > 360;
      drawAdminOnline();
    }
  }
  $('adminOnlinePanel').addEventListener('toggle', drawAdminOnline);
  window.addEventListener('resize', sizeAdminOnline);
  function fillConfig(c) {
    const f = $('configForm');
    if (f.dataset.dirty === 'true') return;
    const a = Array.isArray(c.left) ? c.left : [0, 0, 0, 0],
      b = Array.isArray(c.right) ? c.right : [0, 0, 0, 0];
    for (const [k, v] of Object.entries({
      lx: a[0],
      ly: a[1],
      lw: a[2],
      lh: a[3],
      rx: b[0],
      ry: b[1],
      rw: b[2],
      rh: b[3],
      confidence: c.confidence ?? 0.8,
      maxJump: c.maxJump ?? 50000,
      fps: c.fps ?? 20,
      stableFrames: c.stableFrames ?? 2,
      threshold: c.threshold ?? 0,
      unchangedHeartbeatMs: c.unchangedHeartbeatMs ?? 200,
    }))
      if (f.elements[k]) f.elements[k].value = v;
    if (f.elements.invert) f.elements.invert.checked = !!c.invert;
    f.dataset.extra = JSON.stringify(c);
  }
  function renderWars(list) {
    $('warHistory').innerHTML = list.length
      ? list
          .slice(0, 10)
          .map(
            (x) =>
              `<div class="history-item"><strong>#${safe(x.war)} · ${safe(x.guilds?.[0] || '아군')} vs ${safe(x.guilds?.[1] || '상대')}<br><small>${num(x.left)} : ${num(x.right)}</small></strong><small>${date(x.start)}</small></div>`,
          )
          .join('')
      : '<span class="table-empty">전쟁 기록 없음</span>';
  }
  function renderMetrics(m) {
    const keys = Object.keys(m);
    $('latencyMetrics').innerHTML = keys.length
      ? keys
          .map((k) => {
            const x = m[k] || {};
            return `<div class="latency-row"><strong>${safe(k)}</strong><span>평균 <b>${Math.round(x.avg || 0)}ms</b></span><span>P95 <b>${Math.round(x.p95 || 0)}ms</b></span><span>P99 <b>${Math.round(x.p99 || 0)}ms</b></span><small>${Number(x.n || 0)}회</small></div>`;
          })
          .join('')
      : '<span class="table-empty">지연 데이터 없음</span>';
  }
  function renderPending(p) {
    const e = $('pendingWar');
    if (!p) {
      e.classList.add('hidden');
      return;
    }
    e.classList.remove('hidden');
    e.innerHTML = `<b>전쟁 전환 확인 필요</b><span>후보 ${num(p.left)} : ${num(p.right)}</span>`;
  }
  function renderCommands(list) {
    $('commandHistory').innerHTML = list.length
      ? list
          .slice(0, 12)
          .map(
            (x) =>
              `<div class="history-item ${x.action === 'fire' ? 'fire' : 'hold'}"><strong>${x.action === 'fire' ? '발사' : x.action === 'clear' ? '평시' : '발사 대기'} · ${safe(x.by)}</strong><small>${date(x.at)}</small></div>`,
          )
          .join('')
      : '<span class="table-empty">명령 기록 없음</span>';
  }
  function renderErrors(list) {
    $('errorHistory').innerHTML = list.length
      ? list
          .slice(0, 12)
          .map(
            (x) =>
              `<div class="history-item"><strong>${safe(x.message)}</strong><small>${date(x.at)}</small></div>`,
          )
          .join('')
      : '<span class="table-empty">오류 기록 없음</span>';
  }
  $('configForm').addEventListener('input', (e) => {
    if (e.target.name) e.currentTarget.dataset.dirty = 'true';
  });
  $('configForm').addEventListener('change', (e) => {
    if (e.target.name) e.currentTarget.dataset.dirty = 'true';
  });
  $('configForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.currentTarget;
    try {
      const old = JSON.parse(f.dataset.extra || '{}'),
        g = (k) => Number(f.elements[k].value),
        config = {
          ...old,
          left: [g('lx'), g('ly'), g('lw'), g('lh')],
          right: [g('rx'), g('ry'), g('rw'), g('rh')],
          confidence: g('confidence'),
          maxJump: g('maxJump'),
          fps: g('fps'),
          stableFrames: g('stableFrames'),
          threshold: g('threshold'),
          unchangedHeartbeatMs: g('unchangedHeartbeatMs'),
          invert: f.elements.invert.checked,
        };
      await api('/api/admin/config', config);
      f.dataset.dirty = 'false';
      $('configStatus').textContent = '저장됨';
      toast('설정 저장');
      load();
    } catch (x) {
      $('configStatus').textContent = x.message;
    }
  });
  $('warForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.currentTarget;
    if (!confirm('새 전쟁을 시작할까요? 기록은 보관됩니다.')) return;
    try {
      await api('/api/admin/war', {
        guilds: [f.elements.left.value.trim(), f.elements.right.value.trim()],
      });
      $('warStatus').textContent = '새 전쟁 시작';
      f.reset();
      load();
    } catch (x) {
      $('warStatus').textContent = x.message;
    }
  });
  $('restartBtn').addEventListener('click', async () => {
    if (!confirm('서버 서비스를 재시작할까요?')) return;
    try {
      await api('/api/admin/restart', {});
      $('restartStatus').textContent = '재시작 요청됨';
    } catch (e) {
      $('restartStatus').textContent = e.message;
    }
  });
  $('authForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    $('authError').textContent = '';
    $('authSubmit').disabled = true;
    try {
      const d = await api('/api/login', { code: $('codeInput').value.trim() });
      if (d.role !== 'admin') {
        token = d.token;
        try {
          await api('/api/logout', {});
        } catch {}
        token = '';
        throw Error('관리자 코드가 아닙니다.');
      }
      token = d.token;
      sessionStorage.setItem(tokenKey, token);
      $('codeInput').value = '';
      load();
    } catch (x) {
      $('authError').textContent = x.message;
    } finally {
      $('authSubmit').disabled = false;
    }
  });
  $('officerForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.currentTarget,
      name = f.elements.label.value.trim(),
      code = f.elements.code.value.trim();
    try {
      const d = await api('/api/admin/officer', code ? { label: name, code } : { label: name });
      if (code) {
        // The administrator already knows this code, so it is not kept or shown again.
        f.reset();
        toast('정한 코드로 간부를 추가했습니다.');
        load();
        return;
      }
      const item = { name, code: d.code };
      sessionStorage.setItem(pendingKey, JSON.stringify(item));
      f.reset();
      showOfficerCode(item);
      load();
    } catch (x) {
      toast(x.message);
    }
  });
  $('refreshBtn').addEventListener('click', load);
  $('adminLogout').addEventListener('click', async () => {
    try {
      await api('/api/logout', {});
    } catch {}
    signedOut();
  });
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') load();
  });
  sizeAdminOnline();
  restoreOfficerCode();
  load();
  setInterval(() => {
    if (document.visibilityState === 'visible') load();
  }, 5000);
  setInterval(() => {
    if (adminOnlineCurrent || adminOnline.length)
      $('adminOnlineAge').textContent =
        `마지막 조사 · ${ageOnline((adminOnlineCurrent || adminOnline.at(-1)).at)}`;
  }, 1000);
})();
