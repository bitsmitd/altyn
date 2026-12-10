import React, { useState } from 'react';
import { get } from './api.js';
import { writeSheet } from './google.js';
import { fail, toast, useLoad } from './ui.jsx';

const LINE = (r) => ['', r.tab, r.fio, r.sex, r.department, r.position || '', r.shift, r.camp, r.dateIn, r.dateOut, r.note].join('\t');
const copyText = async (text) => {
  try { if (navigator.clipboard && window.isSecureContext) { await navigator.clipboard.writeText(text); return true; } } catch (e) { /* запасной способ ниже */ }
  const ta = document.createElement('textarea');
  ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
  document.body.appendChild(ta); ta.select();
  let ok = false;
  try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
  document.body.removeChild(ta);
  return ok;
};

/**
 * Комендант добавил жильца или изменил дату выезда в приложении, а в таблице отдела кадров этого нет.
 * Правка коменданта главнее: её можно записать в Google Таблицу одной кнопкой или скопировать строки для Excel.
 */
export default function SheetGap({ canEdit = true }) {
  const [d, reload] = useLoad(() => get('/settlement/missing').catch(() => null), []);
  const [busy, setBusy] = useState(false);
  if (!d || (!d.rows.length && !d.changes.length)) return null;
  const all = [...d.rows.map((r) => ({ ...r, isRow: true })), ...d.changes];
  const google = all.filter((x) => x.google);
  const clientId = (() => { try { return localStorage.getItem('altyn.gcid') || ''; } catch (e) { return ''; } })() || d.googleClientId || '';
  const url = (google[0] || {}).url;
  const write = async () => {
    setBusy(true);
    try {
      const groups = {};
      google.forEach((x) => { const k = x.sheetId + '|' + x.sheet; (groups[k] = groups[k] || { id: x.sheetId, sheet: x.sheet, rows: [], changes: [] })[x.isRow ? 'rows' : 'changes'].push(x); });
      let added = 0, changed = 0;
      for (const g of Object.values(groups)) { const r = await writeSheet(clientId, g.id, g.sheet, g.rows, g.changes); added += r.added; changed += r.changed; }
      toast('Записано в Google Таблицу: строк добавлено ' + added + ', дат изменено ' + changed + '. Приложение сверится с таблицей в течение минуты');
      [8000, 25000, 60000].forEach((ms) => setTimeout(reload, ms));
    } catch (e) { fail(e); } finally { setBusy(false); }
  };
  const copy = () => copyText(d.rows.map(LINE).join('\n')).then((ok) => toast(ok ? 'Строки скопированы. Вставьте их в конец листа «' + (d.rows[0].sheet || 'Заезд') + '»' : 'Браузер не дал скопировать', ok ? undefined : 'err'));
  return (
    <div className="card">
      <div className="row row--wrap"><div className="card__title">Таблица отстала от приложения</div><span className="badge badge--pending">{all.length}</span></div>
      <div className="cap" style={{ marginTop: 4 }}>Это ваши изменения, которых нет в таблице отдела кадров. Правка коменданта главнее: внесите её в таблицу, чтобы у отдела кадров были те же данные.{google.length > 0 ? ' Сервер в таблицу не пишет — запись идёт из вашего браузера под вашей учётной записью Google' : ''}</div>
      <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Человек</th><th>Что не совпадает</th><th>Список</th></tr></thead>
        <tbody>{all.map((x) => (<tr key={(x.isRow ? 'r' : 'c') + x.tab}>
          <td>{x.fio}<small className="num">Таб. № {x.tab} · место {x.bed}</small></td>
          <td>{x.isRow ? <>В таблице нет строки<small>заселён {x.dateIn}{x.dateOut ? ', выезд ' + x.dateOut : ''}</small></> : <>Дата выезда<small>в таблице {x.was} → в приложении <b>{x.now}</b></small></>}</td>
          <td>{x.list}<small>{x.google ? 'Google Таблица · лист «' + x.sheet + '»' : 'файл Excel в папке'}</small></td></tr>))}</tbody></table>
      {canEdit && <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 12, alignItems: 'center' }}>
        {google.length > 0 && clientId && <button className="btn btn--primary btn--small" disabled={busy} onClick={write}>{busy ? 'Записываю…' : 'Записать в Google Таблицу'}</button>}
        {d.rows.length > 0 && <button className="btn btn--outline btn--small" onClick={copy}>Скопировать строки</button>}
        {url && <a className="link" href={url} target="_blank" rel="noreferrer">Открыть таблицу</a>}
        <button className="link" onClick={reload}>Сверить ещё раз</button>
      </div>}
      {google.length > 0 && !clientId && <div className="cap" style={{ marginTop: 8 }}>Чтобы записывать одной кнопкой, укажите идентификатор приложения Google в разделе «Расселение»</div>}
      {google.length < all.length && <div className="cap" style={{ marginTop: 8 }}>Файл Excel приложение не меняет.{d.rows.some((x) => !x.google) ? ' Скопируйте строки и вставьте их в конец листа «Заезд».' : ''}{d.changes.some((x) => !x.google) ? ' Дату выезда поправьте в файле вручную.' : ''} Как только файл совпадёт с приложением, запись отсюда исчезнет</div>}
    </div>
  );
}
