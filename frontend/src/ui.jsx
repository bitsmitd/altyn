import React, { useCallback, useEffect, useRef, useState } from 'react';
import Kern from './Kern.jsx';
import { get, post, shiftName } from './api.js';

/** Загрузка данных с сервера: [данные, перезагрузить, ошибка]. */
export function useLoad(fn, deps) {
  const [data, setData] = useState(null);
  const [error, setError] = useState(null);
  const seq = useRef(0);
  const reload = useCallback(() => {
    const n = ++seq.current;
    return fn().then((d) => { if (n === seq.current) { setData(d); setError(null); } })
      .catch((e) => { if (n === seq.current) setError(e.message); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);
  useEffect(() => { reload(); }, [reload]);
  return [data, reload, error];
}

// ---- сообщения ----
let pushToast = () => {};
export const toast = (text, kind, ms) => pushToast({ text, kind: kind || 'ok', ms, id: Date.now() + Math.random() });
export const fail = (e) => toast(e.message || String(e), 'err');

export function Toasts() {
  const [items, setItems] = useState([]);
  useEffect(() => {
    pushToast = (t) => {
      setItems((x) => [...x, t]);
      setTimeout(() => setItems((x) => x.filter((i) => i.id !== t.id)), t.ms || (t.kind === 'err' ? 7000 : 3500));
    };
  }, []);
  return (
    <div className="toasts" role="status" aria-live="polite">
      {items.map((t) => <div key={t.id} className={'toast toast--' + t.kind}>{t.text}</div>)}
    </div>
  );
}

export function Modal({ title, sub, onClose, children, wide, footer }) {
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div className="modal" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className={'modal__box' + (wide ? ' modal__box--wide' : '')} role="dialog" aria-modal="true" aria-label={title}>
        <div className="modal__head">
          <div>
            <div className="card__title">{title}</div>
            {sub && <div className="cap" style={{ marginTop: 4 }}>{sub}</div>}
          </div>
          <button className="x" onClick={onClose} aria-label="Закрыть">×</button>
        </div>
        <div className="modal__body">{children}</div>
        {footer && <div className="modal__foot">{footer}</div>}
      </div>
    </div>
  );
}

export function Confirm({ title, text, yes, onYes, onClose, danger }) {
  const [busy, setBusy] = useState(false);
  return (
    <Modal title={title} onClose={onClose} footer={<>
      <button className="btn btn--outline btn--small" onClick={onClose}>Отмена</button>
      <button className={'btn btn--small ' + (danger ? 'btn--inverted' : 'btn--primary')} disabled={busy}
        onClick={async () => { setBusy(true); try { await onYes(); onClose(); } catch (e) { fail(e); setBusy(false); } }}>{yes}</button>
    </>}>
      <div className="aa-body-sm" style={{ lineHeight: 1.5 }}>{text}</div>
    </Modal>
  );
}

export const Sec = ({ children }) => (
  <div className="sec"><span className="sec__t">{children}</span>
    <span className="sec__line"><i className="cross" /><i className="cross" /><i className="cross" /></span></div>
);

export const ShiftTag = ({ shift }) => (shift
  ? <span className={'tag ' + (shift === 'DAY' ? 'tag--day' : shift === 'NIGHT' ? 'tag--night' : 'tag--ghost')}>{shiftName(shift)}</span>
  : <span className="muted">—</span>);

export const Stat = ({ label, value, unit, tone, cls }) => (
  <div className={'stat ' + (cls || '')}>
    <div className="stat__label">{label}</div>
    <div className={'stat__value ' + (tone ? 'stat__value--' + tone : '')}>{value}{unit && <span className="stat__unit">{unit}</span>}</div>
  </div>
);

export const Empty = ({ children }) => <div className="empty">{children}</div>;
export const Loading = ({ error }) => <div className="empty">{error ? error : 'Загрузка…'}</div>;

export const Icon = ({ d, size = 18 }) => (
  <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    {d.split('|').map((p, i) => <path key={i} d={p} />)}
  </svg>
);
export const I = {
  upload: 'M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4|M17 8l-5-5-5 5|M12 3v12',
  grid: 'M3 3h7v7H3z|M14 3h7v7h-7z|M3 14h7v7H3z|M14 14h7v7h-7z',
  people: 'M12.5 8a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0z|M2.5 20c.6-3.4 3.2-5.5 6.5-5.5s5.9 2.1 6.5 5.5|M16 4.6a3.5 3.5 0 0 1 0 6.8|M18.5 15c1.6.9 2.7 2.6 3 5',
  log: 'M5 4h14v16H5z|M9 9h6|M9 13h6|M9 17h3',
  chart: 'M4 20V10|M10 20V4|M16 20v-7|M22 20H2',
  home: 'M3 11l9-8 9 8|M5 10v10h14V10',
  sport: 'M6 8v8|M18 8v8|M3 10v4|M21 10v4|M6 12h12',
  list: 'M8 6h13|M8 12h13|M8 18h13|M3 6h.01|M3 12h.01|M3 18h.01',
  bell: 'M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9|M10 21h4',
  file: 'M14 3H6v18h12V7z|M14 3v4h4',
  out: 'M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4|M16 17l5-5-5-5|M21 12H9',
  check: 'M5 12l5 5L20 7',
  user: 'M15.5 8a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0z|M5 20c.7-3.6 3.5-5.5 7-5.5s6.3 1.9 7 5.5',
  wrench: 'M14.5 6.5a4 4 0 0 0-5 5L4 17v3h3l5.5-5.5a4 4 0 0 0 5-5L15 12l-3-3z',
  mic: 'M9 6a3 3 0 0 1 6 0v5a3 3 0 0 1-6 0z|M5 11a7 7 0 0 0 14 0|M12 18v3',
  down: 'M12 3v12|M7 10l5 5 5-5|M5 21h14',
  send: 'M5 12h14|M13 6l6 6-6 6',
};

/**
 * Выбор места для человека: варианты системы (первый — рекомендованный) и любое свободное место вручную.
 * options — готовые варианты (из предпросмотра расселения); если не переданы, запрашиваются по текущему состоянию.
 */
export function BedPicker({ personId, fio, options, hints, onPick, onClose, title }) {
  const [sug, setSug] = useState(options ? { options, hints: hints || [] } : null);
  const [free, setFree] = useState(null);
  const [q, setQ] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!options) get('/people/' + encodeURIComponent(personId) + '/suggest').then(setSug).catch(fail);
    get('/beds/free?person=' + encodeURIComponent(personId)).then(setFree).catch(fail);
  }, [personId, options]);
  const pick = async (bed) => {
    setBusy(true);
    try { await onPick(bed); onClose(); } catch (e) { fail(e); setBusy(false); }
  };
  const k = q.trim().toLowerCase();
  const list = (free || []).filter((f) => !k || f.bed.toLowerCase().includes(k) || f.building.toLowerCase() === k);
  return (
    <Modal title={title || 'Выбор места'} sub={fio} onClose={onClose} wide>
      <div className="grp"><span>Варианты системы</span></div>
      {!sug ? <Loading /> : sug.options.length === 0 ? <Empty>Подходящих свободных мест система не нашла</Empty> : (
        <div className="opts">
          {sug.options.map((o) => (
            <button key={o.bed} className={'opt' + (o.recommended ? ' opt--rec' : '')} disabled={busy} onClick={() => pick(o.bed)}>
              <span className="opt__bed num">{o.bed}</span>
              <span className="opt__note">{o.note}{o.recommended && <span className="badge badge--norma badge--plain" style={{ marginLeft: 8 }}>Рекомендуется</span>}
                {o.violations && o.violations.length > 0 && <small>Отступление от правил: {o.violations.join('; ')}</small>}
              </span>
            </button>
          ))}
        </div>
      )}
      {sug && sug.hints && sug.hints.map((h, i) => <div key={i} className="case__hint" style={{ marginTop: 12 }}>{h}</div>)}
      <div className="grp"><span>Любое свободное место</span><span className="cap">Система проверит пол и занятость и покажет, какие правила нарушены</span></div>
      <input className="inp" placeholder="Номер места, комнаты или корпус, например П2-310" value={q} onChange={(e) => setQ(e.target.value)} />
      <div className="freelist">
        {!free ? <Loading /> : list.length === 0 ? <Empty>Свободных мест не найдено</Empty> : list.slice(0, 60).map((f) => (
          <button key={f.bed} className={'free' + (f.blocked ? ' free--no' : '')} disabled={busy || !!f.blocked} onClick={() => pick(f.bed)}>
            <b className="num">{f.bed}</b>
            <span className="cap">{f.femaleFloor ? 'женский этаж · ' : ''}{f.roomOccupied > 0 ? 'в комнате ' + f.roomOccupied + ' чел.' : 'пустая комната'}{f.roomShift ? ' · ' + shiftName(f.roomShift).toLowerCase() : ''}
              {f.blocked ? <small className="free__warn">Нельзя: {f.blocked}</small> : f.violations && f.violations.length > 0 && <small className="free__warn">Отступление от правил: {f.violations.join('; ')}</small>}</span>
          </button>
        ))}
      </div>
    </Modal>
  );
}

