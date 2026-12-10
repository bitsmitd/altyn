import { session } from './api.js';

/**
 * Создание Google Таблицы из списка на вахту прямо из панели коменданта.
 * Всё делает браузер коменданта под его учётной записью Google: сервер приложения к Диску доступа не получает.
 * Нужен только идентификатор приложения Google (Client ID) — он не секрет.
 */
const cfg = () => Object.assign({ gsi: 'https://accounts.google.com/gsi/client', api: 'https://www.googleapis.com', sheets: 'https://sheets.googleapis.com', token: null }, window.__altynGoogle || {});
const SCOPE = 'https://www.googleapis.com/auth/drive.file';
let token = null;
let until = 0;

function loadGsi() {
  if (window.google && window.google.accounts && window.google.accounts.oauth2) return Promise.resolve();
  return new Promise((ok, no) => {
    const s = document.createElement('script');
    s.src = cfg().gsi; s.async = true;
    s.onload = () => ok();
    s.onerror = () => no(new Error('Нет связи с Google: для создания таблицы нужен интернет'));
    document.head.appendChild(s);
  });
}

/** Разрешение Google на создание файлов. Первый раз открывается окно Google, дальше разрешение действует около часа. */
export async function googleToken(clientId) {
  if (cfg().token) return cfg().token;
  if (token && Date.now() < until) return token;
  await loadGsi();
  return new Promise((ok, no) => {
    const client = window.google.accounts.oauth2.initTokenClient({
      client_id: clientId, scope: SCOPE,
      callback: (r) => {
        if (!r || r.error || !r.access_token) return no(new Error('Google не дал разрешение' + (r && r.error ? ': ' + r.error : '')));
        token = r.access_token; until = Date.now() + (Number(r.expires_in) || 3000) * 1000 - 60000;
        return ok(token);
      },
      error_callback: (e) => no(new Error(e && e.type === 'popup_closed' ? 'Окно Google закрыто без разрешения'
        : e && e.type === 'popup_failed_to_open' ? 'Браузер не дал открыть окно Google: разрешите всплывающие окна для этого сайта'
          : 'Google не дал разрешение. Проверьте идентификатор приложения и адрес сайта в его настройках')),
    });
    client.requestAccessToken();
  });
}

/** Есть ли действующее разрешение Google: тогда таблицы создаются без окна Google. */
export function googleReady() { return !!cfg().token || (!!token && Date.now() < until); }

const why = async (r) => { try { const j = await r.json(); return (j.error && j.error.message) || ''; } catch (e) { return ''; } };

/** Загружает список из папки на Google Диск как таблицу, открывает её по ссылке на чтение и возвращает ссылку. */
export async function createSheet(clientId, fileName) {
  const tok = await googleToken(clientId);
  const f = await fetch('/api/settlement/folder/file?name=' + encodeURIComponent(fileName), { headers: { 'X-Token': (session() || {}).token || '' } });
  if (!f.ok) throw new Error('Файл списка не удалось прочитать');
  const form = new FormData();
  form.append('metadata', new Blob([JSON.stringify({ name: fileName.replace(/\.xlsx?$/i, ''), mimeType: 'application/vnd.google-apps.spreadsheet' })], { type: 'application/json' }));
  form.append('file', await f.blob());
  const auth = { Authorization: 'Bearer ' + tok };
  const up = await fetch(cfg().api + '/upload/drive/v3/files?uploadType=multipart&fields=id', { method: 'POST', headers: auth, body: form });
  if (!up.ok) {
    if (up.status === 401) { token = null; until = 0; }
    throw new Error('Google не создал таблицу' + (up.status === 403 ? ': в проекте Google не включён Google Drive API' : '') + '. ' + await why(up));
  }
  const { id } = await up.json();
  const pr = await fetch(cfg().api + '/drive/v3/files/' + id + '/permissions', {
    method: 'POST', headers: { ...auth, 'Content-Type': 'application/json' }, body: JSON.stringify({ role: 'reader', type: 'anyone' }),
  });
  if (!pr.ok) throw new Error('Таблица создана на вашем Диске, но открыть доступ по ссылке не удалось. Откройте его вручную и вставьте ссылку ниже. ' + await why(pr));
  return 'https://docs.google.com/spreadsheets/d/' + id + '/edit';
}

