import React, { useEffect, useState } from 'react';
import { get, post, enc, ruDate, shiftName } from '../api.js';
import { Confirm, Empty, Loading, Modal, PersonCard, RepairModal, Stat, ctx, fail, toast, useLoad } from '../ui.jsx';

const plural = (n) => (n % 10 === 1 && n % 100 !== 11 ? 'место' : n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14) ? 'места' : 'мест');

/** Карта комнат: корпуса, этажи, кто где живёт, свободные места, ремонт. */
export default function Rooms({ canEdit = true }) {
  const [buildings, reloadB] = useLoad(() => get('/buildings'), []);
  const [code, setCode] = useState(null);
  const [rooms, setRooms] = useState(null);
  const [room, setRoom] = useState(null);
  const [filter, setFilter] = useState('all');
  const cur = code || (buildings && buildings[0] && buildings[0].code);
  const loadRooms = () => cur && get('/buildings/' + enc(cur) + '/rooms').then(setRooms).catch(fail);
  useEffect(() => { setRooms(null); loadRooms(); /* eslint-disable-next-line */ }, [cur]);
  if (!buildings) return <Loading />;
  const b = buildings.find((x) => x.code === cur) || {};
  const refresh = () => { reloadB(); loadRooms(); };

  const floors = {};
  (rooms || []).forEach((r) => {
    if (filter === 'free' && !(r.free > 0 && r.status !== 'REPAIR')) return;
    if (filter === 'repair' && r.status !== 'REPAIR') return;
    (floors[r.floor] = floors[r.floor] || []).push(r);
  });

  return (
    <>
      <div className="head">
        <div><h1>Карта комнат</h1><div className="head__sub">{canEdit ? 'Кто где живёт и где свободно. Нажмите на комнату: увидите жильцов и сможете заселить или переселить человека на свободное место' : 'Кто где живёт и где свободно. Нажмите на комнату, чтобы увидеть жильцов'}</div></div>
      </div>
      <div className="tabs tabs--box tabs--wrap">
        {buildings.map((x) => (
          <button key={x.code} className={'tab' + (x.code === cur ? ' tab--on' : '')} onClick={() => setCode(x.code)}>
            {x.code} <span className="num">{x.free} св.</span></button>
        ))}
      </div>
      <div className="stats stats--5">
        <Stat label={'Корпус ' + b.code + ' · ' + b.camp} value={b.beds} unit="мест" tone="ink" />
        <Stat label="Занято" value={b.occupied} tone="ink" />
        <Stat label="Свободно" value={b.free} cls="stat--yellow" tone="ink" />
        <Stat label="Жильцы на межвахте" value={b.away} unit="мест ждут" tone="ink" />
        <Stat label="На ремонте" value={b.repair} unit={b.repairRooms && b.repairRooms.length ? b.repairRooms.join(', ') : ''} tone={b.repair ? 'alarm' : 'ink'} />
      </div>
      <div className="card">
        <div className="card__head">
          <div><div className="card__title">{b.guest ? 'Гостевой корпус' : (b.departments || []).join(', ')}</div>
            {b.femaleFloor && <div className="cap" style={{ marginTop: 4 }}>В корпусе есть женский этаж</div>}</div>
          <div className="tabs tabs--box">
            {[['all', 'Все комнаты'], ['free', 'Со свободными местами'], ['repair', 'На ремонте']].map(([k, n]) => (
              <button key={k} className={'tab' + (filter === k ? ' tab--on' : '')} onClick={() => setFilter(k)}>{n}</button>))}
          </div>
        </div>
        <div className="legend">
          <span><i className="dot dot--occ" />занято</span><span><i className="dot dot--away" />закреплено, жилец на межвахте</span>
          <span><i className="dot dot--free" />свободно</span><span><i className="dot dot--rep" />ремонт</span>
          <span className="muted">смена комнаты подписана: день / ночь</span>
        </div>
        {!rooms ? <Loading /> : Object.keys(floors).length === 0 ? <Empty>Таких комнат нет</Empty> : Object.keys(floors).sort().map((f) => (
          <div key={f} className="floor">
            <div className="floor__t">{f} этаж{floors[f][0].femaleFloor ? ' · женский' : ''}</div>
            <div className="rooms">
              {floors[f].map((r) => (
                <button key={r.code} className={'room' + (r.status === 'REPAIR' ? ' room--rep' : r.shift === 'DAY' ? ' room--day' : r.shift === 'NIGHT' ? ' room--night' : r.shift === 'MIXED' ? ' room--mixed' : '') + (r.free > 0 && r.status !== 'REPAIR' ? ' room--free' : '')} onClick={() => setRoom(r.code)}>
                  <span className="room__n num">{r.code.split('-').slice(1).join('-')}</span>
                  <span className="room__beds">{r.beds.map((bd) => <i key={bd.code} className={'dot dot--' + ({ OCCUPIED: 'occ', AWAY: 'away', FREE: 'free', REPAIR: 'rep' })[bd.state]} />)}</span>
                  <span className="room__s">{r.status === 'REPAIR' ? 'ремонт' : r.shift === 'DAY' ? 'день' : r.shift === 'NIGHT' ? 'ночь' : r.shift === 'MIXED' ? 'смеш.' : ''}</span>
                  {r.status !== 'REPAIR' && <span className={'room__f' + (r.free > 0 ? ' room__f--yes' : '')}>{r.free > 0 ? (r.free === r.beds.length ? 'пустая' : 'своб. ' + r.free + ' из ' + r.beds.length) : 'занята'}</span>}
                </button>
              ))}
            </div>
          </div>
        ))}
      </div>
      {room && <RoomCard code={room} canEdit={canEdit} onClose={() => setRoom(null)} onChanged={refresh} />}
    </>
  );
}

