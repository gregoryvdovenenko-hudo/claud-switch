const { app, BrowserWindow, WebContentsView, ipcMain, Notification, shell, clipboard, session, dialog, Tray, Menu } = require('electron');
const { spawn } = require('child_process');
const path = require('path');
const fs = require('fs');

const SIDEBAR = 270;
const TOP = 40;
const MAX_CHARS = 150000;
let win, store, active = null;
const views = {};
const sleep = ms => new Promise(r => setTimeout(r, ms));

const file = () => path.join(app.getPath('userData'), 'accounts.json');
function load() {
  let s;
  try { s = JSON.parse(fs.readFileSync(file(), 'utf8')); }
  catch { s = { accounts: [{ id: 'a1', name: 'Аккаунт 1', until: null }], active: 'a1' }; }
  s.settings = Object.assign({ accent: '#f2823a', bg: '#14161a', name: null, card: null, ok: '#4fbf80', wait: '#e0a030', titleA: '#ffb347', titleB: '#ff5e62' }, s.settings);
  return s;
}
function save() { fs.writeFileSync(file(), JSON.stringify(store, null, 2)); }

function getView(id) {
  if (!views[id]) {
    const v = new WebContentsView({ webPreferences: { partition: 'persist:' + id, backgroundThrottling: false } });
    const wc = v.webContents;
    wc.setUserAgent(wc.getUserAgent().replace(/Electron\/\S+\s/, '').replace(/claude-switcher\S*\s/, ''));
    wc.setWindowOpenHandler(({ url }) => {
      const host = new URL(url).hostname;
      if (/(^|\.)(claude\.ai|anthropic\.com|google\.com|apple\.com)$/.test(host)) {
        return { action: 'allow', overrideBrowserWindowOptions: { webPreferences: { partition: 'persist:' + id } } };
      }
      shell.openExternal(url);
      return { action: 'deny' };
    });
    const upd = () => { if (active === id) sendNav(); };
    ['did-navigate', 'did-navigate-in-page', 'did-start-loading', 'did-stop-loading'].forEach(ev => wc.on(ev, upd));
    attachKeys(wc);
    wc.session.on('will-download', onDownload);
    wc.loadURL('https://claude.ai');
    views[id] = v;
  }
  return views[id];
}

function layout() {
  if (!win || !active || !views[active]) return;
  const [w, h] = win.getContentSize();
  views[active].setBounds({ x: SIDEBAR, y: TOP, width: Math.max(w - SIDEBAR, 100), height: Math.max(h - TOP, 100) });
}
function show(id) {
  if (active && views[active]) views[active].setVisible(false);
  active = id; store.active = id; save();
  win.contentView.addChildView(getView(id));
  views[id].setVisible(true);
  layout();
  sendNav();
}
function push() { win.webContents.send('state', store); }

function checkTimers() {
  const now = Date.now(); let changed = false;
  for (const a of store.accounts) {
    if (a.until && a.until <= now) {
      new Notification({ title: 'Лимит сброшен', body: a.name + ' снова доступен' }).show();
      a.until = null; a.auto = false; changed = true;
    }
  }
  if (changed) { save(); push(); }
}

// ---- Навигация (назад/вперёд) и горячие клавиши ----
function sendNav() {
  if (!win || win.isDestroyed() || win.webContents.isDestroyed()) return;
  const v = views[active];
  if (!v || v.webContents.isDestroyed()) return;
  const wc = v.webContents;
  let host = '';
  try { host = new URL(wc.getURL()).host; } catch {}
  win.webContents.send('nav', { back: wc.navigationHistory.canGoBack(), fwd: wc.navigationHistory.canGoForward(), host, loading: wc.isLoading() });
}
function navCmd(cmd) {
  const v = views[active]; if (!v) return;
  const wc = v.webContents;
  if (cmd === 'back' && wc.navigationHistory.canGoBack()) wc.navigationHistory.goBack();
  else if (cmd === 'fwd' && wc.navigationHistory.canGoForward()) wc.navigationHistory.goForward();
  else if (cmd === 'reload') wc.reload();
  else if (cmd === 'home') wc.loadURL('https://claude.ai');
}
function attachKeys(wc) {
  wc.on('before-input-event', (e, i) => {
    if (i.type !== 'keyDown') return;
    if ((i.control || i.meta) && !i.alt && !i.shift && /^[1-9]$/.test(i.key)) {
      const a = store.accounts[Number(i.key) - 1];
      if (a) { e.preventDefault(); show(a.id); push(); }
    } else if ((i.control || i.meta) && ['=', '+', '-', '0'].includes(i.key)) {
      e.preventDefault();
      const t = views[active] && views[active].webContents;
      if (t) t.setZoomLevel(i.key === '0' ? 0 : t.getZoomLevel() + (i.key === '-' ? -0.5 : 0.5));
    } else if (i.alt && i.key === 'ArrowLeft') { e.preventDefault(); navCmd('back'); }
    else if (i.alt && i.key === 'ArrowRight') { e.preventDefault(); navCmd('fwd'); }
  });
}