/** Что сейчас открыто на экране: помощник понимает «эту комнату» и «его». */
export const ctx = { room: null, person: null, personName: null, ticket: null };

/** Закрытие комнаты на ремонт: предпросмотр переселения и подтверждение. */
export function RepairModal({ code, preview, onClose, onDone, reason }) {
  const [rep, setRep] = useState(preview || null);
  useEffect(() => { if (!preview) post('/rooms/' + encodeURIComponent(code) + '/repair', { repair: true, apply: false }).then(setRep).catch((e) => { fail(e); onClose(); }); }, [code]); // eslint-disable-line
  const go = async () => {
    try {
      const x = reason !== undefined ? await post('/assistant/do', { type: 'repair', room: code, reason })
        : await post('/rooms/' + encodeURIComponent(code) + '/repair', { repair: true, apply: true });
      toast('Комната закрыта. Переселено: ' + x.moved + (x.left ? ', без места: ' + x.left : '')); onDone && onDone(); onClose();
    } catch (e) { fail(e); }
  };
  return (
    <Modal wide title={'Закрытие комнаты ' + code + ' на ремонт'} sub="Система сама подобрала новые места по правилам. Жильцы и их сменщики получат сообщения" onClose={onClose}
      footer={<><button className="btn btn--outline btn--small" onClick={onClose}>Отмена</button>
        <button className="btn btn--primary btn--small" disabled={!rep} onClick={go}>Закрыть комнату и переселить</button></>}>
      {!rep ? <Loading /> : rep.moves.length === 0 ? <Empty>В комнате никто не живёт и места ни за кем не закреплены</Empty> : (
        <table className="tbl"><thead><tr><th>Место</th><th>Кого касается</th><th>Новое место</th><th>Пояснение</th></tr></thead>
          <tbody>{rep.moves.map((m) => (
            <tr key={m.fromBed} className={m.toBed ? '' : 'warn'}>
              <td className="place">{m.fromBed}</td>
              <td>{m.people.map((p) => <div key={p.id}>{p.fio}{p.here ? '' : <small>на межвахте</small>}</div>)}</td>
              <td className={m.toBed ? 'place' : 'muted'}>{m.toBed || 'нет'}</td>
              <td className="why">{m.note}{!m.toBed && m.options.length > 0 && <div>Варианты с отступлением от правил: {m.options.map((o) => o.bed).join(', ')}. Заселите вручную из карточки человека.</div>}</td>
            </tr>))}</tbody></table>
      )}
      {rep && rep.left > 0 && <div className="alert" style={{ marginTop: 12 }}>По правилам мест хватило не всем: {rep.left} чел. останутся на своих местах в закрытой комнате, пока комендант не выберет им место вручную.</div>}
    </Modal>
  );
}

