/* LanDrop web client — no build step, no dependencies. */
(() => {
  'use strict';

  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));

  const LS = {
    theme: 'landrop.theme',
    view: 'landrop.view',
    sort: 'landrop.sort',
    dir: 'landrop.dir',
  };

  const TYPE_LABEL = {
    folder: '文件夹', image: '图片', video: '视频', audio: '音频', archive: '压缩文件',
    pdf: 'PDF 文档', doc: 'Word 文档', sheet: 'Excel 工作表', slide: '演示文稿',
    text: '文本文档', code: '源代码', apk: '安卓应用', book: '电子书', font: '字体',
    other: '文件',
  };

  const ICON_BY_KIND = {
    folder: 'folder', image: 'image', video: 'movie', audio: 'music_note',
    archive: 'folder_zip', pdf: 'picture_as_pdf', doc: 'description',
    sheet: 'table_chart', slide: 'slideshow', text: 'text_snippet', code: 'code',
    apk: 'android', book: 'description', font: 'text_snippet', other: 'insert_drive_file',
  };

  const state = {
    cfg: null,
    path: '/',
    parent: null,
    entries: [],
    writable: false,
    readOnly: false,
    selected: new Set(),
    query: '',
    searchResults: null,
    searching: false,
    sortKey: localStorage.getItem(LS.sort) || 'name',
    sortDir: localStorage.getItem(LS.dir) || 'asc',
    view: localStorage.getItem(LS.view) || 'details',
    theme: localStorage.getItem(LS.theme) || 'auto',
    clipboard: null,
    hist: ['/'],
    hi: 0,
    selectMode: false,
    uploads: [],
    uploading: false,
    preview: null,
    authed: false,
  };

  /* ------------------------------------------------------------------ utils */

  function esc(value) {
    return String(value).replace(/[&<>"']/g, (c) => (
      { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]
    ));
  }

  function icon(name, cls = '') {
    const data = (window.ICONS || {})[name] || (window.ICONS || {}).insert_drive_file || { viewBox: '0 0 24 24', paths: [] };
    const paths = (data.paths || []).map((d) => `<path d="${d}"/>`).join('');
    return `<svg class="ico ${cls}" viewBox="${data.viewBox}" aria-hidden="true">${paths}</svg>`;
  }

  function hydrateIcons(root = document) {
    $$('[data-icon]', root).forEach((el) => {
      if (el.dataset.hydrated === '1') return;
      el.innerHTML = icon(el.dataset.icon);
      el.dataset.hydrated = '1';
    });
  }

  function fmtBytes(bytes) {
    if (bytes === 0) return '0 B';
    if (!bytes || bytes < 0) return '—';
    if (bytes < 1024) return `${bytes} B`;
    const units = ['KB', 'MB', 'GB', 'TB'];
    let value = bytes / 1024;
    let i = 0;
    while (value >= 1024 && i < units.length - 1) { value /= 1024; i++; }
    return `${value >= 100 ? value.toFixed(0) : value.toFixed(1)} ${units[i]}`;
  }

  function pad(n) { return String(n).padStart(2, '0'); }

  function fmtDate(ms) {
    if (!ms) return '—';
    const d = new Date(ms);
    return `${d.getFullYear()}/${pad(d.getMonth() + 1)}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }

  function fmtRelDate(ms) {
    if (!ms) return '—';
    const d = new Date(ms);
    const now = new Date();
    const sameDay = d.toDateString() === now.toDateString();
    if (sameDay) return `今天 ${pad(d.getHours())}:${pad(d.getMinutes())}`;
    const yesterday = new Date(now.getTime() - 86400000);
    if (d.toDateString() === yesterday.toDateString()) return `昨天 ${pad(d.getHours())}:${pad(d.getMinutes())}`;
    if (d.getFullYear() === now.getFullYear()) return `${d.getMonth() + 1}月${d.getDate()}日`;
    return `${d.getFullYear()}/${d.getMonth() + 1}/${d.getDate()}`;
  }

  function typeLabel(entry) {
    if (entry.dir) return '文件夹';
    const base = TYPE_LABEL[entry.kind] || '文件';
    const ext = entry.name.includes('.') ? entry.name.split('.').pop().toUpperCase() : '';
    return ext && ext.length <= 5 ? `${ext} ${base}` : base;
  }

  function kindClass(kind) { return `k-${kind || 'other'}`; }

  function parentOf(path) {
    if (!path || path === '/') return '/';
    const idx = path.lastIndexOf('/');
    return idx <= 0 ? '/' : path.slice(0, idx);
  }

  function joinPath(path, name) {
    return (path === '/' ? '/' : path + '/') + name;
  }

  function splitPath(path) {
    return path.split('/').filter(Boolean);
  }

  function toast(message, type = '') {
    const el = document.createElement('div');
    el.className = `toast ${type}`.trim();
    el.textContent = message;
    $('#toasts').appendChild(el);
    setTimeout(() => {
      el.style.transition = 'opacity .2s, transform .2s';
      el.style.opacity = '0';
      el.style.transform = 'translateY(6px)';
      setTimeout(() => el.remove(), 220);
    }, 2400);
  }

  /* -------------------------------------------------------------------- API */

  class ApiError extends Error {
    constructor(message, status) { super(message); this.status = status; }
  }

  async function api(path, options = {}) {
    let response;
    try {
      response = await fetch(path, { credentials: 'same-origin', ...options });
    } catch (e) {
      throw new ApiError('网络连接中断，请检查手机服务', 0);
    }
    let data = null;
    const type = response.headers.get('content-type') || '';
    if (type.includes('application/json')) {
      try { data = await response.json(); } catch (_) { data = null; }
    }
    if (!response.ok) {
      if (response.status === 401) showLogin();
      throw new ApiError((data && data.error) || `请求失败 (${response.status})`, response.status);
    }
    return data;
  }

  function postJSON(path, body) {
    return api(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
  }

  /* ------------------------------------------------------------ theme/config */

  function mediaDark() {
    try { return window.matchMedia('(prefers-color-scheme: dark)').matches; } catch (_) { return false; }
  }

  function resolveTheme() {
    if (state.theme === 'light') return 'light';
    if (state.theme === 'dark') return 'dark';
    if (window.matchMedia) return mediaDark() ? 'dark' : 'light';
    return state.cfg && state.cfg.dark ? 'dark' : 'light';
  }

  function applyTheme() {
    const theme = resolveTheme();
    document.documentElement.dataset.theme = theme;
    const name = theme === 'dark' ? 'light_mode' : 'dark_mode';
    const label = theme === 'dark' ? '切换到浅色' : '切换到深色';
    ['#dTheme', '#mTheme'].forEach((sel) => {
      const el = $(sel);
      if (!el) return;
      const holder = el.querySelector('[data-icon]') || el;
      if (el.id === 'mTheme') {
        el.innerHTML = icon(name) + '<span>切换到' + (theme === 'dark' ? '浅色' : '深色') + '主题</span>';
      } else {
        holder.innerHTML = icon(name);
        holder.dataset.hydrated = '1';
      }
      el.title = label;
    });
    setMetaTheme();
  }

  function setMetaTheme() {
    const meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) return;
    meta.content = state.cfg ? state.cfg.accent : getComputedStyle(document.documentElement).getPropertyValue('--accent').trim() || '#00696D';
  }

  function applyAccent(hex) {
    if (!hex || !/^#[0-9a-f]{6}$/i.test(hex)) return;
    const r = parseInt(hex.slice(1, 3), 16);
    const g = parseInt(hex.slice(3, 5), 16);
    const b = parseInt(hex.slice(5, 7), 16);
    document.documentElement.style.setProperty('--accent', hex);
    document.documentElement.style.setProperty('--accent-rgb', `${r}, ${g}, ${b}`);
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = hex;
  }

  function applyConfig(cfg) {
    state.cfg = cfg;
    state.readOnly = !!cfg.readOnly;
    state.authed = !cfg.authRequired || !!cfg.authed;
    applyAccent(cfg.accent);
    if (state.theme === 'auto') applyTheme();
    const rootName = cfg.rootName || '内部存储';
    const device = $('#mDevice');
    if (device) device.textContent = `${cfg.deviceName || 'Android'} · ${rootName}`;
    const drawerUrl = $('#mDrawerUrl');
    if (drawerUrl) drawerUrl.textContent = cfg.publicUrl || '';
    const mRoot = $('#mRootName');
    if (mRoot) mRoot.textContent = rootName;
    $$('.d-server-url').forEach((el) => { el.textContent = cfg.publicUrl || ''; });
    updateSpace(cfg);
    renderQuickLinks(cfg);
  }

  function updateSpace(cfg) {
    const total = cfg.space ? cfg.space.total : 0;
    const free = cfg.space ? cfg.space.free : 0;
    const used = Math.max(0, total - free);
    const pct = total > 0 ? Math.min(100, Math.round((used / total) * 100)) : 0;
    ['#dSpaceBar', '#mSpaceBar'].forEach((sel) => { const el = $(sel); if (el) el.style.width = `${pct}%`; });
    const text = `${fmtBytes(free)} 可用`;
    ['#dSpaceText', '#mSpaceText'].forEach((sel) => { const el = $(sel); if (el) el.textContent = pct ? `${pct}%` : '—'; });
    ['#dSpaceFoot', '#mSpaceFoot'].forEach((sel) => {
      const el = $(sel);
      if (el) el.textContent = total ? `${fmtBytes(used)} / ${fmtBytes(total)} · ${text}` : '—';
    });
    const drive = $('#dDriveFree');
    if (drive) drive.textContent = total ? `${fmtBytes(free)} 可用` : '';
    const server = $('#dServer');
    if (server) server.textContent = `${cfg.publicUrl || ''}${cfg.readOnly ? '' : ''}`;
    const ro = $('#dReadOnly');
    if (ro) ro.classList.toggle('hidden', !cfg.readOnly);
  }

  function renderQuickLinks(cfg) {
    const links = cfg.quickLinks || [];
    const iconBy = {
      download: 'download', documents: 'description', pictures: 'image',
      music: 'music_note', movies: 'movie', dcim: 'photo_library',
    };
    $('#dQuick').innerHTML = links.map((link) => `
      <button class="nav-item" data-path="${esc(link.path)}">
        <span class="nav-ico">${icon(iconBy[link.icon] || 'folder')}</span>
        <span class="nav-label">${esc(link.label)}</span>
      </button>`).join('');
    $('#mQuick').innerHTML = links.map((link) => `
      <button class="drawer-item" data-path="${esc(link.path)}">
        ${icon(iconBy[link.icon] || 'folder')}<span>${esc(link.label)}</span>
      </button>`).join('');
    hydrateIcons($('#dQuick'));
    hydrateIcons($('#mQuick'));
  }

  /* ------------------------------------------------------------------ login */

  function showLogin(message = '') {
    state.authed = false;
    $('#boot').classList.add('done');
    $('#login').classList.remove('hidden');
    $('#desktop').classList.add('hidden');
    $('#mobile').classList.add('hidden');
    const error = $('#loginError');
    if (message) { error.textContent = message; error.classList.remove('hidden'); } else { error.classList.add('hidden'); }
    setTimeout(() => $('#loginPassword').focus(), 250);
  }

  function hideLogin() {
    $('#login').classList.add('hidden');
    document.body.classList.remove('mobile-mode', 'desktop-mode');
    const wide = window.matchMedia('(min-width: 900px)').matches;
    document.body.classList.add(wide ? 'desktop-mode' : 'mobile-mode');
    $('#desktop').classList.toggle('hidden', !wide);
    $('#mobile').classList.toggle('hidden', wide);
  }

  async function handleLogin(event) {
    event.preventDefault();
    const password = $('#loginPassword').value;
    const button = $('#loginButton');
    button.disabled = true;
    button.textContent = '正在验证…';
    try {
      await postJSON('/api/login', { password });
      const cfg = await api('/api/config');
      applyConfig(cfg);
      hideLogin();
      await loadPath(currentHashPath() || '/', { replace: true, quiet: true });
      toast('欢迎回来', 'success');
    } catch (e) {
      const error = $('#loginError');
      error.textContent = e.status === 429 ? '尝试次数过多，请稍后再试' : '密码不正确，请重试';
      error.classList.remove('hidden');
      $('#loginPassword').select();
    } finally {
      button.disabled = false;
      button.textContent = '进入文件站';
    }
  }

  /* ------------------------------------------------------------------ routing */

  function currentHashPath() {
    const raw = location.hash.replace(/^#/, '');
    if (!raw) return '/';
    try {
      const decoded = decodeURI(raw);
      return decoded.startsWith('/') ? decoded : '/' + decoded;
    } catch (_) { return '/'; }
  }

  function setHash(path) {
    const hash = '#' + encodeURI(path);
    if (location.hash !== hash) history.pushState({ path }, '', hash);
  }

  function navigate(path, opts = {}) {
    return loadPath(path, opts);
  }

  async function loadPath(path, opts = {}) {
    const normalized = path && path.startsWith('/') ? path : '/' + (path || '');
    if (!state.cfg || (state.cfg.authRequired && !state.cfg.authed)) return;
    try {
      const data = await api(`/api/list?path=${encodeURIComponent(normalized)}`);
      state.path = data.path || '/';
      state.parent = data.parent;
      state.entries = data.entries || [];
      state.writable = !!data.writable;
      state.readOnly = !!data.readOnly;
      state.selected.clear();
      state.selectMode = false;
      state.query = '';
      state.searchResults = null;
      state.searching = false;
      clearSearchInputs();
      if (opts.replace) {
        state.hist[state.hi] = state.path;
        history.replaceState({ path: state.path }, '', '#' + encodeURI(state.path));
      } else if (!opts.quiet) {
        state.hist = state.hist.slice(0, state.hi + 1);
        state.hist.push(state.path);
        state.hi = state.hist.length - 1;
        setHash(state.path);
      }
      render();
      updateNavButtons();
      if (!opts.quiet) $('#mBody') && $('#mBody').scrollTo && $('#mBody').scrollTo(0, 0);
      const body = $('.m-body');
      if (body) body.scrollTop = 0;
      const list = $('#dList');
      if (list) list.scrollTop = 0;
    } catch (e) {
      if (e.status === 401) return;
      toast(e.message || '无法打开文件夹', 'error');
      if (normalized !== '/') loadPath('/', { replace: true, quiet: true });
    }
  }

  function updateNavButtons() {
    const back = $('#dBack');
    const forward = $('#dForward');
    if (back) back.disabled = state.hi <= 0;
    if (forward) forward.disabled = state.hi >= state.hist.length - 1;
  }

  function goBack() {
    if (state.hi <= 0) return;
    state.hi--;
    const path = state.hist[state.hi];
    history.replaceState({ path }, '', '#' + encodeURI(path));
    loadPath(path, { quiet: true });
  }

  function goForward() {
    if (state.hi >= state.hist.length - 1) return;
    state.hi++;
    const path = state.hist[state.hi];
    history.replaceState({ path }, '', '#' + encodeURI(path));
    loadPath(path, { quiet: true });
  }

  function goUp() {
    if (state.path === '/') return;
    navigate(state.parent || parentOf(state.path));
  }

  /* ----------------------------------------------------------------- render */

  function visibleEntries() {
    let list = state.searchResults ? state.searchResults : state.entries.slice();
    if (state.query && !state.searchResults) {
      const q = state.query.toLowerCase();
      list = list.filter((e) => e.name.toLowerCase().includes(q));
    }
    const dir = state.sortDir === 'asc' ? 1 : -1;
    const key = state.sortKey;
    list.sort((a, b) => {
      if (!!a.dir !== !!b.dir) return a.dir ? -1 : 1;
      let result = 0;
      if (key === 'name') result = a.name.localeCompare(b.name, 'zh-Hans-CN', { numeric: true, sensitivity: 'base' });
      else if (key === 'size') result = (a.size || 0) - (b.size || 0);
      else if (key === 'mtime') result = (a.mtime || 0) - (b.mtime || 0);
      else if (key === 'kind') result = (TYPE_LABEL[a.kind] || '').localeCompare(TYPE_LABEL[b.kind] || '', 'zh-Hans-CN');
      if (result === 0) result = a.name.localeCompare(b.name, 'zh-Hans-CN', { numeric: true });
      return result * dir;
    });
    return list;
  }

  function render() {
    renderAddress();
    renderDesktopList();
    renderMobileList();
    renderStatus();
    renderSelection();
    updateNavActive();
    hydrateIcons(document);
    updateCommandState();
  }

  function crumbs() {
    const rootName = (state.cfg && state.cfg.rootName) || '内部存储';
    const arr = [{ name: rootName, path: '/' }];
    let acc = '';
    for (const part of splitPath(state.path)) {
      acc += '/' + part;
      arr.push({ name: part, path: acc });
    }
    return arr;
  }

  function renderAddress() {
    const list = crumbs();
    const html = list.map((item, index) => {
      const cls = index === list.length - 1 ? 'crumb current' : 'crumb';
      const ico = index === 0 ? icon('storage') : '';
      return `<button class="${cls}" data-path="${esc(item.path)}" title="${esc(item.name)}">${ico}<span>${esc(item.name)}</span></button>`;
    }).join('<span class="addr-sep">›</span>');
    $('#dAddress').innerHTML = html;

    const mHtml = list.map((item, index) => {
      const cls = index === list.length - 1 ? 'm-crumb current' : 'm-crumb';
      return `<button class="${cls}" data-path="${esc(item.path)}">${index === 0 ? icon('folder') : ''}<span>${esc(item.name)}</span></button>`;
    }).join('<span class="m-crumb-sep">' + icon('chevron_right') + '</span>');
    $('#mCrumbs').innerHTML = mHtml;
    const crumbBar = $('#mCrumbs');
    if (crumbBar) requestAnimationFrame(() => { crumbBar.scrollLeft = crumbBar.scrollWidth; });
    const chip = $('#mChip');
    if (chip) chip.innerHTML = icon('folder') + `<b>${esc(list[list.length - 1].name)}</b>`;
  }

  function updateNavActive() {
    $$('.nav-item, .drawer-item').forEach((el) => {
      if (!el.dataset.path) return;
      el.classList.toggle('active', el.dataset.path === state.path);
    });
  }

  function rowHTML(entry) {
    const size = entry.dir ? '—' : fmtBytes(entry.size);
    return `<div class="file-row${state.selected.has(entry.path) ? ' selected' : ''}" data-path="${esc(entry.path)}" data-dir="${entry.dir ? '1' : '0'}" data-name="${esc(entry.name)}" draggable="false">
      <label class="chk" data-chk><input type="checkbox" ${state.selected.has(entry.path) ? 'checked' : ''} aria-label="选择 ${esc(entry.name)}"><span></span></label>
      <div class="cell cell-name"><span class="f-ico ${kindClass(entry.kind)}">${icon(ICON_BY_KIND[entry.kind] || 'insert_drive_file')}</span><span class="f-name">${esc(entry.name)}</span></div>
      <div class="cell cell-date">${fmtDate(entry.mtime)}</div>
      <div class="cell cell-type">${typeLabel(entry)}</div>
      <div class="cell cell-size">${size}</div>
    </div>`;
  }

  function cardHTML(entry) {
    return `<div class="file-card${state.selected.has(entry.path) ? ' selected' : ''}" data-path="${esc(entry.path)}" data-dir="${entry.dir ? '1' : '0'}">
      <label class="chk" data-chk><input type="checkbox" ${state.selected.has(entry.path) ? 'checked' : ''} aria-label="选择 ${esc(entry.name)}"><span></span></label>
      <span class="f-ico ${kindClass(entry.kind)}">${icon(ICON_BY_KIND[entry.kind] || 'insert_drive_file')}</span>
      <span class="f-name">${esc(entry.name)}</span>
      <span class="f-size">${entry.dir ? '文件夹' : fmtBytes(entry.size)}</span>
    </div>`;
  }

  function mobileRowHTML(entry) {
    const selected = state.selected.has(entry.path);
    const meta = entry.dir
      ? `文件夹`
      : `${fmtBytes(entry.size)} <span class="dot"></span> ${fmtRelDate(entry.mtime)}`;
    const trailing = state.selectMode
      ? `<span class="m-check">${selected ? icon('check') : ''}</span>`
      : (entry.dir ? `<span class="m-chev">${icon('chevron_right')}</span>` : '');
    return `<div class="m-row${selected ? ' selected' : ''}" data-path="${esc(entry.path)}" data-dir="${entry.dir ? '1' : '0'}">
      <span class="m-ico ${kindClass(entry.kind)}">${icon(ICON_BY_KIND[entry.kind] || 'insert_drive_file')}</span>
      <div class="m-info">
        <div class="m-name">${esc(entry.name)}</div>
        <div class="m-meta">${meta}</div>
      </div>
      ${trailing}
    </div>`;
  }

  function renderDesktopList() {
    const list = visibleEntries();
    const isGrid = state.view === 'grid';
    const container = $('#dList');
    container.className = `file-list ${isGrid ? 'grid' : 'details'}`;
    container.innerHTML = list.map(isGrid ? cardHTML : rowHTML).join('');
    $('#dHead').classList.toggle('hidden', isGrid);
    const empty = $('#dEmpty');
    empty.classList.toggle('hidden', list.length > 0);
    if (list.length === 0) {
      empty.querySelector('.empty-title').textContent = state.query || state.searchResults ? '没有找到匹配的文件' : '此文件夹为空';
      empty.querySelector('.empty-desc').textContent = state.query || state.searchResults
        ? '试试其他关键词，或清除搜索'
        : '拖入文件即可上传，或点击「上传」按钮';
    }
    $$('.details-head .col').forEach((col) => {
      col.classList.toggle('asc', col.dataset.sort === state.sortKey && state.sortDir === 'asc');
      col.classList.toggle('desc', col.dataset.sort === state.sortKey && state.sortDir === 'desc');
    });
    const all = $('#dSelectAll');
    if (all) all.checked = list.length > 0 && list.every((e) => state.selected.has(e.path));
  }

  function renderMobileList() {
    const list = visibleEntries();
    const isGrid = state.view === 'grid';
    const container = $('#mList');
    container.className = `m-list${isGrid ? ' grid' : ''}`;
    container.innerHTML = list.map(mobileRowHTML).join('');
    const empty = $('#mEmpty');
    empty.classList.toggle('hidden', list.length > 0);
    if (list.length === 0) {
      empty.querySelector('.empty-title').textContent = state.query || state.searchResults ? '没有找到匹配的文件' : '空文件夹';
      empty.querySelector('.empty-desc').textContent = state.query || state.searchResults
        ? '换个关键词再试试'
        : '点击底部「上传」添加文件';
    }
    const meta = $('#mPathMeta');
    if (meta) {
      const parts = [`${list.length} 项`];
      if (state.cfg && state.cfg.space) parts.push(`${fmtBytes(state.cfg.space.free)} 可用`);
      if (state.cfg && state.cfg.readOnly) parts.push('只读');
      meta.textContent = parts.join(' · ');
    }
    $('#mToolbar').classList.toggle('hidden', state.selectMode);
    $('#mSelectionBar').classList.toggle('hidden', !state.selectMode);
    $('#mSelCount').textContent = String(state.selected.size);
  }

  function renderStatus() {
    const list = visibleEntries();
    $('#dCount').textContent = `${list.length} 个项目`;
    const sel = selectedEntries();
    if (sel.length) {
      const total = sel.reduce((sum, e) => sum + (e.dir ? 0 : e.size || 0), 0);
      $('#dSelection').textContent = `已选择 ${sel.length} 项 · ${fmtBytes(total)}`;
    } else {
      $('#dSelection').textContent = state.searchResults ? `搜索：「${state.query}」` : '';
    }
    const server = $('#dServer');
    if (server && state.cfg) server.textContent = state.cfg.publicUrl || '';
  }

  function selectedEntries() {
    const map = new Map();
    [...state.entries, ...(state.searchResults || [])].forEach((e) => map.set(e.path, e));
    return [...state.selected].map((p) => map.get(p)).filter(Boolean);
  }

  function renderSelection() {
    $$('.file-row, .file-card').forEach((row) => {
      const selected = state.selected.has(row.dataset.path);
      row.classList.toggle('selected', selected);
      const input = row.querySelector('input[type="checkbox"]');
      if (input) input.checked = selected;
    });
    $$('.m-row').forEach((row) => {
      const selected = state.selected.has(row.dataset.path);
      row.classList.toggle('selected', selected);
      const check = row.querySelector('.m-check');
      if (check) check.innerHTML = selected ? icon('check') : '';
    });
    const selCount = $('#mSelCount');
    if (selCount) selCount.textContent = String(state.selected.size);
  }

  function updateCommandState() {
    const hasSel = state.selected.size > 0;
    const one = state.selected.size === 1;
    $$('[data-cmd="rename"]').forEach((el) => { el.disabled = !one; });
    $$('[data-cmd="delete"]').forEach((el) => { el.disabled = !hasSel || state.readOnly; });
    $$('[data-cmd="copy"], [data-cmd="cut"]').forEach((el) => { el.disabled = !hasSel; });
    $$('[data-cmd="paste"]').forEach((el) => { el.disabled = !state.clipboard || state.readOnly || !state.writable; });
    $$('[data-cmd="download"]').forEach((el) => { el.disabled = state.entries.length === 0 && !hasSel; });
    const ro = $('#dReadOnly');
    if (ro) ro.classList.toggle('hidden', !state.readOnly);
  }

  /* ---------------------------------------------------------------- selection */

  function selectOnly(path) {
    state.selected.clear();
    state.selected.add(path);
    renderSelection();
    renderStatus();
    updateCommandState();
  }

  function toggleSelection(path) {
    if (state.selected.has(path)) state.selected.delete(path); else state.selected.add(path);
    if (state.selected.size === 0 && state.selectMode) {
      state.selectMode = false;
      renderMobileList();
    }
    renderSelection();
    renderStatus();
    updateCommandState();
  }

  function selectAllVisible() {
    const list = visibleEntries();
    const all = list.length > 0 && list.every((e) => state.selected.has(e.path));
    if (all) state.selected.clear(); else list.forEach((e) => state.selected.add(e.path));
    if (state.selected.size) state.selectMode = true;
    renderMobileList();
    renderSelection();
    renderStatus();
    updateCommandState();
    $('#dSelectAll') && ($('#dSelectAll').checked = !all);
  }

  function clearSelection() {
    state.selected.clear();
    state.selectMode = false;
    renderSelection();
    renderStatus();
    updateCommandState();
    renderMobileList();
  }

  function enterSelectMode(firstPath) {
    state.selectMode = true;
    if (firstPath) state.selected.add(firstPath);
    renderMobileList();
    renderSelection();
    updateCommandState();
  }

  /* ------------------------------------------------------------------ preview */

  function openPreview(entry) {
    state.preview = entry;
    const pv = $('#preview');
    pv.classList.remove('hidden');
    $('#pvName').textContent = entry.name;
    const pvIcon = $('#pvIcon');
    pvIcon.className = `pv-ico ${kindClass(entry.kind)}`;
    pvIcon.innerHTML = icon(ICON_BY_KIND[entry.kind] || 'insert_drive_file');
    $('#pvDownload').href = `/api/download?path=${encodeURIComponent(entry.path)}`;
    const body = $('#pvBody');
    body.innerHTML = '';

    if (entry.kind === 'image') {
      body.innerHTML = `<img alt="${esc(entry.name)}" src="/api/raw?path=${encodeURIComponent(entry.path)}">`;
    } else if (entry.kind === 'video') {
      body.innerHTML = `<video controls autoplay playsinline src="/api/raw?path=${encodeURIComponent(entry.path)}"></video>`;
    } else if (entry.kind === 'audio') {
      body.innerHTML = `<div style="text-align:center">
        <div style="color:#7b61ff;margin-bottom:18px">${icon('music_note', '')}</div>
        <audio controls autoplay src="/api/raw?path=${encodeURIComponent(entry.path)}"></audio>
        <div class="pv-note">${esc(entry.name)} · ${fmtBytes(entry.size)}</div>
      </div>`;
      const svg = body.querySelector('svg');
      if (svg) { svg.style.width = '84px'; svg.style.height = '84px'; svg.style.margin = '0 auto'; }
    } else if (entry.kind === 'pdf') {
      body.innerHTML = `<iframe title="${esc(entry.name)}" src="/api/raw?path=${encodeURIComponent(entry.path)}"></iframe>`;
    } else if (entry.kind === 'archive') {
      openArchivePreview(entry, body);
    } else if (['text', 'code', 'sheet'].includes(entry.kind) || /\.(txt|md|json|js|ts|kt|java|py|css|html|xml|yml|yaml|log|ini|conf|sh|csv)$/i.test(entry.name)) {
      body.innerHTML = '<div class="pv-note">正在读取文本…</div>';
      api(`/api/text?path=${encodeURIComponent(entry.path)}`).then((data) => {
        body.innerHTML = `<pre class="pv-text">${esc(data.content)}</pre>`;
        if (data.truncated) body.insertAdjacentHTML('beforeend', '<div class="pv-note">文件较大，仅显示前 1 MB 内容</div>');
      }).catch((e) => {
        body.innerHTML = `<div class="pv-unsupported"><div class="pv-big">${icon('error')}</div><div>${esc(e.message)}</div></div>`;
        const svg = body.querySelector('svg'); if (svg) { svg.style.width = '48px'; svg.style.height = '48px'; svg.style.margin = '0 auto'; }
      });
    } else {
      body.innerHTML = `<div class="pv-unsupported">
        <div class="pv-big">${icon('insert_drive_file')}</div>
        <div>此文件类型不支持在线预览</div>
        <div class="pv-note">${fmtBytes(entry.size)} · ${typeLabel(entry)}</div>
        <a class="btn primary" style="margin-top:16px" href="/api/download?path=${encodeURIComponent(entry.path)}">下载文件</a>
      </div>`;
      const svg = body.querySelector('svg'); if (svg) { svg.style.width = '56px'; svg.style.height = '56px'; svg.style.margin = '0 auto'; }
    }
  }

  async function openArchivePreview(entry, body) {
    body.innerHTML = '<div class="pv-note">正在读取压缩包…</div>';
    try {
      const data = await api(`/api/archive?path=${encodeURIComponent(entry.path)}`);
      const rows = data.entries.map((item) => `
        <div class="pv-archive-row">
          <span class="f-ico ${item.dir ? 'k-folder' : 'k-other'}">${icon(item.dir ? 'folder' : 'insert_drive_file')}</span>
          <span class="pv-zname">${esc(item.name)}</span>
          <span class="pv-zsize">${item.dir ? '' : fmtBytes(item.size)}</span>
          ${item.dir ? '' : `<a href="/api/extract?path=${encodeURIComponent(entry.path)}&entry=${encodeURIComponent(item.name)}">解压下载</a>`}
        </div>`).join('');
      body.innerHTML = `<div class="pv-archive">
        <div class="pv-archive-head"><span>${data.count} 个条目</span><span>${esc(entry.name)}</span></div>
        <div class="pv-archive-list">${rows || '<div class="pv-note">空压缩包</div>'}</div>
      </div>`;
    } catch (e) {
      body.innerHTML = `<div class="pv-unsupported"><div>${esc(e.message)}</div></div>`;
    }
  }

  function closePreview() {
    $('#pvBody').innerHTML = '';
    $('#preview').classList.add('hidden');
    state.preview = null;
  }

  /* ------------------------------------------------------------------ uploads */

  function uploadFiles(files) {
    const list = Array.from(files || []).filter((f) => f && f.size >= 0);
    if (!list.length) return;
    if (state.readOnly || !state.writable) {
      toast('当前目录不可写入（只读模式）', 'error');
      return;
    }
    const existing = new Set(state.entries.filter((e) => !e.dir).map((e) => e.name));
    const collisions = list.filter((f) => existing.has(f.name));
    const start = () => runUploads(list, state.path);
    if (collisions.length) {
      confirmDialog({
        title: '存在同名文件',
        message: `${collisions.length} 个文件已存在于当前文件夹，继续上传将覆盖它们。`,
        confirmText: '覆盖并上传',
        danger: true,
      }).then((ok) => { if (ok) start(); });
    } else {
      start();
    }
  }

  function showUploadPanel() {
    $('#uploadPanel').classList.remove('hidden');
  }

  function renderUploadItem(item) {
    const el = document.createElement('div');
    el.className = 'upload-item';
    el.dataset.id = item.id;
    el.innerHTML = `<div class="upload-line"><span class="up-name">${esc(item.name)}</span><span class="up-pct">0%</span></div>
      <div class="upload-bar"><i></i></div>`;
    $('#uploadList').appendChild(el);
    return el;
  }

  function updateUploadItem(item, percent, status) {
    const el = $(`.upload-item[data-id="${item.id}"]`);
    if (!el) return;
    el.querySelector('.up-pct').textContent = status === 'done' ? '完成' : status === 'error' ? '失败' : `${Math.round(percent)}%`;
    el.querySelector('.upload-bar i').style.width = `${status === 'error' ? 100 : percent}%`;
    el.classList.toggle('done', status === 'done');
    el.classList.toggle('error', status === 'error');
  }

  async function runUploads(files, dest) {
    showUploadPanel();
    state.uploading = true;
    const queue = files.map((file) => ({
      id: Math.random().toString(36).slice(2),
      file,
      name: file.name,
      size: file.size,
      el: null,
    }));
    queue.forEach((item) => { item.el = renderUploadItem(item); });
    let done = 0;
    const updateSummary = () => { $('#uploadSummary').textContent = `${done} / ${queue.length}`; };
    updateSummary();

    for (let i = 0; i < queue.length; i++) {
      const item = queue[i];
      try {
        await uploadOne(item, dest, (pct) => updateUploadItem(item, pct, 'uploading'));
        updateUploadItem(item, 100, 'done');
      } catch (e) {
        updateUploadItem(item, 0, 'error');
        toast(`「${item.name}」上传失败：${e.message}`, 'error');
      }
      done++;
      updateSummary();
    }
    state.uploading = false;
    toast(`已上传 ${queue.length} 个文件`, 'success');
    if (state.path === dest) loadPath(dest, { replace: true, quiet: true });
    setTimeout(() => {
      if (!state.uploading) $('#uploadPanel').classList.add('hidden');
    }, 4000);
  }

  function uploadOne(item, dest, onProgress) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const url = `/api/upload?path=${encodeURIComponent(dest)}&name=${encodeURIComponent(item.name)}&overwrite=1`;
      xhr.open('PUT', url, true);
      xhr.setRequestHeader('Content-Type', 'application/octet-stream');
      xhr.upload.onprogress = (event) => {
        if (event.lengthComputable) onProgress((event.loaded / event.total) * 100);
      };
      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) return resolve();
        let message = `HTTP ${xhr.status}`;
        try { const data = JSON.parse(xhr.responseText); if (data.error) message = data.error; } catch (_) {}
        reject(new Error(message));
      };
      xhr.onerror = () => reject(new Error('网络错误'));
      xhr.ontimeout = () => reject(new Error('上传超时'));
      xhr.send(item.file);
    });
  }

  /* ------------------------------------------------------------------ dialogs */

  function closeModal() {
    $('#modal').classList.add('hidden');
    $('#modalBody').innerHTML = '';
    $('#modalActions').innerHTML = '';
  }

  function openDialog(options) {
    const modal = $('#modal');
    $('#modalTitle').textContent = options.title || '';
    $('#modalBody').innerHTML = options.body || '';
    const actions = $('#modalActions');
    actions.innerHTML = '';
    (options.actions || []).forEach((action) => {
      const btn = document.createElement('button');
      btn.className = `btn ${action.kind || 'ghost'}`;
      btn.textContent = action.label;
      btn.addEventListener('click', () => {
        const result = action.onClick ? action.onClick() : undefined;
        if (result !== false) closeModal();
      });
      actions.appendChild(btn);
    });
    modal.classList.remove('hidden');
    const input = modal.querySelector('input, textarea');
    if (input) setTimeout(() => { input.focus(); input.select && input.select(); }, 60);
    return modal;
  }

  function confirmDialog(options) {
    return new Promise((resolve) => {
      let settled = false;
      const finish = (value) => { if (!settled) { settled = true; resolve(value); } };
      openDialog({
        title: options.title,
        body: `<p>${options.message || ''}</p>`,
        actions: [
          { label: '取消', kind: 'ghost', onClick: () => { finish(false); return true; } },
          {
            label: options.confirmText || '确定',
            kind: options.danger ? 'danger' : 'primary',
            onClick: () => { finish(true); return true; },
          },
        ],
      });
      $('#modal').addEventListener('click', (event) => {
        if (event.target.id === 'modal') {
          finish(false);
          closeModal();
        }
      }, { once: true });
    });
  }

  function promptDialog(options) {
    return new Promise((resolve) => {
      openDialog({
        title: options.title,
        body: `<label class="field"><span class="field-label">${esc(options.label || '')}</span>
          <input id="promptInput" type="text" value="${esc(options.value || '')}" placeholder="${esc(options.placeholder || '')}" autocomplete="off"></label>
          ${options.note ? `<p style="margin-top:10px">${options.note}</p>` : ''}`,
        actions: [
          { label: '取消', kind: 'ghost', onClick: () => { resolve(null); return true; } },
          {
            label: options.confirmText || '确定',
            kind: 'primary',
            onClick: () => {
              const value = $('#promptInput').value.trim();
              if (!value) { $('#promptInput').focus(); return false; }
              if (options.validate && !options.validate(value)) return false;
              resolve(value);
              return true;
            },
          },
        ],
      });
      const input = $('#promptInput');
      input.addEventListener('keydown', (event) => {
        if (event.key === 'Enter') {
          event.preventDefault();
          const value = input.value.trim();
          if (!value) return;
          if (options.validate && !options.validate(value)) return;
          resolve(value);
          closeModal();
        }
      });
    });
  }

  function actionSheet(title, actions) {
    openDialog({
      title,
      body: '',
      actions: [],
    });
    const body = $('#modalBody');
    body.style.padding = '0';
    const wrap = document.createElement('div');
    wrap.className = 'sheet-list';
    actions.forEach((action) => {
      const btn = document.createElement('button');
      btn.className = `sheet-item${action.danger ? ' danger' : ''}`;
      btn.innerHTML = `${icon(action.icon || 'chevron_right')}<span>${esc(action.label)}</span>${action.hint ? `<small>${esc(action.hint)}</small>` : ''}`;
      btn.addEventListener('click', () => {
        closeModal();
        if (action.onClick) action.onClick();
      });
      wrap.appendChild(btn);
    });
    body.appendChild(wrap);
    $('#modalActions').innerHTML = '';
    const cancel = document.createElement('button');
    cancel.className = 'btn ghost block';
    cancel.textContent = '取消';
    cancel.style.margin = '8px 16px 16px';
    cancel.addEventListener('click', closeModal);
    $('#modalActions').appendChild(cancel);
    $('#modalActions').style.padding = '0';
  }

  /* ------------------------------------------------------------------ actions */

  async function openEntry(entry) {
    if (entry.dir) {
      await navigate(entry.path);
    } else {
      openPreview(entry);
    }
  }

  function downloadEntry(entry) {
    const link = document.createElement('a');
    link.href = `/api/download?path=${encodeURIComponent(entry.path)}`;
    link.download = entry.name;
    document.body.appendChild(link);
    link.click();
    link.remove();
    toast(`开始下载「${entry.name}」`);
  }

  function downloadZip(entry) {
    toast(`正在打包「${entry.name}」…`);
    const link = document.createElement('a');
    link.href = `/api/zip?path=${encodeURIComponent(entry.path)}`;
    link.download = `${entry.name}.zip`;
    document.body.appendChild(link);
    link.click();
    link.remove();
  }

  function commandDownload() {
    const sel = selectedEntries();
    if (!sel.length) {
      const current = { path: state.path, name: (state.cfg && state.cfg.rootName) || '文件夹' };
      downloadZip(current);
      return;
    }
    sel.forEach((entry, index) => {
      setTimeout(() => {
        if (entry.dir) downloadZip(entry); else downloadEntry(entry);
      }, index * 350);
    });
  }

  async function newFolder() {
    if (state.readOnly) return toast('只读模式，无法新建文件夹', 'error');
    const name = await promptDialog({
      title: '新建文件夹',
      label: '文件夹名称',
      value: '新建文件夹',
      confirmText: '创建',
      validate: (v) => !/[\\/:*?"<>|]/.test(v) || (toast('名称包含非法字符', 'error'), false),
    });
    if (!name) return;
    try {
      await postJSON('/api/mkdir', { path: state.path, name });
      toast('文件夹已创建', 'success');
      loadPath(state.path, { replace: true });
    } catch (e) { toast(e.message, 'error'); }
  }

  async function newFile() {
    if (state.readOnly) return toast('只读模式，无法新建文件', 'error');
    const name = await promptDialog({
      title: '新建文本文件',
      label: '文件名',
      value: '新建文本文档.txt',
      confirmText: '创建',
      validate: (v) => !/[\\/:*?"<>|]/.test(v) || (toast('名称包含非法字符', 'error'), false),
    });
    if (!name) return;
    try {
      await postJSON('/api/mkfile', { path: state.path, name, content: '' });
      toast('文件已创建', 'success');
      loadPath(state.path, { replace: true });
    } catch (e) { toast(e.message, 'error'); }
  }

  async function renameSelected() {
    const sel = selectedEntries();
    if (sel.length !== 1) return toast('请选择一个文件');
    const entry = sel[0];
    const name = await promptDialog({
      title: '重命名',
      label: '新名称',
      value: entry.name,
      confirmText: '重命名',
      validate: (v) => !/[\\/:*?"<>|]/.test(v) || (toast('名称包含非法字符', 'error'), false),
    });
    if (!name || name === entry.name) return;
    try {
      await postJSON('/api/rename', { path: entry.path, name });
      toast('已重命名', 'success');
      loadPath(state.path, { replace: true });
    } catch (e) { toast(e.message, 'error'); }
  }

  async function deleteSelected() {
    const sel = selectedEntries();
    if (!sel.length) return toast('请先选择文件');
    if (state.readOnly) return toast('只读模式，无法删除', 'error');
    const ok = await confirmDialog({
      title: '删除项目',
      message: `确定删除选中的 ${sel.length} 个项目吗？此操作无法撤销。`,
      confirmText: '删除',
      danger: true,
    });
    if (!ok) return;
    try {
      const result = await postJSON('/api/delete', { paths: sel.map((e) => e.path) });
      if (result.failed && result.failed.length) toast(`已删除 ${result.deleted} 项，${result.failed.length} 项失败`, 'error');
      else toast(`已删除 ${result.deleted} 项`, 'success');
      state.selected.clear();
      loadPath(state.path, { replace: true });
    } catch (e) { toast(e.message, 'error'); }
  }

  function copySelected(mode) {
    const sel = selectedEntries();
    if (!sel.length) return toast('请先选择文件');
    state.clipboard = { mode, paths: sel.map((e) => e.path), names: sel.map((e) => e.name) };
    toast(`已${mode === 'copy' ? '复制' : '剪切'} ${sel.length} 项，可在其他文件夹粘贴`, 'success');
    updateCommandState();
  }

  async function pasteClipboard() {
    if (!state.clipboard) return;
    if (state.readOnly) return toast('只读模式，无法写入', 'error');
    const clip = state.clipboard;
    try {
      const result = await postJSON('/api/transfer', {
        paths: clip.paths,
        dest: state.path,
        move: clip.mode === 'move',
      });
      if (result.failed && result.failed.length) toast(`${clip.mode === 'move' ? '移动' : '复制'}完成，${result.failed.length} 项失败`, 'error');
      else toast(`已${clip.mode === 'move' ? '移动' : '复制'} ${result.paths.length} 项`, 'success');
      if (clip.mode === 'move') state.clipboard = null;
      loadPath(state.path, { replace: true });
    } catch (e) { toast(e.message, 'error'); }
  }

  function showEntryInfo() {
    const sel = selectedEntries();
    const entry = sel[0] || (state.preview);
    if (!entry) return toast('请选择文件');
    openDialog({
      title: '详细信息',
      body: `<div class="info-grid">
        <div><span>名称</span><b>${esc(entry.name)}</b></div>
        <div><span>位置</span><b>${esc(entry.path)}</b></div>
        <div><span>类型</span><b>${typeLabel(entry)}</b></div>
        <div><span>大小</span><b>${entry.dir ? '—' : fmtBytes(entry.size)}</b></div>
        <div><span>修改时间</span><b>${fmtDate(entry.mtime)}</b></div>
      </div>`,
      actions: [{ label: '关闭', kind: 'primary' }],
    });
  }

  function showSortSheet() {
    const items = [
      ['name', '名称'], ['mtime', '修改时间'], ['size', '大小'], ['kind', '类型'],
    ];
    actionSheet('排序方式', items.map(([key, label]) => ({
      icon: state.sortKey === key ? 'check' : 'sort',
      label: `${label}${state.sortKey === key ? '（当前）' : ''}`,
      onClick: () => {
        if (state.sortKey === key) state.sortDir = state.sortDir === 'asc' ? 'desc' : 'asc';
        else { state.sortKey = key; state.sortDir = 'asc'; }
        localStorage.setItem(LS.sort, state.sortKey);
        localStorage.setItem(LS.dir, state.sortDir);
        render();
      },
    })).concat([{
      icon: state.sortDir === 'asc' ? 'arrow_upward' : 'arrow_downward',
      label: state.sortDir === 'asc' ? '切换为降序' : '切换为升序',
      onClick: () => { state.sortDir = state.sortDir === 'asc' ? 'desc' : 'asc'; localStorage.setItem(LS.dir, state.sortDir); render(); },
    }]));
  }

  function toggleView() {
    state.view = state.view === 'details' ? 'grid' : 'details';
    localStorage.setItem(LS.view, state.view);
    render();
    toast(state.view === 'grid' ? '网格视图' : '列表视图');
  }

  function showMoreMenu() {
    const actions = [
      { icon: 'create_new_folder', label: '新建文件夹', onClick: newFolder },
      { icon: 'note_add', label: '新建文本文件', onClick: newFile },
      { icon: 'download', label: '下载当前文件夹（ZIP）', onClick: () => downloadZip({ path: state.path, name: (state.cfg && state.cfg.rootName) || '文件夹' }) },
      { icon: 'content_paste', label: '粘贴', onClick: pasteClipboard, hint: state.clipboard ? `${state.clipboard.names.length} 项` : '' },
      { icon: 'select_all', label: '全选', onClick: selectAllVisible },
      { icon: 'grid_view', label: state.view === 'grid' ? '切换为列表视图' : '切换为网格视图', onClick: toggleView },
      { icon: 'refresh', label: '刷新', onClick: () => loadPath(state.path, { replace: true }) },
    ];
    if (state.cfg && state.cfg.authRequired) {
      actions.push({ icon: 'logout', label: '退出登录', danger: true, onClick: logout });
    }
    actionSheet('更多操作', actions);
  }

  function showNewMenu() {
    actionSheet('新建', [
      { icon: 'create_new_folder', label: '新建文件夹', onClick: newFolder },
      { icon: 'note_add', label: '新建文本文件', onClick: newFile },
    ]);
  }

  function showContextMenu(event, entry) {
    event.preventDefault();
    const menu = $('#ctxMenu');
    const actions = entry ? [
      { icon: entry.dir ? 'folder_open' : 'visibility', label: entry.dir ? '打开' : '预览', run: () => openEntry(entry) },
      { icon: 'download', label: entry.dir ? '下载为 ZIP' : '下载', run: () => (entry.dir ? downloadZip(entry) : downloadEntry(entry)) },
      { sep: true },
      { icon: 'drive_file_rename_outline', label: '重命名', run: () => { selectOnly(entry.path); renameSelected(); } },
      { icon: 'content_copy', label: '复制', run: () => { selectOnly(entry.path); copySelected('copy'); } },
      { icon: 'content_cut', label: '剪切', run: () => { selectOnly(entry.path); copySelected('move'); } },
      { icon: 'delete', label: '删除', danger: true, run: () => { selectOnly(entry.path); deleteSelected(); } },
      { sep: true },
      { icon: 'info', label: '详细信息', run: () => { selectOnly(entry.path); showEntryInfo(); } },
    ] : [
      { icon: 'create_new_folder', label: '新建文件夹', run: newFolder },
      { icon: 'upload', label: '上传文件', run: () => $('#fileInput').click() },
      { icon: 'content_paste', label: '粘贴', run: pasteClipboard, disabled: !state.clipboard },
      { sep: true },
      { icon: 'refresh', label: '刷新', run: () => loadPath(state.path, { replace: true }) },
      { icon: 'select_all', label: '全选', run: selectAllVisible },
    ];
    menu.innerHTML = actions.map((action) => {
      if (action.sep) return '<div class="ctx-sep"></div>';
      return `<button class="ctx-item${action.danger ? ' danger' : ''}" ${action.disabled ? 'disabled' : ''} data-act="${esc(action.label)}">${icon(action.icon)}<span>${esc(action.label)}</span></button>`;
    }).join('');
    menu.classList.remove('hidden');
    const rect = menu.getBoundingClientRect();
    const x = Math.min(event.clientX, window.innerWidth - rect.width - 8);
    const y = Math.min(event.clientY, window.innerHeight - rect.height - 8);
    menu.style.left = `${Math.max(8, x)}px`;
    menu.style.top = `${Math.max(8, y)}px`;
    const buttons = $$('.ctx-item', menu);
    buttons.forEach((btn, index) => {
      const action = actions.filter((a) => !a.sep)[index];
      btn.addEventListener('click', () => {
        menu.classList.add('hidden');
        if (action && !action.disabled) action.run();
      });
    });
  }

  function showRowMenu(entry, anchor) {
    const rect = anchor.getBoundingClientRect();
    showContextMenu({ preventDefault() {}, clientX: rect.left + 20, clientY: rect.bottom + 4 }, entry);
  }

  async function logout() {
    try { await api('/api/logout', { method: 'POST' }); } catch (_) {}
    state.cfg = null;
    showLogin();
  }

  function showAbout() {
    const cfg = state.cfg || {};
    openDialog({
      title: '服务器信息',
      body: `<div class="about-wrap">
        <div class="about-logo">${icon('folder_open')}</div>
        <h3>LanDrop Server</h3>
        <p class="about-sub">文件站 · 终端 · 开发环境 · AI 助手</p>
        <div class="info-grid">
          <div><span>访问地址</span><b>${esc(cfg.publicUrl || location.origin)}</b></div>
          <div><span>设备</span><b>${esc(cfg.deviceName || 'Android')}</b></div>
          <div><span>共享目录</span><b>${esc(cfg.rootPath || '/')}</b></div>
          <div><span>监听端口</span><b>${esc(String(cfg.port || location.port || 80))}</b></div>
          <div><span>写入</span><b>${state.readOnly ? '只读' : '允许'}</b></div>
          <div><span>版本</span><b>${esc(cfg.version || '2.0.0')}</b></div>
        </div>
        <p class="about-meta">
          终端 <a href="/terminal">/terminal</a> · 开发环境 <a href="/dev">/dev</a> · AI 助手 <a href="/ai">/ai</a><br>
          作者 tiZAesi · <a href="https://github.com/tiZAesi/PocketServe" target="_blank" rel="noopener">GPL-3.0 源码</a>
        </p>
      </div>`,
      actions: [{ label: '关闭', kind: 'primary' }],
    });
  }

  /* ------------------------------------------------------------------ search */

  function clearSearchInputs() {
    const d = $('#dSearch');
    const m = $('#mSearch');
    if (d) d.value = '';
    if (m) m.value = '';
    $('#dSearchClear') && $('#dSearchClear').classList.add('hidden');
  }

  function setQuery(query) {
    state.query = query;
    state.searchResults = null;
    $('#dSearchClear') && $('#dSearchClear').classList.toggle('hidden', !query);
    render();
  }

  async function runSearch(query) {
    if (!query) return;
    state.searching = true;
    toast('正在搜索子文件夹…');
    try {
      const data = await api(`/api/search?path=${encodeURIComponent(state.path)}&q=${encodeURIComponent(query)}`);
      state.query = query;
      state.searchResults = data.entries || [];
      render();
      if (!data.entries.length) toast('没有找到匹配的文件');
    } catch (e) {
      toast(e.message, 'error');
    } finally {
      state.searching = false;
    }
  }

  /* ------------------------------------------------------------------ events */

  function bindEvents() {
    // navigation buttons
    $('#dBack')?.addEventListener('click', goBack);
    $('#dForward')?.addEventListener('click', goForward);
    $('#dUp')?.addEventListener('click', goUp);
    $('#dRefresh')?.addEventListener('click', () => loadPath(state.path, { replace: true }));
    $('#dTheme')?.addEventListener('click', cycleTheme);
    $('#dInfo')?.addEventListener('click', showAbout);
    $('#mRefresh')?.addEventListener('click', () => { closeDrawer(); loadPath(state.path, { replace: true }); });
    $('#mAbout')?.addEventListener('click', () => { closeDrawer(); showAbout(); });
    $('#mTheme')?.addEventListener('click', () => { cycleTheme(); });

    // address crumbs
    $('#dAddress')?.addEventListener('click', (event) => {
      const btn = event.target.closest('[data-path]');
      if (btn) navigate(btn.dataset.path);
    });
    $('#mCrumbs')?.addEventListener('click', (event) => {
      const btn = event.target.closest('[data-path]');
      if (btn) navigate(btn.dataset.path);
    });

    // desktop list
    const dList = $('#dList');
    dList.addEventListener('click', (event) => {
      const row = event.target.closest('.file-row, .file-card');
      if (!row) { if (!event.ctrlKey) { state.selected.clear(); renderSelection(); renderStatus(); updateCommandState(); } return; }
      if (event.target.closest('[data-chk]') || event.target.type === 'checkbox') {
        event.preventDefault();
        toggleSelection(row.dataset.path);
        return;
      }
      if (event.shiftKey && state.lastClicked) {
        const list = visibleEntries();
        const a = list.findIndex((e) => e.path === state.lastClicked);
        const b = list.findIndex((e) => e.path === row.dataset.path);
        if (a >= 0 && b >= 0) {
          const [from, to] = a < b ? [a, b] : [b, a];
          for (let i = from; i <= to; i++) state.selected.add(list[i].path);
          renderSelection(); renderStatus(); updateCommandState();
          return;
        }
      }
      if (event.ctrlKey || event.metaKey) {
        toggleSelection(row.dataset.path);
      } else {
        selectOnly(row.dataset.path);
      }
      state.lastClicked = row.dataset.path;
    });
    dList.addEventListener('dblclick', (event) => {
      const row = event.target.closest('.file-row, .file-card');
      if (!row || event.target.closest('[data-chk]')) return;
      const entry = visibleEntries().find((e) => e.path === row.dataset.path);
      if (entry) openEntry(entry);
    });
    dList.addEventListener('contextmenu', (event) => {
      const row = event.target.closest('.file-row, .file-card');
      if (!row) { showContextMenu(event, null); return; }
      if (!state.selected.has(row.dataset.path)) selectOnly(row.dataset.path);
      const entry = visibleEntries().find((e) => e.path === row.dataset.path);
      showContextMenu(event, entry || null);
    });
    dList.addEventListener('dragstart', (event) => event.preventDefault());

    // column sorting
    $$('.details-head .col').forEach((col) => {
      col.addEventListener('click', () => {
        const key = col.dataset.sort;
        if (state.sortKey === key) state.sortDir = state.sortDir === 'asc' ? 'desc' : 'asc';
        else { state.sortKey = key; state.sortDir = 'asc'; }
        localStorage.setItem(LS.sort, state.sortKey);
        localStorage.setItem(LS.dir, state.sortDir);
        render();
      });
    });
    $('#dSelectAll')?.addEventListener('change', selectAllVisible);

    // mobile list
    const mList = $('#mList');
    mList.addEventListener('click', (event) => {
      if (suppressClick) { suppressClick = false; return; }
      const row = event.target.closest('.m-row');
      if (!row) return;
      const entry = visibleEntries().find((e) => e.path === row.dataset.path);
      if (!entry) return;
      if (state.selectMode) { toggleSelection(entry.path); return; }
      openEntry(entry);
    });
    let pressTimer = null;
    let pressed = null;
    let suppressClick = false;
    mList.addEventListener('pointerdown', (event) => {
      const row = event.target.closest('.m-row');
      if (!row) return;
      pressed = row;
      clearTimeout(pressTimer);
      pressTimer = setTimeout(() => {
        if (!pressed) return;
        const entry = visibleEntries().find((e) => e.path === pressed.dataset.path);
        if (!entry) return;
        if (navigator.vibrate) navigator.vibrate(12);
        suppressClick = true;
        if (!state.selectMode) enterSelectMode(entry.path);
        else toggleSelection(entry.path);
        pressed = null;
      }, 460);
    });
    ['pointerup', 'pointercancel', 'pointermove', 'scroll'].forEach((type) => {
      mList.addEventListener(type, () => { clearTimeout(pressTimer); pressed = null; }, { passive: true });
    });

    // commands (desktop + mobile)
    document.addEventListener('click', (event) => {
      const cmdEl = event.target.closest('[data-cmd]');
      if (!cmdEl) return;
      if (cmdEl.disabled) return;
      const cmd = cmdEl.dataset.cmd;
      switch (cmd) {
        case 'new': showNewMenu(); break;
        case 'upload': $('#fileInput').click(); break;
        case 'download': commandDownload(); break;
        case 'copy': copySelected('copy'); break;
        case 'cut': copySelected('move'); break;
        case 'paste': pasteClipboard(); break;
        case 'rename': renameSelected(); break;
        case 'delete': deleteSelected(); break;
        case 'sort': showSortSheet(); break;
        case 'view': toggleView(); break;
        case 'refresh': loadPath(state.path, { replace: true }); break;
        case 'select':
          if (!state.selectMode) { enterSelectMode(); } else { selectAllVisible(); }
          break;
        case 'more': showMoreMenu(); break;
        case 'info': showEntryInfo(); break;
        default: break;
      }
    });

    // quick links
    document.addEventListener('click', (event) => {
      const nav = event.target.closest('.nav-item[data-path], .drawer-item[data-path]');
      if (!nav) return;
      closeDrawer();
      navigate(nav.dataset.path);
    });

    // search
    $('#dSearch')?.addEventListener('input', (event) => setQuery(event.target.value.trim()));
    $('#dSearch')?.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && state.query) runSearch(state.query);
    });
    $('#mSearch')?.addEventListener('input', (event) => setQuery(event.target.value.trim()));
    $('#mSearch')?.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && state.query) { event.target.blur(); runSearch(state.query); }
    });
    $('#dSearchClear')?.addEventListener('click', () => { clearSearchInputs(); state.query = ''; state.searchResults = null; render(); });
    $('#mSearchBtn')?.addEventListener('click', () => {
      const wrap = $('#mSearchWrap');
      wrap.classList.toggle('hidden');
      if (!wrap.classList.contains('hidden')) setTimeout(() => $('#mSearch').focus(), 50);
    });
    $('#mSearchClose')?.addEventListener('click', () => { $('#mSearchWrap').classList.add('hidden'); clearSearchInputs(); state.query = ''; render(); });
    $('#mSortBtn')?.addEventListener('click', showSortSheet);
    $('#mMore')?.addEventListener('click', showMoreMenu);
    $('#mMenu')?.addEventListener('click', openDrawer);
    $('#mScrim')?.addEventListener('click', closeDrawer);
    $('#mLogout')?.addEventListener('click', () => { closeDrawer(); logout(); });
    $('#dLogout')?.addEventListener('click', logout);

    // file picker
    $('#fileInput')?.addEventListener('change', (event) => {
      uploadFiles(event.target.files);
      event.target.value = '';
    });
    $('#uploadClose')?.addEventListener('click', () => $('#uploadPanel').classList.add('hidden'));

    // login
    $('#loginForm')?.addEventListener('submit', handleLogin);

    // modal backdrop
    $('#modal')?.addEventListener('click', (event) => {
      if (event.target.id === 'modal') closeModal();
    });

    // preview
    $('#pvClose')?.addEventListener('click', closePreview);
    $('#preview')?.addEventListener('click', (event) => {
      if (event.target.id === 'preview') closePreview();
    });

    // drag & drop
    let dragDepth = 0;
    const isFileDrag = (event) => event.dataTransfer && Array.from(event.dataTransfer.types || []).includes('Files');
    window.addEventListener('dragenter', (event) => {
      if (!isFileDrag(event)) return;
      event.preventDefault();
      dragDepth++;
      $('#dropDest').textContent = `上传到 ${state.path === '/' ? (state.cfg && state.cfg.rootName) || '根目录' : state.path}`;
      $('#dropOverlay').classList.remove('hidden');
    });
    window.addEventListener('dragover', (event) => { if (isFileDrag(event)) event.preventDefault(); });
    window.addEventListener('dragleave', (event) => {
      if (!isFileDrag(event)) return;
      dragDepth = Math.max(0, dragDepth - 1);
      if (dragDepth === 0) $('#dropOverlay').classList.add('hidden');
    });
    window.addEventListener('drop', (event) => {
      if (!isFileDrag(event)) return;
      event.preventDefault();
      dragDepth = 0;
      $('#dropOverlay').classList.add('hidden');
      uploadFiles(event.dataTransfer.files);
    });

    // outside click closes menus
    document.addEventListener('click', (event) => {
      if (!event.target.closest('#ctxMenu')) $('#ctxMenu').classList.add('hidden');
    });
    window.addEventListener('resize', () => { $('#ctxMenu').classList.add('hidden'); });

    // history
    window.addEventListener('popstate', () => {
      const path = currentHashPath();
      const index = state.hist.lastIndexOf(path);
      if (index >= 0) state.hi = index; else { state.hist.push(path); state.hi = state.hist.length - 1; }
      state.path = path;
      loadPath(path, { quiet: true });
      updateNavButtons();
    });
    window.addEventListener('hashchange', () => {
      const path = currentHashPath();
      if (path !== state.path) loadPath(path, { quiet: true });
    });

    // keyboard
    document.addEventListener('keydown', (event) => {
      const tag = (event.target.tagName || '').toLowerCase();
      const typing = tag === 'input' || tag === 'textarea' || event.target.isContentEditable;
      if (event.key === 'Escape') {
        if (!$('#preview').classList.contains('hidden')) { closePreview(); return; }
        if (!$('#modal').classList.contains('hidden')) { closeModal(); return; }
        $('#ctxMenu').classList.add('hidden');
        if (state.selectMode) clearSelection();
        closeDrawer();
        return;
      }
      if (typing) return;
      if (event.key === 'F2') { event.preventDefault(); renameSelected(); }
      else if (event.key === 'Delete') { if (state.selected.size) { event.preventDefault(); deleteSelected(); } }
      else if (event.key === 'Enter') {
        const sel = selectedEntries();
        if (sel.length === 1) { event.preventDefault(); openEntry(sel[0]); }
      } else if (event.key === 'Backspace') {
        if (state.hi > 0) { event.preventDefault(); goUp(); }
      } else if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'a') {
        event.preventDefault(); selectAllVisible();
      } else if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'c') {
        if (state.selected.size) copySelected('copy');
      } else if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'x') {
        if (state.selected.size) copySelected('move');
      } else if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'v') {
        pasteClipboard();
      }
    });
  }

  function cycleTheme() {
    const current = resolveTheme();
    state.theme = current === 'dark' ? 'light' : 'dark';
    localStorage.setItem(LS.theme, state.theme);
    applyTheme();
    render();
  }

  function openDrawer() {
    $('#mDrawer').classList.add('open');
    $('#mScrim').classList.remove('hidden');
  }

  function closeDrawer() {
    $('#mDrawer').classList.remove('open');
    $('#mScrim').classList.add('hidden');
  }

  /* -------------------------------------------------------------------- boot */

  async function boot() {
    hydrateIcons(document);
    applyTheme();
    bindEvents();
    try {
      const cfg = await api('/api/config');
      applyConfig(cfg);
      $('#mLogout')?.classList.toggle('hidden', !cfg.authRequired);
      $('#dLogout')?.classList.toggle('hidden', !cfg.authRequired);
      if (cfg.authRequired && !cfg.authed) {
        showLogin();
        $('#boot').classList.add('done');
        setTimeout(() => $('#boot').remove(), 400);
        return;
      }
      hideLogin();
      await loadPath(currentHashPath(), { replace: true, quiet: true });
      $('#boot').classList.add('done');
      setTimeout(() => $('#boot').remove(), 400);
      setInterval(refreshConfig, 15000);
    } catch (e) {
      $('#boot').innerHTML = `<div class="boot-text">无法连接到 LanDrop：${esc(e.message)}</div>`;
    }
  }

  async function refreshConfig() {
    if (document.hidden || !state.cfg || !state.cfg.authed) return;
    try {
      const cfg = await api('/api/config');
      state.cfg = cfg;
      state.readOnly = !!cfg.readOnly;
      applyAccent(cfg.accent);
      updateSpace(cfg);
      const dot = $('#dDot');
      if (dot) dot.classList.toggle('off', false);
      const conn = $('#dConn');
      if (conn) conn.textContent = '已连接';
    } catch (e) {
      const dot = $('#dDot');
      if (dot) dot.classList.add('off');
      const conn = $('#dConn');
      if (conn) conn.textContent = '连接中断';
    }
  }

  document.addEventListener('DOMContentLoaded', boot);
})();