// ---- Запуск отдельного окна Claude Desktop под аккаунт ----
function findClaude() {
  if (store.claudePath && fs.existsSync(store.claudePath)) return store.claudePath;
  const L = process.env.LOCALAPPDATA || '', P = process.env.ProgramFiles || 'C:\\Program Files';
  const c = [];
  try {
    const root = path.join(L, 'AnthropicClaude');
    fs.readdirSync(root).filter(n => /^app-/.test(n)).sort((a, b) => a.localeCompare(b, undefined, { numeric: true })).reverse()
      .forEach(n => c.push(path.join(root, n, 'claude.exe')));
    c.push(path.join(root, 'claude.exe'));
  } catch {}
  c.push(path.join(L, 'Programs', 'Claude', 'Claude.exe'), path.join(P, 'Claude', 'Claude.exe'));
  return c.find(p => fs.existsSync(p)) || null;
}
function tryRun(exe, args, via) {
  return new Promise(res => {
    const q = s => '"' + s + '"';
    let c;
    try {
      c = via === 'start'
        ? spawn('cmd.exe', ['/c', 'start', '""', q(exe), ...args.map(q)], { detached: true, stdio: 'ignore', windowsVerbatimArguments: true, windowsHide: true })
        : spawn(exe, args, { detached: true, stdio: 'ignore' });
    } catch (e) { return res({ ok: false, err: e.code || e.message }); }
    c.once('spawn', () => { c.unref(); res({ ok: true }); });
    c.once('error', e => res({ ok: false, err: e.code || e.message }));
  });
}
// Запуск установленного из Microsoft Store (MSIX) приложения с аргументами
function tryAppx(dir) {
  return new Promise(res => {
    const d = dir.replace(/'/g, "''");
    const script =
      "$p=Get-AppxPackage | Where-Object { $_.Name -like '*Claude*' -and $_.Name -notlike '*Code*' } | Select-Object -First 1;" +
      "if(!$p){exit 2};" +
      "$id=(Get-AppxPackageManifest $p).Package.Applications.Application.Id | Select-Object -First 1;" +
      "Start-Process ('shell:AppsFolder\\' + $p.PackageFamilyName + '!' + $id) -ArgumentList '--user-data-dir=\"" + d + "\"'";
    let c;
    try { c = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], { stdio: 'ignore', windowsHide: true }); }
    catch (e) { return res({ ok: false, err: e.code || e.message }); }
    const t = setTimeout(() => { try { c.kill(); } catch {} res({ ok: false, err: 'таймаут' }); }, 20000);
    c.once('error', e => { clearTimeout(t); res({ ok: false, err: e.code || e.message }); });
    c.once('exit', code => { clearTimeout(t); res(code === 0 ? { ok: true } : { ok: false, err: code === 2 ? 'пакет Claude из Store не найден' : 'код ' + code }); });
  });
}
async function launchDesktop(id, pick) {
  const dir = path.join(process.env.LOCALAPPDATA || app.getPath('userData'), 'ClaudeSwitcherProfiles', id);
  try { fs.mkdirSync(dir, { recursive: true }); } catch {}
  const args = ['--user-data-dir=' + dir];
  const errs = [];

  let exe = pick ? null : findClaude();
  if (pick) {
    const r = await dialog.showOpenDialog(win, { title: 'Где находится Claude.exe?', filters: [{ name: 'Claude.exe', extensions: ['exe'] }], properties: ['openFile'] });
    if (r.canceled || !r.filePaths[0]) return { ok: false, err: 'Путь к Claude.exe не выбран.' };
    exe = r.filePaths[0];
  }
  if (exe) {
    for (const via of ['direct', 'start']) {
      const r = await tryRun(exe, args, via);
      if (r.ok) { store.claudePath = exe; save(); return { ok: true }; }
      errs.push((via === 'direct' ? 'напрямую' : 'через оболочку') + ': ' + r.err);
    }
  }
  if (!pick) {
    const r = await tryAppx(dir);
    if (r.ok) return { ok: true };
    errs.push('через Microsoft Store: ' + r.err);
  }
  store.claudePath = null; save();
  return { ok: false, err: 'Не удалось запустить' + (exe ? ' (' + exe + ')' : ' (Claude.exe не найден)') + '. ' + errs.join('; ') + '.', canPick: true };
}

