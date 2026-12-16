/* 万椿设备调试助手 · Android 工作台 */
(() => {
  'use strict';
  const D = {tables:[], sites:[], name:'',history:[]};
  const $ = (s, el = document) => el.querySelector(s);
  const $$ = (s, el = document) => [...el.querySelectorAll(s)];
  const ic = (n, cls = '') => `<svg class="${cls}"><use href="#i-${n}"/></svg>`;
  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const now = () => { const d = new Date(); return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0'); };
  let seed = 20261215;
  const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;

  /* ======================= 数据模型 ======================= */
  const MODEL = { X1: { name: '生命体征 X1', short: 'X1', icon: 'heart' }, L4P: { name: '跌倒 L4P', short: 'L4P', icon: 'fall' } };
  const STAGE = { only:'仅登记', empty: '未入库', reg: '待配网', net: '配网成功', done: '已完成', warn: '待复查', bad: '需处理' };

  const slots = () => D.tables.flatMap(t => t.slots);
  const byId = id => slots().find(d => d.id === id);
  const tableOf = d => D.tables.find(t => t.id === d.table);
  const loc = d => roomKey(d) + (d.bed ? ' · ' + d.bed + '床' : '');
  const bedLabel = d => d.bed ? d.bed + '床' : (d.model === 'L4P' ? '跌倒' : '—');
  const floorName = f => f.replace(/^(\d+)(楼|F)$/i,'$1');
  const floorBadge = f => /^\d+(楼|F)?$/i.test(f)?floorName(f)+"F":f;
  const floorKey = f => { const m = f.match(/^(\d+)(A?)/); return m ? +m[1] + (m[2] ? .5 : 0) : 99; };
  const floors = () => [...new Set(slots().map(t => t.floor))].sort((a, b) => floorKey(a) - floorKey(b));
  const roomNum = r => { const m = String(r).match(/(\d+)$/); return m ? +m[1] : 0; };

  function stage(d) {
    if (!d.code) return 'empty';

    if (d.prov === '失败' || d.issue === '位置冲突') return 'bad';
    if (d.prov === '待复查') return 'warn';
    if (d.prov === '待配网') return 'reg';

    return d.prov==='成功'?'done':'reg';
  }
  function badKind(d) {
    if (d.prov === '失败') return '配网失败';
    if (d.issue === '位置冲突') return '位置冲突';

    if (d.prov === '待复查') return '待复查';
    return '';
  }
  const matchesLens=(d,lens)=>lens==='all'||!lens||(lens==='network'?!!d.code&&!['done','only'].includes(stage(d)):lens==='problem'?['warn','bad'].includes(stage(d)):stage(d)===lens);
  const actionable=d=>d.code&&d.supported&&!d.issue&&d.prov!=='成功';
  function counts(list = slots()) {
    const c = { only:0,total: list.length, empty: 0, reg: 0, net: 0, done: 0, warn: 0, bad: 0, filled: 0, provOk: 0, checked: 0 };
    list.forEach(d => { c[stage(d)]++; if (d.code) c.filled++; if (stage(d)==='done') c.provOk++; if (d.code && d.prov === '成功') c.checked++; });
    return c;
  }
  const roomKey=d=>d.building?d.building+' · '+d.room:d.room;
  const normCode=v=>String(v||'').trim().toUpperCase().replace(/[- ]/g,'_');
  const roomsOf = f => {
    const map = new Map();
    slots().filter(d => d.floor === f).forEach(d => { if (!map.has(roomKey(d))) map.set(roomKey(d), []); map.get(roomKey(d)).push(d); });
    return map;
  };

  const activity = [];

  const ACT_STYLE = { scan: ['scan', 'var(--reg-s)', '#3567D9'], ok: ['wifi', 'var(--done-s)', 'var(--done)'], bad: ['alert', 'var(--bad-s)', 'var(--bad)'], check: ['check', 'var(--net-s)', '#16897A'], swap: ['swap', 'var(--warn-s)', '#B26F00'] };
  const pushAct = (k, title, sub) => { activity.unshift({ t: now(), k, title, sub }); activity.length = Math.min(activity.length, 12); };

  /* ======================= 界面状态 ======================= */
  const S = {
    tab: 'home', theme: 'light', homeFloor: 'ALL',
    set: { continuous: true, sound: true, voice: false, mute: false, conc: 3, retry: true, hideChecks: false },
    wifi:'选择网络',
    inbox: 'empty', sel: new Set(), checkFloor: '全部',
    tableFilter: {}, lens: 'all'
  };
  const P = { step: 'range', floors: new Set([]), rooms: null, types: new Set(['X1', 'L4P']), incl: false, found: [], missing: [], scanning: false, queue: [], lanes: [], done: [], running: false, paused: false, rf: 'ok', total: 0, history: [], label: '' };

  /* ======================= 基础设施 ======================= */
  const screen = $('#screen');
  const viewsEl = $('#views');
  const VIEWS = {};
  ['home', 'sheets', 'prov', 'inbox'].forEach(t => { const v = document.createElement('div'); v.className = 'view'; v.dataset.tab = t; v.hidden = true; viewsEl.appendChild(v); VIEWS[t] = v; });

  function toast(text, o = {}) {
    const el = document.createElement('div');
    el.className = 'toast';
    const tone = o.tone || 'ok';
    const colors = { ok: ['#3BE58D', '#052'], bad: ['#FF6B6F', '#fff'], info: ['var(--lime)', 'var(--lime-ink)'], warn: ['#F5B73B', '#3A2600'] }[tone];
    el.innerHTML = `<span class="t-ic" style="background:${colors[0]};color:${colors[1]}">${ic(o.icon || (tone === 'bad' ? 'x' : tone === 'warn' ? 'alert' : 'check'))}</span><span class="t-txt">${text}</span>${o.action ? `<button>${o.action}</button>` : ''}`;
    if (o.action) el.querySelector('button').onclick = () => { o.onAction(); kill(); };
    $('#toasts').appendChild(el);
    const kill = () => { el.classList.add('out'); setTimeout(() => el.remove(), 300); };
    setTimeout(kill, o.ms || 2600);
    const all = $$('.toast', $('#toasts')); if (all.length > 2) all[0].remove();
  }

  let actx;
  function beep(ok = true) {
    if (!S.set.sound) return;
    try {
      actx = actx || new (window.AudioContext || window.webkitAudioContext)();
      const t = actx.currentTime;
      (ok ? [880, 1320] : [420, 300]).forEach((f, i) => {
        const o = actx.createOscillator(), g = actx.createGain();
        o.type = 'sine'; o.frequency.value = f; o.connect(g); g.connect(actx.destination);
        g.gain.setValueAtTime(0.0001, t + i * .09); g.gain.exponentialRampToValueAtTime(.16, t + i * .09 + .015); g.gain.exponentialRampToValueAtTime(.0001, t + i * .09 + .12);
        o.start(t + i * .09); o.stop(t + i * .09 + .14);
      });
    } catch (e) { /* noop */ }
  }
  function buzz() { if (!S.set.mute && navigator.vibrate && (!navigator.userActivation || navigator.userActivation.hasBeenActive)) { try { navigator.vibrate(22); } catch (e) { /* noop */ } } }
  function speak(t) { if (!S.set.voice || !window.speechSynthesis) return; try { speechSynthesis.cancel(); const u = new SpeechSynthesisUtterance(t); u.lang = 'zh-CN'; u.rate = 1.1; speechSynthesis.speak(u); } catch (e) { /* noop */ } }

  function countUp(root) {
    $$('[data-count]', root).forEach(el => {
      const to = +el.dataset.count, dur = 900, t0 = performance.now();
      const step = t => { const p = Math.min(1, (t - t0) / dur), e = 1 - Math.pow(1 - p, 3); el.textContent = Math.round(to * e); if (p < 1 && el.isConnected) requestAnimationFrame(step); };
      el.textContent = '0'; requestAnimationFrame(step);
      setTimeout(() => { if (el.isConnected) el.textContent = to; }, dur + 100);
    });
  }

  /* ---------- 页面栈 ---------- */
  const pages = [];
  function push(name, params = {}) {
    const el = document.createElement('div'); el.className = 'page';
    const pg = { name, params, el };
    pages.push(pg); $('#stack').appendChild(el); renderPage(pg, true); chrome();
    return pg;
  }
  function renderPage(pg, first) {
    const st = pg.el.scrollTop;
    pg.el.innerHTML = PAGES[pg.name].render(pg.params);
    pg.el.scrollTop = st;
    PAGES[pg.name].mount && PAGES[pg.name].mount(pg.el, pg.params, first);
  }
  function pop() { const pg = pages.pop(); if (!pg) return; pg.el.classList.add('out'); setTimeout(() => pg.el.remove(), 320); chrome(); }
  function popAll() { while (pages.length) pages.pop().el.remove(); chrome(); }

  /* ---------- 弹层 ---------- */
  const sheets = [];
  function openSheet(render, opts = {}) {
    const el = document.createElement('div'); el.className = 'sheet';
    el.innerHTML = '<div class="grab"><i></i></div><div class="sheet-body"></div>';
    const sh = { el, body: $('.sheet-body', el), render, opts };
    sh.body.innerHTML = render();
    $('#sheets').appendChild(el); sheets.push(sh);
    $('#scrim').classList.add('on');
    requestAnimationFrame(() => requestAnimationFrame(() => el.classList.add('on')));
    opts.mount && opts.mount(sh.body);
    dragClose(sh);
    return sh;
  }
  function closeSheet(sh = sheets[sheets.length - 1]) {
    if (!sh) return;
    sheets.splice(sheets.indexOf(sh), 1);
    sh.el.classList.remove('on'); sh.el.style.transform = '';
    setTimeout(() => sh.el.remove(), 430);
    if (!sheets.length) $('#scrim').classList.remove('on');
    sh.opts.onClose && sh.opts.onClose();
  }
  function closeAllSheets() { while (sheets.length) closeSheet(); }
  function rerenderSheets() { sheets.forEach(sh => { if (sh.opts.static) return; const st = sh.body.scrollTop; sh.body.innerHTML = sh.render(); sh.body.scrollTop = st; sh.opts.mount && sh.opts.mount(sh.body); }); }
  function dragClose(sh) {
    const g = $('.grab', sh.el); let y0 = null, dy = 0;
    g.addEventListener('pointerdown', e => { y0 = e.clientY; dy = 0; sh.el.classList.add('drag'); g.setPointerCapture(e.pointerId); });
    g.addEventListener('pointermove', e => { if (y0 === null) return; dy = Math.max(0, e.clientY - y0); sh.el.style.transform = `translateY(${dy}px)`; });
    const end = () => { if (y0 === null) return; y0 = null; sh.el.classList.remove('drag'); if (dy > 110) closeSheet(sh); else sh.el.style.transform = ''; };
    g.addEventListener('pointerup', end); g.addEventListener('pointercancel', end);
  }
  $('#scrim').addEventListener('click', () => closeSheet());
  const sheetHead = (title, sub) => `<div class="sheet-head"><div><h2>${title}</h2>${sub ? `<p>${sub}</p>` : ''}</div><button class="sheet-close" data-a="closeSheet" aria-label="关闭">${ic('close')}</button></div>`;

  /* ---------- 外框 ---------- */
  let overlayKind = null;
  function chrome() {
    const hideTab = pages.length > 0 || !!overlayKind;
    $('#tabbar').classList.toggle('hide', hideTab);
    $('#statusbar').classList.toggle('light', overlayKind === 'scan');
    Object.entries(VIEWS).forEach(([k, v]) => v.classList.toggle('dim', pages.length > 0 && k === S.tab));
    runPill();
  }
  function renderTabbar() {
    const c = counts();
    const fix = c.total-c.done-c.only;
    $('#tabbar').innerHTML = `
      <button class="tab ${S.tab === 'home' ? 'on' : ''}" data-a="tab" data-t="home">${ic('site')}<span>现场</span></button>
      <button class="tab ${S.tab === 'sheets' ? 'on' : ''}" data-a="tab" data-t="sheets">${ic('sheet')}<span>表格</span></button>
      <button class="fab" data-a="scan" aria-label="扫码登记">${ic('scan')}</button>
      <button class="tab ${S.tab === 'prov' ? 'on' : ''}" data-a="tab" data-t="prov">${ic('wifi')}<span>配网</span></button>
      <button class="tab ${S.tab === 'inbox' ? 'on' : ''}" data-a="tab" data-t="inbox" aria-label="待办，${fix} 台需处理">${ic('inbox')}<span>待办</span>${fix ? `<i class="badge">${fix}</i>` : ''}</button>`;
  }
  function switchTab(t, enter = true) {
    if (pages.length) popAll();
    if(t!=='sheets')picked.clear();
    S.tab = t;
    Object.entries(VIEWS).forEach(([k, v]) => { v.hidden = k !== t; });
    renderView(t, enter);
    renderTabbar(); chrome();
  }
  function renderView(t, enter) {
    const v = VIEWS[t]; const st = v.scrollTop;
    v.innerHTML = VIEW[t]();
    if (enter) { v.scrollTop = 0; v.classList.remove('enter'); void v.offsetWidth; v.classList.add('enter'); countUp(v); setTimeout(() => v.classList.remove('enter'), 900); }
    else v.scrollTop = st;
    MOUNT[t] && MOUNT[t](v, enter);
  }
  function refresh() {
    renderView(S.tab, false);
    pages.forEach(pg => renderPage(pg, false));
    rerenderSheets(); renderTabbar(); chrome();
  }

  /* ======================= 视图：现场 ======================= */
  const segBar = (c, dark) => {
    const parts = [['only',c.only],['done', c.done], ['net', c.net], ['reg', c.reg], ['warn', c.warn], ['bad', c.bad], ['empty', c.empty]];
    return `<div class="seg">${parts.filter(p => p[1]).map(([k, n]) => `<i class="c-${k}" style="flex:${n} 1 0;${dark && k === 'empty' ? 'background:rgba(255,255,255,.14)!important' : ''}"></i>`).join('')}</div>`;
  };
  function nextActions() {
    const c = counts(); const out = [];
    if (c.bad + c.warn) {
      const f = slots().filter(d => d.code && d.prov === '失败').length, k = slots().filter(d => d.issue === '位置冲突').length, w = slots().filter(d => d.code && d.prov === '待复查').length;
      out.push({ a: 'networkTodo', t: 'inbox', icon: 'alert', bg: 'var(--bad-s)', fg: 'var(--bad)', title: `处理 ${c.bad + c.warn} 台异常设备`, p: [f && `失败 ${f}`, w && `待复查 ${w}`, k && `冲突 ${k}`].filter(Boolean).join(' · '), cta: '去处理' });
    }
    const t = D.tables.find(t => t.slots.some(s => !s.code));
    if (t) { const e = t.slots.filter(s => !s.code); out.push({ a: 'scan', table: t.id, icon: 'scan', bg: 'var(--reg-s)', fg: '#3567D9', title: `${t.floor}还剩 ${e.length} 个空位`, p: `从 ${loc(e[0])} 开始，扫完自动跳下一床`, cta: '继续扫码' }); }
    const pend = floors().map(f => [f, slots().filter(d => d.floor === f && actionable(d)).length]).sort((a, b) => b[1] - a[1])[0];
    if (pend && pend[1]) out.push({ a: 'provFloor', floor: pend[0], icon: 'bt', bg: 'var(--lime)', fg: 'var(--lime-ink)', title: `${pend[0]} ${pend[1]} 台待配网`, p: `蓝牙批量下发，${S.set.conc} 路并发，失败自动重试`, cta: '去配网' });

    return out;
  }
  const VIEW = {};
  const MOUNT = {};
  VIEW.home = () => {
    const allC = counts();
    const fl = floors().slice().reverse();
    const activeF = S.homeFloor === 'ALL' ? null : S.homeFloor;
    const curList = activeF ? slots().filter(d => d.floor === activeF) : slots();
    const cur = counts(curList);
    const curPct = cur.total ? Math.round((cur.done+cur.only) / cur.total * 100) : 0;
    const label = activeF ? `${floorBadge(activeF)} · ${cur.total} 台` : `整栋 ${allC.total} 台`;
    const fix = allC.total-allC.done-allC.only;
    const nextSlot=curList.find(d=>!d.code)||slots().find(d=>!d.code);const scanT=nextSlot?tableOf(nextSlot):D.tables.find(t=>t.slots.some(s=>!s.code))||D.tables[D.tables.length-1];
    const emptySlots = scanT ? scanT.slots.filter(s => !s.code) : [];
    const pend = floors().map(f => [f, slots().filter(d => d.floor === f && actionable(d)).length]).sort((a, b) => b[1] - a[1])[0] || ['', 0];
    const failN = slots().filter(d => d.code && d.prov === '失败').length;
    const warnN = slots().filter(d => d.code && d.prov === '待复查').length;
    const confN = slots().filter(d => d.issue === '位置冲突').length;
    const openFloor = activeF || fl[0] || '';
    const last = activity[0];
    return `
    <div class="home-top">
      <button class="home-site" data-a="sites">
        <b>${esc(D.name)}${ic('down')}</b>
        <small>${label} · 整体完工 ${curPct}%</small>
      </button>
      <div class="home-acts">
        <button class="icon-btn" data-a="search" aria-label="搜索">${ic('search')}</button>
        <button class="icon-btn" data-a="settings" aria-label="设置">${ic('gear')}</button>
      </div>
    </div>

    <div class="fpills">
      <button class="fpill ${!activeF ? 'on' : ''}" data-a="homeFloor" data-floor="ALL">全部楼层</button>
      ${fl.map(f => `<button class="fpill ${activeF === f ? 'on' : ''}" data-a="homeFloor" data-floor="${f}">${floorBadge(f)}</button>`).join('')}
    </div>

    <section class="space-card">
      <div class="sc-nums">
        <div><b><i style="font-style:normal" data-count="${cur.filled}">${cur.filled}</i><span>/${cur.total}</span></b><small><i class="c-reg"></i>已登记</small></div>
        <div><b><i style="font-style:normal" data-count="${cur.provOk}">${cur.provOk}</i><span>/${cur.filled-cur.only || 0}</span></b><small><i class="c-net"></i>配网成功</small></div>
        <div><b>${cur.reg}</b><small>待配网</small></div>
      </div>
      <div class="bands">
        ${fl.map(f => {
          const list = slots().filter(d => d.floor === f);
          const fc = counts(list);
          const fFix = fc.bad + fc.warn;
          const fPct = fc.total ? Math.round((fc.done+fc.only) / fc.total * 100) : 0;
          return `<button class="band ${activeF === f ? 'hi' : ''}" data-a="floor" data-floor="${f}">
            <span class="band-f">${floorBadge(f)}</span>
            <span class="band-track">
              ${fc.only ? `<i class="c-only" style="flex:${fc.only}"></i>` : ''}${fc.done ? `<i class="c-done" style="flex:${fc.done}"></i>` : ''}
              ${fc.net ? `<i class="c-net" style="flex:${fc.net}"></i>` : ''}
              ${fc.reg ? `<i class="c-reg" style="flex:${fc.reg}"></i>` : ''}
              ${fFix ? `<i class="c-bad" style="flex:${fFix}"></i>` : ''}
              ${fc.empty ? `<i style="flex:${fc.empty};background:transparent"></i>` : ''}
            </span>
            <span class="band-r ${fFix ? 'bad' : fPct >= 80 ? 'ok' : 'mid'}">${fFix ? fFix + ' 异常' : fPct + '%'}</span>
          </button>`;
        }).join('')}
      </div>
      <div class="sc-foot">
        <span>${fl.length?'点上方胶囊切数据 · 点楼层进走廊':'导入或新建表格后显示楼层'}</span>
        <button data-a="${fl.length?'floor':'newTable'}" data-floor="${openFloor}">${fl.length?'进入走廊平面':'新建表格'}${ic('right')}</button>
      </div>
    </section>

    <div class="sec"><h3>高频作业</h3><small>四项一屏直达</small></div>
    <div class="act-grid-4">
      <button class="acard" data-a="tab" data-t="inbox">
        <div class="ac-top"><span class="ac-ic" style="background:var(--bad-s);color:var(--bad)">${ic('alert')}</span><span class="ac-n" style="color:var(--bad)">${fix}</span></div>
        <div><b>待办进度</b><small>未入库 ${allC.empty} · 未配网 ${fix-allC.empty}</small></div>
      </button>
      <button class="acard" data-a="${nextSlot?'scanAt':'scan'}" data-id="${nextSlot?.id||''}" data-table="${scanT ? scanT.id : ''}">
        <div class="ac-top"><span class="ac-ic" style="background:var(--reg-s);color:var(--reg)">${ic('scan')}</span><span class="ac-n" style="color:var(--reg)">${emptySlots.length}</span></div>
        <div><b>${nextSlot?.floor||scanT?.floor||''}扫码入库</b><small>${emptySlots.length ? `从 ${loc(nextSlot||emptySlots[0])} 继续` : scanT?'已全部登记':'先建表格'}</small></div>
      </button>
      <button class="acard" data-a="provFloor" data-floor="${pend[0]}">
        <div class="ac-top"><span class="ac-ic" style="background:var(--net-s);color:var(--net)">${ic('bt')}</span><span class="ac-n" style="color:var(--net)">${pend[1]}</span></div>
        <div><b>${pend[0]}批量配网</b><small>蓝牙 ${S.set.conc} 路并发下发</small></div>
      </button>
      <button class="acard" data-a="history">
        <div class="ac-top"><span class="ac-ic" style="background:var(--done-s);color:var(--done)">${ic('check')}</span><span class="ac-n" style="color:var(--done)">${P.history.length}</span></div>
        <div><b>配网历史</b><small>查看或导出记录</small></div>
      </button>
    </div>

    ${last ? `<div class="last-log"><i></i><span>最近：<b>${esc(last.title)}</b> · ${esc(last.sub)}</span><time>${last.t}</time></div>` : ''}

    <div class="sec"><h3>作业动态</h3><small>${activity.length} 条记录</small></div>
    <section class="feed">${activity.slice(0, 5).map(a => { const s = ACT_STYLE[a.k]; return `
      <div class="feed-row"><span class="feed-ic" style="background:${s[1]};color:${s[2]}">${ic(s[0])}</span><span><b>${esc(a.title)}</b><small>${esc(a.sub)}</small></span><time>${a.t}</time></div>`; }).join('')}</section>`;
  };

  /* ======================= 页面：楼层走廊 ======================= */
  const PAGES = {};
  const thumbPos = {};
  function slideThumb(wrap, key) {
    const on = $('button.on', wrap), th = $('.lens-thumb', wrap); if (!on || !th) return;
    const prev = thumbPos[key];
    const next = [on.offsetLeft, on.offsetWidth];
    if (prev && (prev[0] !== next[0])) {
      th.style.transition = 'none'; th.style.left = prev[0] + 'px'; th.style.width = prev[1] + 'px'; void th.offsetWidth; th.style.transition = '';
    }
    th.style.left = next[0] + 'px'; th.style.width = next[1] + 'px';
    thumbPos[key] = next;
  }
  const navbar = (title = '', right = '') => `<div class="navbar"><button class="icon-btn ghost" data-a="back" aria-label="返回">${ic('back')}</button><div class="nb-title">${title}</div>${right || '<span class="nb-sp"></span>'}</div>`;
  function devDot(d, lens) {
    const st = stage(d);
    return `<span class="dev-dot ${matchesLens(d,lens)?'':'muted-dot'} c-${st} ${d.model === 'L4P' ? 'l4p' : ''}" title="${esc(loc(d))} ${STAGE[st]}">${d.model === 'L4P' ? ic('fall') : `<span class="num" style="font-size:10.5px;font-weight:700">${d.bed || '·'}</span>`}</span>`;
  }
  function roomTile(f, room, list, lens) {
    const st = list.map(d => stage(d));
    const bad = st.includes('bad'), warn = st.includes('warn'), all = st.every(s => s === 'done');
    const cls = bad ? 'r-bad' : warn ? 'r-warn' : all ? 'r-allDone' : '';
    const flag = bad ? `<span class="room-flag" style="background:var(--bad);color:#fff">${ic('alert')}</span>` : warn ? `<span class="room-flag" style="background:var(--warn);color:#fff">${ic('clock')}</span>` : all ? `<span class="room-flag" style="background:var(--done);color:#fff">${ic('check')}</span>` : '';
    return `<button class="room ${cls} ${list.some(d=>matchesLens(d,lens))?'':'muted-room'}" data-a="room" data-floor="${f}" data-room="${room}"><span class="room-top"><span class="room-no">${room}</span>${flag}</span><span class="room-devs">${list.map(d => devDot(d, lens)).join('')}</span></button>`;
  }
  const LENS = [['all','全部'],['empty','未入库'],['network','未配网'],['done','已完成'],['problem','异常']];

  const layoutKey=floor=>'room-layout:'+JSON.stringify([D.id,floor]);
  function roomLayout(floor,keys){
    const left=new Set(keys),cols=[[],[]];
    try{
      const saved=JSON.parse(localStorage.getItem(layoutKey(floor)));
      if(saved?.length===2)cols.forEach((col,i)=>saved[i].forEach(r=>{if(left.delete(r))col.push(r)}));
    }catch{}
    left.forEach(r=>cols[roomNum(r)%2===1?0:1].push(r));
    return cols;
  }
  function bindRooms(el,floor){
    const grid=$('.plan-grid',el),cols=$$('.plan-col',grid);
    const redraw=()=>renderPage(pages.find(p=>p.el===el),false);
    const save=order=>{
      try{
        if(order)localStorage.setItem(layoutKey(floor),JSON.stringify(order));
        else localStorage.removeItem(layoutKey(floor));
      }catch{return toast('布局保存失败，请检查本机存储')}
      redraw();toast(order?'已保存房间位置':'已恢复默认位置');
    };
    $('.reset-layout',el).onclick=()=>{
      const sh=openSheet(()=>`${sheetHead('恢复默认位置？','仅重置本楼层的房间排列，设备记录保持不变。')}<button class="btn primary block">确认恢复</button>`,{static:true});
      $('.btn',sh.body).onclick=()=>{closeSheet();save(null)};
    };

    let tile,timer,ghost,gap,x,y,sx,sy,raf,lastX,lastY,base;
    const reduced=matchMedia('(prefers-reduced-motion: reduce)').matches;
    function bounce(node,dx,dy,landing=false){
      if(reduced)return;
      node.getAnimations().forEach(a=>a.cancel());
      const pose=(k,w,h)=>`translate(${dx*k}px,${dy*k}px) scale(${w},${h})`;
      node.animate([{transform:pose(1,landing?1.07:1,landing?.94:1)},
        {transform:pose(.42,1.055,.89),offset:.28},
        {transform:pose(-.065,.965,1.075),offset:.58},
        {transform:pose(.018,1.015,.98),offset:.81},
        {transform:pose(0,1,1)}],{duration:landing?410:340,easing:'ease-out'});
    }
    function place(){
      const rect=grid.getBoundingClientRect(),mid=rect.left+rect.width/2;
      const col=cols[x<mid-6?0:x>mid+6?1:cols.indexOf(gap.parentElement)];
      const cards=$$('.room',col).filter(n=>n!==tile);
      const center=y-sy+base.height/2+base.top;
      let top=col.getBoundingClientRect().top;
      const before=cards.find(n=>{
        const threshold=top+n.offsetHeight/2;
        top+=n.offsetHeight+8;
        return center<threshold;
      })||null;
      const next=gap.nextElementSibling===tile?tile.nextElementSibling:gap.nextElementSibling;
      if(col===gap.parentElement&&before===next)return;
      const prev=$$('.room',grid).filter(n=>n!==tile).map(n=>[n,n.getBoundingClientRect()]);
      col.insertBefore(gap,before);
      prev.forEach(([n,r])=>n.getAnimations().forEach(a=>a.cancel()));
      const moves=prev.map(([n,r])=>[n,r,n.getBoundingClientRect()]);
      for(const [n,r,b] of moves)if(Math.abs(r.top-b.top)>1)bounce(n,0,r.top-b.top);
    }
    function draw(){
      if(!grid.isConnected)return end(false);
      const top=el.getBoundingClientRect().top,bottom=$('.dock',el).getBoundingClientRect().top;
      const scroll=el.scrollTop;
      if(travel&&y<top+65)el.scrollTop-=7;
      else if(travel&&y>bottom-48)el.scrollTop+=7;
      const speed=reduced?0:Math.min(.09,Math.abs(y-lastY)*.003);
      ghost.style.transform=`translate3d(${x-sx}px,${y-sy}px,0) scale(${1.04-speed},${1.04+speed})`;
      if(lastX!==x||lastY!==y||scroll!==el.scrollTop)place();
      lastX=x;lastY=y;raf=requestAnimationFrame(draw);
    }
    const mode=$('.layout-mode',el),hint=$('.plan-tools span',el);
    const updateMode=()=>{
      mode.textContent=el.sortRooms?'完成':'调整位置';
      mode.setAttribute('aria-pressed',String(!!el.sortRooms));
      hint.textContent=el.sortRooms?'直接拖动 · 沿走廊滚动':'长按房间拖动';
    };
    mode.onclick=()=>{el.sortRooms=!el.sortRooms;updateMode()};
    updateMode();
    let started=0,travel=false;
    let pointer=null,scrolling=false,suppress=false,velocity=0,stamp=0,inertia;
    function begin(e,p){
      end(false);
      tile=e.target.closest('.room');
      if(!tile)return;
      x=sx=lastX=p.clientX;y=sy=lastY=p.clientY;
      tile.classList.add('holding');
      started=performance.now();travel=false;
      if(el.sortRooms)lift();else timer=setTimeout(lift,280);
    }
    function lift(){
        if(!tile?.isConnected)return;
        tile.classList.remove('holding');
        suppress=true;
        base=tile.getBoundingClientRect();
        ghost=tile.cloneNode(true);ghost.classList.add('drag-room');
        Object.assign(ghost.style,{top:base.top+'px',left:base.left+'px',width:base.width+'px',height:base.height+'px'});
        $('#screen').appendChild(ghost);
        gap=document.createElement('div');gap.className='room-gap';gap.style.height=base.height+'px';
        gap.textContent='松手插入 '+tile.dataset.room;
        tile.before(gap);tile.classList.add('picked');grid.classList.add('moving');
        if(navigator.userActivation?.hasBeenActive)navigator.vibrate?.(20);
        draw();

    }
    function move(e){
      if(!tile)return;
      const now=performance.now(),dy=y-e.clientY;
      x=e.clientX;y=e.clientY;
      const distance=Math.hypot(x-sx,y-sy);
      if(!ghost&&!scrolling&&now-started>=235){clearTimeout(timer);lift()}
      if(ghost){if(distance>5)travel=true;return}
      if(!scrolling&&distance>17){
        scrolling=suppress=true;
        tile.classList.remove('holding');
        clearTimeout(timer);
        el.scrollTop+=sy-y;
      }else if(scrolling)el.scrollTop+=dy;
      velocity=dy/Math.max(8,now-stamp);
      stamp=now;
    }
    function coast(){
      if(!grid.isConnected||Math.abs(velocity)<.05)return;
      el.scrollTop+=Math.max(-48,Math.min(48,velocity*16));
      velocity*=.91;inertia=requestAnimationFrame(coast);
    }
    function end(commit,e){
      clearTimeout(timer);
      tile?.classList.remove('holding');if(!ghost){tile=null;return}
      if(e?.cancelable)e.preventDefault();
      cancelAnimationFrame(raf);
      commit=commit&&travel;
      if(commit)place();
      const id=tile.dataset.room;
      const order=cols.map(col=>Array.from(col.children).filter(n=>n!==tile).map(n=>n===gap?id:n.dataset.room));
      const pos=ghost.getBoundingClientRect();
      ghost.remove();ghost=null;gap.remove();tile.classList.remove('picked');grid.classList.remove('moving');tile=null;
      if(commit){
        save(order);
        const landed=$$('.plan-grid .room',el).find(n=>n.dataset.room===id);
        if(landed){const r=landed.getBoundingClientRect();bounce(landed,pos.left-r.left,pos.top-r.top,true)}
      }
    }
    grid.oncontextmenu=e=>e.preventDefault();
    grid.addEventListener('click',e=>{
      if(suppress&&e.detail){e.preventDefault();e.stopPropagation()}
    },true);
    function cancel(){
      if(pointer===null)return;
      pointer=null;suppress=true;end(false);
    }
    el.onpointerdown=()=>cancelAnimationFrame(inertia);
    // Keep the original touch sequence on the grid even when its tile is hidden.
    grid.addEventListener('touchstart',e=>{
      if(pointer!==null)cancel();
      if(e.touches.length!==1)return;
      if(!e.target.closest('.room'))return;
      if(e.cancelable)e.preventDefault();
      const t=e.touches[0];
      pointer='touch'+t.identifier;
      suppress=scrolling=false;velocity=0;stamp=performance.now();
      begin(e,t);
    },{passive:false});
    grid.addEventListener('touchmove',e=>{
      if(!tile)return;
      if(e.touches.length!==1){cancel();return}
      const t=e.touches[0];
      if(pointer!=='touch'+t.identifier)return;
      if(e.cancelable)e.preventDefault();
      move(t);
    },{passive:false});
    grid.addEventListener('touchend',e=>{
      const t=e.changedTouches[0];
      if(!t||pointer!=='touch'+t.identifier)return;
      if(e.cancelable)e.preventDefault();
      const tap=!ghost&&!scrolling?tile:null;
      pointer=null;
      if(ghost){x=t.clientX;y=t.clientY}
      end(true,e);
      if(scrolling&&!reduced&&performance.now()-stamp<65)coast();
      if(tap)tap.click();
    },{passive:false});
    grid.addEventListener('touchcancel',cancel,{passive:true});

    grid.onpointerdown=e=>{
      if(e.pointerType==="touch")return;
      if(pointer!==null){cancel();return}
      if(!e.isPrimary||e.button!==0)return;
      suppress=scrolling=false;velocity=0;stamp=performance.now();
      begin(e,e);
      if(!tile)return;
      pointer=e.pointerId;
      if(tile.hasPointerCapture(pointer)||e.isTrusted)tile.setPointerCapture(pointer);
    };
    grid.onpointermove=e=>{if(e.pointerId===pointer)move(e)};
    grid.onpointerup=e=>{
      if(pointer!==e.pointerId)return;
      pointer=null;
      if(ghost){x=e.clientX;y=e.clientY}
      end(true,e);
      if(scrolling&&!reduced&&performance.now()-stamp<65)coast();
    };
    grid.onpointercancel=grid.onlostpointercapture=e=>{if(pointer===e.pointerId&&e.target===tile)cancel()};
  }
  PAGES.floor = {
    render: ({ floor }) => {
      const rooms = roomsOf(floor); const list = slots().filter(d => d.floor === floor); const c = counts(list);
      const keys = [...rooms.keys()];
      const [odd,even]=roomLayout(floor,keys);
      const lens = S.lens;
      const pend = list.filter(actionable).length;
      const empty = list.filter(d => !d.code).length;
      const lg=[['empty','未入库'],['reg','待配网'],['done','已完成'],['warn','待复查'],['bad','失败或冲突']];
      return `${navbar('', `<button class="icon-btn ghost" data-a="search" aria-label="搜索">${ic('search')}</button>`)}
      <div class="floor-head"><div class="big">${/^\d+(楼|F)?$/i.test(floor)?floorName(floor)+'<small>楼</small>':esc(floor)}</div>
        <div class="floor-stats"><div><small>登记</small><b>${c.filled}<span style="font-size:12px;color:var(--ink-3)">/${c.total}</span></b></div><div><small>配网成功</small><b>${c.provOk}</b></div><div><small>未配网</small><b>${c.filled-c.done-c.only}</b></div></div></div>
      <div class="floor-filters" id="lens">${LENS.map(([k, n]) => `<button class="${lens === k ? 'on' : ''}" data-a="lens" data-lens="${k}">${n} ${list.filter(d=>matchesLens(d,k)).length}</button>`).join('')}</div>
      <section class="plan">
        <div class="plan-tools"><span>长按拖动 · 松手插入</span><button class="layout-mode">调整位置</button><button class="reset-layout">恢复默认</button></div><div class="plan-ends"><span>${ic('lift')}电梯厅</span><span>走廊</span><span>${ic('stairs')}楼梯</span></div>
        <div class="plan-grid">
          <div class="plan-col">${odd.map(r => roomTile(floor, r, rooms.get(r), lens)).join('')}</div>
          <div class="corridor"><span class="you" id="you" title="建议从这里开始">${ic('route')}</span></div>
          <div class="plan-col">${even.map(r => roomTile(floor, r, rooms.get(r), lens)).join('')}</div>
        </div>
        <div class="plan-legend">${lg.map(([k, n]) => `<span><i class="c-${k}"></i>${n}</span>`).join('')}<span style="margin-left:auto">${ic('route')} 建议从这里开始</span></div>
      </section>
      <div class="dock">
        <button class="btn line" data-a="scanAt" data-id="${list.find(d=>!d.code)?.id||''}" ${empty ? '' : 'disabled'}>${ic('scan')}${empty ? `扫码 ${empty} 空位` : '已全部登记'}</button>
        <button class="btn primary" data-a="provFloor" data-floor="${floor}" ${pend ? '' : 'disabled'}>${ic('bt')}${pend ? `配网 ${pend} 台` : c.done===c.total?'已全部配网':c.empty===c.total?'请先入库':c.filled===c.done?'剩余待入库':'暂无可配设备'}</button>
      </div>`;
    },
    mount: (el, { floor }) => {
      bindRooms(el,floor);const strip=$('#lens',el);strip.scrollLeft=$('.on',strip).offsetLeft-strip.clientWidth/3;
      const rooms = roomsOf(floor);
      const target = [...rooms.entries()].find(([, l]) => l.some(d => !d.code || d.prov !== '成功' || stage(d) === 'bad'));
      const you = $('#you', el);
      if (target) {
        const tile = $(`.room[data-room="${target[0]}"]`, el);
        const grid = $('.plan-grid', el);
        you.style.top = (tile.offsetTop - grid.offsetTop + tile.offsetHeight / 2 - 11) + 'px';
      } else you.style.display = 'none';
    }
  };

  /* ---------- 房间弹层 ---------- */
  function roomSheet(floor, room) {
    return () => {
      const list = roomsOf(floor).get(room) || [];
      const c = counts(list);
      const empty = list.filter(d => !d.code).length, pend = list.filter(actionable).length, net = list.filter(d => stage(d) === 'net').length;
      return `${sheetHead(`${room} 房`, `${floor} · ${list.length} 个点位${c.bad + c.warn ? ` · <b style="color:var(--bad)">${c.bad + c.warn} 台需处理</b>` : ''}`)}
      <div class="list">${list.map(d => devRow(d)).join('')}</div>
      <div class="btn-row" style="margin-top:14px">
        ${empty ? `<button class="btn primary" data-a="scanAt" data-id="${list.find(d => !d.code).id}">${ic('scan')}扫码 ${empty} 个空位</button>` : ''}
        ${pend ? `<button class="btn ${empty ? '' : 'primary'}" data-a="provRoom" data-floor="${floor}" data-room="${room}">${ic('bt')}配网这间</button>` : ''}

        ${list.every(d=>stage(d)==='done') ? `<button class="btn" data-a="closeSheet">${ic('check')}这间已完成</button>` : ''}
      </div>`;
    };
  }
  function devRow(d, extra = '') {
    const st = stage(d);
    const label = st === 'bad' ? badKind(d) : STAGE[st];
    return `<button class="row" data-a="dev" data-id="${d.id}">
      <span class="model-ic c-${st} ${d.model === 'L4P' ? 'l4p' : ''}" ${st === 'empty' ? 'style="color:var(--ink-3)"' : ''}>${ic(MODEL[d.model].icon)}</span>
      <span class="row-main"><b>${extra || `${bedLabel(d)} · ${MODEL[d.model].name}`}</b><small class="${d.code ? 'mono' : ''}">${d.code || '空位 · 第 ' + d.row + ' 行'}</small></span>
      <span class="row-end"><span class="pill p-${st}">${label}</span>${ic('right')}</span></button>`;
  }

  /* ---------- 设备护照 ---------- */
  function devSheet(id) {
    return () => {
      const d = byId(id); if (!d) return '';
      const st = stage(d); const t = tableOf(d);
      if (!d.code) {
        return `<div class="passport bg-empty"><div class="pp-top"><span class="pp-model">${ic(MODEL[d.model].icon)}${MODEL[d.model].name}</span><span>第 ${d.row} 行 · ${esc(t.name)}</span></div>
          <div class="pp-code" style="opacity:.7">— 空位 —</div><div class="pp-loc">${d.floor}${ic('right')}${d.room}${d.bed ? ic('right') + d.bed + '床' : ''}</div><span class="pp-state">未入库</span></div>
          <button class="btn lime block" data-a="scanAt" data-id="${d.id}">${ic('scan')}从这个位置开始扫码</button>`;
      }
      const provSt = d.prov === '成功' ? 'ok' : d.prov === '失败' ? 'bad' : d.prov === '待复查' ? 'warn' : 'cur';

      const issueOn = d.issueState;
      return `
      <div class="passport bg-${st}">
        <div class="pp-top"><span class="pp-model">${ic(MODEL[d.model].icon)}${MODEL[d.model].name}</span><span>第 ${d.row} 行 · ${esc(t.name.replace('.xlsx', ''))}</span></div>
        <div class="pp-code">${d.code}<button data-a="copy" data-text="${d.code}" aria-label="复制编码">${ic('copy')}</button></div>
        <div class="pp-loc">${d.floor}${ic('right')}${d.room} 房${d.bed ? ic('right') + d.bed + '床' : ''}</div>
        <span class="pp-state">${st === 'bad' ? badKind(d) : STAGE[st]}</span>
      </div>
      <div class="steps3">
        <div class="st3 ok"><span class="st3-dot">${ic('check')}</span><b>登记</b><small>${d.regAt || '刚刚'}</small></div>
        <div class="st3 ${provSt}"><span class="st3-dot">${provSt === 'ok' ? ic('check') : provSt === 'bad' ? ic('x') : provSt === 'warn' ? ic('clock') : ic('bt')}</span><b>配网</b><small>${d.prov === '成功' ? d.provAt : d.prov === '待配网' ? '等待下发' : esc(d.why.split('，')[0].split('：')[0])}</small></div>

      </div>
      ${d.why && d.prov !== '成功' ? `<div class="tip" style="margin:0 0 12px;background:var(--bad-s)">${ic('alert')}<span><b>${d.prov}：</b>${esc(d.why)}。靠近设备 3 米内，长按配网键 3 秒后重试。</span></div>` : ''}
      ${d.note && d.issue ? `<div class="tip" style="margin:0 0 12px">${ic('flag')}<span><b>${d.issue || '有差异'}：</b>${esc(d.note)}</span></div>` : ''}
      <div class="act-grid">
        <button class="act" data-a="reprov" data-id="${d.id}"><span>${ic('refresh')}</span>${d.prov === '成功' ? '重新配网' : '配网'}</button>


        <button class="act" data-a="replace" data-id="${d.id}"><span>${ic('swap')}</span>更换编码</button>
      </div>
      <div class="sec" style="margin-top:14px"><h3 style="font-size:15px">现场问题</h3><small>${issueOn ? '已标记' : '可选'}</small></div>
      <div class="seg-pick">${['待处理', '待复测', '已解决'].map(v => `<button class="chip ${issueOn === v ? 'on' : ''}" data-a="issue" data-id="${d.id}" data-v="${v}">${v}</button>`).join('')}</div>
      <textarea class="note-in" rows="2" placeholder="故障备注或更换原因（例如：床头无插座，改到床尾）" data-note="${d.id}">${esc(d.issueNote || '')}</textarea>
      <div class="sec" style="margin-top:8px"><h3 style="font-size:15px">记录</h3><small>${d.log.length} 条</small></div>
      <div class="timeline">${d.log.slice().reverse().map(l => `<div class="tl"><i class="c-${{ reg: 'reg', ok: 'done', bad: 'bad', warn: 'warn', done: 'net', swap: 'warn' }[l.c] || 'reg'}"></i><span><b>${esc(l.m)}</b></span><time>${l.t}</time></div>`).join('') || '<div class="tl"><i class="c-empty"></i><span><small>暂无记录</small></span><time></time></div>'}</div>`;
    };
  }
  const openDev = id => openSheet(devSheet(id), { mount: b => { const ta = $('[data-note]', b); if (ta) ta.oninput = () => { byId(ta.dataset.note).issueNote = ta.value; }; } });

  /* ======================= 扫码 ======================= */
  const SC = { open: false };

  const nextEmpty = (t, from = 0) => { for (let i = from; i < t.slots.length; i++) if (!t.slots[i].code) return i; for (let i = 0; i < from; i++) if (!t.slots[i].code) return i; return -1; };

  function openScanner(o = {}) {
    closeAllSheets();
    const mode = o.mode || 'register';
    let table = o.table ? D.tables.find(t => t.id === o.table) : null;
    if(!table&&mode==='register'){
      const [uid,index]=JSON.parse(localStorage.getItem('resume:'+D.id)||'[]');
      table=D.tables.find(t=>t.uid===uid&&t.slots.some(d=>!d.code));
      if(table)o={...o,from:index};
    }
    if (!table && mode === 'register') table = D.tables.find(t => t.slots.some(s => !s.code)) || D.tables[0];
    if(!table && mode==='register'){switchTab('sheets');toast('请先新建或导入表格',{tone:'info'});return}
    zoom=1;resetFrames(true);Object.assign(SC, { open: true, denied:false, mode, table, ptr: table ? nextEmpty(table, o.from || 0) : -1, phase: 'aim', last: null, torch: false, n: 0, target: o.target || null, cb: o.cb || null, cand: null });
    if (mode === 'register' && SC.ptr < 0) SC.phase = 'done';
    prepAim();
    overlayKind = 'scan';syncBars();
    const el = document.createElement('div'); el.className = 'scanner'; el.id = 'scanner';
    $('#overlay').innerHTML = ''; $('#overlay').appendChild(el);
    renderScanner(); chrome();
  }
  function prepAim(){ SC.kind='single'; SC.aim=''; SC.raw=''; }

  function closeScanner() {
    stopCamera();
    if(SC.mode==='register'&&SC.table)localStorage.setItem('resume:'+D.id,JSON.stringify([SC.table.uid,Math.max(0,SC.ptr)]));
    const el = $('#scanner'); if (!el) return;
    el.classList.add('out'); SC.open = false;syncBars(); overlayKind = null;
    setTimeout(() => el.remove(), 280);
    chrome(); refresh();
  }
  function scanTargetHtml() {
    if (SC.mode === 'replace') { const d = SC.target; return `<div class="ss-eyebrow"><span>更换编码 · 扫描新设备</span><span class="pill">${d.floor}</span></div><div class="ss-target"><span class="num">${d.room}</span>${d.bed ? `<span class="bed">${d.bed}床</span>` : ''}<span class="mdl"><b>${ic(MODEL[d.model].icon)}${MODEL[d.model].name}</b><span class="mono">原 ${d.code}</span></span></div>`; }
    if (SC.mode === 'search') return `<div class="ss-eyebrow"><span>扫码查询</span><span class="pill">全部 ${D.tables.length} 张表格</span></div><div class="ss-target"><span style="font-size:22px;font-weight:700;line-height:1.3">对准设备标签<br><span style="color:rgba(255,255,255,.5);font-size:14px;font-weight:500">识别后直接打开设备护照</span></span></div>`;
    const t = SC.table, s = t.slots[SC.ptr];
    return `<div class="ss-eyebrow"><span>下一位置 · 第 ${s.row} 行</span><span class="pill">${s.floor}</span></div>
      <div class="ss-target swap"><span class="num">${s.room}</span>${s.bed ? `<span class="bed">${s.bed}床</span>` : ''}<span class="mdl"><b>${ic(MODEL[s.model].icon)}${MODEL[s.model].name}</b>还剩 ${t.slots.filter(x => !x.code).length} 个空位</span></div>`;
  }
  function routeHtml() {
    const t = SC.table; if (!t || SC.ptr < 0) return '';
    const out = [];
    const prev = SC.last && SC.last.table === t.id ? SC.last : null;
    if (prev) out.push(`<span class="done">${ic('check')}${loc(prev)}</span>`);
    let i = SC.ptr, k = 0;
    while (i >= 0 && k < 7) { const s = t.slots[i]; if (!s.code) { out.push(`<span class="${k === 0 ? 'cur' : ''}">${loc(s)}</span>`); k++; } i++; if (i >= t.slots.length) break; }
    return `<div class="route">${out.join('')}</div>`;
  }
  function renderScanner() {
    const el = $('#scanner'); if (!el) return;
    el.classList.toggle('torch', SC.torch);
    const t = SC.table;
    const filled = t ? t.slots.filter(s => s.code).length : 0, total = t ? t.slots.length : 1;

    let sheet = '';
    if (SC.phase === 'done') {
      sheet = `<div class="celebrate"><div class="big-ok">${ic('check')}</div><h3 style="margin:0 0 4px;font-size:20px">${esc(t.name.replace('.xlsx', ''))} 已全部登记</h3><p style="margin:0 0 16px;color:rgba(255,255,255,.55);font-size:13px">${total} 行全部填好，已自动保存到手机</p></div>
        <div class="btn-row"><button class="btn" style="background:rgba(255,255,255,.1);color:#fff" data-a="scanTables">${ic('sheet')}换一张表</button><button class="btn lime" data-a="scanToProv">${ic('bt')}去配网</button></div>`;
    } else if (SC.phase === 'tables') {
      sheet = `<div class="ss-choice"><h4>扫到哪张表？</h4><p>扫码会按表格顺序填入下一个空位</p>${D.tables.map(x => { const e = x.slots.filter(s => !s.code).length; return `<button class="choice" data-a="scanPickTable" data-table="${x.id}"><span class="n">${floorName(x.floor)}</span><span style="flex:1"><b style="font-family:inherit;font-weight:600">${esc(x.name)}</b><small>${e ? `空位 ${e} · 下一个 ${loc(x.slots[nextEmpty(x)])}` : '已全部登记'}</small></span></button>`; }).join('')}</div>`;
    } else if (SC.phase === 'multi') {
      sheet=`<div class="ss-choice"><h4>识别到 ${SC.choices.length} 个编码</h4><p>请选择本次使用的编码</p>${SC.choices.map((c,i)=>`<button class="choice" data-a="scanChoose" data-index="${i}"><span class="n">${i+1}</span><b>${esc(c)}</b></button>`).join("")}

        <button class="btn block" style="background:rgba(255,255,255,.08);color:#fff;margin-top:4px" data-a="scanReset">都不是，重新扫</button></div>`;
    } else if (SC.phase === 'dup') {
      const o = SC.dupOf;
      sheet = `<div class="ss-choice"><h4 style="display:flex;align-items:center;gap:8px"><span class="pill" style="background:var(--warn);color:#3A2600;height:24px">${ic('alert')}重复</span>这个编码已经登记过</h4><p><span class="mono" style="color:#fff">${o.code}</span> 在 <b style="color:#fff">${o.floor} ${loc(o)}</b>（${esc(tableOf(o).name)} 第 ${o.row} 行）</p>
        <button class="choice" data-a="scanReset"><span class="n">${ic('skip')}</span><span style="flex:1"><b style="font-family:inherit;font-weight:600">跳过，扫下一个标签</b><small>多半是扫到了旁边的设备</small></span></button>
        <button class="choice warn" data-a="scanMove"><span class="n">${ic('swap')}</span><span style="flex:1"><b style="font-family:inherit;font-weight:600">改登记到 ${loc(t.slots[SC.ptr])}</b><small>原位置会清空，撤销可恢复原位置</small></span></button></div>`;
    } else if (SC.phase === 'manual') {
      sheet = `${scanTargetHtml()}<div class="manual"><input id="manualIn" placeholder="输入完整编码，如 X1_S01B06N893" autocomplete="off" spellcheck="false"><button class="btn lime" data-a="manualOk">填入</button></div>
        <div class="ss-tools"><button data-a="scanCancelManual">${ic('scan')}回到扫码</button><button data-a="scanGallery">${ic('image')}相册</button><button data-a="scanSkip" ${SC.mode !== 'register' ? 'disabled' : ''}>${ic('skip')}跳过此位</button><button data-a="scanUndo" ${SC.last ? '' : 'disabled'}>${ic('undo')}撤销</button></div>`;
    } else if (SC.phase === 'confirm') {
      sheet = `${scanTargetHtml()}<div class="manual" style="align-items:center"><div style="flex:1;background:rgba(255,255,255,.09);height:48px;border-radius:14px;display:flex;align-items:center;padding:0 14px" class="mono">${SC.cand}</div><button class="btn lime" data-a="scanConfirm">确认填入</button></div>
        <div class="ss-tools"><button data-a="scanReset">${ic('refresh')}重扫</button><button data-a="scanGallery">${ic('image')}相册</button><button data-a="scanManual">${ic('keyboard')}手动输入</button><button data-a="scanSkip">${ic('skip')}跳过此位</button></div>`;
    } else {
      const last = SC.last;
      sheet = `${last ? `<div class="ss-last"><span class="ok">${ic('check')}</span><div>已填入 ${loc(last)} · <b>${last.code}</b></div><button data-a="scanUndo">${ic('undo')}撤销</button></div>` : ''}
        ${scanTargetHtml()}${routeHtml()}
        <div class="ss-tools"><button data-a="scanGallery">${ic('image')}相册</button><button data-a="scanManual">${ic('keyboard')}手动输入</button><button data-a="scanSkip" ${SC.mode !== 'register' ? 'disabled' : ''}>${ic('skip')}跳过此位</button><button data-a="scanTables" ${SC.mode !== 'register' ? 'disabled' : ''}>${ic('sheet')}换表</button></div>`;
    }

    el.innerHTML = `
      <div class="cam ${SC.phase !== 'aim' ? 'still' : ''}">
        <button class="zoom" ${SC.phase==='aim'?'':'hidden'} aria-label="镜头倍率">${zoom.toFixed(1)}×</button>
        ${SC.phase === 'aim' || SC.phase === 'manual' ? `<button class="vf" aria-label="点按对焦" style="top:300px;margin-top:-125px"><i></i><i></i><i></i><i></i><span class="laser"></span></button><div class="vf-hint" style="top:440px">${aimHint}</div>` : ''}

      </div>
      <div class="scan-top">
        <button class="glass-btn" data-a="scanClose" aria-label="关闭扫码">${ic('close')}</button>
        <button class="scan-title" data-a="${SC.mode === 'register' ? 'scanTables' : 'noop'}">${ic(SC.mode === 'register' ? 'sheet' : SC.mode === 'replace' ? 'swap' : 'search')}<b>${SC.mode === 'register' ? esc(t.name) : SC.mode === 'replace' ? '更换编码' : '扫码查询'}</b>${SC.mode === 'register' ? ic('down') : ''}</button>
        <button class="glass-btn ${SC.torch ? 'on' : ''}" data-a="torch" aria-label="手电筒">${ic('flash')}</button>
      </div>
      ${SC.mode === 'register' ? `<div class="scan-prog"><i style="width:${filled / total * 100}%"></i></div><div class="scan-prog-cap"><span>已登记 <b>${filled}</b> / ${total}</span><span>${S.set.continuous ? '连续扫码 · 自动填入' : '每次确认后填入'}</span></div>` : ''}
      <div class="scan-sheet">${sheet}</div>`;
    if (SC.phase === 'manual') setTimeout(() => { const i = $('#manualIn'); i && i.focus(); }, 60);
    if(SC.phase==="aim"){
      if(SC.denied)cameraError();else startCamera();
    }else stopCamera();
  }

  async function register(code, moved) {
    const t = SC.table, s = t.slots[SC.ptr];
    const norm=normCode(code);
    if (!moved) { const exist = slots().find(d => d.code && d.key === norm && d !== s); if (exist) { SC.dupOf = exist; SC.aim = norm; SC.phase = 'dup'; beep(false); renderScanner(); return; } }
    if(!validCode(norm))return;
    await request("register",{id:s.id,old:"",code:norm,raw:SC.raw,move:moved?SC.dupOf.id:""});
    t.edited = '刚刚';
    if(!SC.open||SC.table!==t||t.slots[SC.ptr]!==s){refresh();return;} SC.last = s; beep(); buzz();

    SC.ptr = nextEmpty(t, SC.ptr + 1);
    if (SC.ptr < 0) { SC.phase = 'done'; renderScanner(); speak('本表已全部登记'); renderTabbar(); return; }
    const n = t.slots[SC.ptr];
    speak(`下一位置 ${n.room}${n.bed ? ' ' + n.bed + '床' : ''}`);
    SC.phase = 'aim'; prepAim(); renderScanner(); renderTabbar();
  }

  /* ======================= 视图：表格 ======================= */
  VIEW.sheets = () => {
    const all = slots(); const filled = all.filter(d => d.code).length;
    return `
    <div class="topbar"><div style="flex:1"><div class="h-title">表格</div></div>
      <button class="icon-btn" data-a="importX" aria-label="导入 Excel">${ic('upload')}</button>
      <button class="icon-btn" data-a="newTable" aria-label="新建表格">${ic('plus')}</button></div>
    <p class="h-sub" style="margin-top:-10px">${D.tables.length} 张表格 · 已填 ${filled} / ${all.length} 行 · 全部保存在本机</p>
    <div class="pick-tools">${picked.size?`<b>已选 ${picked.size}</b><button class="btn sm" data-a="manage_floor">移至楼层</button><button class="btn sm danger" data-a="manage_trash">删除</button><button class="link" data-a="unpick">取消</button>`:`<span>长按多选</span><button class="link" data-a="bin">回收站 · ${snapshot.trash?.length||0}</button>`}</div>
    ${D.tables.map(t => { const e = t.slots.filter(s => !s.code).length, f = t.slots.length - e, nx = nextEmpty(t); return `
      <div class="tcard ${picked.has(t.uid)?'picked':''}" data-a="${picked.size?'manage_select':'table'}" data-table="${t.id}" role="button" tabindex="0">
        <div class="tc-head"><span class="tc-ic">${ic('file')}</span><span style="min-width:0"><b>${esc(t.name)}</b><small>${esc(t.sheet)} · ${[...new Set(t.slots.map(d=>d.floor))].join("、")} · ${t.slots.length} 行</small></span>${picked.size?(picked.has(t.uid)?'✓':'○'):`<button class="icon-btn" data-a="tableMenu" aria-label="管理表格" data-table="${t.id}">⋯</button>`}</div>
        <div class="tc-progress"><div class="tc-bar" role="progressbar" aria-label="入库进度" aria-valuemin="0" aria-valuenow="${f}" aria-valuemax="${t.slots.length}">${t.slots.length<=64?t.slots.map((s,i)=>`<i class="${s.code?'f':i===nx?'nx':''}"></i>`).join(''):`<i class="f" style="flex:${f}"></i><i style="flex:${e}"></i>`}</div><span class="tc-pct">${Math.floor(f*100/(t.slots.length||1))}<small>%</small></span></div>
        <div class="tc-foot"><span>${e ? `空位 ${e} · 下一个 <b style="color:var(--ink)">${loc(t.slots[nx])}</b>` : `已全部入库 · ${t.edited} 编辑`}</span>
          ${picked.size?'':e ? `<button class="btn lime" data-a="scan" data-table="${t.id}">${ic('scan')}继续扫码</button>` : `<button class="btn" data-a="exportT" data-table="${t.id}">${ic('share')}导出</button>`}</div>
      </div>`; }).join('')}
    <div class="sec"><h3>导入表格</h3></div>
    <div class="list">
      <button class="row" data-a="importX" data-dl="1"><span class="row-ic">${ic('file')}</span><span class="row-main"><b>读取下载目录的导出表</b><small>别人发来的表，比对后另存为新表</small></span><span class="row-end">${ic('right')}</span></button>
    </div>`;
  };

  PAGES.table = {
    render: ({ id }) => {
      const t = D.tables.find(x => x.id === id); const f = S.tableFilter[id] || 'all';
      const e = t.slots.filter(s => !s.code).length; const nx = nextEmpty(t);
      const codes = t.slots.filter(s => s.code).map(s => s.code); const dup = codes.length - new Set(codes).size;
    const groups=[];
      t.slots.forEach((s, i) => { if (f === 'empty' && s.code) return; if (f === 'filled' && !s.code) return; if(groups[groups.length-1]?.[0]!==s.room)groups.push([s.room,[]]);groups[groups.length-1][1].push([s,i]); });
      return `${navbar(esc(t.name.replace('.xlsx', '')), `<button class="btn sm" data-a="editTable" data-table="${t.id}">批量编辑</button><button class="icon-btn ghost" data-a="exportT" data-table="${t.id}" aria-label="导出">${ic('share')}</button>`)}
      <div class="diff-grid"><div><small><i class="c-done"></i>已登记</small><b>${t.slots.length - e}</b></div><div><small><i class="c-empty"></i>空位</small><b>${e}</b></div><div><small><i class="c-bad"></i>重复</small><b>${dup}</b></div></div>
      ${floorButton([...new Set(t.slots.map(s=>s.floor))].join('、'),id)}
      <div class="sec"><h3>表格记录</h3><button class="link" data-a="rowForm" data-table="${id}">${ic('plus')}添加记录</button></div>
      <div class="chips" style="margin-bottom:10px">${[['all', '全部', t.slots.length], ['empty', '空位', e], ['filled', '已登记', t.slots.length - e]].map(([k, n, c]) => `<button class="chip ${f === k ? 'on' : ''}" data-a="tfilter" data-table="${id}" data-f="${k}">${n} <b>${c}</b></button>`).join('')}</div>
      <div class="list">${groups.map(([room, rows]) => `
        <div class="room-group"><span>${room} 房</span><span>${rows.filter(([s]) => s.code).length}/${rows.length}</span></div>
        ${rows.map(([s, i]) => `<div class="record-line"><button class="trow ${i === nx ? 'next' : ''}" data-a="${s.code ? 'dev' : 'scanAt'}" data-id="${s.id}">
          <span class="rn">${s.row}</span><span class="loc">${bedLabel(s)}<small>${MODEL[s.model].short}</small></span>
          <span class="cd ${s.code ? '' : 'empty'}">${s.code || (i === nx ? '下一个' : '空位')}</span>
          <span class="row-end">${s.code ? `<span class="pill p-${stage(s)}">${stage(s) === 'bad' ? badKind(s) : STAGE[stage(s)]}</span>` : ic('scan')}</span></button><button class="record-edit" data-a="rowForm" data-table="${id}" data-index="${i}" aria-label="编辑第 ${s.row} 行">编辑</button></div>`).join('')}`).join('') || '<div class="empty-state"><b>没有符合的行</b></div>'}</div>
      <div class="dock"><button class="btn line" data-a="exportT" data-table="${t.id}">${ic('share')}导出</button><button class="btn primary" data-a="scan" data-table="${t.id}" ${e ? '' : 'disabled'}>${ic('scan')}${e ? '从下一个空位扫码' : '已全部登记'}</button></div>`;
    }
  };

  function exportSheet(id) {
    S.exportID=id;
    const t = D.tables.find(x => x.id === id);
    const fname=esc(t.name);
    openSheet(() => `${sheetHead('导出表格', `${esc(t.name)} · ${t.slots.filter(s => s.code).length} 个编码 · 保留当前格式。没有楼层列时，楼层归属仅保存在项目内。`)}
      <div class="list">
        <button class="row" data-a="doExport" data-how="share" data-name="${fname}"><span class="row-ic" style="background:#E3F5EC;color:#128A5C">${ic('share')}</span><span class="row-main"><b>分享</b><small>微信、邮件、文件管理器</small></span><span class="row-end">${ic('right')}</span></button>
        <button class="row" data-a="doExport" data-how="dl" data-name="${fname}"><span class="row-ic" style="background:var(--reg-s);color:#3567D9">${ic('download')}</span><span class="row-main"><b>保存到"下载"</b><small>写入后重新读取校验</small></span><span class="row-end">${ic('right')}</span></button>
        <button class="row" data-a="doExport" data-how="pick" data-name="${fname}"><span class="row-ic">${ic('file')}</span><span class="row-main"><b>选择保存位置…</b><small>系统文件选择器</small></span><span class="row-end">${ic('right')}</span></button>
      </div>
      <p style="font-size:12px;color:var(--ink-3);margin:12px 4px 0;line-height:1.6">文件名：<span class="mono">${fname}</span></p>`, { static: true });
  }

  /* ---------- 新建表格 ---------- */
  const NT = { name: '6楼设备表格', floor: '6楼', prefix: '6', start: 1, pad: 2, count: 20, skip4: true, beds: true, bedN: 2, suffix: '床', bedSkip4: true, l4p: true };
  function genRooms() {
    const out = []; let n = NT.start; let guard = 0;
    while (out.filter(x => !x.skip).length < NT.count && guard++ < 400) { const s = NT.prefix + String(n).padStart(NT.pad, '0'); const skip = NT.skip4 && String(n).includes('4'); out.push({ s, skip }); n++; }
    return out;
  }
  function genBeds() { const b = []; let n = 1; while (b.length < NT.bedN && n < 40) { if (!(NT.bedSkip4 && String(n).includes('4'))) b.push(String(n)); n++; } return b; }
  PAGES.newTable = {
    render: () => {
      const rooms = genRooms(); const real = rooms.filter(r => !r.skip); const beds = NT.beds ? genBeds() : [];
      const rows = real.length * ((NT.beds ? beds.length : 1) + (NT.l4p ? 1 : 0));
      const stepper = (k, min, max) => `<span class="stepper"><button data-a="nt" data-k="${k}" data-d="-1" data-min="${min}" data-max="${max}" aria-label="减少">${ic('minus')}</button><span>${NT[k]}</span><button data-a="nt" data-k="${k}" data-d="1" data-min="${min}" data-max="${max}" aria-label="增加">${ic('plus')}</button></span>`;
      const sw = k => `<button class="switch ${NT[k] ? 'on' : ''}" data-a="ntSw" data-k="${k}" aria-label="切换"></button>`;
      return `${navbar('新建表格')}
      <div class="form">
        <div class="f-row"><label>表名</label><input type="text" data-nt="name" value="${esc(NT.name)}" style="width:170px"></div>
        <div class="f-row"><label>楼层</label><input type="text" data-nt="floor" value="${esc(NT.floor)}"></div>
      </div>
      <div class="set-label">房号规则</div>
      <div class="form">
        <div class="f-row"><label>前缀<small>例如楼栋号、楼层号</small></label><input type="text" data-nt="prefix" value="${esc(NT.prefix)}"></div>
        <div class="f-row"><label>起始号</label>${stepper('start', 0, 99)}</div>
        <div class="f-row"><label>补零位数<small>2 位 → ${esc(NT.prefix)}01</small></label>${stepper('pad', 1, 3)}</div>
        <div class="f-row"><label>房间数</label>${stepper('count', 1, 60)}</div>
        <div class="f-row"><label>跳过含 4 的房号<small>如 ${esc(NT.prefix)}04、${esc(NT.prefix)}14</small></label>${sw('skip4')}</div>
      </div>
      <div class="set-label">床位</div>
      <div class="form">
        <div class="f-row"><label>按床位登记<small>每张床一台生命体征 X1</small></label>${sw('beds')}</div>
        ${NT.beds ? `<div class="f-row"><label>每间床数</label>${stepper('bedN', 1, 6)}</div>
        <div class="f-row"><label>跳过含 4 的床号</label>${sw('bedSkip4')}</div>` : ''}
        <div class="f-row"><label>每间加一台跌倒 L4P<small>装在卫生间门口</small></label>${sw('l4p')}</div>
      </div>
      <div class="sec"><h3>预览</h3><small>划线的会被跳过</small></div>
      <div class="card">
        <div class="preview-grid">${rooms.slice(0, 48).map((r, i) => `<span class="${r.skip ? 'skip' : ''}" style="animation-delay:${i * 12}ms">${esc(r.s)}</span>`).join('')}</div>
        ${NT.beds ? `<p style="font-size:12.5px;color:var(--ink-3);margin:12px 2px 0">每间：${beds.map(b => b + esc(NT.suffix)).join('、')}${NT.l4p ? '，外加跌倒 L4P 一台' : ''}</p>` : ''}
        <div class="preview-sum"><div><small>房间</small><b>${real.length}</b></div><div><small>表格行数</small><b>${rows}</b></div><div><small>跳过</small><b>${rooms.length - real.length}</b></div></div>
      </div>
      <div class="dock"><button class="btn primary" data-a="ntCreate">${ic('plus')}生成 ${rows} 行的新表</button></div>`;
    },
    mount: el => { $$('[data-nt]', el).forEach(i => { i.onchange = () => { NT[i.dataset.nt] = i.value; if (i.dataset.nt === 'prefix') refresh(); }; }); }
  };

  /* ---------- 导入 Excel ---------- */
  const IMP = { step: 0, roles: ['楼栋', '楼层', '房间', '床位', '编码', '型号'], file: '' };
  const ROLE_OPTS = ['楼栋', '楼层', '房间', '床位', '编码', '型号', '不导入'];
  let IMP_ROWS=[];
  PAGES.importX = {
    render: () => {
      if (IMP.step === 0) return `${navbar('导入 Excel')}
        <button class="dropzone" data-a="impPick"><span class="dz-ic">${ic('file')}</span><b>选择 Excel 文件</b><small>.xlsx · 最大 32 MB · 自动识别表头和列</small></button>
        <div class="list">
          <button class="row" data-a="impPick" data-mode="saved"><span class="row-ic">${ic("download")}</span><span class="row-main"><b>打开已保存的文件</b><small>从系统文件选择器读取</small></span></button>

        </div>
        <div class="tip">${ic('spark')}<span>导入不会覆盖现有表格：先和本项目比对，<b>确认后另存为新表</b>。</span></div>`;
      const hdr = ['楼栋', '楼层', '房间号', '床位', '设备编码', '型号'];
      const rows = IMP_ROWS;
      const ci=IMP.roles.indexOf("编码");const codes = rows.map(r => r[ci]).filter(Boolean); const dupN = codes.length - new Set(codes).size; const emptyN = rows.filter(r => !r[ci]).length;
      const exist = new Set(slots().map(d => d.code)); const added = new Set(codes.filter(c => !exist.has(c))).size;
      return `${navbar('核对导入')}
        <div class="card" style="display:flex;align-items:center;gap:12px;padding:14px;margin-bottom:12px"><span class="tc-ic">${ic('file')}</span><span style="flex:1;min-width:0"><b style="display:block;font-size:15px">${esc(IMP.name)}</b><small style="color:var(--ink-3);font-size:12px">${esc(IMP.sheet)} · 表头第 ${IMP.header} 行 · ${rows.length} 行数据</small></span><button class="btn sm" data-a="impBack">换文件</button></div>
        ${floorButton(IMP.floor||'沿用原表楼层')}
        <div class="sec" style="margin-top:6px"><h3 style="font-size:15px">列对应</h3><small>点列头标签可修改</small></div>
        <div class="xls"><div class="xls-scroll"><table>
          <tr><th class="rn"></th>${IMP.roles.map((r, i) => `<th>${!IMP.columns[i]?'<small>无此列</small>':`<span class="role ${r === '不导入' ? 'none' : ''}" data-a="impRole" data-i="${i}">${r}${ic('down')}</span>`}</th>`).join('')}</tr>
          <tr class="hdr"><td class="rn">1</td>${hdr.map(h => `<td>${h}</td>`).join('')}</tr>
          ${rows.slice(0, 7).map((r, i) => `<tr><td class="rn">${i + 2}</td>${r.map((v, j) => `<td class="${j === 4 ? 'mono' : ''}" style="${IMP.roles[j] === '不导入' ? 'opacity:.35' : ''}">${v ? esc(v) : `<span style="color:var(--bad)">空</span>`}</td>`).join('')}</tr>`).join('')}
          <tr><td class="rn">…</td><td colspan="6" style="color:var(--ink-3)">还有 ${Math.max(0,rows.length - 7)} 行</td></tr>
        </table></div></div>
        <div class="sec" style="margin-top:6px"><h3 style="font-size:15px">和本项目比对</h3><small>${esc(D.name)}</small></div>
        <div class="diff-grid">
          <div><small><i class="c-done"></i>新增编码</small><b>${added}</b></div>
          <div><small><i class="c-warn"></i>表内重复</small><b>${dupN}</b></div>
          <div><small><i class="c-empty"></i>空缺编码</small><b>${emptyN}</b></div>
        </div>
        <div class="list">
          <div class="row"><span class="row-ic" style="background:var(--warn-s);color:#B26F00">${ic('alert')}</span><span class="row-main"><b>表内重复 ${dupN} 条</b><small>请核对重复编码</small></span><span class="row-end"></span></div>
          <div class="row"><span class="row-ic">${ic('clock')}</span><span class="row-main"><b>${emptyN} 行编码为空</b><small>导入后作为空位，可以直接扫码补齐</small></span><span class="row-end"></span></div>
          <div class="row"><span class="row-ic" style="background:var(--done-s);color:var(--done)">${ic('check')}</span><span class="row-main"><b>与现有表格重复 ${new Set(codes.filter(c=>exist.has(c))).size} 个编码</b><small>原表格不会被修改</small></span><span class="row-end"></span></div>
        </div>
        <div class="dock"><button class="btn line" data-a="back">仅比对</button><button class="btn primary" data-a="impSave">${ic('check')}另存为新表</button></div>`;
    }
  };

  /* ======================= 视图：配网 ======================= */
  const PSTEPS = [['range', '选择设备'], ['run', '下发'], ['result', '结果']];
  const pstep = () => { const i = PSTEPS.findIndex(s => s[0] === P.step); return `<div class="pstep">${PSTEPS.map(([k, n], j) => `<div class="${j < i ? 'done' : j === i ? 'on' : ''}"><i></i><span>${j + 1} ${n}</span></div>`).join('')}</div>`; };
  const inScope=d=>(!P.building||P.building===d.building)&&(!P.codeQuery||d.key.includes(P.codeQuery))&&(!P.codeList||P.codeList.has(d.key));
  const provable = d => inScope(d) && d.code && d.supported && !d.issue && (d.prov === '待配网' || (P.incl && (d.prov === '失败' || d.prov === '待复查')));
  function targets() {
    return slots().filter(d => P.floors.has(d.floor) && provable(d) && P.types.has(d.model) && (!P.rooms || P.rooms.has(d.floor + '|' + roomKey(d))));
  }
  function resetRooms() { P.rooms = new Set(slots().filter(d => P.floors.has(d.floor)).map(d => d.floor + '|' + roomKey(d))); }
  function ringSvg(p, size = 104, bad = 0) {
    const r = size === 104 ? 44 : 12, C = 2 * Math.PI * r, sw = size === 104 ? 10 : 4;
    return `<svg viewBox="0 0 ${r * 2 + sw * 2} ${r * 2 + sw * 2}"><circle class="bgc" cx="${r + sw}" cy="${r + sw}" r="${r}" style="stroke-width:${sw}${size !== 104 ? ';stroke:var(--line-2)' : ''}"/><circle class="fgc" cx="${r + sw}" cy="${r + sw}" r="${r}" stroke-dasharray="${C}" stroke-dashoffset="${C * (1 - p)}" style="stroke-width:${sw}${size !== 104 ? ';stroke:var(--done)' : ''}"/>${bad ? `<circle class="bdc" cx="${r + sw}" cy="${r + sw}" r="${r}" stroke-dasharray="${C * bad} ${C}" stroke-dashoffset="${-C * (p - bad)}" style="stroke-width:${sw}"/>` : ''}</svg>`;
  }
  VIEW.prov = () => {
    const head = `<div class="topbar"><div style="flex:1"><div class="h-title">批量配网</div></div><button class="icon-btn" data-a="history" aria-label="历史记录">${ic('clock')}</button></div>
      <p class="h-sub" style="margin-top:-10px">希卡立 X1 / L4P · ESP-Blufi 蓝牙 · 并发 ${S.set.conc} 路</p>
      <div class="wifi-card"><span class="wf-ic">${ic('wifi')}</span><span><b>${esc(S.wifi)}<span class="pill">2.4G</span></b><small>${ic('lock')}密码只存本机 · 不进项目包</small></span><button class="btn sm" data-a="wifi" ${P.running ? 'disabled' : ''}>更换</button></div>
      ${pstep()}`;
    if (P.step === 'range') {
      if (!P.rooms) resetRooms();
      const tg = targets();
      const active=P.scanning||P.hasScan;
      const fl = floors();
      const idleLabel=l=>l.every(d=>d.prov==='成功'&&d.code)?'已完成':l.some(d=>!d.code)?'待登记':l.some(d=>d.prov==='待复查'||d.prov==='失败'||d.issue)?'待处理':'未选中';
      const roomList = [];
      fl.filter(f => P.floors.has(f)).forEach(f => roomsOf(f).forEach((l, r) => { const n = l.filter(provable).filter(d => P.types.has(d.model)).length; roomList.push({ f, r, n,idle:idleLabel(l) }); }));
      return `${head}
      ${active?discoveryPanel():""}
      ${P.hasScan?"":`<fieldset class="scope-fields" ${P.scanning?"disabled":""}><div class="sec" style="margin-top:4px"><h3>楼层</h3><button class="link" data-a="rangeFilter">${P.codeList||P.building||P.codeQuery?"已筛选 · 修改":"楼栋与编码筛选"}</button></div>
      <div class="floor-pick ${fl.some(f=>floorName(f).length>3)?'long-labels':''}">${fl.map(f => { const n = slots().filter(d => d.floor === f && provable(d)&&P.types.has(d.model)).length; return `<button class="fp ${P.floors.has(f) ? 'on' : ''} ${n ? '' : 'zero'}" data-a="pFloor" data-floor="${f}"><span class="tick">${ic('check')}</span><b>${floorName(f)}</b><small>${n ? `${n} 台待配` : idleLabel(slots().filter(d=>d.floor===f))}</small></button>`; }).join('')}</div>
      ${roomList.length ? `<div class="sec"><h3>房间</h3><button class="link" data-a="pRoomsAll">${P.rooms && roomList.filter(x => x.n).every(x => P.rooms.has(x.f + '|' + x.r)) ? '清空' : '全选'}</button></div>
      <div class="card" style="padding:12px"><div class="room-pick ${roomList.some(x=>x.r.length>4)?'long-labels':''}">${roomList.map(x => `<button class="rp ${P.rooms.has(x.f + '|' + x.r) && x.n ? 'on' : ''} ${x.n ? '' : 'zero'}" data-a="pRoom" data-k="${x.f}|${x.r}"><span>${x.r}</span><small>${x.n ? x.n + ' 台' : x.idle}</small></button>`).join('')}</div></div>` : `<div class="empty-state" style="padding:30px"><b>先选一个楼层</b></div>`}
      <div class="sec"><h3>设备类型</h3></div>
      <div class="chips">${['X1', 'L4P'].map(m => `<button class="chip ${P.types.has(m) ? 'on' : ''}" data-a="pType" data-m="${m}">${ic(MODEL[m].icon)}${MODEL[m].name}</button>`).join('')}<button class="chip ${P.incl ? 'on' : ''}" data-a="pIncl">${ic('refresh')}含失败 / 待复查</button></div>
      </fieldset>`}
      ${active?(P.scanning?'':`<div class="dock"><button class="btn line" data-a="scanAgain">重新扫描</button><button class="btn primary" data-a="pRun" ${P.found.length?'':'disabled'}>确认配网 ${P.found.length} 台</button></div>`):`<div class="dock" style="align-items:center"><div class="sum-bar" style="padding-left:8px;flex:1"><span class="num">${tg.length}</span><span><small>台已选</small><small>约 ${Math.max(0, Math.round(tg.length * 6 / S.set.conc / 60))} 分钟</small></span></div><button class="btn lime" style="flex:1.4" data-a="pScan">${ic('bt')}扫描附近设备</button></div>`}`;
    }
    if (P.step === 'run') {
      const ok = P.done.filter(x => x.ok).length, bad = P.done.length - ok;
      return `${head}
      <section class="run-hero">
        <div class="ring" id="runRing">${ringSvg(P.done.length / P.total, 104, bad / P.total)}<div class="ring-txt"><b id="runN">${P.done.length}</b><small>/ ${P.total}</small></div></div>
        <div class="run-meta"><h4>${P.paused ? '已暂停' : '正在配网'} · ${esc(P.label)}</h4><p id="runSub">成功 ${ok} · 失败 ${bad} · 排队 ${P.queue.length}<br>保持屏幕常亮，可以切到别的页面</p>
          <div class="btn-row"><button class="btn" data-a="pPause">${ic(P.paused?"play":"pause")}${P.paused?"继续":"暂停"}</button><button class="btn" data-a="pStop">${ic('stop')}停止</button></div></div>
      </section>
      <div class="lanes">${P.lanes.map((l, i) => `<div class="lane" id="lane-${i}">${laneInner(l, i)}</div>`).join('')}</div>
      <div class="sec"><h3>刚完成</h3><small id="streamN">${P.done.length} 台</small></div>
      <div class="list stream" id="stream">${P.done.slice(0, 8).map(streamRow).join('') || `<div class="row"><span class="row-ic">${ic('clock')}</span><span class="row-main"><b>等待第一台完成…</b></span><span></span></div>`}</div>`;
    }
    // result
    const ok = P.done.filter(x => x.ok), bad = P.done.filter(x => !x.ok);
    const list = P.rf === 'ok' ? ok : P.rf === 'bad' ? bad : P.missing.map(d => ({ dev: d, ok: false, why: '未关联蓝牙设备', miss: true }));
    return `${head}
      <div class="res-hero">
        <button class="${P.rf === 'ok' ? 'on' : ''}" data-a="pRf" data-f="ok"><small><i class="c-done"></i>成功</small><b>${ok.length}</b></button>
        <button class="${P.rf === 'bad' ? 'on' : ''}" data-a="pRf" data-f="bad"><small><i class="c-bad"></i>失败</small><b>${bad.length}</b></button>
        <button class="${P.rf === 'miss' ? 'on' : ''}" data-a="pRf" data-f="miss"><small><i class="c-warn"></i>未关联</small><b>${P.missing.length}</b></button>
      </div>
      <div class="btn-row" style="margin-bottom:12px"><button class="btn" data-a="pCopy">${ic('copy')}复制结果</button><button class="btn ${bad.length ? 'primary' : ''}" data-a="pRetry" ${bad.length ? '' : 'disabled'}>${ic('refresh')}重试失败 ${bad.length} 台</button></div>
      <div class="list">${list.slice(0, 40).map(streamRow).join('') || `<div class="empty-state" style="padding:30px"><div class="es-ic">${ic('check')}</div><b>${P.rf === 'ok' ? '没有成功的设备' : '一台都没有'}</b></div>`}</div>
      ${P.rf === 'miss' && P.missing.length ? `<div class="tip">${ic('alert')}<span>靠近设备 3 米内，<b>长按配网键 3 秒</b>让它重新进入配网模式，再扫描一次。</span></div>` : ''}
      <div class="dock"><button class="btn line" data-a="pNew">${ic('plus')}新一轮</button><button class="btn primary" style="flex:1.4" data-a="history">${ic('check')}查看配网历史</button></div>`;
  };

  function discoveryPanel(){
    if(P.scanning)return `<div class="scan-inline" role="status">${ic('bt')}正在扫描附近设备…<button class="link" data-a="pBack">停止</button></div>`;
    return `<div class="scan-inline"><span>已选 ${P.tg.length} 台 · 已关联 ${P.found.length} 台</span><button class="link" data-a="pBack">修改范围</button></div>
      ${nearbyRows()}
      ${P.missing.length?`<details class="no-link"><summary>未关联位置 ${P.missing.length} 个 · 不会下发</summary><div class="list">${P.missing.map(d=>devRow(d,`${d.floor} ${loc(d)}`)).join('')}</div></details>`:''}`;
  }

  const STG = ['连接', '安全协商', '下发 WiFi', '等待联网', '断开'];
  function laneInner(l, i) {
    if (!l) return `<div class="lane-head"><span class="lane-no">${i + 1}</span><b style="color:var(--ink-3)">${P.queue.length ? '准备中…' : '空闲'}</b></div><div class="lane-track">${STG.map(() => '<i></i>').join('')}</div>`;
    const d = l.dev;
    return `<div class="lane-head"><span class="lane-no" style="background:var(--ink);color:var(--bg)">${i + 1}</span><span><b>${d.floor} ${loc(d)}</b><br><small>${d.code}</small></span><span class="lane-stage">${l.retry ? '<span class="pill p-warn" style="margin-right:6px">重试</span>' : ''}${l.message||STG[l.stage]}</span></div>
      <div class="lane-track">${STG.map((_, j) => `<i class="${j < l.stage ? 'done' : j === l.stage ? 'cur' : ''}" ${j === l.stage ? `style="--d:${l.dur}ms"` : ''}></i>`).join('')}</div>
      <div class="lane-labels">${STG.map((s, j) => `<span class="${j === l.stage ? 'on' : ''}">${s}</span>`).join('')}</div>`;
  }
  const streamRow = x => { const d = x.dev; const st = x.ok ? 'done' : x.miss ? 'warn' : 'bad'; return `<button class="row" data-a="${d.id?"dev":"noop"}" data-id="${d.id}"><span class="model-ic c-${st} ${d.model === 'L4P' ? 'l4p' : ''}">${ic(x.ok ? 'check' : x.miss ? 'bt' : 'x')}</span><span class="row-main"><b>${d.floor} ${loc(d)}</b><small>${x.ok ? `<span class="mono">${d.code}</span> · ${x.t || ''}` : esc(x.why)}</small></span><span class="row-end"><span class="pill p-${st}">${x.ok ? '成功' : x.miss ? '未关联' : '失败'}</span></span></button>`; };

  function runPill() {
    const el = $('#runpill');
    const show = P.running && (S.tab !== 'prov' || pages.length > 0) && overlayKind !== 'scan';
    el.hidden = !show;
    if (!show) return;
    el.innerHTML = `<span class="rp-ring">${ringSvg(P.done.length / P.total, 30)}</span><span>${P.paused ? '已暂停' : '正在配网'} ${P.done.length} / ${P.total}</span><small>${esc(P.label)}</small>`;
  }
  $('#runpill').addEventListener('click', () => switchTab('prov'));

  /* ======================= 视图：待办 ======================= */

  VIEW.inbox=()=>{
    const all=slots(),empty=all.filter(d=>!d.code),network=all.filter(d=>matchesLens(d,'network')),only=all.filter(d=>stage(d)==='only').length;
    const scanning=S.inbox==='empty',list=scanning?empty:network;
    const total=scanning?all.length:all.length-empty.length-only,done=total-list.length;
    const head=`<div class="topbar"><div style="flex:1"><div class="h-title">待办</div></div><button class="icon-btn" data-a="search" aria-label="搜索">${ic('search')}</button></div>
      <div class="lens" id="ilens">${[['empty','未入库',empty.length],['network','未配网',network.length]].map(([k,title,n])=>`<button class="${S.inbox===k?'on':''}" data-a="inboxTab" data-t="${k}">${title} ${n}</button>`).join('')}<i class="lens-thumb"></i></div>
      <div class="card todo-meter"><div><b>${scanning?'已入库':'配网完成'} ${done} / ${total}</b><strong>${total?Math.round(100*done/total):0}%</strong></div>
      <progress value="${done}" max="${total||1}"></progress><small>${scanning?'按表格位置统计，点击空位即可扫码':'非标准编码可在扫描后手动关联'}</small></div>`;
    if(!list.length)return head+`<div class="empty-state"><div class="es-ic">${ic('check')}</div><b>${!all.length?'暂无表格':!total&&only?'仅登记设备无需配网':!total?'请先扫码入库':scanning?'全部位置已入库':'已入库设备均已配网'}</b><button class="btn" data-a="tab" data-t="sheets">查看表格</button></div>`;
    function group(title,items){
      if(!items.length)return '';
      return `<section class="inbox-group"><div class="ig-head"><b>${esc(title)}</b><small>${items.length} ${scanning?'个位置':'台'}</small>${title==='配网失败'&&items.length>1?`<button data-a="retryAll">全部重试</button>`:''}</div>
      ${items.map(d=>{
        const action=scanning?'scanAt':d.issue||!d.supported?'dev':'quickProv';
        return `<div class="task" data-a="${scanning?'scanAt':'dev'}" data-id="${d.id}" role="button" tabindex="0"><span style="min-width:0;overflow-wrap:anywhere">
          <b>${d.floor} · ${loc(d)}</b><small>${esc(tableOf(d).name)} · 第 ${d.row} 行</small>
          ${scanning?'':`<small class="mono">${d.code}</small>${d.why?`<small>${esc(d.why)}</small>`:''}`}</span>
          <button class="btn ${action==='dev'?'':'primary'}" data-a="${action}" data-id="${d.id}">${scanning?'扫码':action==='dev'?'查看':d.prov==='待配网'?'配网':'重试'}</button></div>`;
      }).join('')}</section>`;
    }
    const groups=new Map();
    list.forEach(d=>{
      const key=scanning?d.floor:d.issue?'位置冲突':!d.supported?'仅登记 · 不支持自动配网':d.prov==='失败'?'配网失败':d.prov;
      if(!groups.has(key))groups.set(key,[]);
      groups.get(key).push(d);
    });
    return head+[...groups].map(([k,v])=>group(k,v)).join('');
  };
































  MOUNT.inbox = v => { const l = $('#ilens', v); if (l) slideThumb(l, 'inbox'); };

  /* ======================= 设置 ======================= */
  PAGES.settings = {
    render: () => {
      const c = counts();
      const sw = (k, label, sub, icon) => `<div class="set-row"><span class="row-ic">${ic(icon)}</span><span class="sr-main"><b>${label}</b><small>${sub}</small></span><button class="switch ${S.set[k] ? 'on' : ''}" data-a="setSw" data-k="${k}" aria-label="${label}"></button></div>`;
      return `${navbar('设置')}
      <div class="site-card"><small>当前机构</small><h3>${esc(D.name)}</h3><div class="sc-stats"><div><b>${D.tables.length}</b><small>表格</small></div><div><b>${c.filled}</b><small>已登记</small></div><div><b>${c.done}</b><small>已完成</small></div></div></div>
      <div class="set-group">
        <button class="set-row" data-a="sites"><span class="row-ic">${ic('site')}</span><span class="sr-main"><b>切换 / 新建机构</b><small>每个机构的数据各自独立</small></span>${ic('right')}</button>
        <button class="set-row" data-a="pkgImport"><span class="row-ic">${ic('download')}</span><span class="sr-main"><b>导入项目包</b><small>创建独立副本，不覆盖当前机构</small></span>${ic('right')}</button>
        <button class="set-row" data-a="pkgExport"><span class="row-ic">${ic('archive')}</span><span class="sr-main"><b>导出项目包</b><small>不含 WiFi 密码，可以发给同事</small></span>${ic('right')}</button>
        <button class="set-row" data-a="search"><span class="row-ic">${ic('search')}</span><span class="sr-main"><b>跨机构搜索编码</b><small>查一台设备装在哪个机构</small></span>${ic('right')}</button>
      </div>
      <div class="set-label">扫码</div>
      <div class="set-group">
        ${sw('continuous', '连续扫码 · 自动填入', '扫到就填下一位置，不用点确认', 'scan')}
        <button class="set-row" data-a="multiMode"><span class="row-ic">${ic('scan')}</span><span class="sr-main"><b>同时识别多个码</b><small>${autoPick()?'自动选择 · 镜头优先取中央的码':'手动选择 · 连续扫码时也先询问'}</small></span>${ic('right')}</button>
        <div class="set-row"><span class="row-ic">${ic('sound')}</span><span class="sr-main"><b>成功提示音</b><small><button data-a="tryBeep" style="color:var(--ink-2);text-decoration:underline">试听</button></small></span><button class="switch ${S.set.sound ? 'on' : ''}" data-a="setSw" data-k="sound" aria-label="成功提示音"></button></div>
        ${sw('voice', '语音播报下一位置', '不用低头看屏幕', 'voice')}
        ${sw('mute', '关闭扫码振动', '', 'vibrate')}
      </div>
      <div class="set-label">配网</div>
      <div class="set-group">
        <div class="set-row"><span class="row-ic">${ic('layers')}</span><span class="sr-main"><b>并发台数</b><small>一间房最多 5 台</small></span><span class="conc">${[1, 2, 3, 4, 5].map(n => `<button class="${S.set.conc === n ? 'on' : ''}" data-a="conc" data-n="${n}">${n}</button>`).join('')}</span></div>
        ${sw('retry', '失败自动重试一次', '', 'refresh')}
        <button class="set-row" data-a="wifi"><span class="row-ic">${ic('wifi')}</span><span class="sr-main"><b>${esc(S.wifi)}</b><small>已保存的网络</small></span>${ic('right')}</button>
      </div>
      <div class="set-label">外观</div>
      <div class="set-group"><div class="theme-pick">
        <button class="${S.theme === 'light' ? 'on' : ''}" data-a="theme" data-v="light"><span class="mini" style="background:#F4F6FA"><i style="background:#2563EB;width:50%"></i><i style="background:#fff"></i><i style="background:#fff;width:70%"></i></span><b>${ic('sun')}浅色</b></button>
        <button class="${S.theme === 'dark' ? 'on' : ''}" data-a="theme" data-v="dark"><span class="mini" style="background:#0C121D"><i style="background:#38BDF8;width:50%"></i><i style="background:#1A2436"></i><i style="background:#1A2436;width:70%"></i></span><b>${ic('moon')}深色</b></button>
      </div></div>
      <button class="row" data-a="inspectData">数据检查与任务恢复 ${ic('right')}</button>
      <div class="set-label">关于</div>
      <div class="set-group">
        <div class="set-row"><span class="row-ic">${ic('leaf')}</span><span class="sr-main"><b>万椿设备调试助手 ${D.version}</b><small>构建号 ${D.build} · 数据全部保存在本机</small></span><button class="btn sm" data-a="update" id="updBtn">检查更新</button></div>
        <button class="set-row" data-a="manage"><span class="row-ic">${ic("gear")}</span><span class="sr-main"><b>机构管理</b><small>修改名称、归档与恢复</small></span></button>      </div>`;
    }
  };

  /* ---------- 搜索 ---------- */
  function openSearch(q = '') {
    overlayKind = 'search';
    $('#overlay').innerHTML = `<div class="search-ov" id="searchOv"><div class="search-bar"><label class="search-in">${ic('search')}<input id="sIn" placeholder="编码、房间号或型号" value="${esc(q)}" autocomplete="off" spellcheck="false"></label><button class="icon-btn" data-a="searchScan" aria-label="扫码查询">${ic('scan')}</button><button style="font-size:15px;font-weight:600;padding:0 4px" data-a="searchClose">取消</button></div><div class="search-res" id="sRes"></div></div>`;
    const inp = $('#sIn'); inp.oninput = () => paintSearch(inp.value); paintSearch(q); setTimeout(() => inp.focus(), 50); chrome();
  }
  function paintSearch(q) {
    const r = $('#sRes'); if (!r) return; q = q.trim();
    if (!q) {
      r.innerHTML = `<div class="set-label" style="margin-top:6px">试试</div><div class="hint-chips">${['L4P', '失败'].map(s => `<button class="chip" data-a="searchFill" data-q="${s}">${s}</button>`).join('')}</div>
         `;
      return;
    }
    searchOthers(q,r);const Q = q.toUpperCase();
    const hits = slots().filter(d => (d.code && d.code.toUpperCase().includes(Q)) || d.room.toUpperCase().startsWith(Q) || (Q === '失败' && d.prov === '失败' && d.code) || MODEL[d.model].name.toUpperCase().includes(Q)).slice(0, 40);
    const hl = s => { const i = s.toUpperCase().indexOf(Q); return i < 0 ? esc(s) : esc(s.slice(0, i)) + '<mark>' + esc(s.slice(i, i + Q.length)) + '</mark>' + esc(s.slice(i + Q.length)); };
    r.innerHTML = hits.length ? `<div class="set-label" style="margin-top:4px">${hits.length >= 40 ? '前 40 条' : hits.length + ' 条结果'}</div><div class="list">${hits.map(d => { const st = stage(d); return `<button class="row" data-a="dev" data-id="${d.id}"><span class="model-ic c-${st} ${d.model === 'L4P' ? 'l4p' : ''}" ${st === 'empty' ? 'style="color:var(--ink-3)"' : ''}>${ic(MODEL[d.model].icon)}</span><span class="row-main"><b>${d.floor} ${hl(d.room)}${d.bed ? ' · ' + d.bed + '床' : ''}</b><small class="mono">${d.code ? hl(d.code) : '空位'}</small></span><span class="row-end"><span class="pill p-${st}">${st === 'bad' ? badKind(d) : STAGE[st]}</span></span></button>`; }).join('')}</div>`
      : `<div class="empty-state"><b>没有找到 "${esc(q)}"</b>请核对编码或位置</div>`;
  }
  function closeSearch() { const el = $('#searchOv'); if (!el) return; el.classList.add('out'); overlayKind = null; setTimeout(() => { if (overlayKind !== 'scan') $('#overlay').innerHTML = ''; }, 200); chrome(); }

  /* ---------- 其他弹层 ---------- */
  function sitesSheet() {
    openSheet(() => `${sheetHead('机构', '每个机构的表格、配网记录各自独立')}
      <div class="list">
        <div class="row"><span class="site-logo" style="width:34px;height:34px;border-radius:11px">${ic('leaf')}</span><span class="row-main"><b>${esc(D.name)}</b><small>${D.tables.length} 张表格 · ${slots().length} 个点位 · 当前</small></span><span class="row-end" style="color:var(--done)">${ic('check')}</span></div>
        ${D.sites.filter(v=>v.id!==D.id).map(v=>`<button class="row" data-a="siteOther" data-id="${v.id}"><span class="row-ic">${ic("site")}</span><b>${esc(v.name)}</b></button>`).join("")}

      </div>
      <div class="btn-row" style="margin-top:14px"><button class="btn primary" data-a="siteNew">${ic('plus')}新建机构</button></div>`, { static: true });
  }

  function historySheet() {
    openSheet(() => `${sheetHead('配网历史', `最多保留 1000 条 · 共 ${P.history.length} 条`)}
      <div class="btn-row" style="margin-bottom:12px"><button class="btn sm" data-a="pCopyHist">${ic('copy')}复制全部</button><button class="btn sm" data-a="exportHistory">导出 XLSX</button><button class="btn sm danger" data-a="noopClear">清空</button></div>
      <div class="list">${P.history.map(h => streamRow({ dev: h.d, ok: h.ok, why: h.why, t: h.t })).join('')}
      </div>`);
  }
  function replaceConfirm(code, d) {
    openSheet(() => `${sheetHead('确认更换编码', `${d.floor} ${loc(d)} · 旧记录会保留`)}
      <div class="card" style="display:grid;gap:10px">
        <div style="display:flex;align-items:center;gap:10px"><span class="pill p-empty" style="width:34px;justify-content:center">旧</span><span class="mono" style="text-decoration:line-through;color:var(--ink-3)">${d.code}</span></div>
        <div style="display:flex;align-items:center;gap:10px"><span class="pill p-done" style="width:34px;justify-content:center">新</span><span class="mono" style="font-weight:600">${code}</span></div>
      </div>
      <textarea class="note-in" style="margin-top:12px" rows="2" placeholder="更换原因（选填），例如：原设备无法开机" id="repNote"></textarea>
      <p style="font-size:12.5px;color:var(--ink-3);line-height:1.6;margin:0 4px 14px">更换后新设备需要重新配网，旧编码记为"已更换"。</p>
      <div class="btn-row"><button class="btn" data-a="closeSheet">取消</button><button class="btn primary" data-a="doReplace" data-id="${d.id}" data-code="${code}">${ic('swap')}确认更换</button></div>`, { static: true });
  }

  /* ======================= 动作 ======================= */
  const A = {
    noop(){},
    tab: el => switchTab(el.dataset.t),
    homeFloor: el => { const f = el.dataset.floor; S.homeFloor = (S.homeFloor === f && f !== 'ALL') ? 'ALL' : f; renderView('home', false); },
    back: () => pop(),
    closeSheet: () => closeSheet(),
    floor: el => push('floor', { floor: el.dataset.floor }),
    lens: el => { S.lens = el.dataset.lens; const pg = pages[pages.length - 1]; renderPage(pg, false); },
    room: el => openSheet(roomSheet(el.dataset.floor, el.dataset.room)),
    dev: (el, e) => { e.stopPropagation(); openDev(el.dataset.id); },
    copy: el => { navigator.clipboard && navigator.clipboard.writeText(el.dataset.text).catch(() => {}); toast('已复制 ' + el.dataset.text, { icon: 'copy' }); },
    search: () => { closeAllSheets(); openSearch(); },
    searchClose: () => closeSearch(),
    searchFill: el => { $('#sIn').value = el.dataset.q; paintSearch(el.dataset.q); },
    searchScan: () => { closeSearch(); setTimeout(() => openScanner({ mode: 'search' }), 120); },
    settings: () => push('settings'),
    sites: () => sitesSheet(),

    scan: (el, e) => { e && e.stopPropagation(); openScanner({ table: el.dataset.table || null }); },
    scanAt: (el, e) => { e && e.stopPropagation(); const d = byId(el.dataset.id); const t = tableOf(d); openScanner({ table: t.id, from: t.slots.indexOf(d) }); },
    scanClose: () => closeScanner(),


    scanTables: () => { if (SC.mode !== 'register') return; SC.phase = SC.phase === 'tables' ? (SC.ptr < 0 ? 'done' : 'aim') : 'tables'; renderScanner(); },
    scanPickTable: el => { SC.table = D.tables.find(t => t.id === el.dataset.table); SC.ptr = nextEmpty(SC.table); SC.last = null; SC.phase = SC.ptr < 0 ? 'done' : 'aim'; if (SC.ptr >= 0) prepAim(); renderScanner(); },

    scanSkip: () => { if (SC.mode !== 'register' || SC.ptr < 0) return; const from = SC.ptr; SC.ptr = nextEmpty(SC.table, SC.ptr + 1); if (SC.ptr === from || SC.ptr < 0) { toast('这是最后一个空位了', { tone: 'info' }); SC.ptr = from; return; } SC.phase = 'aim'; prepAim(); renderScanner(); },
    scanManual: () => { SC.phase = 'manual'; renderScanner(); },
    scanCancelManual: () => { SC.phase = 'aim'; renderScanner(); },

    scanConfirm: () => { SC.phase = 'aim'; return register(SC.cand); },
    scanToProv: () => { const list=SC.table.slots.filter(actionable);closeScanner();
      if(!list.length)return toast('本表没有待配网设备');
      Object.assign(P,{floors:new Set(list.map(d=>d.floor)),codeList:new Set(list.map(d=>d.key)),building:'',codeQuery:'',incl:true,types:new Set(['X1','L4P']),hasScan:false,step:'range'});
      resetRooms();switchTab('prov'); },
    table: el => push('table', { id: el.dataset.table }),
    tfilter: el => { S.tableFilter[el.dataset.table] = el.dataset.f; refresh(); },
    exportT: (el, e) => { e && e.stopPropagation(); exportSheet(el.dataset.table); },

    newTable: () => push('newTable'),
    nt: el => { const k = el.dataset.k; NT[k] = Math.max(+el.dataset.min, Math.min(+el.dataset.max, NT[k] + +el.dataset.d)); renderPage(pages[pages.length - 1], false); },
    ntSw: el => { NT[el.dataset.k] = !NT[el.dataset.k]; renderPage(pages[pages.length - 1], false); },

    importX: () => { IMP.step = 0; IMP.roles = ['楼栋', '楼层', '房间', '床位', '编码', '型号']; push('importX'); },

    impBack: () => { IMP.step = 0; renderPage(pages[pages.length - 1], false); },

    provFloor: (el, e) => { e && e.stopPropagation(); provPreset(el.dataset.floor); },
    provRoom: el => { closeSheet(); provPreset(el.dataset.floor, el.dataset.room); },
    pFloor: el => { const f = el.dataset.floor; P.floors.has(f) ? P.floors.delete(f) : P.floors.add(f); resetRooms(); renderView('prov', false); },
    pRoom: el => { const k = el.dataset.k; P.rooms.has(k) ? P.rooms.delete(k) : P.rooms.add(k); renderView('prov', false); },
    pRoomsAll: () => { const all = slots().filter(d => P.floors.has(d.floor) && provable(d) && P.types.has(d.model)).map(d => d.floor + '|' + roomKey(d)); const full = all.every(k => P.rooms.has(k)); P.rooms = full ? new Set() : new Set(all); renderView('prov', false); },
    pType: el => { const m = el.dataset.m; if (P.types.has(m) && P.types.size === 1) return; P.types.has(m) ? P.types.delete(m) : P.types.add(m); renderView('prov', false); },
    pIncl: () => { P.incl = !P.incl; resetRooms(); renderView('prov', false); },
    pScan: () => provStartScan(),
    pBack: () => { if(P.scanning)Wanchun.cancel();P.scanning = false; P.hasScan=false;P.step = 'range'; renderView('prov', false); },
    pRun: () => confirmBatch(P.found),

    pRf: el => { P.rf = el.dataset.f; renderView('prov', false); },
    pRetry: () => { const list = P.done.filter(x => !x.ok).map(x => x.dev); return provStartScan(list,true); },
    pNew: () => { P.hasScan=false;P.step = 'range'; P.found = []; P.done = []; resetRooms(); renderView('prov', true); },
    pCopy: () => { const rows = [...P.done.map(x => [x.dev.code, x.dev.floor + ' ' + loc(x.dev), x.ok ? '成功' : '失败', x.why]), ...P.missing.map(d => [d.code, d.floor + ' ' + loc(d), '未关联', '蓝牙没扫到'])]; navigator.clipboard && navigator.clipboard.writeText(rows.map(r => r.join('\t')).join('\n')).catch(() => {}); toast(`已复制 ${rows.length} 行 · 编码 / 位置 / 状态 / 说明`, { icon: 'copy' }); },

    history: () => historySheet(),

    replace: el => { const d = byId(el.dataset.id); closeAllSheets(); setTimeout(() => openScanner({ mode: 'replace', target: d, cb: replaceConfirm }), 200); },

    inboxTab: el => { S.inbox = el.dataset.t; renderView('inbox', true); },
    networkTodo:()=>{S.inbox='network';switchTab('inbox')},

    checkFloor: el => { S.checkFloor = el.dataset.f; S.sel.clear(); renderView('inbox', false); },
    sel: (el, e) => { const id = el.dataset.id; S.sel.has(id) ? S.sel.delete(id) : S.sel.add(id); renderView('inbox', false); },
    selAll: () => { const net = slots().filter(d => stage(d) === 'net' && (S.checkFloor === '全部' || d.floor === S.checkFloor)); const all = net.every(d => S.sel.has(d.id)); net.forEach(d => all ? S.sel.delete(d.id) : S.sel.add(d.id)); renderView('inbox', false); },
    selClear: () => { S.sel.clear(); renderView('inbox', false); },

    setSw: el => { const k = el.dataset.k; S.set[k] = !S.set[k]; el.classList.toggle('on', S.set[k]); if (k === 'sound' && S.set.sound) beep(); },
    tryBeep: () => { const s = S.set.sound; S.set.sound = true; beep(); S.set.sound = s; },
    conc: el => { S.set.conc = +el.dataset.n; renderPage(pages[pages.length - 1], false); },
    theme: el => { S.theme = el.dataset.v; screen.classList.toggle('dark', S.theme === 'dark'); renderPage(pages[pages.length - 1], false); renderView(S.tab, false); },

  };
  function provPreset(floor, room) {
    if (P.running) { switchTab('prov'); toast('正在配网，等这一轮结束再选新范围', { tone: 'info', icon: 'bt' }); return; }
    closeAllSheets();
    Object.assign(P,{types:new Set(['X1','L4P']),incl:true,building:'',codeQuery:'',codeList:null});
    P.floors = new Set([floor]); P.hasScan=false;P.step = 'range'; resetRooms();
    if (room) P.rooms = new Set([floor + '|' + room]);
    switchTab('prov');
  }

  document.addEventListener('click', e => {
    const el = e.target.closest('[data-a]');
    if (!el || el.disabled) return;
    const fn = A[el.dataset.a];
    if(fn) Promise.resolve().then(()=>fn(el,e)).catch(fail);
  });
  document.addEventListener('keydown', e => {
    if (e.key === 'Enter' && e.target.id === 'manualIn') A.manualOk();
    if (e.key === 'Escape') { if (sheets.length) closeSheet(); else if (overlayKind === 'scan') closeScanner(); else if (overlayKind === 'search') closeSearch(); else if (pages.length) pop(); }

  });
  let pending,snapshot,decoding=false;
  const autoPick=()=>localStorage.getItem('multiPick')==='auto';
  const candidates=new Set(),blockedCodes=new Set();
  let firstFrame=0,seenFrames=0,emptyFrames=0;
  function resetFrames(clear=false){
    candidates.clear();firstFrame=seenFrames=emptyFrames=0;
    if(clear)blockedCodes.clear();
  }
  A.multiMode=()=>openSheet(()=>`${sheetHead('同时识别多个码','仅在本机生效')}
    <div class="list">${[['manual','手动选择','显示编码列表，选定后继续'],['auto','自动选择','相机优先取中心附近的码，相册取第一个']].map(([mode,title,sub])=>`<button class="row" data-a="pickMode" data-mode="${mode}"><span class="row-main"><b>${title}</b><small>${sub}</small></span>${autoPick()===(mode==='auto')?ic('check'):''}</button>`).join('')}</div>`);
  A.pickMode=b=>{localStorage.setItem('multiPick',b.dataset.mode);closeSheet();refresh()};
  const fail=e=>toast(e.message||String(e),{tone:'bad'});
  const clean=s=>String(s??'').replace(/[<>"'&]/g,x=>({'<':'＜','>':'＞','"':'＂',"'":'＇','&':'＆'}[x]));
  const stamp=t=>t?new Date(t).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit'}):'';
  function request(action,data={}){
    if(pending)return Promise.reject(Error('上一项操作尚未结束'));
    if(!window.Wanchun)return Promise.reject(Error('此操作需要 Android 设备'));
    return new Promise((resolve,reject)=>{
      pending={resolve,reject};
      Wanchun.post(JSON.stringify({action,...data}));
    });
  }
  function sync(raw){
    const records=raw.history||[], latest=new Map();
    records.forEach(r=>{const key=normCode(r.code); if(!latest.has(key))latest.set(key,r)});
    const old = new Map(D.id===raw.id?slots().map(d=>[d.id,d]):[]);
    const counts=new Map();
    D.tables=(raw.tables||[]).map((table,i)=>{
      const t={uid:table.id,id:String(i),name:table.name.replace(/台账/g,'表格'),sheet:table.sheetName,edited:stamp(table.importedAt),floor:'',slots:[]};
      t.slots=table.slots.map((r,j)=>{
        const id=i+'-'+j, key=normCode(r.deviceId), record=latest.get(key)?.t>=(r.since||0)?latest.get(key):null;
        const check=raw.checks?.[key], issue=raw.issues?.[key], prov=raw.results?.[key]||'待配网';
        const log=[], regAt=stamp(r.createdAt),provAt=stamp(record?.t);
        if(regAt)log.push({t:regAt,c:'reg',m:'扫码登记'});
        if(record)log.push({t:provAt,c:record.ok?'done':'bad',m:record.message});

        if(issue?.State)log.push({t:clean(issue.At),c:'warn',m:issue.State+' '+issue.Note});
        if(key)counts.set(key,(counts.get(key)||0)+1);
        return Object.assign((D.tables[i]?.uid===table.id&&old.get(id))||{},{
          id,table:t.id,row:r.row,room:clean(r.room)||'未分房间',bed:clean(r.bed),
          building:clean(r.Building),floor:clean(r.Floor||'未分楼层').trim().replace(/^(\d+)(?:楼|F)?$/i,'$1楼'),code:clean(r.deviceId),original:r.deviceId,key,
          model:(/^(X1|L4P)/.test(key)?key:r.Model||'').includes('L4P')?'L4P':'X1',supported:!!key,
          prov,issueState:issue?.State||'',issue:'',note:issue?.Note||'',
          issueNote:issue?.Note||'',why:record?.message||'',log,regAt,provAt
        });
      });
      t.floor=t.slots[0]?.floor||'未分楼层';
      return t;
    });
    slots().forEach(d=>{if(counts.get(d.key)>1)d.issue='位置冲突'});
    Object.assign(D,{id:raw.id,sites:(raw.sites||[]).filter(v=>!v.archived),name:raw.name,version:clean(raw.version),build:raw.build,history:records});
    Object.assign(S.set,raw.set);
    S.wifi=raw.wifi||'选择网络';
    P.history=records.map(r=>({d:slots().find(d=>d.key===normCode(r.code))||{id:"",room:clean(r.label||r.code),code:clean(r.code),floor:""},ok:r.ok,why:r.message,t:stamp(r.t)})).filter(h=>h.d);
    activity.length=0;
    const registered=slots().filter(d=>d.regAt).sort((a,b)=>b.regAt.localeCompare(a.regAt)).slice(0,10);
    for(const d of registered)activity.push({k:'scan',title:d.floor+' '+loc(d)+' 已登记',sub:d.code,t:d.regAt});
    for(const r of records.slice(0,10))activity.push({t:stamp(r.t),k:r.ok?'ok':'bad',title:r.code+' '+(r.ok?'配网成功':'配网未完成'),sub:r.message});
    for(const r of (raw.log||[]).slice(-6).reverse())activity.unshift({t:clean(r.slice(11,16)),k:'check',title:r.slice(17),sub:r.slice(0,10)});
  }
  window.receiveNative=message=>{
    const res=typeof message==='string'?JSON.parse(message):message;
    if(res.progress){if(P.running)showProgress(res.progress);return}
    const job=pending;pending=null;
    if(res.snapshot){
      const first=!snapshot||snapshot.id!==res.snapshot.id;
      snapshot=res.snapshot;
      sync(snapshot);
      if(first){
        P.building=P.codeQuery='';P.codeList=null;
        P.floors=new Set([floors().find(f=>slots().some(d=>d.floor===f&&provable(d)))||floors()[0]].filter(Boolean));P.rooms=null;S.homeFloor='ALL';
        S.theme=localStorage.getItem('color')||'light';screen.classList.toggle('dark',S.theme==='dark');syncBars();
        switchTab('home');
      }
    }
    if(res.error)job?job.reject(Error(res.error)):fail(Error(res.error));else job?.resolve(res);
  };
  window.backPage=()=>{
    if(sheets.length)closeSheet();
    else if(overlayKind==='scan')closeScanner();
    else if(overlayKind==='search')closeSearch();
    else if(pages.length)pop();
    else if(S.tab!=='home')switchTab('home');
    else return false;
    return true;
  };


  let cameraId=0,session=0,zoom=1,maxZoom=5,focusTimer;
  function control(action,x=0,y=0){
    if(session)window.Wanchun?.cameraControl(session,action,x,y);
  }
  function stopCamera(){
    control('stop');session=0;SC.torch=false;clearTimeout(focusTimer);resetFrames();
    document.body.classList.remove('live-camera');
  }
  function setZoom(value){
    zoom=Math.max(1,Math.min(maxZoom,value));
    const display=$('#scanner .zoom');
    if(display)display.textContent=zoom.toFixed(1)+'×';
    control('zoom',zoom);
  }
  const aimHint='轻点画面对焦 · 自动识别';
  function focusHint(message,duration=2400){
    const hint=$('#scanner .vf-hint');
    if(hint)hint.textContent=message;
    clearTimeout(focusTimer);
    focusTimer=setTimeout(()=>{if(hint)hint.textContent=aimHint;$('#scanner .focus-mark')?.remove()},duration);
  }
  function bindCamera(cam){
    if(cam.dataset.bound)return;
    cam.dataset.bound='1';
    let distance=0,base=1,ignoreUntil=0,tap=null;
    const span=e=>Math.hypot(e.touches[0].clientX-e.touches[1].clientX,e.touches[0].clientY-e.touches[1].clientY);
    cam.addEventListener('touchstart',e=>{
      tap=e.touches.length===1&&!e.target.closest('button.zoom,.cam-error')?e.touches[0]:null;
      if(e.touches.length===2){e.preventDefault();distance=span(e);base=zoom}
    },{passive:false});
    cam.addEventListener('touchmove',e=>{
      if(distance&&e.touches.length===2){e.preventDefault();setZoom(base*span(e)/distance)}
    },{passive:false});
    cam.addEventListener('touchcancel',()=>{tap=null;distance=0});
    cam.addEventListener('touchend',e=>{
      const end=e.changedTouches[0];
      if(tap&&end&&Math.hypot(tap.clientX-end.clientX,tap.clientY-end.clientY)<14){
        e.preventDefault();focusAt(end);
      }
      if(distance||tap)ignoreUntil=Date.now()+450;
      distance=0;tap=null;
    },{passive:false});
    cam.querySelector('.zoom').onclick=()=>setZoom(zoom>=Math.min(3,maxZoom)?1:Math.floor(zoom)+1);
    cam.onclick=e=>{
      if(e.target.closest('.zoom')||Date.now()<ignoreUntil||SC.phase!=='aim')return;
      focusAt(e.detail?e:null);
    };
    function focusAt(e){
      if(!session||SC.phase!=='aim'||!cam.isConnected)return;
      const box=cam.getBoundingClientRect(),x=e?(e.clientX-box.left)/box.width:.5,y=e?(e.clientY-box.top)/box.height:.5;
      cam.querySelector('.focus-mark')?.remove();
      const mark=document.createElement('i');mark.className='focus-mark';
      mark.style.left=x*100+'%';mark.style.top=y*100+'%';cam.appendChild(mark);
      focusHint('正在对焦…',6500);control('focus',x,y);
    };
  }
  function cameraError(){
    const cam=$('#scanner .cam');
    if(!SC.open||SC.phase!=='aim'||!cam)return;
    cam.onclick=null;
    cam.innerHTML='<div class="cam-error"><b>无法打开相机</b><p>请在系统设置中允许相机权限，或使用相册和手动输入。</p><button class="btn primary" data-a="retryCamera">重试</button></div>';
  }
  A.retryCamera=()=>{SC.denied=false;renderScanner()};
  function startCamera(){
    const cam=$('#scanner .cam');
    if(!cam||!SC.open||SC.denied||SC.phase!=='aim'||document.hidden)return;
    cam.style.bottom=$('#scanner .scan-sheet').offsetHeight+'px';
    bindCamera(cam);
    if(!window.Wanchun||session)return;
    session=++cameraId;maxZoom=5;
    document.body.classList.add('live-camera');
    control('open',cam.offsetHeight/innerHeight);
  }
  window.cameraEvent=async raw=>{
    const event=JSON.parse(raw);
    if(event.session!==session||!SC.open||SC.phase!=='aim')return;
    if(event.error){stopCamera();SC.denied=true;cameraError();return}
    if(event.maxZoom){maxZoom=Math.min(5,event.maxZoom);setZoom(zoom);if(SC.torch)control("torch",1)}
    if(event.noFlash)toast('相机不支持手电筒');
    if('torch' in event){SC.torch=event.torch;$('#scanner [data-a=torch]')?.classList.toggle('on',SC.torch)}
    if(event.focus){
      focusHint(event.focus==='ok'?'相机已对焦':event.focus==='retry'?'请稍微拉远，再轻点标签对焦':'镜头不支持点按对焦，请拉远后放大');
      $('#scanner .focus-mark')?.classList.toggle('locked',event.focus==='ok');
      $('#scanner .focus-mark')?.classList.toggle('missed',event.focus!=='ok');
    }
    if(!event.codes||decoding||pending||sheets.length)return;
    const codes=[...new Set(event.codes.filter(Boolean))];
    if(!codes.length){if(++emptyFrames>=2)resetFrames(true);return}
    emptyFrames=0;
    if(codes.some(c=>blockedCodes.has(c)))return;
    const now=performance.now();
    if(!seenFrames||now-firstFrame>1800){resetFrames();firstFrame=now}
    seenFrames++;codes.forEach(c=>candidates.add(c));
    if(candidates.size===1&&(seenFrames<3||now-firstFrame<530))return;
    const list=[...new Set([...codes,...candidates])];
    resetFrames(true);list.forEach(c=>blockedCodes.add(c));decoding=true;
    try{await choose(list)}catch(e){resetFrames(true);fail(e)}finally{decoding=false}



  };
  let resizeCamera;
  window.addEventListener('resize',()=>{
    clearTimeout(resizeCamera);
    resizeCamera=setTimeout(()=>{
      if(!session||!SC.open||SC.phase!=='aim')return;
      const torch=SC.torch;
      stopCamera();SC.torch=torch;startCamera();
    },180);
  });
  document.addEventListener('visibilitychange',()=>{if(document.hidden)stopCamera();else startCamera()});
  function validCode(code){if(!code||code.length>512||/[<>"'&\r\n\t,，;；]/.test(code)){toast('请核对设备编码');return false}return true}
  async function choose(list){
    if(!SC.open||!list?.length||pending)return;

    list=[...new Set(list)];
    if(list.length>1&&!autoPick()){SC.choices=list;SC.phase='multi';renderScanner();return}
    const target=SC.table,ptr=SC.ptr;const raw=list[0],{code}=await request('parse',{raw});if(target!==SC.table||ptr!==SC.ptr)return;
    if(!SC.open||!validCode(code)){resetFrames(true);return}
    SC.raw=raw;SC.aim=code;
    if(SC.mode==='replace'){const {target,cb}=SC;closeScanner();setTimeout(()=>cb(code,target),320);return}
    if(SC.mode==='search'){closeScanner();setTimeout(()=>{openSearch();$('#sIn').value=code;paintSearch(code)},320);return}
    if(!S.set.continuous){SC.cand=code;SC.phase='confirm';renderScanner();return}
    await register(code);
  }
  async function provStartScan(list=targets(),retry=false){
    const missed=retry?P.missing.filter(d=>!list.includes(d)):[];
    if(P.running||P.scanning||pending)return;
    Object.assign(P,{tg:list.map(d=>({...d,address:""})),nearby:[],previousMissing:missed,found:[],missing:[],scanning:true,hasScan:false,step:'range',label:[...P.floors].join('、')});
    renderView('prov',false);VIEWS.prov.scrollTop=0;
    try{
      const {nearby,positions}=await request('scan');
      if(!P.scanning)return;
      P.hasScan=true;P.scannedAt=Date.now();P.nearby=nearby||[];
      const matched=new Map();
      for(const v of P.nearby){const k=normCode(v.name);matched.set(k,matched.has(k)?null:v.address)}
      for(const d of P.tg){d.address=matched.get(d.key)||'';d.position=positions[d.key]}
      refreshLinks();
    }catch(e){P.hasScan=false;P.step='range';throw e}
    finally{P.scanning=false;renderView('prov',false)}
  }

  function refreshLinks(){
    P.found=P.tg.filter(d=>d.address);
    P.missing=P.previousMissing.concat(P.tg.filter(d=>!d.address));
    renderView('prov',false);
  }
  function nearbyRows(){
    const used=new Map(P.found.map(d=>[d.address,d]));
    const known=new Set(slots().map(d=>d.key));
    return `<div class="sec"><h3>附近设备 · ${P.nearby.length}</h3></div>
    ${!P.tg.length?'<p class="row-tip">当前范围没有可关联位置。可查看附近设备，改范围后重新扫描。</p>':''}
    <div class="list">${P.nearby.map((v,i)=>{
      const d=used.get(v.address),reserved=known.has(normCode(v.name));
      return `<button class="row" data-a="linkRadio" data-i="${i}" ${!d&&(!P.tg.length||reserved&&!P.tg.some(x=>x.key===normCode(v.name)))?'disabled':''}><span class="row-main"><b>${esc(v.name)}</b><small>${esc(v.address)} · ${v.rssi} dBm</small><small>${d?`${d.floor} ${loc(d)} · ${esc(d.code)}`:reserved?'表中同码，需核对范围或冲突':'未匹配'}</small></span><span class="row-end">${d?'解除':'关联'}</span></button>`;
    }).join('')||'<p class="row-tip">未发现兼容设备，请检查设备是否进入配网模式。</p>'}</div>`;
  }
  A.scanAgain=()=>provStartScan(P.tg);
  A.linkRadio=el=>{
    const v=P.nearby[+el.dataset.i],linked=P.found.find(d=>d.address===v.address);
    if(linked){linked.address='';refreshLinks();return}
    const key=normCode(v.name),reserved=slots().some(d=>d.key===key);
    const choices=P.tg.filter(d=>!d.address&&(!reserved||d.key===key));
    if(!choices.length)return toast('没有空闲位置，请先解除原关联或更改范围');
    const sh=openSheet(()=>sheetHead('关联表格位置',esc(v.name)+' · '+esc(v.address))+'<label class="search-in"><input placeholder="搜索房间或设备编码"></label><div class="list link-options"></div>',{static:true});
    const input=$('input',sh.body);
    input.oninput=()=>{
      const query=input.value.trim().toUpperCase();
      $('.link-options',sh.body).innerHTML=choices.map((d,i)=>({i,label:`${d.floor} ${loc(d)} · ${d.code} · ${tableOf(d).name}`})).filter(x=>x.label.toUpperCase().includes(query)).slice(0,100).map(x=>`<button class="row" data-a="pickRadio" data-i="${x.i}"><span class="row-main">${esc(x.label)}</span></button>`).join('')||'没有匹配的位置';
    };
    input.oninput();
    A.pickRadio=b=>{const d=choices[+b.dataset.i];d.address=v.address;closeSheet();refreshLinks()};
  };

  function showProgress(items){
    const states=new Map(items.map(i=>[i.address,i.message]));
    P.done=[];P.queue=[];P.lanes=[];
    for(const d of P.batch){
      const m=states.get(d.address);
      if(!m||m==='等待')P.queue.push(d);
      else if(/^(成功|失败)：/.test(m))P.done.push({dev:d,ok:m.startsWith('成功'),why:m.slice(3),t:now()});
      else P.lanes.push({dev:d,stage:Math.max(0,STG.findIndex(s=>m.includes(s))),dur:900,retry:m.includes('重试'),message:clean(m)});
    }
    while(P.lanes.length<S.set.conc)P.lanes.push(null);
    renderView('prov',false);runPill();
  }
  async function provStartRun(list){
    if(!list.length||P.running||pending)return;
    Object.assign(P,{paused:false,batch:list,total:list.length,step:'run',running:true,done:[],rf:'ok'});
    showProgress([]);
    try{
      const {reports}=await request('run',{codes:list.map(d=>d.key),rows:list.map(d=>[d.address,d.position]),conc:S.set.conc,retry:S.set.retry});
      P.done=(reports||[]).map(r=>({dev:list.find(d=>d.address===r.address),ok:r.ok,why:r.message,t:now()})).filter(x=>x.dev);
      P.step='result';P.rf=P.done.some(x=>!x.ok)?'bad':'ok';
    }catch(e){P.hasScan=false;P.step='range';throw e}
    finally{P.running=false;refresh()}
  }
  async function mark(list,state,note='',op='mark'){
    await request(op,{codes:list.map(d=>d.key),state,note});
    S.sel.clear();refresh();toast('已保存 '+list.length+' 台');
  }
  const quick=el=>{if(P.running||P.scanning)return;const d=byId(el.dataset.id);closeAllSheets();P.floors=new Set([d.floor]);switchTab('prov');return provStartScan([d])};
  Object.assign(A,{

    siteOther:el=>request('site',{id:el.dataset.id}).then(resetSite),
    siteNew:()=>openSheet(()=>`${sheetHead('新建机构','表格按机构独立保存')}<input id="org" class="note-in" placeholder="机构名称"><button class="btn lime block" data-a="addOrg">新建并切换</button>`),
    addOrg:async()=>{await request('site',{name:$('#org').value});resetSite()},
    pkgImport:async()=>{await request('package',{mode:'import'});resetSite()},
    pkgExport:async()=>{await request('package',{mode:'export'});toast('项目包已导出')},
    doExport:async el=>{await request('export',{mode:el.dataset.how,id:S.exportID});closeSheet();toast('已生成并校验表格')},
    ntCreate:async()=>{
      const rows=[];
      for(const r of genRooms().filter(r=>!r.skip)){
        if(NT.beds)for(const b of genBeds())rows.push([NT.floor,r.s,String(b),'','X1']);
        if(NT.l4p||!NT.beds)rows.push([NT.floor,r.s,'','',NT.l4p?'L4P':'X1']);
      }
      await request('create',{name:NT.name,rows});afterAdd();
    },
    impPick:async el=>{
      const r=await request('pick',{mode:el.dataset.mode||''});
      IMP.floor='';      IMP_ROWS=r.rows;IMP.name=r.name;IMP.sheet=r.sheet;IMP.header=r.columns.Header;
      IMP.columns=['Building','Floor','Room','Bed','Code','Model'].map(k=>r.columns[k]);
      IMP.roles=IMP.columns.map((c,i)=>c?ROLE_OPTS[i]:'不导入');IMP.step=1;renderPage(pages[pages.length-1],false);
    },
    impRole:el=>{
      const i=+el.dataset.i;
      if(!IMP.columns[i])return toast('原表没有该列',{tone:'info'});
      const pg=pages[pages.length-1],left=$('.xls-scroll',pg.el).scrollLeft;
      openSheet(()=>sheetHead('选择列对应','选择已占用的字段会交换两列')+'<div class="list">'+ROLE_OPTS.map((role,k)=>'<button class="row" data-a="selectRole" data-k="'+k+'">'+role+(role===IMP.roles[i]?ic('check'):'')+'</button>').join('')+'</div>');
      A.selectRole=b=>{
        const role=ROLE_OPTS[+b.dataset.k],other=IMP.roles.indexOf(role);
        if(role!=='不导入'&&other>=0)IMP.roles[other]=IMP.roles[i];
        IMP.roles[i]=role;closeSheet();renderPage(pg,false);$('.xls-scroll',pg.el).scrollLeft=left;
      };

    },
    impSave:async()=>{await request('import',{codes:IMP.roles,floor:IMP.floor});afterAdd()},
    torch:()=>control('torch',SC.torch?0:1),
    scanChoose:el=>choose([SC.choices[+el.dataset.index]]),
    scanGallery:async()=>choose((await request('image')).codes),
    manualOk:()=>choose([$('#manualIn').value.trim()]),
    scanReset:()=>{resetFrames(true);SC.phase='aim';prepAim();renderScanner()},
    scanMove:()=>register(SC.aim,true),
    scanUndo:async()=>{const d=SC.last;if(!d)return;await request('register',{id:d.id,mode:'undo',old:d.original});SC.ptr=SC.table.slots.indexOf(d);SC.last=null;SC.phase='aim';renderScanner()},

    reprov:quick,quickProv:quick,
    retryAll:()=>{const list=slots().filter(d=>d.prov==='失败'&&d.supported&&!d.issue);P.floors=new Set(list.map(d=>d.floor));switchTab('prov');return provStartScan(list)},
    pPause:()=>{P.paused=!P.paused;Wanchun.pause(P.paused);renderView("prov",false)},
    pStop:()=>Wanchun.cancel(),
    pCopyHist:()=>navigator.clipboard.writeText(D.history.map(r=>[stamp(r.t),r.label,r.code,r.message,r.ssid].join('\t')).join('\n')).then(()=>toast('已复制')),
    noopClear:()=>openSheet(()=>`${sheetHead('清空配网记录？','清空后无法恢复历史明细，设备最新配网状态保留。')}<button class="btn block" data-a="clearHistory">确认清空</button>`),
    clearHistory:async()=>{await request('clear');closeAllSheets();refresh()},

    issue:el=>{const d=byId(el.dataset.id);return mark([d],d.issueState===el.dataset.v?'':el.dataset.v,d.issueNote,'issue')},


    doReplace:async el=>{const d=byId(el.dataset.id);await request('replace',{old:d.original,code:el.dataset.code,note:$('#repNote')?.value||''});closeAllSheets();refresh();toast('已更换设备')},
  });
  function resetSite(){closeSearch();closeAllSheets();popAll();S.sel.clear();P.hasScan=false;P.step='range';P.found=[];P.done=[];P.rooms=null;S.checkFloor="全部";S.tableFilter={};switchTab('home');refresh()}
  function afterAdd(){P.hasScan=false;const t=D.tables[D.tables.length-1];P.floors=new Set([t.floor]);P.rooms=null;pop();setTimeout(()=>{refresh();push('table',{id:t.id})},240)}




  A.rangeFilter=()=>{
    const buildings=[...new Set(slots().map(d=>d.building).filter(Boolean))];
    const sh=openSheet(()=>`${sheetHead('配网范围','在已选楼层、房间和设备类型内筛选')}
      ${buildings.length?`<label class="search-in">楼栋<select><option value="">全部</option>${buildings.map(b=>`<option ${b===P.building?'selected':''}>${esc(b)}</option>`).join('')}</select></label>`:''}
      <div class="set-label">设备编码包含</div><label class="search-in"><input value="${esc(P.codeQuery)}" placeholder="留空不限"></label>
      <div class="set-label">指定设备清单 · 可粘贴多个编码</div>
      <textarea class="range-list" placeholder="每行一个或用逗号分隔">${esc([...(P.codeList||[])].join('\n'))}</textarea>
      <div class="btn-row"><button class="btn" data-a="resetFilter">清除</button><button class="btn primary" data-a="applyFilter">应用筛选</button></div>`);
    const apply=clear=>{
      P.building=clear?'':$('select',sh.body)?.value||'';
      P.codeQuery=clear?'':$('input',sh.body).value.trim().toUpperCase();
      const codes=$('textarea',sh.body).value.toUpperCase().split(/[\s,，;；]+/).filter(Boolean);
      P.codeList=clear||!codes.length?null:new Set(codes);
      closeSheet();resetRooms();renderView('prov',false);
    };
    A.resetFilter=()=>apply(true);A.applyFilter=()=>apply(false);
  };
  A.manage=()=>openSheet(()=>`${sheetHead('机构管理','归档后隐藏机构，数据保留，可随时恢复')}
    <div class="list">${snapshot.sites.map(v=>`<button class="row" data-a="manageSite" data-id="${esc(v.id)}"><span class="row-ic">${ic('site')}</span><span class="row-main"><b>${esc(v.name)}</b><small>${v.archived?'已归档':v.id===D.id?'当前机构':'使用中'}</small></span>${ic('right')}</button>`).join('')}</div>`);
  A.manageSite=el=>{
    const id=el.dataset.id,v=snapshot.sites.find(x=>x.id===id);
    const sh=openSheet(()=>`${sheetHead('编辑机构',v.id===D.id?'请切换到其他机构后再归档':'')}
      <label class="search-in"><input value="${esc(v.name)}"></label>
      <div class="btn-row" style="margin-top:16px">${id===D.id?'':`<button class="btn" data-a="siteChange" data-mode="${v.archived?'restore':'archive'}">${v.archived?'恢复':'归档'}</button>`}
      <button class="btn primary" data-a="siteChange" data-mode="rename">保存名称</button></div>`);
    A.siteChange=async b=>{await request('manage',{id,mode:b.dataset.mode,name:$('input',sh.body).value});closeSheet();refresh()};
  };
  A.exportHistory=async()=>{await request('exportHistory');toast('已导出配网记录')};
  const fields=['楼栋','楼层','房间号','床位号','设备编码','设备型号'],pageSize=12;


  function floorButton(label,id=''){
    return `<button class="row card" style="width:100%;margin:12px 0;text-align:left" data-a="chooseFloor" data-table="${id}"><span class="row-ic">${ic('site')}</span><span class="row-main"><b>所属楼层</b><small style="overflow-wrap:anywhere">${esc(label)}</small></span><span class="link">选择 / 新建</span></button>`;
  }
  A.chooseFloor=el=>{
    const id=el.dataset.table,t=snapshot.tables?.[id],opts=floors().filter(f=>f!=='未分楼层');
    const current=t?new Set(t.slots.map(r=>r.Floor||'')):null;
    let choice=t?(current.size===1?[...current][0]:''):IMP.floor;
    const sh=openSheet(()=>`${sheetHead('所属楼层','选定楼层后，整张表的记录都将归到该楼层。原 Excel 文件不变。')}
      <div class="chips" style="flex-wrap:wrap;margin-bottom:16px">${(t?opts:['',...opts]).map(f=>`<button class="chip ${f===choice?'on':''}" data-a="pickFloor" data-floor="${esc(f)}">${esc(f||'沿用原表楼层')}</button>`).join('')}</div>
      <label class="search-in">新建楼层<input maxlength="40" placeholder="如 6楼、B1、东区二楼"></label>
      <button class="btn primary block" style="margin-top:16px" data-a="applyFloor">${t?'确认修改整表楼层':'确认选择'}</button>`,{static:true});
    const input=$('input',sh.body);
    input.oninput=()=>{choice=null;$$('.chip',sh.body).forEach(b=>b.classList.remove('on'))};
    A.pickFloor=b=>{input.value='';choice=b.dataset.floor;$$('.chip',sh.body).forEach(x=>x.classList.toggle('on',x===b))};
    A.applyFloor=async()=>{
      let floor=input.value.trim()||choice;
      if(floor==null||(!floor&&t))return toast('请选择楼层或输入新楼层');
      if(/^\d+$/.test(input.value.trim()))floor+='楼';
      if(/[<>"'&|]/.test(floor)||['ALL','全部','未分楼层'].includes(floor))return toast('请换一个楼层名称');
      if(t){
        await request('floor',{id,old:t.id,floor});
        P.hasScan=false;P.floors=new Set([floor]);P.rooms=null;S.homeFloor='ALL';
        closeSheet();refresh();toast('已归入 '+floor);
      }else{
        IMP.floor=floor;$('.row-main small',el).textContent=floor||'沿用原表楼层';closeSheet();
      }
    };
  };
  A.rowForm=el=>{
    const id=el.dataset.table,t=snapshot.tables[id],state=el.dataset.index,direction=el.dataset.direction,adding=state==null||!!direction;
    const r=state==null?t.slots[t.slots.length-1]:t.slots[state];
    const values=[r.Building,r.Floor,state==null?'':r.room,adding?'':r.bed,adding?'':r.deviceId,r.Model];
    const sh=openSheet(()=>`${sheetHead(direction?(direction==='above'?'向上插入一行':'向下插入一行'):adding?'添加记录':`编辑第 ${r.row} 行`,esc(t.name.replace(/台账/g,'表格')))}
      ${adding?'':'<div class="btn-row" style="margin-bottom:12px"><button class="btn sm" data-a="insertRow" data-direction="above">向上插入一行</button><button class="btn sm" data-a="insertRow" data-direction="below">向下插入一行</button></div>'}
      <section class="edit-row card">${fields.map((f,i)=>`<label>${f}${i===2?' *':''}<input autocomplete="off" value="${esc(values[i])}" placeholder="${i===2?'必填':i===4?'可留空':''}"></label>`).join('')}</section>
      <p class="row-tip">优先保留原格式。增删行或原列无法保存时，将转换为标准六列，原表备份到回收站。外部文件不变。</p>
      <div class="btn-row">${adding?'':`<button class="btn danger" data-a="deleteRecord">删除此行</button>`}<button class="btn primary" data-a="saveRecord">${direction?'确认插入':adding?'确认添加':'保存修改'}</button></div>`,{static:true});
    A.insertRow=b=>{
      if($$('input',sh.body).some((input,i)=>input.value!==(values[i]||'')))return toast('请先保存当前修改');
      closeSheet();A.rowForm({dataset:{table:id,index:state,direction:b.dataset.direction}});
    };
    const commit=async(mode,rows=[])=>{
      await request(direction?'insert':'row',{mode,id,old:t.id,state,code:r.deviceId||'',rows});
      if(!sheets.includes(sh))return;
      closeAllSheets();S.sel.clear();S.tableFilter[id]='all';P.rooms=null;P.hasScan=false;P.step='range';P.done=[];P.found=[];
      S.homeFloor='ALL';refresh();
      const index=direction?+state+(direction==='below'?1:0):adding?D.tables[id].slots.length-1:Math.min(+state,D.tables[id].slots.length-1);
      const line=pages[pages.length-1]?.el.querySelector('[data-a="rowForm"][data-index="'+index+'"]')?.closest('.record-line');
      line?.scrollIntoView({block:'center'});
      if(direction)line?.animate([{background:'#38bdf866'},{background:'transparent'}],2200);
      toast(direction?'已插入一行，共 '+D.tables[id].slots.length+' 行':mode==='remove'?'已删除一行':adding?'已添加记录':'修改已保存');
    };
    A.saveRecord=()=>{
      const row=$$('input',sh.body).map(i=>i.value.trim());
      if(!row[2])return toast('请填写房间号');
      if(!adding&&r.deviceId&&r.deviceId!==row[4]){
        openSheet(()=>`${sheetHead('更改设备编码？',`此行原编码 ${esc(r.deviceId)} 将被${row[4]?'替换':'清空'}，配网记录仍归原编码。`)}<button class="btn primary block" data-a="changeRecord">确认修改</button>`);
        A.changeRecord=()=>{closeSheet();return commit('save',[row])};
        return;
      }
      return commit(adding?(direction||'add'):'save',[row]);
    };
    A.deleteRecord=()=>{
      if(t.slots.length===1)return toast('最后一个位置可清空编码，整表删除请进入批量编辑');
      openSheet(()=>`${sheetHead('删除此行？',esc([r.Floor,r.room,r.bed,r.deviceId].filter(Boolean).join(' · '))+'，删除后无法撤销。')}
        <div class="btn-row"><button class="btn" data-a="cancelEdit">取消</button><button class="btn danger" data-a="removeRecord">确认删除</button></div>`);
      A.removeRecord=()=>{closeSheet();return commit('remove')};
    };
  };

  A.editTable=el=>{
    const id=el.dataset.table,t=snapshot.tables[id];
    let saved;
    try{saved=JSON.parse(localStorage.getItem('draft:'+t.id))}catch{}
    if(saved&&saved.base===JSON.stringify(t.slots)){
      A.restoreDraft=()=>{closeSheet();push('editor',{...saved.draft,id})};
      A.ignoreDraft=()=>{closeSheet();localStorage.removeItem('draft:'+t.id);A.editTable(el)};
      return openSheet(()=>sheetHead('有未保存的修改',esc(t.name))+'<div class="btn-row"><button class="btn" data-a="ignoreDraft">舍弃草稿</button><button class="btn primary" data-a="restoreDraft">继续编辑</button></div>');
    }
    push('editor',{id,old:t.id,name:t.name.replace(/\.xlsx$/i,''),offset:0,
      rows:t.slots.map(r=>[r.Building,r.Floor,r.room,r.bed,r.deviceId,r.Model].map(x=>x||''))});
  };
  function saveDraft(draft){
    try{localStorage.setItem('draft:'+draft.old,JSON.stringify({base:JSON.stringify(snapshot.tables[draft.id].slots),draft}))}
    catch{toast('草稿空间不足，请及时保存')}
  }
  PAGES.editor={
    render:({name,rows,offset})=>`${navbar('编辑表格','<button class="btn sm danger" data-a="deleteTable">删表</button>')}
      <label class="search-in">表名<input data-name value="${esc(name)}" maxlength="80"></label>
      <div class="set-label">共 ${rows.length} 个位置 · 房间号必填</div>
      ${rows.slice(offset,offset+pageSize).map((r,k)=>`<section class="edit-row card">
        <div class="section-title"><b>位置 ${offset+k+1}</b><button class="btn sm danger" data-a="removeRow" data-index="${offset+k}">移除</button></div>
        ${fields.map((f,i)=>`<label>${f}<input data-index="${offset+k}" data-field="${i}" value="${esc(r[i])}" autocomplete="off"></label>`).join('')}
      </section>`).join('')}
      ${rows.length>pageSize?`<div class="btn-row"><button class="btn" data-a="editPage" data-step="-1" ${offset?'':'disabled'}>上一页</button><button class="btn" data-a="editPage" data-step="1" ${offset+pageSize>=rows.length?'disabled':''}>下一页</button></div>`:''}
      <div class="dock"><button class="btn line" data-a="addRow">添加位置</button><button class="btn primary" data-a="saveRows">保存修改</button></div>`,
    mount:(el,draft)=>el.oninput=({target:t})=>{
      if(t.hasAttribute('data-name'))draft.name=t.value;
      if(t.hasAttribute('data-field'))draft.rows[t.dataset.index][t.dataset.field]=t.value;
      saveDraft(draft);
    }
  };
  function editPage(offset,scroll=0){
    const pg=pages[pages.length-1];pg.params.offset=offset;saveDraft(pg.params);
    renderPage(pg,false);pg.el.scrollTop=scroll;
  }
  A.editPage=el=>editPage(pages[pages.length-1].params.offset+Number(el.dataset.step)*pageSize);
  A.addRow=()=>{
    const {rows}=pages[pages.length-1].params,r=rows[rows.length-1]||[];
    rows.push([r[0]||'',r[1]||'','','','',r[5]||'X1']);
    editPage(Math.floor((rows.length-1)/pageSize)*pageSize,1e7);
    pages[pages.length-1].el.querySelector('.edit-row:last-of-type input[data-field="2"]')?.focus();
  };
  A.removeRow=el=>{
    const pg=pages[pages.length-1],{rows,offset}=pg.params;
    if(rows.length===1)return toast('至少保留一个位置');
    rows.splice(+el.dataset.index,1);editPage(offset>=rows.length?offset-pageSize:offset,pg.el.scrollTop);
  };
  function confirmEdit(del){
    const {id,old,rows,name}=pages[pages.length-1].params,t=snapshot.tables[id];
    const missing=rows.findIndex(r=>!r[2].trim());
    if(!del&&missing>=0){editPage(Math.floor(missing/pageSize)*pageSize);return toast(`请填写位置 ${missing+1} 的房间号`)}
    const codes=new Set(rows.map(r=>r[4].trim().toUpperCase()));
    const lost=t.slots.filter(r=>r.deviceId&&!codes.has(r.deviceId.trim().toUpperCase())).length;
    openSheet(()=>`${sheetHead(del?'删除整张表格？':'保存表格修改？',del?`${esc(t.name)} 的 ${t.slots.length} 个位置将从本机移除，无法撤销。`:
      `${lost?`将移除 ${lost} 个原登记编码。`:''}优先保留原格式。增删行或原列无法保存时，将转换为标准六列，原表备份到回收站。外部文件不变。`)}
      <div class="btn-row"><button class="btn" data-a="cancelEdit">取消</button><button class="btn ${del?'danger':'primary'}" data-a="commitEdit">${del?'确认删除':'确认保存'}</button></div>`);
    A.cancelEdit=()=>closeSheet();
    A.commitEdit=async()=>{
      closeSheet();
      await request(del?'delete':'edit',{id,old,name,rows:del?[]:rows});localStorage.removeItem("draft:"+old);
      popAll();S.tableFilter={};S.sel.clear();S.homeFloor='ALL';
      Object.assign(P,{rooms:null,hasScan:false,step:'range',found:[],done:[],floors:new Set([D.tables[id]?.floor||floors()[0]].filter(Boolean))});
      switchTab('sheets');refresh();if(!del)push('table',{id});toast(del?'已删除表格':'修改已保存');
    };
  }

  const picked=new Set();
  const selectCard=id=>{
    const key=D.tables[id].uid;
    if(picked.has(key))picked.delete(key);else picked.add(key);
    renderView('sheets',false);
  };
  let hold,blockUntil=0;
  document.addEventListener('pointerdown',e=>{
    const card=e.target.closest('.tcard');
    if(!card||e.target.closest('button')||!e.isPrimary)return;
    hold={x:e.clientX,y:e.clientY,t:setTimeout(()=>{
      blockUntil=Date.now()+600;
      selectCard(card.dataset.table);
    },420)};
  });
  function stopHold(){clearTimeout(hold?.t);hold=null}
  document.addEventListener('pointermove',e=>{if(hold&&Math.hypot(e.clientX-hold.x,e.clientY-hold.y)>9)stopHold()});
  for(const k of ['pointerup','pointercancel'])document.addEventListener(k,stopHold);
  document.addEventListener('contextmenu',e=>{if(e.target.closest('.tcard'))e.preventDefault()});
  document.addEventListener('click',e=>{
    if(Date.now()<blockUntil&&e.target.closest('.tcard')){e.preventDefault();e.stopImmediatePropagation();blockUntil=0}
  },true);
  const listAction=(action,title,id='',danger=false)=>`<button class="row ${danger?'danger':''}" data-a="${action}" data-table="${id}">${title}${ic('right')}</button>`;
  function manageTables(mode,items){
    const title={trash:'移入回收站',floor:'指定楼层',rename:'重命名',purge:'永久删除',restore:'恢复表格'}[mode];
    const notes={trash:'可在本机构的回收站恢复，外部文件不变。',floor:'所选表格内所有位置将归入同一楼层。',purge:'将删除本机副本，无法撤销。',restore:'作为独立表格恢复，重复设备码将标记冲突。',rename:'仅修改应用中的表名。'};
    const sh=openSheet(()=>`${sheetHead(title,notes[mode])}
      <div class="manage-summary">${items.map(t=>`<p>${esc(t.name)} · 已入库 ${t.count??t.slots.filter(d=>d.code).length} / ${t.total??t.slots.length}</p>`).join('')}</div>
      ${mode==='floor'||mode==='rename'?`<label class="search-in"><input maxlength="${mode==='floor'?40:80}" placeholder="${mode==='floor'?'输入新楼层或选择已有楼层':'表格名称'}"></label>`:''}
      ${mode==='floor'?`<div class="pick-tools">${floors().map(f=>`<button class="btn sm" data-a="useFloor" data-floor="${esc(f)}">${esc(f)}</button>`).join('')}</div>`:''}
      <button class="btn block ${['trash','purge'].includes(mode)?'danger':'primary'}" data-a="applyTables">确认${title}</button>`,{static:true});
    const input=$('input',sh.body);
    if(mode==='rename')input.value=items[0].name.replace(/\.xlsx$/i,'');
    A.useFloor=el=>input.value=el.dataset.floor;
    A.applyTables=async()=>{
      await request('tables',{mode,codes:items.map(t=>t.uid),name:input?.value,floor:input?.value});
      if(mode==="purge")items.forEach(t=>localStorage.removeItem("draft:"+t.uid));
      picked.clear();closeAllSheets();popAll();S.tableFilter={};S.sel.clear();S.homeFloor='ALL';
      Object.assign(P,{rooms:null,hasScan:false,step:'range',found:[],done:[],floors:new Set(floors().slice(0,1)),building:'',codeQuery:'',codeList:null});
      switchTab('sheets');refresh();toast('已'+title);
    };
  }
  A.tableMenu=el=>{
    const id=el.dataset.table;
    openSheet(()=>`${sheetHead(esc(D.tables[id].name),'长按表格可多选')}<div class="list">${[['rename','重命名'],['floor','指定楼层'],['edit','批量编辑'],['export','导出表格'],['select','多选'],['trash','删除表格']].map(([m,n])=>listAction('manage_'+m,n,id,m==='trash')).join('')}</div>`);
  };
  for(const m of ['rename','floor','edit','export','select','trash']){
    A['manage_'+m]=el=>{
      const id=el.dataset.table;
      if(m!=='select')closeSheet();
      if(m==='edit')return A.editTable(el);
      if(m==='export')return exportSheet(id);
      if(m==='select'){if(el.tagName==='BUTTON')closeSheet();return selectCard(id)}
      manageTables(m,id!==undefined?[D.tables[id]]:D.tables.filter(t=>picked.has(t.uid)));
    };
  }
  A.unpick=()=>{picked.clear();renderView('sheets',false)};
  A.bin=()=>openSheet(()=>`${sheetHead('回收站','包含删除的表格和格式转换前的副本')}<div class="manage-summary">${(snapshot.trash||[]).map((t,i)=>`<p>${esc(t.name)} · ${esc(t.reason||"历史副本")} ${stamp(t.time)} · 已入库 ${t.count} / ${t.total}</p><div class="btn-row"><button class="btn sm" data-a="restore" data-i="${i}">恢复</button><button class="btn sm danger" data-a="purge" data-i="${i}">永久删除</button></div>`).join('')||'暂无表格'}</div>`);
  for(const m of ['restore','purge'])A[m]=el=>manageTables(m,[snapshot.trash[el.dataset.i]]);
  A.deleteTable=()=>manageTables('trash',[D.tables[pages[pages.length-1].params.id]]);

  A.saveRows=()=>confirmEdit(false);

  const savedNetworks=()=>[...new Set([snapshot.wifi,...(snapshot.networks||[])].filter(Boolean))];
  function wifiSheet(){
    const sh=openSheet(()=>`${sheetHead('Wi-Fi 设置','仅用于设备配网 · 请选择 2.4 GHz 网络')}
      <div class="btn-row"><button class="btn" data-a="readWifi" data-mode="current">${ic('wifi')}读取当前</button><button class="btn" data-a="readWifi" data-mode="nearby">附近网络</button></div>
      <div class="set-label">网络名称</div><label class="search-in"><input id="ssid" placeholder="输入 Wi-Fi 名称" autocomplete="off"></label>
      <div class="set-label">密码</div><label class="search-in"><input type="password" id="secret" autocomplete="off"><button data-a="revealWifi">显示</button></label>
      <label style="display:block;margin:14px 0;font-size:14px"><input type="checkbox" id="openNet"> 开放网络，无需密码</label>
      <button class="btn primary block" data-a="wifiSave">保存并使用</button>
      <button class="btn block" style="margin-top:10px" data-a="wifiQR">${ic('image')}从相册导入 Wi-Fi 分享码</button>
      <div class="set-label">系统不会提供密码，可选择分享二维码截图</div>
      <div id="known"></div>`,{static:true});
    const find=s=>sh.body.querySelector(s),ssid=find('#ssid'),pw=find('#secret'),free=find('#openNet');
    function select(name){
      ssid.value=name;pw.value='';free.checked=false;pw.disabled=false;
      pw.placeholder=savedNetworks().includes(name)?'已保存，留空直接使用':'输入密码或导入分享码';
    }
    function known(){
      find('#known').innerHTML=savedNetworks().length?`<div class="set-label">本机已保存</div><div class="list">${savedNetworks().map(n=>`<div class="row"><button class="row-main" data-a="wifiPick" data-n="${esc(n)}">${esc(n)}</button><button data-a="forgetWifi" data-n="${esc(n)}">移除</button></div>`).join('')}</div>`:'';
    }
    select(snapshot.wifi||'');known();
    ssid.oninput=()=>{const p=ssid.selectionStart;select(ssid.value);ssid.setSelectionRange(p,p)};
    free.onchange=()=>{pw.disabled=free.checked;if(free.checked)pw.value=''};
    A.revealWifi=el=>{pw.type=pw.type==='password'?'text':'password';el.textContent=pw.type==='password'?'显示':'隐藏'};
    A.wifiPick=el=>select(el.dataset.n);
    A.forgetWifi=el=>{
      const name=el.dataset.n;
      openSheet(()=>`${sheetHead('移除已保存网络？',esc(name))}<button class="btn block" data-a="removeWifi">确认移除</button>`);
      A.removeWifi=async()=>{await request('wifi',{mode:'forget',name});closeSheet();known();if(ssid.value===name)select('');refresh()};
    };
    A.readWifi=async el=>{
      const mode=el.dataset.mode,{names}=await request('wifi',{mode});
      if(!names?.length)return toast('未读取到网络，请检查 Wi-Fi 和定位开关');
      if(mode==='current'){select(names[0]);return toast(savedNetworks().includes(names[0])?'已匹配本机保存的网络':'已读取名称，可导入分享码')}
      openSheet(()=>`${sheetHead('附近网络','2.4 GHz')}<div class="list">${names.map(n=>`<button class="row" data-a="nearPick" data-n="${esc(n)}">${esc(n)}</button>`).join('')}</div>`);
      A.nearPick=el=>{select(el.dataset.n);closeSheet()};
    };
    A.wifiQR=async()=>{
      const code=(await request('image')).codes?.find(x=>/^WIFI:/i.test(x));
      const data=Object.fromEntries(Array.from((code||'').slice(5).matchAll(/(?:^|;)([A-Z]+):((?:\\.|[^;\\])*)/g),m=>[m[1],m[2].replace(/\\(.)/g,'$1')]));
      if(!data.S||(!data.P&&data.T!=='nopass')||/EAP/i.test(data.T))return toast('请选择个人 Wi-Fi 分享二维码截图');
      select(data.S);pw.value=data.P||'';free.checked=!data.P;pw.disabled=free.checked;toast('已填入网络信息，请确认');
    };
    A.wifiSave=async()=>{
      const name=ssid.value,code=pw.value;
      if(!name.trim()||new TextEncoder().encode(name).length>32)return toast('请填写有效网络名称，最多 32 字节');
      const mode=free.checked?'open':code?'save':'reuse';
      if(mode==='reuse'&&!savedNetworks().includes(name))return toast('请输入密码或导入分享码');
      await request('wifi',{mode,name,code});pw.value='';closeSheet();refresh();toast('已保存网络');
    };
  }
  A.wifi=wifiSheet;
  function confirmBatch(list){
    if(Date.now()-P.scannedAt>85000)return provStartScan(list,true);
    if(!snapshot.wifi)return wifiSheet();
    openSheet(()=>`${sheetHead('确认配网',`${list.length} 台设备将接入 ${esc(snapshot.wifi)}`)}<div class="manage-summary">${list.map(d=>`<p>${d.floor} ${loc(d)} · ${esc(d.code)}<br>→ ${esc(P.nearby.find(v=>v.address===d.address)?.name||"")} · ${esc(d.address)}</p>`).join("")}</div><button class="btn primary block" data-a="startBatch">开始配网</button>`);
    A.startBatch=()=>{closeSheet();return provStartRun(list)};
  }
  A.update=async el=>{
    const {update}=await request('update',{mode:el.dataset.mode||''});
    if(update.status==='available'){
      openSheet(()=>`${sheetHead('发现新版本 '+esc(update.version),'万椿设备调试助手')}<p>${esc(update.notes)}</p><button class="btn primary block" data-a="update" data-mode="install">下载更新</button>`);
    }else toast(update.message||'已完成检查',{tone:'info'});
  };
  let searchTimer;
  function searchOthers(q,r){
    clearTimeout(searchTimer);
    if(!window.Wanchun||D.sites.length<2||q.length<2)return;
    searchTimer=setTimeout(async()=>{
      if(pending||$('#sIn')?.value.trim()!==q)return;
      try{
        const {hits}=await request('search',{code:q});
        if($('#sIn')?.value.trim()!==q||!hits.length)return;
        r.insertAdjacentHTML('beforeend',`<div class="set-label">其他机构</div><div class="list">${hits.map(h=>`<button class="row" data-a="siteOther" data-id="${h.id}"><span class="row-ic">${ic('site')}</span><span class="row-main"><b>${esc(h.name)} · ${esc(h.room)}</b><small>${esc(h.code)}</small></span>${ic('right')}</button>`).join('')}</div>`);
      }catch(e){fail(e)}
    },350);
  }


  function syncBars(){window.Wanchun?.bars?.(S.theme==='dark',!!SC.open)}
  A.inspectData=()=>{
    const all=slots(),conflict=all.filter(d=>d.issue),c=counts(all),pending=all.filter(actionable);
    const env=window.Wanchun?.diagnose?.()||'浏览器预览';
    openSheet(()=>sheetHead('数据检查',`空位 ${c.empty} · 可配网 ${pending.length} · 冲突位置 ${conflict.length}`)+
      '<p class="row-tip">'+esc(env)+'</p><div class="list">'+conflict.map(d=>`<button class="row" data-a="fixEntry" data-id="${d.id}"><span class="row-main">${esc(tableOf(d).name)} · ${d.floor} · ${loc(d)}<small>${d.code} · 编辑此位置</small></span></button>`).join('')+'</div>'+
      (pending.length?'<button class="btn block" data-a="resumePending">查看未配网设备</button>':'')+
      '<button class="btn block" data-a="bin">备份与回收站</button>');
  };
  A.resumePending=()=>{closeAllSheets();popAll();S.inbox='network';switchTab('inbox')};
  A.fixEntry=el=>{const d=byId(el.dataset.id);closeAllSheets();popAll();switchTab('sheets');push('table',{id:d.table});A.rowForm({dataset:{table:d.table,index:String(tableOf(d).slots.indexOf(d))}})};

  const theme=A.theme;A.theme=el=>{theme(el);localStorage.setItem('color',S.theme);syncBars()};
  for(const k of ['setSw','conc']){
    const fn=A[k];A[k]=async el=>{
      fn(el);
      const {conc,retry}=S.set;
      await request('settings',S.set);
      if(k==='conc'||el.dataset.k==='retry')await request('preferences',{conc,retry});
      refresh();
    };
  }
  if(!window.Wanchun)window.receiveNative({snapshot:{name:'本地工作台',tables:[],version:'开发预览',build:0}});

})();