function RoomCard({ code, onClose, onChanged, canEdit }) {
  const [r, reload] = useLoad(() => get('/rooms/' + enc(code)), [code]);
  const [person, setPerson] = useState(null);
  const [rep, setRep] = useState(null);
  const [hist, setHist] = useState(null);
  const [back, setBack] = useState(false);
  const [settle, setSettle] = useState(null);
  const [done, setDone] = useState(null);
  useEffect(() => { ctx.room = code; return () => { ctx.room = null; }; }, [code]);
  if (!r) return <Modal title={'Комната ' + code} onClose={onClose}><Loading /></Modal>;
  const changed = () => { reload(); onChanged(); };
  const previewRepair = () => post('/rooms/' + enc(code) + '/repair', { repair: true, apply: false }).then(setRep).catch(fail);
  // Пока открыто заселение или ремонт, окно комнаты не показываем: одно окно — один крестик.
  if (settle) return <SettleModal bed={settle} onClose={() => setSettle(null)} onDone={(d) => { setSettle(null); setDone(d); changed(); }} />;
  if (rep) return <RepairModal code={code} preview={rep} onClose={() => setRep(null)} onDone={changed} />;
  return (
    <Modal wide title={'Комната ' + r.code} onClose={onClose}
      sub={r.camp + ' · ' + r.floor + ' этаж' + (r.femaleFloor ? ' (женский)' : '') + ' · мест: ' + r.capacity + (r.shift ? ' · ' + shiftName(r.shift).toLowerCase() : '')}
      footer={canEdit && (r.status === 'REPAIR'
        ? <button className="btn btn--inverted btn--small" onClick={() => setBack(true)}>Вернуть комнату в работу</button>
        : <button className="btn btn--outline btn--small" onClick={previewRepair}>Закрыть на ремонт</button>)}>
      {r.status === 'REPAIR' && <div className="alert">Комната на ремонте: в неё никого не заселяют.</div>}
      {r.status !== 'REPAIR' && (() => { const fr = r.beds.filter((b) => b.state === 'FREE').length, occ = r.beds.filter((b) => b.occupant).length; return (
        <div className={'roomsum' + (fr ? ' roomsum--free' : '')}>Занято <b className="num">{occ}</b> из <b className="num">{r.beds.length}</b> · свободно <b className="num">{fr}</b> {plural(fr)}
          {fr > 0 && canEdit && <span> — нажмите «Заселить сюда» у свободного места</span>}</div>); })()}
      <table className="tbl">
        <thead><tr><th>Место</th><th>Сейчас живёт</th><th>Выезд</th><th>Закреплено за</th><th /></tr></thead>
        <tbody>{r.beds.map((b) => (
          <tr key={b.code}>
            <td className="place">{b.code}</td>
            <td>{b.occupant ? <button className="plain" onClick={() => setPerson(b.occupant.id)}>{b.occupant.fio}{b.occupant.kind === 'GUEST' && <small>гость</small>}</button>
              : <span className="muted">{b.state === 'FREE' ? 'свободно' : b.state === 'REPAIR' ? 'ремонт' : 'жилец на межвахте'}</span>}</td>
            <td className="num">{b.occupant ? ruDate(b.occupant.plannedOut) : ''}</td>
            <td>{b.owners.length === 0 ? <span className="muted">не закреплено</span> : b.owners.map((o) => (
              <button key={o.tab} className="plain plain--line" onClick={() => setPerson(o.tab)}>{o.fio || o.tab}</button>))}</td>
            <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>{canEdit && b.state === 'FREE' && r.status !== 'REPAIR' && <button className="btn btn--primary btn--small" style={{ marginRight: 8 }} onClick={() => setSettle(b.code)}>Заселить сюда</button>}<button className="mini" onClick={() => get('/beds/' + enc(b.code) + '/history').then((h) => setHist({ bed: b.code, rows: h })).catch(fail)}>История</button></td>
          </tr>
        ))}</tbody>
      </table>
      {person && <PersonCard id={person} canEdit={canEdit} onClose={() => setPerson(null)} onChanged={changed} />}
      {done && <Modal title={done.from ? 'Переселение выполнено' : 'Заселение выполнено'} onClose={() => setDone(null)}
        footer={<button className="btn btn--primary btn--small" onClick={() => setDone(null)}>Понятно</button>}>
        <div className="moved"><b>{done.fio}</b>
          <div className="moved__way">{done.from ? <><span className="place">{done.from}</span><span className="moved__ar">→</span></> : <span className="muted">не проживал</span>}{!done.from && <span className="moved__ar">→</span>}<span className="place place--new">{done.to}</span></div>
          <div className="cap">{done.from ? 'Старое место ' + done.from + ' освободилось.' : ''} Жилец увидит сообщение в телефоне. Запись есть в журнале правок.</div>
          {done.violations.length > 0 && <div className="alert" style={{ marginTop: 12 }}>Отступление от правил записано в журнал: {done.violations.join('; ')}</div>}</div>
      </Modal>}
      {hist && (
        <Modal title={'История места ' + hist.bed} onClose={() => setHist(null)} wide>
          {hist.rows.length === 0 ? <Empty>На этом месте ещё никто не жил</Empty> : (
            <table className="tbl"><thead><tr><th>Кто</th><th>Заезд</th><th>Выезд</th><th>Основание</th></tr></thead>
              <tbody>{hist.rows.map((h) => (<tr key={h.id}><td>{h.fio}</td><td className="num">{ruDate(h.dateIn)}</td>
                <td className="num">{h.actualOut ? ruDate(h.actualOut) : 'живёт, по плану до ' + ruDate(h.plannedOut)}</td><td className="why">{h.note}</td></tr>))}</tbody></table>
          )}
        </Modal>
      )}
      {back && <Confirm title={'Вернуть комнату ' + r.code + ' в работу?'} yes="Вернуть" onClose={() => setBack(false)}
        text="Комната снова станет доступна для заселения."
        onYes={async () => { await post('/rooms/' + enc(code) + '/repair', { repair: false, apply: true }); toast('Комната возвращена в работу'); changed(); }} />}
    </Modal>
  );
}