// ---- Загрузки: прогресс, оставшееся время, сигнал ----
function banner(text) {
  if (!win || win.isDestroyed()) return;
  win.webContents.executeJavaScript(`(() => {
    let d = document.getElementById('dl');
    if (!d) { d = document.createElement('div'); d.id = 'dl'; document.body.appendChild(d);
      d.style.cssText = 'position:fixed;top:0;right:0;height:40px;line-height:40px;padding:0 14px;background:#222;color:#fff;font:13px sans-serif;z-index:9999'; }
    d.onclick = () => { d.style.display = 'none'; };
    d.textContent = ${JSON.stringify(text)}; d.style.display = d.textContent ? 'block' : 'none';
  })()`).catch(() => {});
}
function onDownload(_e, item) {
  item.setSaveDialogOptions({ title: 'Куда сохранить файл?', defaultPath: path.join(app.getPath('downloads'), item.getFilename()) });
  let start = 0;
  const name = () => path.basename(item.getSavePath() || item.getFilename());
  item.on('updated', (_ev, st) => {
    if (!item.getSavePath()) return;
    if (!start) start = Date.now();
    if (st === 'interrupted') return banner('⚠ ' + name() + ': загрузка прервалась');
    const got = item.getReceivedBytes(), total = item.getTotalBytes(), sec = (Date.now() - start) / 1000;
    let text = '⬇ ' + name() + ': ';
    if (total > 0 && got > 0 && sec > 0.5) {
      const left = Math.ceil((total - got) / (got / sec));
      text += Math.floor(got / total * 100) + '%, осталось ~' + (left >= 60 ? Math.ceil(left / 60) + ' мин' : left + ' сек');
      win.setProgressBar(got / total);
    } else text += 'скачивается… ' + (got / 1048576).toFixed(1) + ' МБ';
    banner(text);
  });
  item.once('done', (_ev, state) => {
    win.setProgressBar(-1);
    if (state === 'cancelled') return banner('');
    const ok = state === 'completed', target = item.getSavePath();
    banner((ok ? '✔ Скачано: ' : '✖ Не скачалось: ') + name() + '  (нажми, чтобы закрыть)');
    const n = new Notification({ title: ok ? 'Файл скачан' : 'Загрузка не удалась', body: name() });
    if (ok) n.on('click', () => shell.showItemInFolder(target));
    n.show();
    shell.beep();
  });
}

