(() => {
  'use strict';
  const $ = (id) => document.getElementById(id),
    // Inside the Android app the session, the device key and the officer login belong to the app.
    app = window.ForgeApp || null,
    ICONS = {
      points: 'star',
      skill: 'ticket',
      mount: 'mount',
      petMerge: 'pet',
      mountMerge: 'shoe',
      eggShell: 'egg',
      greenPotion: 'potion',
    },
    UNITS = { skill: '회', mount: '회', eggShell: '개' },
    DAYS = [1, 2, 3, 4, 5],
    // Shortened in the table. Points stay whole.
    AMOUNTS = new Set(['skill', 'eggShell', 'petMerge', 'mount', 'mountMerge', 'greenPotion']),
    // Grouped by the game screen that shows the numbers. The last item marks amounts the game shortens to 26.1k.
    GROUPS = [
      ['스킬', 'ticket', '스킬 화면에 있습니다.', [
        ['skillTicket', '스킬 티켓', true],
        ['skillCost', '스킬 5회 비용'],
      ]],
      ['펫과 알', 'pet', '펫 화면과 펫 합성 화면에 있습니다.', [
        ['eggShell', '알껍질', true],
        ['eggCost', '알 1회 비용'],
        ['petMerge', '합칠 펫과 알 수'],
      ]],
      ['탈것', 'mount', '탈것 소환 화면과 탈것 합성 화면에 있습니다.', [
        ['mountKey', '태엽', true],
        ['mountCost', '탈것 1회 비용'],
        ['mountMerge', '합칠 탈것 수'],
      ]],
      ['기술', 'potion', '기술 트리 화면에 있습니다.', [['greenPotion', '녹색 물약', true]]],
      ['총 보너스 (선택)', 'star', '기술 트리의 총 보너스 목록에 있습니다. 모두 비워 두면 15%로 계산합니다.', [
        ['mountExtra', '추가 탈것 소환 (%)'],
        ['mountDiscount', '탈것 비용 할인 (%)'],
        ['eggExtra', '추가 알 소환 (%)'],
        ['skillDiscount', '스킬 비용 할인 (%)'],
      ]],
    ],
    FIELDS = GROUPS.flatMap((group) => group[3]),
    memory = {};
  let view = null,
    sort = { key: 'points', down: true },
    editing = null,
    toastTimer = 0,
    estimateTimer = 0,
    estimateRun = 0;

  function stored(key, value) {
    try {
      if (value === undefined) return localStorage.getItem(key) ?? memory[key] ?? '';
      if (value === null) localStorage.removeItem(key);
      else localStorage.setItem(key, value);
    } catch {}
    if (value === null) delete memory[key];
    else if (value !== undefined) memory[key] = value;
    return memory[key] ?? '';
  }
  let keptKey = false;
  async function deviceKey() {
    if (app) return app.key();
    let key = stored('forgewar.resource.key');
    // The server keeps a copy in a cookie, because Safari clears this storage after a week without a visit.
    if (!keptKey)
      try {
        key = (await api('/api/resources/device', key ? { key } : {})).key;
        stored('forgewar.resource.key', key);
        keptKey = true;
      } catch (e) {
        // An older server has no such address. Any other failure must not create a second key.
        if (e.status !== 404 && e.status !== 405 && !key) throw e;
      }
    if (!key) {
      key = [...crypto.getRandomValues(new Uint8Array(24))].map((n) => n.toString(16).padStart(2, '0')).join('');
      stored('forgewar.resource.key', key);
    }
    return key;
  }
  const myName = () => (app ? app.name() : stored('forgewar.resource.name'));
  function toast(text) {
    $('toast').textContent = text;
    $('toast').classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => $('toast').classList.remove('show'), 2600);
  }
  // The app sends requests itself and answers through forgeReply.
  const waiting = new Map();
  let requests = 0;
  window.forgeReply = (id, status, text) => {
    waiting.get(id)?.(new Response(text, { status: status || 503 }));
    waiting.delete(id);
  };
  function viaApp(path, body, token) {
    return new Promise((resolve) => {
      waiting.set(++requests, resolve);
      app.request(requests, path, body ? JSON.stringify(body) : '', token || '');
    });
  }
  async function send(path, body, token) {
    let res;
    try {
      if (app) res = await viaApp(path, body, token);
      else res = await fetch(path, {
        method: body ? 'POST' : 'GET',
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
        ...(body ? { body: JSON.stringify(body) } : {}),
      });
    } catch {
      throw Error('서버에 연결할 수 없습니다.');
    }
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw Object.assign(Error(data.detail || '요청을 완료하지 못했습니다.'), { status: res.status });
    return data;
  }
  async function guest() {
    const saved = stored('forgewar.guest');
    if (saved) return saved;
    const made = await send('/api/guest', {});
    stored('forgewar.guest', made.token);
    return made.token;
  }
  async function api(path, body) {
    for (let again = 0; ; again++) {
      const token = app ? app.token() : stored('forgewar.officer') || (await guest());
      try {
        return await send(path, body, token);
      } catch (e) {
        if (e.status !== 401 || again) throw e;
        // The session ended. Forget only the one that was refused, then join again.
        if (app) app.expired(token);
        else if (stored('forgewar.officer') === token) {
          stored('forgewar.officer', null);
          toast('간부 로그인이 끝났습니다.');
        } else stored('forgewar.guest', null);
      }
    }
  }
  const digits = (n) => Number(n).toLocaleString('en-US');
  /** 26,150 becomes 26.1k. Like the game it rounds down, so nobody seems to have more than they do. */
  function short(n) {
    if (n < 1000) return digits(n);
    return (Math.floor(n / 100) / 10).toLocaleString('en-US', { maximumFractionDigits: 1 }) + 'k';
  }
  function age(at) {
    const minutes = Math.max(0, Math.floor((view.serverAt - at) / 60000));
    if (minutes < 1) return '방금';
    if (minutes < 60) return minutes + '분 전';
    if (minutes < 1440) return Math.floor(minutes / 60) + '시간 전';
    return Math.floor(minutes / 1440) + '일 전';
  }
  function parse(text) {
    const clean = text.trim().toLowerCase().replaceAll(',', '');
    if (!clean) return null;
    const match = /^(\d+)(?:\.(\d+))?([km]?)$/.exec(clean);
    if (!match || (match[2] && !match[3])) return NaN;
    return Math.floor(Number(match[1] + '.' + (match[2] || 0)) * { '': 1, k: 1e3, m: 1e6 }[match[3]] + 1e-6);
  }
  function make(tag, props = {}, ...children) {
    const node = Object.assign(document.createElement(tag), props);
    node.append(...children);
    return node;
  }
  function icon(name) {
    const ns = 'http://www.w3.org/2000/svg',
      svg = document.createElementNS(ns, 'svg'),
      use = document.createElementNS(ns, 'use');
    svg.setAttribute('aria-hidden', 'true');
    use.setAttribute('href', '/static/icons.svg#' + name);
    svg.append(use);
    return svg;
  }

  function sorted() {
    const value = (row) => (sort.key === 'name' ? row.name : (row.cells[sort.key]?.value ?? -1));
    return [...view.rows].sort((a, b) => {
      // Whoever has not entered this week's numbers yet comes last, whatever the order.
      if (a.registered !== b.registered) return a.registered ? -1 : 1;
      const x = value(a),
        y = value(b),
        order = typeof x === 'string' ? x.localeCompare(y, 'ko') : x - y;
      return (sort.down ? -order : order) || a.name.localeCompare(b.name, 'ko');
    });
  }
  function heading(column) {
    const button = make('button', { type: 'button', className: 'sort' });
    if (ICONS[column.key]) button.append(icon(ICONS[column.key]));
    button.append(column.label);
    const on = sort.key === column.key;
    if (on) {
      button.dataset.on = '';
      button.append(sort.down ? ' ▾' : ' ▴');
    }
    button.onclick = () => {
      sort = { key: column.key, down: on ? !sort.down : column.key !== 'name' };
      render();
    };
    const cell = make('div', { className: 'head-cell' }, button);
    if (view.officer && column.key !== 'name') {
      const drop = make('button', { type: 'button', className: 'drop', textContent: '✕' });
      drop.setAttribute('aria-label', column.label + ' 열 삭제');
      drop.onclick = () =>
        ask(`'${column.label}' 열을 삭제할까요?`, '모든 사람의 표에서 사라집니다. 간부 메뉴에서 되돌릴 수 있습니다.', [
          ['삭제', 'red', () => change('/column', { key: column.key, deleted: true }, '열을 삭제했습니다.')],
        ]);
      cell.append(drop);
    }
    const th = make('th', { scope: 'col' }, cell);
    if (on) th.setAttribute('aria-sort', sort.down ? 'descending' : 'ascending');
    return th;
  }
  function render() {
    // A sort key can disappear together with its column.
    if (sort.key !== 'name' && !view.columns.some((c) => c.key === sort.key)) sort = { key: 'name', down: false };
    const scroll = document.querySelector('.scroll').scrollLeft;
    $('head').replaceChildren(heading({ key: 'name', label: '닉네임' }), ...view.columns.map(heading));
    const mine = myName();
    $('rows').replaceChildren(
      ...sorted().map((row, i) => {
        const tr = make('tr', { className: row.name === mine ? 'me' : '' }),
          name = view.officer
            ? make('button', { type: 'button', className: 'name', textContent: row.name, onclick: () => manage(row) })
            : make('span', { className: 'name', textContent: row.name }),
          rank = make('span', {
            className: 'rank r' + (row.registered && sort.key === 'points' && sort.down ? i + 1 : 0),
            textContent: row.registered ? i + 1 : '–',
          });
        tr.classList.toggle('away', !row.registered);
        tr.append(make('td', {}, make('div', { className: 'who' }, rank, name)));
        if (!row.registered && !row.cells.points) name.textContent += ' (미등록)';
        for (const { key } of view.columns) {
          const cell = row.cells[key] || {},
            td = make('td', { className: key === 'points' ? 'points' : '' });
          if (cell.value == null) {
            td.textContent = key === 'points' && !row.registered ? '미등록' : '—';
            td.classList.add('none');
          } else if (key === 'at') td.textContent = age(cell.value);
          else {
            td.textContent = AMOUNTS.has(key) ? short(cell.value) : digits(cell.value);
            if (AMOUNTS.has(key)) td.title = digits(cell.value);
            const notes = [];
            if (cell.assumed) notes.push('보너스 ' + cell.assumed + '%로 계산');
            if (UNITS[key] && cell.count != null) notes.push(digits(cell.count) + UNITS[key]);
            if (cell.points !== undefined) notes.push(digits(cell.points) + '점');
            if (notes.length) td.append(make('small', { textContent: notes.join(' · ') }));
          }
          tr.append(td);
        }
        return tr;
      }),
    );
    document.querySelector('.scroll').scrollLeft = scroll;
    $('empty').hidden = view.rows.length > 0;
    $('empty').textContent = '아직 등록한 사람이 없습니다. 위 버튼으로 첫 번째로 등록해 보세요.';
    const total = (key, write = digits) =>
      view.columns.some((c) => c.key === key) ? write(view.rows.reduce((sum, r) => sum + (r.cells[key].value || 0), 0)) : '—';
    $('sumPoints').textContent = total('points');
    $('sumPotion').textContent = total('greenPotion', short);
    $('sumPotion').title = total('greenPotion');
    showDays('sumDays', (day) => total('day' + day));
    const people = view.rows.filter((r) => r.registered).length;
    $('sumPeople').textContent = people + '명';
    $('sumMissing').textContent = Math.max(0, view.members - people) + '명';
    $('mineBtn').textContent = view.rows.some((r) => r.name === mine && r.registered) ? '내 재화 수정' : '내 재화 입력';
    renderShifts();
    $('officerBtn').textContent = view.officer ? '간부 로그아웃' : '간부 로그인';
    $('officerBtn').hidden = Boolean(app && view.officer);
    $('officerPanel').hidden = !view.officer;
    if (!view.officer) return;
    chips('goneColumns', '삭제한 열', view.deletedColumns, (c) =>
      change('/column', { key: c.key, deleted: false }, '열을 되돌렸습니다.'),
    );
    chips('goneRows', '삭제한 닉네임', view.deletedRows.map((label) => ({ label })), (r) =>
      change('/row', { name: r.label, action: 'restore' }, '닉네임을 되돌렸습니다.'),
    );
    for (const input of $('bonusForm').elements)
      if (input.name && input !== document.activeElement) input.value = view.bonus[input.name] ?? 0;
  }
  const SHIFTS = [['am', '오전조'], ['pm', '오후조']],
    WEEK = ['', '화', '수', '목', '금', '토', '일'];
  /** Which half of today this device's nickname signed up for. */
  const myShift = () => SHIFTS.find(([key]) => view.shifts[key].some((p) => p.name === myName()))?.[0] ?? null;
  function renderShifts() {
    // The web is deployed before the server, and an older one knows no sign-ups.
    $('shifts').hidden = !view.shifts;
    if (!view.shifts) return;
    const { day } = view.shifts,
      mine = myShift();
    for (const [key, label] of SHIFTS) {
      const people = view.shifts[key],
        button = $(key + 'Btn');
      button.textContent = label + (mine === key ? ' 지원함 ✓' : ' 지원');
      button.setAttribute('aria-pressed', mine === key);
      button.disabled = !day;
      $(key + 'Count').textContent = people.length + '명';
      $(key + 'List').replaceChildren(
        ...people.map((p) =>
          make(
            'li',
            { className: p.name === myName() ? 'me' : '' },
            make('span', { textContent: p.name }),
            make('strong', { textContent: p.points == null ? '—' : digits(p.points) }),
          ),
        ),
        ...(people.length ? [] : [make('li', { className: 'none', textContent: '아직 없습니다' })]),
      );
    }
    $('shiftNote').textContent = !day
      ? '월요일은 전쟁이 없는 날입니다. 화요일 오전 9시부터 지원할 수 있습니다.'
      : `오늘은 ${day}일차(${WEEK[day]})입니다. ` +
        (day === 6 ? '공격하는 날이라 재화 점수는 없습니다. ' : '점수는 오늘 낼 수 있는 예상 점수입니다. ') +
        (mine ? '다시 누르면 취소됩니다.' : '목록은 매일 오전 9시에 새로 시작합니다.');
  }
  for (const [key, label] of SHIFTS)
    $(key + 'Btn').onclick = async () => {
      const name = myName();
      if (!name) {
        toast('닉네임과 재화를 먼저 저장해 주세요.');
        return openEntry('', {}, false);
      }
      const shift = myShift() === key ? null : key,
        buttons = SHIFTS.map(([k]) => $(k + 'Btn'));
      for (const button of buttons) button.disabled = true;
      try {
        await api('/api/resources/shift', { name, key: await deviceKey(), shift });
        toast(shift ? label + '에 지원했습니다.' : '지원을 취소했습니다.');
      } catch (e) {
        toast(e.message);
      }
      // Still locked while the new list loads, or a quick second tap would act on the old one.
      await load(true);
      for (const button of buttons) button.disabled = !view.shifts?.day;
    };
  function showDays(id, text) {
    $(id).replaceChildren(
      ...DAYS.map((day) => make('div', {}, make('span', { textContent: day + '일차' }), make('strong', { textContent: text(day) }))),
    );
  }
  function chips(id, title, items, restore) {
    $(id).hidden = !items.length;
    $(id).replaceChildren(
      title + ':',
      ...items.map((item) => make('button', { type: 'button', textContent: item.label + ' 되돌리기', onclick: () => restore(item) })),
    );
  }
  async function load(quiet) {
    try {
      const next = await api('/api/resources');
      // The web is deployed up to an hour before the server. An older one sends neither of these.
      for (const row of next.rows) row.registered ??= true;
      next.members ??= 50;
      view = next;
      render();
    } catch (e) {
      if (!view) $('empty').textContent = e.message;
      else if (!quiet) toast(e.message);
    }
  }
  async function change(path, body, done) {
    try {
      await api('/api/resources' + path, body);
      toast(done);
      await load();
      return true;
    } catch (e) {
      toast(e.message);
      if (e.status === 403) load(true);
      return false;
    }
  }

  function ask(title, text, choices) {
    $('askTitle').textContent = title;
    $('askText').textContent = text;
    $('askActions').replaceChildren(
      ...[...choices, ['취소', 'slate', null]].map(([label, color, run]) =>
        make('button', {
          type: 'button',
          className: 'btn ' + color,
          textContent: label,
          onclick: () => {
            $('ask').close();
            run?.();
          },
        }),
      ),
    );
    $('ask').showModal();
  }
  function manage(row) {
    ask(row.name, '잠금 해제하면 이 닉네임을 다른 기기에서 새로 등록할 수 있습니다.', [
      ['숫자 수정', '', () => openEntry(row.name, row.values, true)],
      ['잠금 해제', '', () => change('/row', { name: row.name, action: 'unlock' }, '잠금을 해제했습니다.')],
      ['닉네임 삭제', 'red', () => change('/row', { name: row.name, action: 'delete' }, '삭제했습니다.')],
    ]);
  }

  function field([key, label, short]) {
    // The number pad of a phone has no letter k, so a button adds it.
    const input = make('input', { id: 'f-' + key, name: key, inputMode: 'decimal', autocomplete: 'off', maxLength: 13 }),
      title = make('label', { htmlFor: input.id, textContent: label });
    if (!short) return make('div', {}, title, input);
    const unit = make('button', { type: 'button', textContent: 'k' });
    unit.setAttribute('aria-label', label + '에 k 붙이기');
    unit.onclick = () => {
      const text = input.value.trim();
      if (!text) return input.focus();
      input.value = /k$/i.test(text) ? text.slice(0, -1) : text.replace(/m$/i, '') + 'k';
      input.dispatchEvent(new Event('input', { bubbles: true }));
    };
    return make('div', {}, title, make('div', { className: 'amount' }, input, unit));
  }
  GROUPS.forEach(([title, image, where, fields], i) => {
    const folded = i === GROUPS.length - 1;
    $('entryFields').append(
      make(
        folded ? 'details' : 'section',
        { className: 'group' },
        make(folded ? 'summary' : 'h3', {}, icon(image), title),
        make('p', { className: 'hint', textContent: where }),
        make('div', { className: 'fields' }, ...fields.map(field)),
      ),
    );
  });
  function readForm() {
    const values = {};
    for (const [key, label] of FIELDS) {
      const value = parse($('entryForm').elements[key].value);
      if (Number.isNaN(value)) throw Error(label + '에 적은 숫자를 확인해 주세요.');
      if (value !== null) values[key] = value;
    }
    if (values.skillCost !== undefined) values.skillCount = 5;
    if (values.mountCost !== undefined) values.mountCount = 1;
    if (values.eggCost !== undefined) values.eggCount = 1;
    return values;
  }
  async function showEstimate() {
    const run = ++estimateRun;
    let result = null;
    try {
      const values = readForm();
      if (Object.keys(values).length) result = await api('/api/resources/estimate', values);
    } catch {}
    if (run !== estimateRun) return;
    $('entryPoints').textContent = result ? digits(result.points) : '—';
    showDays('entryDays', (day) => (result?.days?.[day] == null ? '—' : digits(result.days[day])));
  }
  function openEntry(name, values, other) {
    editing = { other };
    const form = $('entryForm').elements;
    $('entryTitle').textContent = other ? name + ' 숫자 수정' : '내 재화';
    form.name.value = name || '';
    form.name.readOnly = Boolean(other);
    $('entryError').textContent = '';
    fill(values);
    showEstimate();
    if (!$('entry').open) $('entry').showModal();
  }
  function fill(values, onlyEmpty) {
    const form = $('entryForm').elements;
    for (const [key] of FIELDS) {
      if (onlyEmpty && form[key].value.trim()) continue;
      let value = values[key];
      // Prices are stored per press of the button. This form always shows five skills and one mount.
      if (key === 'skillCost' && value) value = Math.round((value / values.skillCount) * 5);
      if (key === 'mountCost' && value) value = Math.round(value / values.mountCount);
      if (key === 'eggCost' && value) value = Math.round(value / values.eggCount);
      form[key].value = value == null ? '' : value;
    }
  }
  // Typing a nickname this device registered before brings its numbers back. Numbers already typed stay.
  $('entryForm').elements.name.onchange = async (event) => {
    const name = event.target.value.trim();
    if (!name || editing.other) return;
    try {
      const mine = await api('/api/resources/mine', { name, key: await deviceKey() });
      if (!mine.found || event.target.value.trim() !== name) return;
      fill(mine.values, true);
      showEstimate();
    } catch {}
  };
  $('mineBtn').onclick = async () => {
    const name = myName();
    let values = {};
    if (name)
      try {
        values = (await api('/api/resources/mine', { name, key: await deviceKey() })).values;
      } catch (e) {
        toast(e.message);
        return;
      }
    openEntry(name, values, false);
  };
  $('entryForm').oninput = () => {
    clearTimeout(estimateTimer);
    estimateTimer = setTimeout(showEstimate, 300);
  };
  $('entryForm').onsubmit = async (event) => {
    event.preventDefault();
    const submit = event.submitter,
      name = $('entryForm').elements.name.value.trim();
    $('entryError').textContent = '';
    if (submit) submit.disabled = true;
    try {
      const values = readForm();
      if (!Object.keys(values).length) throw Error('숫자를 하나 이상 적어 주세요.');
      await api('/api/resources', { name, key: await deviceKey(), values });
      if (!editing.other) {
        if (app) app.saveName(name);
        else stored('forgewar.resource.name', name);
      }
      $('entry').close();
      toast('저장했습니다.');
      load();
    } catch (e) {
      $('entryError').textContent = e.message;
    } finally {
      if (submit) submit.disabled = false;
    }
  };

  $('officerBtn').onclick = async () => {
    if (app) return app.login();
    if (view?.officer) {
      const token = stored('forgewar.officer');
      stored('forgewar.officer', null);
      await send('/api/logout', {}, token).catch(() => {});
      return load();
    }
    $('loginForm').reset();
    $('loginError').textContent = '';
    $('login').showModal();
  };
  $('loginForm').onsubmit = async (event) => {
    event.preventDefault();
    try {
      const made = await send('/api/login', { code: $('loginForm').elements.code.value.trim() });
      if (made.role === 'member') {
        send('/api/logout', {}, made.token).catch(() => {});
        throw Error('간부 코드가 아닙니다.');
      }
      stored('forgewar.officer', made.token);
      $('login').close();
      toast('간부로 로그인했습니다.');
      load();
    } catch (e) {
      $('loginError').textContent = e.message;
    }
  };
  $('bonusForm').onsubmit = (event) => {
    event.preventDefault();
    const body = {};
    for (const input of $('bonusForm').elements) if (input.name) body[input.name] = parse(input.value) ?? 0;
    if (Object.values(body).some((n) => !(n >= 0 && n <= 40))) return toast('보너스는 0~40으로 적어 주세요.');
    change('/bonus', body, '보너스를 저장했습니다.');
  };
  for (const button of document.querySelectorAll('[data-close]')) button.onclick = () => button.closest('dialog').close();

  document.documentElement.classList.toggle('in-app', Boolean(app));
  // The app calls this after a scan was uploaded or an officer signed in.
  window.reloadTable = () => load();
  document.addEventListener('visibilitychange', () => !document.hidden && load(true));
  setInterval(() => !document.hidden && load(true), 30000);
  load();
})();