/** Заселение на конкретное свободное место: ищем человека по фамилии или табельному, видим, где он сейчас, и что скажут правила. */
function SettleModal({ bed, onClose, onDone }) {
  const [q, setQ] = useState('');
  const [list, setList] = useState(null);
  const [pick, setPick] = useState(null);
  const [check, setCheck] = useState(null);
  const [busy, setBusy] = useState(false);
  const [fit, setFit] = useState({});
  const bld = bed.split('-')[0];
  // Для найденных людей сразу спрашиваем правила: подходящие идут первыми, у остальных написано, что мешает.
  const rank = (p) => { const c = fit[p.id]; return p.bed === bed ? 9 : !c ? 3 : c.blocked ? 5 : c.violations.length ? 2 : 1; };
  useEffect(() => {
    if (q.trim().length < 2) { setList(null); return; }
    const id = setTimeout(() => get('/people?q=' + enc(q.trim())).then((r) => {
      const top = r.slice(0, 10); setList(top);
      top.forEach((p) => get('/beds/free?building=' + enc(bld) + '&person=' + enc(p.id)).then((fb) => setFit((f) => ({ ...f, [p.id]: fb.find((x) => x.bed === bed) || null }))).catch(() => {}));
    }).catch(fail), 250);
    return () => clearTimeout(id);
  }, [q]);
  const choose = (p) => {
    setPick(p); setCheck(null);
    get('/beds/free?building=' + enc(bed.split('-')[0]) + '&person=' + enc(p.id))
      .then((r) => setCheck(r.find((x) => x.bed === bed) || { blocked: null, violations: [] })).catch(fail);
  };
  const go = async () => {
    setBusy(true);
    try {
      const r = pick.bed ? await post('/stays/move', { personId: pick.id, bed }) : await post('/stays/place', { personId: pick.id, bed });
      toast(pick.fio + (pick.bed ? ': ' + pick.bed + ' → ' + bed : ' заселён на ' + bed));
      onDone({ fio: pick.fio, from: pick.bed, to: bed, violations: (r && r.violations) || (check && check.violations) || [] });
    } catch (e) { fail(e); }
    setBusy(false);
  };
  return (
    <Modal title={'Заселить на место ' + bed} sub="Найдите человека. Если он уже живёт в лагере, он будет переселён сюда, а старое место освободится" onClose={onClose}>
      <input className="inp" autoFocus placeholder="Фамилия, имя или табельный номер" value={q} onChange={(e) => { setQ(e.target.value); setPick(null); }} />
      {!pick && list && (list.length === 0 ? <Empty>Никого не нашли. Проверьте фамилию или табельный номер</Empty> : (
        <div className="found">{[...list].sort((a, b) => rank(a) - rank(b)).map((p) => (
          <button key={p.id} className="found__i" disabled={p.bed === bed} onClick={() => choose(p)}>
            <span><b>{p.fio}</b><small className="num">{p.id}{p.department ? ' · ' + p.department : ''}{p.shift ? ' · ' + shiftName(p.shift).toLowerCase() + ' смена' : ''}{p.kind === 'GUEST' ? ' · гость' : ''}</small>
              {fit[p.id] && (fit[p.id].blocked ? <small className="found__no">Сюда нельзя: {fit[p.id].blocked}</small> : fit[p.id].violations.length ? <small className="found__warn">Отступление: {fit[p.id].violations.join('; ')}</small> : <small className="found__ok">Подходит по правилам</small>)}</span>
            <span className="badge badge--neutral badge--plain">{p.bed ? 'живёт: ' + p.bed : 'не проживает'}</span>
            <span className="found__do">{p.bed ? 'Переселить сюда' : 'Заселить сюда'}</span>
          </button>))}</div>))}
      {!pick && !list && <div className="cap" style={{ marginTop: 12 }}>Введите хотя бы две буквы</div>}
      {pick && <div className="moved" style={{ marginTop: 16 }}>
        <b>{pick.fio}</b>
        <div className="moved__way">{pick.bed ? <span className="place">{pick.bed}</span> : <span className="muted">не проживает</span>}<span className="moved__ar">→</span><span className="place place--new">{bed}</span></div>
        {!check ? <Loading /> : check.blocked ? <div className="alert">Сюда нельзя: {check.blocked}</div>
          : check.violations.length > 0 ? <div className="alert">Отступление от правил: {check.violations.join('; ')}. Можно заселить, запись попадёт в журнал</div>
          : <div className="cap">Правила не нарушаются</div>}
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
          <button className="btn btn--outline" onClick={() => setPick(null)}>Выбрать другого</button>
          <button className="btn btn--primary" disabled={busy || !check || !!check.blocked} onClick={go}>{pick.bed ? 'Переселить сюда' : 'Заселить сюда'}</button></div>
      </div>}
    </Modal>
  );
}