// ---- «Подхватить чат» ----
async function fetchChat(id) {
  const m = views[id].webContents.getURL().match(/\/chat\/([0-9a-f-]{36})/);
  if (!m) return '';
  const orgs = await getJSON(id, '/api/organizations');
  const chats = orgs.filter(o => (o.capabilities || []).includes('chat'));
  for (const org of chats.length ? chats : orgs) {
    let c;
    try { c = await getJSON(id, '/api/organizations/' + org.uuid + '/chat_conversations/' + m[1] + '?tree=True&rendering_mode=messages&render_all_tools=true'); }
    catch { continue; }
    const byId = new Map(c.chat_messages.map(x => [x.uuid, x]));
    let list = [];
    for (let x = byId.get(c.current_leaf_message_uuid); x; x = byId.get(x.parent_message_uuid)) list.unshift(x);
    if (!list.length) list = c.chat_messages;
    return list.map(x => {
      const parts = (x.content || []).map(b => {
        if (b.type === 'text') return b.text;
        const i = b.type === 'tool_use' && b.input;
        const body = i && (i.file_text || i.content || i.new_str || i.command || i.code);
        return body ? '[' + b.name + ' ' + (i.path || i.title || '') + ']\n' + body : '';
      });
      for (const a of x.attachments || []) parts.push('[Вложение ' + (a.file_name || '') + ']\n' + (a.extracted_content || ''));
      for (const f of x.files || []) parts.push('[Файл «' + f.file_name + '» не перенесён, прикрепи заново]');
      return (x.sender === 'human' ? 'Пользователь: ' : 'Claude: ') + parts.filter(Boolean).join('\n');
    }).join('\n\n');
  }
  return '';
}
function extractChat() {
  const sel = '[data-testid="user-message"], .font-claude-response, [class*="font-claude-response"]';
  let nodes = [...document.querySelectorAll(sel)];
  nodes = nodes.filter(n => !nodes.some(m => m !== n && m.contains(n)));
  const out = [];
  for (const n of nodes) {
    const isUser = n.matches('[data-testid="user-message"]');
    const t = (n.innerText || '').trim();
    if (t) out.push((isUser ? 'Пользователь: ' : 'Claude: ') + t);
  }
  if (out.length) return out.join('\n\n');
  const m = document.querySelector('main');
  return m ? m.innerText : '';
}
function focusComposer() {
  const el = document.querySelector('div[contenteditable="true"]');
  if (el) { el.focus(); return true; }
  return false;
}
function clickSend() {
  const b = document.querySelector('button[aria-label*="Send" i], button[aria-label*="Отправ" i]');
  if (b && !b.disabled) { b.click(); return true; }
  return false;
}

// Меню: в какой чат второго аккаунта переносить
async function pickChat(id) {
  let chats = [];
  try {
    const orgs = await getJSON(id, '/api/organizations');
    const org = orgs.find(o => (o.capabilities || []).includes('chat')) || orgs[0];
    const list = await getJSON(id, '/api/organizations/' + org.uuid + '/chat_conversations');
    chats = list.sort((a, b) => String(b.updated_at).localeCompare(String(a.updated_at))).slice(0, 25);
  } catch {}
  return new Promise(res => {
    const items = [{ label: '➕ Новый чат', click: () => res('https://claude.ai/new') }, { type: 'separator' }];
    for (const c of chats) items.push({ label: (c.name || 'Без названия').slice(0, 60).replace(/&/g, '&&'), click: () => res('https://claude.ai/chat/' + c.uuid) });
    if (!chats.length) items.push({ label: 'Список чатов не загрузился', enabled: false });
    items.push({ type: 'separator' }, { label: 'Отмена', click: () => res(null) });
    // callback срабатывает и после выбора пункта, поэтому даём click отработать первым
    Menu.buildFromTemplate(items).popup({ window: win, callback: () => setTimeout(() => res(null), 200) });
  });
}