// Колонки листа «Заезд» ищутся по заголовкам: отдел кадров может переставить их местами.
const COLS = [['tab', /таб/], ['fio', /фио|фамил/], ['sex', /^пол/], ['department', /подраздел|отдел/], ['position', /должн/], ['shift', /смен/],
  ['camp', /лагер/], ['dateIn', /заезд/], ['dateOut', /выезд/], ['note', /примеч|коммент/]];
const colName = (i) => { let s = ''; for (let n = i + 1; n > 0; n = Math.floor((n - 1) / 26)) s = String.fromCharCode(65 + ((n - 1) % 26)) + s; return s; };

/**
 * Записывает в Google Таблицу то, что комендант изменил в приложении: новые строки жильцов и даты выезда.
 * Пишет браузер коменданта под его учётной записью. Google даёт запись только в таблицы, созданные через приложение.
 */
export async function writeSheet(clientId, sheetId, sheetName, rows, changes) {
  const tok = await googleToken(clientId);
  const auth = { Authorization: 'Bearer ' + tok, 'Content-Type': 'application/json' };
  const base = cfg().sheets + '/v4/spreadsheets/' + sheetId + '/values/';
  const rng = (a1) => encodeURIComponent("'" + sheetName.replace(/'/g, "''") + "'!" + a1);
  const bad = async (r) => {
    const msg = await why(r);
    if (r.status === 401) { token = null; until = 0; return new Error('Разрешение Google истекло. Нажмите ещё раз'); }
    if (r.status === 403 && /has not been used|is disabled|not been enabled/i.test(msg)) return new Error('В проекте Google не включён Google Sheets API: включите его в Google Cloud рядом с Drive API. ' + msg);
    if (r.status === 403 || r.status === 404) return new Error('Google не дал записать в эту таблицу. Запись работает только для таблиц, созданных кнопкой «Создать таблицу» в приложении. Скопируйте строки и вставьте их вручную');
    return new Error('Google не записал изменения. ' + msg);
  };
  const g = await fetch(base + rng('A1:Z3000') + '?valueRenderOption=UNFORMATTED_VALUE', { headers: auth });
  if (!g.ok) throw await bad(g);
  const values = (await g.json()).values || [];
  let h = values.findIndex((r) => (r || []).some((c) => /таб/i.test(String(c))));
  const map = {};
  if (h >= 0) values[h].forEach((c, i) => { const v = String(c).trim().toLowerCase(); for (const [k, re] of COLS) if (map[k] == null && re.test(v)) { map[k] = i; break; } });
  if (map.tab == null) { Object.assign(map, { tab: 1, fio: 2, sex: 3, department: 4, position: 5, shift: 6, camp: 7, dateIn: 8, dateOut: 9, note: 10 }); if (h < 0) h = 0; }
  const tabOf = (r) => String((r || [])[map.tab] == null ? '' : r[map.tab]).trim();
  const have = new Set(values.slice(h + 1).map(tabOf));
  const width = Math.max(...Object.values(map)) + 1;
  const add = rows.filter((r) => !have.has(String(r.tab))).map((r) => { const line = Array(width).fill(''); Object.keys(map).forEach((k) => { if (r[k] != null) line[map[k]] = r[k]; }); return line; });
  let added = 0, changed = 0;
  if (add.length) {
    const a = await fetch(base + rng('A' + (h + 1) + ':' + colName(width - 1) + '3000') + ':append?valueInputOption=USER_ENTERED&insertDataOption=INSERT_ROWS',
      { method: 'POST', headers: auth, body: JSON.stringify({ values: add }) });
    if (!a.ok) throw await bad(a);
    added = add.length;
  }
  for (const c of changes) {
    const i = values.findIndex((r, n) => n > h && tabOf(r) === String(c.tab));
    if (i < 0 || map.dateOut == null) continue;
    const u = await fetch(base + rng(colName(map.dateOut) + (i + 1)) + '?valueInputOption=USER_ENTERED', { method: 'PUT', headers: auth, body: JSON.stringify({ values: [[c.now]] }) });
    if (!u.ok) throw await bad(u);
    changed += 1;
  }
  return { added, changed, skipped: rows.length - add.length };
}
