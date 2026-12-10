import React, { useEffect, useState } from 'react';
import { get, post, ruDate, ruDay } from '../api.js';
import { Empty, Loading, Modal, PersonCard, Stat, fail, toast, useLoad } from '../ui.jsx';
import SheetGap from '../SheetGap.jsx';

const LIST = {
  TODAY: ['pending', 'На сегодня'],
  MISSED: ['avariya', 'Пропущен'],
  CHANGED: ['avariya', 'Изменён'],
  DRAFT: ['neutral', 'Черновик'],
};

/** Дела коменданта на сегодня: кого заселить, кого выселить, какие списки не разобраны. */
export default function Todo({ onChanged }) {
  let [d, reload, err] = useLoad(() => get('/todo'), []);
  const [person, setPerson] = useState(null);
  const [busy, setBusy] = useState(null);
  const [lim, setLim] = useState(30);
  const [q, setQ] = useState('');
  const [reset, setReset] = useState(false);
  const [dropSheets, setDropSheets] = useState(true);
  const [resetting, setResetting] = useState(false);
  // Ближайшая нехватка мест по будущим спискам: считается один раз при открытии, а не каждые 10 секунд.
  const [fc, setFc] = useState(null);
  useEffect(() => { get('/forecast/decisions').then(setFc).catch(() => {}); }, []);
  useEffect(() => { const id = setInterval(reload, 10000); return () => clearInterval(id); }, []);
  if (!d) return <Loading error={err} />;

  const open = (id) => { location.hash = '#/settlement/' + id; };
  const take = (l) => {
    if (l.draft && l.runId) return open(l.runId);
    setBusy(l.name);
    return post('/settlement/folder/take', { name: l.name }).then((r) => open(r.id)).catch(fail).finally(() => setBusy(null));
  };
  const changed = () => { reload(); onChanged && onChanged(); };
  // Один поиск на все списки «Дел»: ФИО, табельный номер или место.
  const needle = q.trim().toLowerCase();
  const hit = (p) => !needle || [p.fio, p.id, p.personId, p.bed].some((x) => x && String(x).toLowerCase().includes(needle));
  const allNotes = d.notes || [];
  const total = { settle: d.settle.length, leave: d.leaveToday.length };
  const people = allNotes.length + d.settle.length + d.leaveToday.length + d.overdue.length;
  const notes = allNotes.filter(hit);
  d = { ...d, settle: d.settle.filter(hit), leaveToday: d.leaveToday.filter(hit), overdue: d.overdue.filter(hit) };
  const overdueN = needle ? d.overdue.length : d.overdueTotal;
  const found = notes.length + d.settle.length + d.leaveToday.length + d.overdue.length;
  const noteAct = (n) => {
    const a = n.action;
    setBusy('n' + n.id);
    const run = a.type === 'MOVE' ? post('/stays/move', { personId: n.personId, bed: a.bed })
      : a.type === 'PLACE' ? post('/stays/place', { personId: n.personId, bed: a.bed })
      : post('/todo/note/unpin', { id: n.id });
    return run.then(() => { toast(a.type === 'MOVE' ? 'Переселён на место ' + a.bed : a.type === 'PLACE' ? 'Заселён на место ' + a.bed : 'Закрепление сменщика снято'); changed(); })
      .catch(fail).finally(() => setBusy(null));
  };
  const noteDone = (n) => post('/todo/note/done', { id: n.id }).then(() => { toast('Отмечено как разобранное'); changed(); }).catch(fail);
  const doReset = async () => {
    setResetting(true);
    try {
      const r = await post('/admin/reset', { sheets: dropSheets });
      toast('Данные сброшены к исходным' + (r.sheetsRemoved ? '. Отключено Google Таблиц: ' + r.sheetsRemoved : ''));
      setReset(false); changed();
    } catch (e) { fail(e); } finally { setResetting(false); }
  };
  const waiting = d.tickets + d.requests;
  const clear = !total.settle && !total.leave && !d.overdueTotal && !d.lists.length && !waiting && !allNotes.length;

  return (
    <>
      <div className="head"><div><h1>Дела на сегодня</h1>
        <div className="head__sub">{ruDate(d.today)} · всё, что ждёт решения коменданта, в одном списке</div></div>
        <div className="head__actions">
          <button className="btn btn--outline btn--danger" onClick={() => setReset(true)}>Сбросить всё</button>
          <a className="btn btn--primary" href="#/settlement">Загрузить список</a></div></div>

      <div className="stats stats--4">
        <Stat label="Нужно заселить" value={total.settle} unit="чел." tone={total.settle ? 'alarm' : ''} />
        <Stat label="Выезжают сегодня" value={total.leave} unit="чел." />
        <Stat label="Выезд просрочен" value={d.overdueTotal} unit="чел." tone={d.overdueTotal ? 'alarm' : ''} />
        <Stat label="Ждут ответа" value={waiting} unit="обращ." />
      </div>

      {fc && fc.firstShortage && (() => { const best = (fc.decisions || []).find((x) => x.recommended); return (
        <div className="card fcnote">
          <div><b>Заранее: {ruDate(fc.firstShortage)} не хватит мест.</b> По будущим спискам без места останутся {fc.unplaced} чел.
            {best && <> Совет системы: {best.title.charAt(0).toLowerCase() + best.title.slice(1)} — тогда {best.unplaced ? 'останется ' + best.unplaced : 'места хватит всем'}.</>}</div>
          <a className="btn btn--outline btn--small" href="#/forecast">Открыть прогноз</a>
        </div>); })()}

      {clear && <div className="card"><Empty>Всё разобрано: заселять и выселять сегодня некого</Empty></div>}

      {d.lists.length > 0 && <div className="card">
        <div className="row row--wrap"><div className="card__title">Списки отдела кадров</div>
          <span className="cap">расселяйте по порядку дат</span></div>
        {d.missed > 0 && <div className="alert" style={{ marginTop: 12 }}>
          <b>Пропущено списков: {d.missed}.</b> Дата в системе ушла вперёд, а эти списки не расселены: люди из них числятся по старым данным. {d.lists.some((l) => l.blockedBy)
            ? 'Список на дату раньше уже применённого расселить нельзя: откройте его и сверьте людей вручную'
            : 'Начните с самого раннего'}</div>}
        <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Список</th><th>Дата</th><th>Заезд</th><th>Выезд</th><th>Состояние</th><th /></tr></thead>
          <tbody>{d.lists.map((l) => (<tr key={l.name}>
            <td>{l.name}</td><td className="num">{ruDate(l.date)}</td><td className="num">{l.arrivals}</td><td className="num">{l.departures}</td>
            <td><span className={'badge badge--' + LIST[l.kind][0]}>{LIST[l.kind][1]}</span>
              {l.blockedBy && <div className="cap" style={{ marginTop: 4 }}>расселить нельзя: уже применён список на {ruDate(l.blockedBy)}</div>}</td>
            <td style={{ textAlign: 'right' }}>{l.applied
              ? <a className="link" href="#/settlement">Что изменилось</a>
              : <button className="btn btn--outline btn--small" disabled={busy === l.name} onClick={() => take(l)}>{busy === l.name ? 'Читаю…' : l.draft || l.blockedBy ? 'Открыть' : 'Расселить'}</button>}</td>
          </tr>))}</tbody></table>
      </div>}

      {people > 8 && <div className="row" style={{ justifyContent: 'flex-start', gap: 12, marginBottom: 16 }}>
        <input className="inp" style={{ maxWidth: 420, background: 'var(--corp-white)' }} placeholder="Найти в делах: ФИО, таб. № или место" value={q} onChange={(e) => setQ(e.target.value)} />
        {needle && <span className="cap">Найдено: {found}</span>}
        {needle && <button className="link" onClick={() => setQ('')}>Сбросить</button>}
      </div>}
      {needle && !found && <div className="card"><Empty>По запросу «{q.trim()}» в делах никого нет</Empty></div>}

      {!needle && <SheetGap />}
      {notes.length > 0 && <div className="card">
        <div className="row row--wrap"><div className="card__title">Правки в таблице: нужно ваше решение</div><span className="badge badge--avariya">{notes.length}</span></div>
        <div className="cap" style={{ marginTop: 4 }}>Данные и новые заезды из таблицы приложение вносит само. Переселять и выселять из-за правки оно не станет: система показывает, в чём проблема, и советует, что сделать, — решение за вами</div>
        <div className="advs">{notes.map((n) => { const act = n.action && n.action.type !== 'OPEN' ? n.action : null; return (<div className="adv" key={n.id}>
          <div><button className="link" onClick={() => setPerson(n.personId)}>{n.fio || 'Таб. № ' + n.personId}</button>
            <div className="cap">Таб. № {n.personId}{n.bed ? ' · место ' + n.bed : ''}</div>
            <div className="cap">{n.source}</div></div>
          <dl className="adv__body">
            <dt>Что изменилось</dt><dd>{n.changed || n.text}</dd>
            {n.problem && <><dt>В чём проблема</dt><dd>{n.problem}</dd></>}
            {n.advice && <><dt>Рекомендация</dt><dd className="adv__do">{n.advice}</dd></>}
          </dl>
          <div className="adv__act">
            {act && <button className="btn btn--inverted btn--small" disabled={busy === 'n' + n.id} onClick={() => noteAct(n)}>{busy === 'n' + n.id ? 'Выполняю…' : act.label}</button>}
            <button className={act ? 'link' : 'btn btn--inverted btn--small'} onClick={() => setPerson(n.personId)}>{act && act.type === 'MOVE' ? 'Выбрать другое место' : 'Открыть карточку'}</button>
            <button className="link" onClick={() => noteDone(n)}>Оставить как есть</button>
          </div>
        </div>); })}</div>
      </div>}

      {d.settle.length > 0 && <div className="card">
        <div className="row row--wrap"><div className="card__title">Нужно заселить</div><span className="badge badge--avariya">{d.settle.length}</span></div>
        <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Человек</th><th>Откуда</th><th>Почему без места</th><th /></tr></thead>
          <tbody>{d.settle.map((p) => (<tr key={p.id}>
            <td><button className="link" onClick={() => setPerson(p.id)}>{p.fio}</button>
              <div className="cap">{p.kind === 'GUEST' ? 'Гость' : 'Таб. № ' + p.id}{p.department ? ' · ' + p.department : ''}</div></td>
            <td><span className="badge badge--neutral badge--plain">{p.tag}</span></td>
            <td className="why">{p.why}</td>
            <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>
              {p.runId && <button className="link" style={{ marginRight: 12 }} onClick={() => open(p.runId)}>В расселении</button>}
              <button className="btn btn--inverted btn--small" onClick={() => setPerson(p.id)}>Заселить</button></td>
          </tr>))}</tbody></table>
      </div>}

      {d.leaveToday.length > 0 && <div className="card">
        <div className="row row--wrap"><div className="card__title">Выезжают сегодня</div><span className="cap">{d.leaveToday.length}{needle ? ' из ' + total.leave : ''} чел. · место освободится после выселения</span></div>
        <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Человек</th><th>Место</th><th>Сдача места</th><th /></tr></thead>
          <tbody>{d.leaveToday.slice(0, lim).map((p) => (<tr key={p.id}>
            <td><button className="link" onClick={() => setPerson(p.id)}>{p.fio}</button></td><td className="place">{p.bed}</td>
            <td>{p.left ? <span className="badge badge--norma">Место сдал: бельё и вещи</span> : <span className="cap">с телефона не отмечал</span>}</td>
            <td style={{ textAlign: 'right' }}><button className="btn btn--outline btn--small" onClick={() => setPerson(p.id)}>Открыть</button></td>
          </tr>))}</tbody></table>
        {d.leaveToday.length > lim && <button className="link" style={{ marginTop: 8 }} onClick={() => setLim(lim + 50)}>Показать ещё</button>}
      </div>}

      {overdueN > 0 && <div className="card">
        <div className="row row--wrap"><div className="card__title">Выезд просрочен</div><span className="badge badge--avariya">{overdueN}</span></div>
        <div className="cap" style={{ marginTop: 4 }}>По плану эти люди уже уехали, но числятся живущими и занимают места. Обычно это значит, что список на их дату не расселён</div>
        <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Человек</th><th>Место</th><th>Выезд по плану</th><th>Просрочено</th><th /></tr></thead>
          <tbody>{d.overdue.slice(0, lim).map((p) => (<tr key={p.id}>
            <td><button className="link" onClick={() => setPerson(p.id)}>{p.fio}</button></td><td className="place">{p.bed}</td>
            <td className="num">{ruDay(p.plannedOut)}</td><td className="num">{p.days} дн.</td>
            <td style={{ textAlign: 'right' }}><button className="btn btn--outline btn--small" onClick={() => setPerson(p.id)}>Открыть</button></td>
          </tr>))}</tbody></table>
        {overdueN > lim && <button className="link" style={{ marginTop: 8 }} onClick={() => setLim(lim + 50)}>Показать ещё ({d.overdueTotal - Math.min(lim, d.overdue.length)})</button>}
      </div>}

      {waiting > 0 && <div className="card">
        <div className="card__title">Ждут ответа</div>
        <div className="row row--wrap" style={{ marginTop: 12, justifyContent: 'flex-start', gap: 12 }}>
          {d.tickets > 0 && <a className="btn btn--outline btn--small" href="#/tickets">Поломки без передачи службе: {d.tickets}</a>}
          {d.requests > 0 && <a className="btn btn--outline btn--small" href="#/requests">Просьбы жильцов без ответа: {d.requests}</a>}
        </div>
      </div>}

      {reset && <Modal title="Сбросить всё к исходным данным?" sub="Отменить сброс нельзя" onClose={() => setReset(false)} footer={<>
        <button className="btn btn--outline btn--small" onClick={() => setReset(false)}>Не сбрасывать</button>
        <button className="btn btn--inverted btn--small" disabled={resetting} onClick={doReset}>{resetting ? 'Сбрасываю…' : 'Сбросить всё'}</button></>}>
        <div className="aa-body-sm" style={{ lineHeight: 1.5 }}>
          <b>Вернётся:</b> исходная дата системы и проживание на эту дату из папки data.<br />
          <b>Удалится:</b> все расселения и ручные правки, добавленные вручную люди, заявки о поломках, просьбы, записи на спорт, сообщения жильцам и журнал правок.<br />
          <b>Не изменится:</b> файлы Excel в папке списков и сами таблицы на Google Диске.</div>
        <label className="row" style={{ justifyContent: 'flex-start', gap: 8, marginTop: 12, cursor: 'pointer' }}>
          <input type="checkbox" checked={dropSheets} onChange={(e) => setDropSheets(e.target.checked)} />
          <span>Также отключить подключённые Google Таблицы</span></label>
      </Modal>}
      {person && <PersonCard id={person} canEdit onClose={() => setPerson(null)} onChanged={changed} />}
    </>
  );
}
