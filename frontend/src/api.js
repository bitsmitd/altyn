// Обращения к серверу. Имя пользователя уходит в заголовке X-Actor и попадает в журнал правок.

const KEY = 'altyn.session';

export function session() {
  try { return JSON.parse(localStorage.getItem(KEY)) || null; } catch { return null; }
}
export function setSession(s) {
  if (s) localStorage.setItem(KEY, JSON.stringify(s)); else localStorage.removeItem(KEY);
}

async function call(method, path, body, isForm) {
  const s = session();
  const headers = {};
  if (s && s.token) headers['X-Token'] = s.token;
  if (body && !isForm) headers['Content-Type'] = 'application/json';
  let res;
  try {
    res = await fetch('/api' + path, { method, headers, body: body ? (isForm ? body : JSON.stringify(body)) : undefined });
  } catch {
    throw new Error('Нет связи с сервером. Проверьте, что система запущена');
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { /* не JSON */ }
  // Сеанс закончился или сервер перезапущен: возвращаем на страницу входа.
  if (res.status === 401 && path !== '/login') { setSession(null); location.reload(); }
  if (!res.ok) throw new Error((data && data.message) || 'Ошибка сервера (' + res.status + ')');
  return data;
}

export const get = (path) => call('GET', path);
export const post = (path, body) => call('POST', path, body || {});
export const del = (path) => call('DELETE', path);
export const upload = (path, form) => call('POST', path, form, true);

// ---- форматирование ----
export const ruDate = (iso) => (iso ? iso.slice(8, 10) + '.' + iso.slice(5, 7) + '.' + iso.slice(0, 4) : '');
export const ruDay = (iso) => (iso ? iso.slice(8, 10) + '.' + iso.slice(5, 7) : '');
export const ruTime = (ts) => {
  if (!ts) return '';
  const d = new Date(ts);
  const p = (n) => String(n).padStart(2, '0');
  return p(d.getDate()) + '.' + p(d.getMonth() + 1) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
};
export const shiftName = (s) => (s === 'DAY' ? 'Дневная' : s === 'NIGHT' ? 'Ночная' : s === 'MIXED' ? 'Разные смены' : '');
export const addDays = (iso, n) => {
  const d = new Date(iso + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
};
export const WEEK = ['Вс', 'Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб'];
export const weekDay = (iso) => WEEK[new Date(iso + 'T00:00:00Z').getUTCDay()];
export const enc = encodeURIComponent;
/** Ссылка на скачивание файла: ключ сеанса передаётся в адресе, потому что браузер качает файл без заголовков. */
export const dl = (path) => '/api' + path + '?token=' + ((session() || {}).token || '');