/** Карточка человека: место, сменщик, соседи, история проживания. */
export function PersonCard({ id, onClose, onChanged, canEdit }) {
  const [p, reload] = useLoad(() => get('/people/' + encodeURIComponent(id)), [id]);
  const [pickBed, setPickBed] = useState(false);
  useEffect(() => { ctx.person = id; return () => { ctx.person = null; ctx.personName = null; }; }, [id]);
  const [out, setOut] = useState(null);
  const [reason, setReason] = useState('');
  const [comment, setComment] = useState('');
  const [pre, reloadPre] = useLoad(() => (canEdit ? get('/stays/checkout-preview?person=' + encodeURIComponent(id)) : Promise.resolve(null)), [id]);
  if (!p) return <Modal title="Карточка" onClose={onClose}><Loading /></Modal>;
  const e = p.employee, g = p.guest, fio = e ? e.fio : g.fio;
  ctx.personName = fio;
  const linen = () => post('/stays/linen', { personId: id, given: !p.stay.linen }).then(() => { toast(p.stay.linen ? 'Отметка о белье снята' : 'Бельё выдано'); reload(); onChanged && onChanged(); }).catch(fail);
  const act = async (bed) => {
    const r = await post(p.stay ? '/stays/move' : '/stays/place', { personId: id, bed });
    toast((p.stay ? 'Переселён на место ' : 'Заселён на место ') + r.bed + (r.violations && r.violations.length ? '. Отступления: ' + r.violations.join('; ') : ''));
    // После переселения или заселения карточка закрывается: итог виден в сообщении внизу экрана.
    onChanged && onChanged(); onClose && onClose();
  };
  const askOut = () => { setReason(''); setComment(''); setOut(pre); };
  const checkout = async () => {
    try { await post('/stays/checkout', { personId: id, reason, comment }); toast('Выселен. Жилец получил сообщение'); setOut(null); await reload(); await reloadPre(); onChanged && onChanged(); } catch (err) { fail(err); }
  };
  const undoOut = async () => {
    try { const r = await post('/stays/checkout-undo', { personId: id }); toast('Выселение отменено, человек снова на месте ' + r.bed); await reload(); await reloadPre(); onChanged && onChanged(); } catch (err) { fail(err); }
  };
  return (
    <Modal title={fio} wide onClose={onClose}
      sub={e ? 'Таб. № ' + e.tab + ' · ' + e.department + ' · ' + e.position : 'Гость · ' + (g.org || '') + (g.purpose ? ' · ' + g.purpose : '')}
      footer={canEdit && <>
        {p.stay && <button className="btn btn--outline btn--small" onClick={linen}>{p.stay.linen ? 'Бельё выдано ✓' : 'Отметить: бельё выдано'}</button>}
        {p.stay && pre && <button className="btn btn--outline btn--small" onClick={askOut}>Выселить</button>}
        {!p.stay && pre && pre.undoBed && (pre.canUndo ? <button className="btn btn--outline btn--small" onClick={undoOut}>Отменить выселение ({pre.undoBed})</button> : <span className="cap">{pre.undoWhy}</span>)}
        <button className="btn btn--inverted btn--small" onClick={() => setPickBed(true)}>{p.stay ? 'Переселить' : 'Заселить'}</button>
      </>}>
      <div className="kv kv--4">
        <div><span className="cap">Сейчас живёт</span><b className="num">{p.stay ? p.stay.bedCode : 'не проживает'}</b></div>
        <div><span className="cap">Закреплённое место</span><b className="num">{p.ownBed ? p.ownBed.code : '—'}</b></div>
        <div><span className="cap">{e ? 'Смена' : 'Бронь'}</span><b>{e ? shiftName(e.shift) : ruD(g.dateIn) + ' – ' + ruD(g.dateOut)}</b></div>
        <div><span className="cap">Выезд по плану</span><b className="num">{p.stay ? ruD(p.stay.plannedOut) : '—'}</b></div>
        {e && <div><span className="cap">Лагерь по месту работы</span><b>{e.camp}</b></div>}
        {e && <div><span className="cap">Категория</span><b>{e.category || '—'}</b></div>}
        {p.partner && <div><span className="cap">Сменщик</span><b>{p.partner.fio || p.partner.tab}{p.partner.here ? ' (на вахте)' : ''}</b></div>}
        {p.roommates && p.roommates.length > 0 && <div><span className="cap">Соседи</span><b>{p.roommates.map((m) => m.fio).join(', ')}</b></div>}
      </div>
      {e && <Kern tab={e.tab} />}
      <div className="grp"><span>История проживания</span></div>
      {p.history.length === 0 ? <Empty>Записей нет</Empty> : (
        <table className="tbl"><thead><tr><th>Место</th><th>Заезд</th><th>Выезд</th><th>Основание</th></tr></thead><tbody>
          {p.history.map((h) => (
            <tr key={h.id}><td className="place">{h.bedCode}</td><td className="num">{ruD(h.dateIn)}</td>
              <td className="num">{h.actualOut ? ruD(h.actualOut) : 'по плану ' + ruD(h.plannedOut)}</td><td className="why">{h.note}</td></tr>
          ))}
        </tbody></table>
      )}
      {pickBed && <BedPicker personId={id} fio={fio} onPick={act} onClose={() => setPickBed(false)} title={p.stay ? 'Переселение' : 'Заселение'} />}
      {out && <Modal title={'Выселить: ' + fio + '?'} sub={'Место ' + out.bed + ' освободится сегодня'} onClose={() => setOut(null)}>
        {out.early && <div className="alert" style={{ marginBottom: 12 }}><b>Вахта ещё идёт: выезд по плану {ruD(out.plannedOut)}, осталось {out.daysLeft} дн.</b><br />После выселения человеку негде жить в лагере. Если ему нужно другое место — используйте «Переселить»</div>}
        <div className="cap" style={{ marginBottom: 8 }}>Причина. Её увидит жилец, и она попадёт в журнал</div>
        <div className="reasons2">{Object.entries(out.reasons).map(([k, n]) => (
          <button key={k} className={'tab' + (reason === k ? ' tab--on' : '')} onClick={() => setReason(k)}>{n}</button>))}</div>
        <input className="inp" style={{ marginTop: 12 }} placeholder={reason === 'OTHER' ? 'Напишите причину' : 'Пояснение (по желанию)'} value={comment} onChange={(e) => setComment(e.target.value)} />
        <ul className="cap" style={{ margin: '12px 0 0', paddingLeft: 18 }}>
          <li>Жилец получит сообщение на телефон</li>
          {out.sport > 0 && <li>Будут сняты записи на спорт: {out.sport}</li>}
          {out.requests > 0 && <li>Будут закрыты его просьбы коменданту: {out.requests}</li>}
          {out.tickets > 0 && <li>Заявки о поломках ({out.tickets}) останутся в работе: они относятся к комнате</li>}
          <li>Отменить выселение можно сегодня, пока место не занято</li>
        </ul>
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
          <button className="btn btn--outline" onClick={() => setOut(null)}>Не выселять</button>
          <button className="btn btn--primary" disabled={!reason || (reason === 'OTHER' && !comment.trim())} onClick={checkout}>Выселить</button></div>
      </Modal>}
    </Modal>
  );
}

const ruD = (iso) => (iso ? iso.slice(8, 10) + '.' + iso.slice(5, 7) + '.' + iso.slice(0, 4) : '—');