async function handoff(toId) {
  const from = active;
  if (!from || from === toId) return { ok: false, err: 'Выбери другой аккаунт.' };
  let text = '';
  try { text = await fetchChat(from); } catch {}
  if (!text) try { text = await views[from].webContents.executeJavaScript('(' + extractChat.toString() + ')()'); }
  catch { return { ok: false, err: 'Не получилось прочитать чат на текущем аккаунте.' }; }
  if (!text || text.trim().length < 20) return { ok: false, err: 'Не нашёл переписку. Открой нужный чат на текущем аккаунте и попробуй снова.' };

  let note = '';
  if (text.length > MAX_CHARS) { text = text.slice(-MAX_CHARS); note = '(Начало переписки обрезано из-за размера, ниже — последняя часть.)\n'; }
  const prompt =
    'Это продолжение разговора из другого аккаунта: там закончился лимит. Ниже вся переписка. ' +
    'Прочитай её и продолжи ровно с того места, где остановились: доделай последний незавершённый ответ или задачу. ' +
    'Ничего заново не пересказывай.\n' + note + '\n=== ПЕРЕПИСКА ===\n' + text + '\n=== КОНЕЦ ПЕРЕПИСКИ ===\n\nПродолжай.';

  const url = await pickChat(toId);
  if (!url) return { ok: false, err: 'Перенос отменён.' };
  show(toId); push();
  const wc = getView(toId).webContents;
  try { await wc.loadURL(url); } catch {}
  let ready = false;
  for (let i = 0; i < 30 && !ready; i++) {
    try { ready = await wc.executeJavaScript('!!document.querySelector(\'div[contenteditable="true"]\')'); } catch {}
    if (!ready) await sleep(500);
  }
  if (!ready) return { ok: false, err: 'На втором аккаунте не нашёл поле ввода. Скорее всего, там не выполнен вход: войди и попробуй ещё раз.' };

  const prev = clipboard.readText();
  clipboard.writeText(prompt);
  await wc.executeJavaScript('(' + focusComposer.toString() + ')()');
  wc.focus();
  wc.paste();
  await sleep(Math.min(800 + prompt.length / 150, 5000));
  clipboard.writeText(prev);

  let sent = false;
  for (let i = 0; i < 20 && !sent; i++) {
    try { sent = await wc.executeJavaScript('(' + clickSend.toString() + ')()'); } catch {}
    if (!sent) await sleep(500);
  }
  if (!sent) for (const type of ['keyDown', 'char', 'keyUp']) wc.sendInputEvent({ type, keyCode: 'Return' });
  return { ok: true };
}


// ---- Расход лимита (внутренний запрос claude.ai, тот же, что использует сам сайт) ----
const samples = {};
async function getJSON(id, p) {
  const v = views[id];
  if (v && !v.webContents.isDestroyed() && /^https:\/\/claude\.ai/.test(v.webContents.getURL())) {
    return v.webContents.executeJavaScript(
      'fetch(' + JSON.stringify(p) + ',{credentials:"include",headers:{accept:"application/json"}}).then(r=>r.ok?r.json():Promise.reject(new Error("HTTP "+r.status)))');
  }
  const ses = session.fromPartition('persist:' + id);
  const ua = ses.getUserAgent().replace(/Electron\/\S+\s/, '').replace(/claude-switcher\S*\s/, '');
  const r = await ses.fetch('https://claude.ai' + p, { credentials: 'include', headers: { accept: 'application/json', 'user-agent': ua } });
  if (!r.ok) throw new Error('HTTP ' + r.status);
  return r.json();
}
const win_ = x => (x && typeof x.utilization === 'number')
  ? { pct: Math.min(100, Math.max(0, x.utilization)), resets: x.resets_at ? Date.parse(x.resets_at) : null } : null;

async function pollUsage(id) {
  const a = store.accounts.find(x => x.id === id); if (!a) return;
  try {
    const orgs = await getJSON(id, '/api/organizations');
    const org = orgs.find(o => Array.isArray(o.capabilities) && o.capabilities.includes('chat')) || orgs[0];
    const u = await getJSON(id, '/api/organizations/' + org.uuid + '/usage');
    const now = Date.now();
    const five = win_(u.five_hour), week = win_(u.seven_day);
    let rate = null, etaMs = null;
    if (five) {
      const arr = samples[id] = (samples[id] || []).filter(s => s.resets && five.resets && Math.abs(s.resets - five.resets) < 120000);
      arr.push({ t: now, pct: five.pct, resets: five.resets });
      if (arr.length > 60) arr.shift();
      const recent = arr.filter(s => now - s.t <= 30 * 60000);
      const dh = (recent[recent.length - 1].t - recent[0].t) / 3600000;
      if (dh >= 0.1) rate = Math.max(0, (recent[recent.length - 1].pct - recent[0].pct) / dh);
      else if (five.resets && five.pct > 0) {
        const el = (now - (five.resets - 5 * 3600000)) / 3600000;
        if (el > 0.05) rate = five.pct / el;
      }
      if (rate && rate > 0.3 && five.pct < 100) etaMs = (100 - five.pct) / rate * 3600000;
    }
    const hit = [five, week].filter(x => x && x.pct >= 99.5 && x.resets && x.resets > now);
    if (hit.length) { a.until = Math.max(...hit.map(x => x.resets)); a.auto = true; }
    else if (a.auto) { a.until = null; a.auto = false; }
    a.usage = { t: now, five, week, rate, etaMs };
  } catch (e) {
    a.usage = { t: Date.now(), err: String(e.message || e) };
  }
}
let polling = false;
async function pollAll() {
  if (polling || !store) return;
  polling = true;
  try { for (const a of [...store.accounts]) await pollUsage(a.id); save(); push(); } finally { polling = false; }
}

let tray, quitting = false;
function reveal() { win.show(); if (win.isMinimized()) win.restore(); win.focus(); }
function setupTray() {
  // portable-версия распаковывается во временную папку, поэтому в автозапуск пишем путь к самому exe
  const login = { path: process.env.PORTABLE_EXECUTABLE_FILE || process.execPath, args: ['--hidden'] };
  const auto = on => { store.autostart = on; save(); app.setLoginItemSettings({ openAtLogin: on, ...login }); };
  if (app.isPackaged) auto(store.autostart !== false);
  tray = new Tray(path.join(__dirname, 'icon.ico'));
  tray.setToolTip('Claude Switcher');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: 'Открыть', click: reveal },
    { label: 'Запускать вместе с Windows', type: 'checkbox', checked: store.autostart !== false, click: m => auto(m.checked) },
    { label: 'Выход', click: () => app.quit() }
  ]));
  tray.on('click', reveal);
}
app.on('before-quit', () => { quitting = true; });
if (!app.requestSingleInstanceLock()) app.exit();
app.on('second-instance', () => win && reveal());

app.whenReady().then(() => {
  store = load();
  win = new BrowserWindow({
    show: !process.argv.includes('--hidden'),
    width: 1280, height: 860, minWidth: 800, minHeight: 500,
    title: 'Claude Switcher v1.3.2', backgroundColor: '#14161a', autoHideMenuBar: true,
    icon: path.join(__dirname, 'icon.ico'),
    webPreferences: { preload: path.join(__dirname, 'preload.js') }
  });
  win.loadFile('index.html');
  setupTray();
  win.on('close', e => { if (!quitting) { e.preventDefault(); win.hide(); } });
  win.on('resize', layout);
  win.on('app-command', (e, cmd) => { if (cmd === 'browser-backward') navCmd('back'); else if (cmd === 'browser-forward') navCmd('fwd'); });
  attachKeys(win.webContents);
  win.webContents.on('did-finish-load', () => {
    push();
    show(store.accounts.find(a => a.id === store.active) ? store.active : store.accounts[0].id);
  });
  setInterval(checkTimers, 3000);
  setTimeout(pollAll, 4000);
  setInterval(pollAll, 60000);
  ipcMain.on('refresh', () => pollAll());

  ipcMain.on('select', (_, id) => { show(id); push(); setTimeout(() => pollUsage(id).then(() => { save(); push(); }), 3500); });
  ipcMain.on('add', () => {
    const id = 'a' + Date.now();
    store.accounts.push({ id, name: 'Аккаунт ' + (store.accounts.length + 1), until: null });
    save(); show(id); push();
  });
  ipcMain.on('rename', (_, id, name) => {
    const a = store.accounts.find(x => x.id === id);
    if (a && name.trim()) { a.name = name.trim(); save(); }
    push();
  });
  ipcMain.on('timer', (_, id, until) => {
    const a = store.accounts.find(x => x.id === id); if (a) { a.until = until; save(); push(); }
  });
  ipcMain.on('settings', (_, s) => { Object.assign(store.settings, s); save(); push(); });
  ipcMain.on('remove', (_, id) => {
    if (store.accounts.length < 2) return;
    store.accounts = store.accounts.filter(x => x.id !== id);
    if (views[id]) {
      win.contentView.removeChildView(views[id]);
      views[id].webContents.session.clearStorageData();
      views[id].webContents.close(); delete views[id];
    }
    delete samples[id];
    if (active === id) { active = null; show(store.accounts[0].id); }
    save(); push();
  });
  ipcMain.handle('handoff', (_, id) => handoff(id));
  ipcMain.handle('launch', (_, id, pick) => launchDesktop(id, pick));
  ipcMain.on('nav', (_, cmd) => navCmd(cmd));
});
app.on('window-all-closed', () => app.quit());
