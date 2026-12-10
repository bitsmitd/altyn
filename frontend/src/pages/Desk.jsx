import React, { useState } from 'react';
import { get, post, dl, enc, addDays, ruDate, ruTime } from '../api.js';
import { Confirm, Empty, Loading, Modal, PersonCard, Sec, ShiftTag, Stat, fail, toast, useLoad } from '../ui.jsx';

/** Жильцы: поиск по ФИО, табельному номеру, подразделению или месту. */
export function People({ canEdit = true }) {
  const [q, setQ] = useState('');
  const [living, setLiving] = useState(true);
  const [arr, setArr] = useState(false);
  const [list, reload] = useLoad(() => get('/people?living=' + living + '&q=' + enc(q)), [q, living]);
  const [came, reloadCame] = useLoad(() => get('/stays/arrivals'), []);
  const linen = (p) => post('/stays/linen', { personId: p.id, given: !p.linen }).then(reloadCame).catch((e) => toast(e.message, 'err'));
  const [person, setPerson] = useState(null);
  const [lim, setLim] = useState(50);
  const [add, setAdd] = useState(false);
  React.useEffect(() => { setLim(50); }, [q, living]);
  return (
    <>
      <div className="head"><div><h1>Жильцы</h1><div className="head__sub">Сотрудники и гости: где живут сейчас, закреплённое место, история проживания</div></div>
        {canEdit && <button className="btn btn--primary" onClick={() => setAdd(true)}>Добавить жильца</button>}</div>
      <div className="card card--flush">
        <div className="filebar">
          <input className="inp" style={{ maxWidth: 420 }} placeholder="ФИО, табельный номер, подразделение или место" value={q} onChange={(e) => setQ(e.target.value)} />
          <div className="tabs tabs--box sp">
            <button className={'tab' + (living && !arr ? ' tab--on' : '')} onClick={() => { setArr(false); setLiving(true); }}>Проживают сейчас</button>
            <button className={'tab' + (!living && !arr ? ' tab--on' : '')} onClick={() => { setArr(false); setLiving(false); }}>Все</button>
            <button className={'tab' + (arr ? ' tab--on' : '')} onClick={() => setArr(true)}>Заехали сегодня{came && came.length > 0 && <span className="num"> {came.filter((x) => x.linen).length}/{came.length}</span>}</button>
          </div>
          <a className="btn btn--outline btn--small" href={dl('/export/living.xlsx')}>Выгрузить в Excel</a>
        </div>
        <div className="tblwrap">
          {arr ? (!came ? <Loading /> : came.length === 0 ? <Empty>{canEdit ? 'Сегодня никто не заезжал. Список появится после применения расселения на эту дату' : 'Сегодня никто не заезжал'}</Empty> : (
            <table className="tbl">
              <thead><tr><th>Место</th><th>ФИО</th><th>Кто</th><th>Заезд</th><th style={{ width: 240 }}>Бельё</th></tr></thead>
              <tbody>{came.map((p) => (
                <tr key={p.id}><td className="place">{p.bed}</td><td><button className="plain" onClick={() => setPerson(p.id)}>{p.fio}</button></td>
                  <td>{p.kind === 'GUEST' ? 'Гость' : 'Таб. № ' + p.id}</td>
                  <td>{p.arrived ? <span className="badge badge--norma">подтвердил с телефона</span> : <span className="cap">не отмечал</span>}</td>
                  <td>{canEdit ? <button className={'mark' + (p.linen ? ' mark--yes' : '')} onClick={() => linen(p)}>{p.linen ? 'Бельё выдано' : 'Отметить выдачу'}</button>
                    : <span className={'badge badge--' + (p.linen ? 'norma' : 'pending')}>{p.linen ? 'Выдано' : 'Не выдано'}</span>}</td></tr>))}</tbody>
            </table>)) : !list ? <Loading /> : list.length === 0 ? <Empty>Никого не найдено</Empty> : (
            <table className="tbl">
              <thead><tr><th>Таб. №</th><th>ФИО</th><th>Подразделение</th><th>Смена</th><th>Живёт</th><th>Закреплено</th><th>Выезд</th></tr></thead>
              <tbody>{list.slice(0, lim).map((p) => (
                <tr key={p.id} className="click" title="Открыть карточку" onClick={() => setPerson(p.id)}>
                  <td className="num">{p.kind === 'GUEST' ? 'гость' : p.id}</td><td>{p.fio}</td>
                  <td>{p.department}<small>{p.position}</small></td>
                  <td>{p.kind === 'GUEST' ? <span className="tag tag--ghost">Гость</span> : <ShiftTag shift={p.shift} />}</td>
                  <td className={p.bed ? 'place' : 'muted'}>{p.bed || 'не проживает'}</td>
                  <td className="num">{p.ownBed || ''}</td><td className="num">{p.bed ? ruDate(p.plannedOut) : ''}</td>
                </tr>))}</tbody>
            </table>
          )}
          {!arr && list && list.length > lim && <div style={{ padding: 16, display: 'flex', gap: 12, alignItems: 'center' }}><button className="btn btn--outline btn--small" onClick={() => setLim(lim + 50)}>Показать ещё 50</button>
            <span className="cap">Показано {lim} из {list.length === 300 ? 'более чем 300' : list.length}. Быстрее найти через поиск</span></div>}
        </div>
      </div>
      {person && <PersonCard id={person} canEdit={canEdit} onClose={() => setPerson(null)} onChanged={() => { reload(); reloadCame(); }} />}
      {add && <NewPerson onClose={() => setAdd(false)} onDone={() => { reload(); reloadCame(); }} />}
    </>
  );
}

/** Журнал правок: кто, когда и что изменил. */
export function Journal({ state, onChanged }) {
  const [rows, reload] = useLoad(() => get('/audit'), []);
  const [reset, setReset] = useState(false);
  const [grp, setGrp] = useState('');
  const [q, setQ] = useState('');
  // Разделы журнала: откуда пришла правка. «Из таблиц» — всё, что приложение внесло само по Excel и Google Таблицам.
  const groupOf = (a) => /^Помощник/.test(a.action || '') || /помощник/i.test(a.details || '') ? 'assist' : /^Таблица:|^Google Таблицы|^Папка/.test(a.actor || '') || /таблиц|Список изменён|Черновик обновлён/i.test(a.action || '') ? 'table'
    : /асселени|Загрузка списка/.test(a.action || '') ? 'settle'
    : /засел|пересел|ысел|Закрепление|ремонт/i.test(a.action || '') ? 'move' : 'other';
  const GROUPS = [['', 'Все'], ['assist', 'Через помощника'], ['table', 'Из таблиц'], ['settle', 'Расселение по спискам'], ['move', 'Заселения, переселения, ремонт'], ['other', 'Остальное']];
  const needle = q.trim().toLowerCase();
  const byText = (rows || []).filter((a) => !needle || [a.actor, a.action, a.details].some((x) => x && x.toLowerCase().includes(needle)));
  const shown = byText.filter((a) => !grp || groupOf(a) === grp);
  const cnt = (g) => byText.filter((a) => !g || groupOf(a) === g).length;
  const [date, setDate] = useState(state.today);
  return (
    <>
      <div className="head">
        <div><h1>Журнал правок</h1><div className="head__sub">Каждое изменение записано: кто, когда и что сделал</div></div>
      </div>
      <div className="row row--wrap" style={{ marginBottom: 12, gap: 12 }}>
        <div className="tabs tabs--box tabs--wrap">{GROUPS.map(([g, n]) => (
          <button key={g} className={'tab' + (grp === g ? ' tab--on' : '')} onClick={() => setGrp(g)} style={cnt(g) ? null : { opacity: 0.5 }}>{n}<span className="num"> {cnt(g)}</span></button>))}</div>
        <input className="inp" style={{ maxWidth: 320, height: 36, background: 'var(--corp-white)' }} placeholder="Поиск: ФИО, таб. №, место, действие" value={q} onChange={(e) => setQ(e.target.value)} />
      </div>
      <div className="card card--flush">
        <div className="tblwrap">
          {!rows ? <Loading /> : rows.length === 0 ? <Empty>Записей нет</Empty> : shown.length === 0 ? <Empty>По этому отбору записей нет</Empty> : (
            <table className="tbl">
              <thead><tr><th style={{ width: 110 }}>Когда</th><th style={{ width: 180 }}>Кто</th><th style={{ width: 220 }}>Действие</th><th>Подробности</th></tr></thead>
              <tbody>{shown.map((a) => (<tr key={a.id}><td className="num">{ruTime(a.ts)}</td><td>{a.actor}</td><td>{a.action}</td><td className="why">{a.details}</td></tr>))}</tbody>
            </table>
          )}
        </div>
      </div>
      <Sec>ИИ в системе</Sec>
      <AiInfo state={state} />
      <Sec>Служебное</Sec>
      <div className="card">
        <div className="row row--wrap">
          <div><div className="aa-body-medium">Текущая дата в системе: <span className="num">{ruDate(state.today)}</span></div>
            <div className="cap" style={{ marginTop: 4 }}>Меняется сама при применении расселения. От неё считаются «сегодня» в спорте и сроки вахты</div></div>
          <div className="row"><input className="inp inp--date" type="date" value={date} onChange={(e) => setDate(e.target.value)} />
            <button className="btn btn--outline btn--small" onClick={() => post('/state/today', { date }).then(() => { toast('Дата изменена'); onChanged(); reload(); })
              .catch((e) => toast(e.message, 'err'))}>Установить</button></div>
        </div>
        <div className="row row--wrap" style={{ marginTop: 20 }}>
          <div><div className="aa-body-medium">Вернуть исходные данные</div>
            <div className="cap" style={{ marginTop: 4 }}>Все изменения будут удалены, данные загрузятся заново из папки data</div></div>
          <button className="btn btn--outline btn--small btn--danger" onClick={() => setReset(true)}>Сбросить все данные</button>
        </div>
      </div>
      {reset && <Confirm title="Вернуть исходные данные?" yes="Сбросить" danger onClose={() => setReset(false)}
        text="Все расселения, переселения, записи на спорт и журнал правок будут удалены. Справочники и проживание загрузятся заново из исходных файлов."
        onYes={async () => { await post('/admin/reset'); toast('Исходные данные загружены'); onChanged(); reload(); }} />}
    </>
  );
}

/** Обзор для руководителя: заполненность лагерей, нерешённые случаи, посещаемость спорта. */
export function Overview() {
  const [o] = useLoad(() => get('/overview'), []);
  const [fc] = useLoad(() => get('/forecast?days=14'), []);
  const [tk] = useLoad(() => get('/tickets'), []);
  const [fl] = useLoad(() => get('/forecast/lists'), []);
  const [ev] = useLoad(() => get('/events'), []);
  if (!o) return <Loading />;
  const sum = (k, camp) => o.buildings.filter((b) => !camp || b.camp === camp).reduce((a, b) => a + b[k], 0);
  const camps = [...new Set(o.buildings.map((b) => b.camp))];
  const sportBooked = o.sport.reduce((a, s) => a + s.booked, 0), sportCame = o.sport.reduce((a, s) => a + s.attended, 0);
  return (
    <>
      <div className="head"><div><h1>Обзор лагерей</h1><div className="head__sub">Состояние на {ruDate(o.today)} · оба лагеря в графиках</div></div>
        <div style={{ display: 'flex', gap: 8 }}><ExcelLink /><a className="btn btn--outline" href={dl('/export/living.xlsx')}>Выгрузить в Excel</a></div></div>
      <Verdict o={o} fl={fl} ev={ev} />
      <div className="stats stats--6">
        <Stat cls="stat--dark" label="Проживает сейчас" value={sum('occupied')} unit={'из ' + sum('beds') + ' мест'} />
        <Stat label="Свободно мест" value={sum('free')} cls="stat--yellow" tone="ink" />
        <Stat label="Места жильцов на межвахте" value={sum('away')} tone="ink" />
        <Stat label="На ремонте" value={sum('repair')} tone="ink" unit={'мест · комнат ' + o.buildings.reduce((a, b) => a + b.repairRooms.length, 0)} />
        <Stat label="Просьбы жильцов" value={ev ? ev.now.requestsNew : '…'} tone="ink" unit="ждут ответа" />
        <Stat label="Ждут решения коменданта" value={o.unresolved.length} tone={o.unresolved.length ? 'alarm' : 'ink'} unit="чел." />
      </div>
      {fc && <Forecast fc={fc} />}
      {tk && <Breaks list={tk} />}
      {camps.map((camp) => (
        <React.Fragment key={camp}>
          <Sec>{camp}</Sec>
          <div className="bgrid">
            {o.buildings.filter((b) => b.camp === camp).map((b) => (
              <div className="card" key={b.code}>
                <div className="row"><span className="big">{b.code}</span>
                  <span className="cap" style={{ textAlign: 'right' }}>{b.guest ? 'Гости и подрядчики' : (b.departments || []).join(', ')}</span></div>
                <div className="bar" style={{ margin: '16px 0 8px' }}>
                  <span className="dark" style={{ width: 100 * b.occupied / b.beds + '%' }} /><span style={{ width: 100 * b.away / b.beds + '%' }} />
                  <span className="rep" style={{ width: 100 * b.repair / b.beds + '%' }} /></div>
                <div className="row cap"><span>занято <b className="num">{b.occupied}</b> из {b.beds}</span><span>свободно <b className="num">{b.free}</b></span></div>
                {b.repairRooms.length > 0 && <div className="cap" style={{ marginTop: 8 }}>На ремонте: {b.repairRooms.join(', ')}</div>}
              </div>
            ))}
          </div>
        </React.Fragment>
      ))}
      <Sec>Спорт за 7 дней</Sec>
      {sportBooked === 0 && sportCame === 0 ? <div className="card"><div className="cap">За 7 дней записей на спорт не было. Занятий по расписанию: {o.sport.reduce((a, s) => a + s.sessions, 0)}</div></div> : <div className="card card--flush"><div className="tblwrap">
        <table className="tbl">
          <thead><tr><th>Объект</th><th>Лагерь</th><th>Инструктор</th><th>Занятий</th><th>Мест</th><th>Записей</th><th>Пришло</th><th style={{ width: 180 }}>Загрузка</th></tr></thead>
          <tbody>{o.sport.map((s, i) => (
            <tr key={i}><td>{s.object}</td><td>{s.camp}</td><td>{s.instructor}</td><td className="num">{s.sessions}</td><td className="num">{s.places}</td>
              <td className="num">{s.booked}</td><td className="num">{s.attended}</td>
              <td><div className="bar"><span style={{ width: (s.places ? 100 * s.booked / s.places : 0) + '%' }} /></div></td></tr>))}
            <tr><td colSpan="5"><b>Итого</b></td><td className="num"><b>{sportBooked}</b></td><td className="num"><b>{sportCame}</b></td><td /></tr>
          </tbody>
        </table></div></div>}
      {o.unresolved.length > 0 && <>
        <Sec>Ждут решения коменданта</Sec>
        <div className="card">{o.unresolved.map((u) => (
          <div className="case" key={u.item.key}><div className="case__top"><span className="case__name">{u.item.fio}</span>
            <span className="case__meta num">{u.item.key} · {u.item.department} · список на {ruDate(u.date)}</span></div>
            <div className="case__reason">{u.item.reason}</div></div>))}</div>
      </>}
    </>
  );
}

/** Загрузка по дням вперёд: брони гостей и плановые выезды. Дни, когда мест не хватит, видны заранее. */
function Forecast({ fc }) {
  const total = Object.values(fc.capacity).reduce((a, b) => a + b, 0);
  const guest = fc.guestBuildings[0];
  const rows = fc.days.map((d) => ({ date: d.date, used: Object.values(d.used).reduce((a, b) => a + b, 0), guest: guest ? d.used[guest] || 0 : 0, shortage: d.shortage }));
  // Занятый бронями гостевой корпус — это план, а не тревога. Красным отмечаем только дни, когда мест не хватает людям.
  const real = (r) => r.shortage.filter((x) => !guest || !x.includes(guest));
  const bad = rows.filter((r) => r.shortage.length > 0);
  const gcap = guest ? fc.capacity[guest] : 0;
  const why = {};
  bad.forEach((r) => r.shortage.forEach((x) => { (why[x] = why[x] || []).push(ruDate(r.date).slice(0, 5)); }));
  return (
    <>
      <Sec>Загрузка по дням вперёд</Sec>
      <div className="charts">
        <div className="card">
          <div className="card__head"><div><div className="card__title">Оба лагеря: занято мест из {total} (без мест на ремонте)</div>
            <div className="cap" style={{ marginTop: 4 }}>По плановым выездам и броням гостей. Сменщики меняются в один день, поэтому их места считаются занятыми</div></div></div>
          <div className="vbars">{rows.map((r) => (
            <div key={r.date} className={'vbar' + (real(r).length ? ' vbar--bad' : '')} title={r.shortage.join('; ')}>
              <span className="vbar__v num">{r.used}</span>
              <span className="vbar__b"><i style={{ height: Math.max(4, 100 * r.used / total) + '%' }} /></span>
              <span className="vbar__d num">{r.date.slice(8, 10)}.{r.date.slice(5, 7)}</span></div>))}</div>
        </div>
        {guest && <div className="card">
          <div className="card__head"><div><div className="card__title">Гостевой корпус {guest}: занято из {gcap}</div>
            <div className="cap" style={{ marginTop: 4 }}>Резерв для сотрудников есть только в дни, когда корпус не занят бронями</div></div></div>
          <div className="vbars">{rows.map((r) => (
            <div key={r.date} className={'vbar' + (r.guest >= gcap ? ' vbar--full' : '')} title={r.guest >= gcap ? 'Корпус занят бронями гостей' : ''}>
              <span className="vbar__v num">{r.guest}</span>
              <span className="vbar__b"><i style={{ height: Math.max(4, Math.min(100, 100 * r.guest / (gcap || 1))) + '%' }} /></span>
              <span className="vbar__d num">{r.date.slice(8, 10)}.{r.date.slice(5, 7)}</span></div>))}</div>
        </div>}
      </div>
      {Object.keys(why).length > 0 && <div className={bad.some((r) => real(r).length) ? 'alert' : 'note'}>{Object.entries(why).map(([text, days]) => (
        <div key={text}><b>{days.length > 1 ? days[0] + ' – ' + days[days.length - 1] : days[0]}</b> · {text}</div>))}</div>}
    </>
  );
}

/** Поломки: сколько открыто, сколько висит, что ломается чаще. */
function Breaks({ list }) {
  if (list.length === 0) return <><Sec>Поломки</Sec><div className="card"><div className="cap">Заявок о поломках нет</div></div></>;
  const by = {};
  list.forEach((t) => { by[t.categoryName] = (by[t.categoryName] || 0) + 1; });
  const max = Math.max(...Object.values(by));
  const open = list.filter((t) => t.status !== 'DONE');
  return (
    <>
      <Sec>Поломки</Sec>
      <div className="charts">
        <div className="card">
          <div className="card__head"><div className="card__title">Что ломается чаще</div><span className="cap">всего заявок: {list.length}</span></div>
          {Object.entries(by).sort((a, b) => b[1] - a[1]).map(([k, n]) => (
            <div className="hbar" key={k}><span>{k}</span><div className="bar"><span style={{ width: 100 * n / max + '%' }} /></div><b className="num">{n}</b></div>))}
        </div>
        <div className="card">
          <div className="card__head"><div className="card__title">Состояние заявок</div></div>
          <div className="kv kv--4">
            <div><span className="cap">Открыто</span><b className="big">{open.length}</b></div>
            <div><span className="cap">Ждут передачи</span><b className="big">{open.filter((t) => t.status === 'NEW').length}</b></div>
            <div><span className="cap">Дольше двух дней</span><b className="big" style={{ color: open.some((t) => t.overdue) ? 'var(--status-avariya)' : undefined }}>{open.filter((t) => t.overdue).length}</b></div>
            <div><span className="cap">Устранено</span><b className="big">{list.length - open.length}</b></div>
          </div>
        </div>
      </div>
    </>
  );
}

/** Одна строка сверху «Обзора»: всё ли в порядке, а если нет — что именно и куда нажать. */
function Verdict({ o, fl, ev }) {
  if (!fl || !ev) return <div className="verdict verdict--wait">Считаю прогноз по будущим спискам…</div>;
  const n = ev.now, items = [];
  if (fl.firstShortage) {
    const days = Math.round((new Date(fl.firstShortage) - new Date(fl.today)) / 86400000);
    items.push(['#/forecast', ruDate(fl.firstShortage) + ' (через ' + days + ' дн.) не хватит мест. Всего за период без места: ' + fl.unplaced + ' чел.']);
  }
  if (o.unresolved.length) items.push(['#/overview', 'Ждут решения коменданта по расселению: ' + o.unresolved.length + ' чел.']);
  if (n.ticketsNotFixed) items.push(['#/events', 'Поломки не устранены после ремонта: ' + n.ticketsNotFixed]);
  if (n.ticketsOverdue) items.push(['#/events', 'Заявки о поломках висят дольше двух дней: ' + n.ticketsOverdue]);
  if (n.ticketsNew) items.push(['#/events', 'Новые заявки о поломках ждут передачи службе: ' + n.ticketsNew]);
  if (n.requestsNew) items.push(['#/events', 'Просьбы жильцов ждут ответа: ' + n.requestsNew]);
  if (items.length === 0) return <div className="verdict verdict--ok"><b>Всё в порядке.</b> Мест хватает всем до {ruDate(fl.to)}, открытых заявок и просьб нет{n.repairRooms ? '. Комнат на ремонте: ' + n.repairRooms : ''}.</div>;
  return (
    <div className="verdict verdict--warn"><b>Требует внимания: {items.length}</b>
      <ul>{items.map(([href, text]) => <li key={text}><a href={href}>{text}</a></li>)}</ul>
      {n.repairRooms > 0 && <div className="cap">Комнат на ремонте: {n.repairRooms}</div>}</div>
  );
}

/** Живая таблица для Excel: по этой ссылке Excel сам забирает актуальное проживание, без входа в приложение. */
export function ExcelLink() {
  const [open, setOpen] = useState(false);
  const [k] = useLoad(() => get('/export/link'), []);
  if (!k) return null;
  const url = location.origin + '/api/open/living.csv?key=' + k.key;
  const copy = () => { try { navigator.clipboard.writeText(url).then(() => toast('Ссылка скопирована')); } catch (e) { toast('Выделите ссылку и скопируйте вручную'); } };
  return (<>
    <button className="btn btn--outline" onClick={() => setOpen(true)}>Живая таблица в Excel</button>
    {open && <Modal title="Живая таблица в Excel" sub="Таблица «кто где живёт», которая обновляется сама" onClose={() => setOpen(false)}>
      <ol className="nextlist">
        <li>Откройте Excel на компьютере в сети лагеря</li>
        <li>«Данные» → «Из Интернета» (или «Из текста/CSV») → вставьте ссылку ниже</li>
        <li>Нажмите «Загрузить». Дальше достаточно «Данные» → «Обновить всё»: в таблице будет то, что сейчас в приложении</li>
      </ol>
      <div className="row" style={{ marginTop: 12 }}><input className="inp" readOnly value={url} onFocus={(e) => e.target.select()} />
        <button className="btn btn--primary btn--small" onClick={copy}>Копировать</button></div>
      <div className="cap" style={{ marginTop: 8 }}>Ссылка только для чтения: изменить данные через неё нельзя. Интернет не нужен. Файл Excel с подключением можно переслать коллеге — у него он тоже будет обновляться, пока компьютер в сети лагеря</div>
    </Modal>}
  </>);
}

/**
 * Новый жилец вручную. Подразделение и лагерь выбираются из того, что уже есть в системе, а подсказки показывают,
 * как живут люди этого подразделения сейчас. После сохранения система сразу предлагает места по правилам.
 */
function NewPerson({ onClose, onDone }) {
  const [h] = useLoad(() => get('/people-hints'), []);
  const [f, setF] = useState({ fio: '', tab: '', sex: '', department: '', camp: '', shift: '', position: '', crew: '' });
  const [busy, setBusy] = useState(false);
  const [dup, setDup] = useState(null);
  const [made, setMade] = useState(null);
  const [sug, setSug] = useState(null);
  const [out, setOut] = useState('');
  React.useEffect(() => { if (h) { setF((x) => ({ ...x, tab: x.tab || h.nextTab })); setOut(addDays(h.today, 15)); } }, [h]);
  if (!h) return <Modal title="Новый жилец" onClose={onClose}><Loading /></Modal>;
  const set = (k, v) => { setDup(null); setF((x) => ({ ...x, [k]: v })); };
  const dep = h.departments.find((d) => d.name === f.department);
  const names = (list) => list.map((x) => x.name + ' (' + x.count + ')').join(', ');
  const SHIFT = { DAY: 'дневная', NIGHT: 'ночная' };
  // Выбор подразделения сразу подставляет самое частое для него: лагерь и смену. Их можно поменять.
  const pickDep = (name) => { const d = h.departments.find((x) => x.name === name); setDup(null);
    setF((x) => ({ ...x, department: name, camp: d && d.camp[0] ? d.camp[0].name : x.camp, shift: x.shift || (d && d.shift[0] ? d.shift[0].name : ''), position: '' })); };
  const ready = f.fio.trim().split(/\s+/).length >= 2 && f.tab.trim() && f.sex && f.department && f.camp && f.shift;
  const save = (force) => { setBusy(true);
    post('/people/add', { ...f, ...(force ? { force: 'true' } : {}) }).then((r) => { setMade(r); onDone(); return get('/people/' + enc(r.id) + '/suggest').then(setSug); })
      .catch((e) => { if (/таким ФИО/.test(e.message)) setDup(e.message); else fail(e); }).finally(() => setBusy(false)); };
  const place = (o) => { setBusy(true);
    post('/stays/place', { personId: made.id, bed: o.bed, plannedOut: out }).then(() => { toast(made.fio + ' заселён на место ' + o.bed); onDone(); onClose(); }).catch(fail).finally(() => setBusy(false)); };

  if (made) return (
    <Modal wide title={'Куда заселить: ' + made.fio} sub={'Человек добавлен, таб. № ' + made.id + '. Система подобрала места по правилам'} onClose={onClose}>
      <div className="row" style={{ justifyContent: 'flex-start', marginBottom: 12 }}><span className="cap">Выезд по плану:</span>
        <input className="inp inp--date" type="date" value={out} onChange={(e) => setOut(e.target.value)} /></div>
      {!sug ? <Loading /> : (sug.options || []).length === 0 ? <div className="cap">{sug.reason || 'Свободных мест по правилам нет'}. Человека можно заселить позже с карты комнат</div> : (
        <div className="opts">{sug.options.slice(0, 5).map((o) => (
          <button key={o.bed} className={'opt' + (o.violations.length === 0 ? ' opt--rec' : '')} disabled={busy || !out} onClick={() => place(o)}>
            <span className="opt__bed num">{o.bed}</span>
            <span className="opt__note">{o.note}{o.violations.length > 0 ? <small>Отступление от правил: {o.violations.join('; ')}</small> : <small className="ok">Правила не нарушаются</small>}</span>
            <span className="opt__go">Заселить сюда</span></button>))}</div>)}
      <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 16 }}><button className="btn btn--outline" onClick={onClose}>Пока не заселять</button></div>
    </Modal>);

  return (
    <Modal wide title="Новый жилец" sub="Для человека, которого нет в списке отдела кадров. Подразделение и лагерь выбираются из существующих" onClose={onClose}>
      <div className="form2">
        <label className="fld fld--wide"><span>Фамилия и имя</span><input className="inp" autoFocus placeholder="Например: Асанов Тимур" value={f.fio} onChange={(e) => set('fio', e.target.value)} /></label>
        <label className="fld"><span>Табельный номер</span><input className="inp" value={f.tab} onChange={(e) => set('tab', e.target.value)} />
          <small>Следующий свободный: {h.nextTab}. С ним человек входит в приложение с телефона</small></label>
        <div className="fld"><span>Пол</span><div className="tabs tabs--box">
          <button className={'tab' + (f.sex === 'M' ? ' tab--on' : '')} onClick={() => set('sex', 'M')}>Мужской</button>
          <button className={'tab' + (f.sex === 'F' ? ' tab--on' : '')} onClick={() => set('sex', 'F')}>Женский</button></div>
          <small>Мужчин и женщин в одну комнату система не селит</small></div>
        <label className="fld fld--wide"><span>Подразделение</span>
          <select className="inp" value={f.department} onChange={(e) => pickDep(e.target.value)}>
            <option value="">Выберите из списка</option>
            {h.departments.map((d) => <option key={d.name} value={d.name}>{d.name} · {d.count} чел.</option>)}</select></label>
        {dep && <div className="fld fld--wide hint">
          <b>Что система знает о подразделении «{dep.name}»</b>
          <span>Лагерь: {names(dep.camp)}</span>
          <span>{dep.building.length ? 'Сейчас живут в корпусах: ' + names(dep.building) : 'Сейчас из этого подразделения никто не проживает'}</span>
          <span>Смены: {dep.shift.map((x) => (SHIFT[x.name] || x.name) + ' (' + x.count + ')').join(', ')}</span>
        </div>}
        <label className="fld"><span>Лагерь</span>
          <select className="inp" value={f.camp} onChange={(e) => set('camp', e.target.value)}>
            <option value="">Выберите</option>{h.camps.map((c) => <option key={c} value={c}>{c}</option>)}</select>
          {dep && f.camp && dep.camp[0] && dep.camp[0].name !== f.camp && <small style={{ color: 'var(--corp-avariya)' }}>Обычно это подразделение живёт в другом лагере: {dep.camp[0].name}</small>}</label>
        <div className="fld"><span>Смена</span><div className="tabs tabs--box">
          <button className={'tab' + (f.shift === 'DAY' ? ' tab--on' : '')} onClick={() => set('shift', 'DAY')}>Дневная</button>
          <button className={'tab' + (f.shift === 'NIGHT' ? ' tab--on' : '')} onClick={() => set('shift', 'NIGHT')}>Ночная</button></div>
          <small>Дневную и ночную смены система селит в разные комнаты</small></div>
        <label className="fld"><span>Должность</span>
          <input className="inp" list="np-pos" placeholder={dep ? 'Начните печатать или выберите' : 'Сначала выберите подразделение'} value={f.position} onChange={(e) => set('position', e.target.value)} />
          <datalist id="np-pos">{dep && dep.position.map((p) => <option key={p.name} value={p.name} />)}</datalist>
          {dep && <small>В подразделении есть: {dep.position.slice(0, 3).map((p) => p.name).join(', ')}{dep.position.length > 3 ? ' и ещё ' + (dep.position.length - 3) : ''}</small>}</label>
        <label className="fld"><span>Бригада (если есть)</span>
          <input className="inp" list="np-crew" value={f.crew} onChange={(e) => set('crew', e.target.value)} />
          <datalist id="np-crew">{(dep && dep.crew.length ? dep.crew.map((c) => c.name) : h.crews).map((c) => <option key={c} value={c} />)}</datalist></label>
      </div>
      {dup && <div className="alert" style={{ marginTop: 12 }}>{dup}</div>}
      <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
        <button className="btn btn--outline" onClick={onClose}>Отмена</button>
        {dup ? <button className="btn btn--primary" disabled={busy} onClick={() => save(true)}>Всё равно добавить</button>
          : <button className="btn btn--primary" disabled={!ready || busy} onClick={() => save(false)}>Добавить и подобрать место</button>}
      </div>
    </Modal>
  );
}

/** Где в системе работает ИИ, почему он может не отвечать и как его подключить. Проверка ничего не создаёт и не меняет. */
function AiInfo({ state }) {
  const [res, setRes] = useState(null);
  const [busy, setBusy] = useState(false);
  const check = () => {
    setBusy(true); const t0 = Date.now();
    post('/worker/understand', { person: '0', text: 'сосед курит в комнате, дышать нечем' })
      .then((r) => setRes({ ok: r && r.by === 'ai', sec: ((Date.now() - t0) / 1000).toFixed(1) }))
      .catch((e) => setRes({ ok: false, sec: ((Date.now() - t0) / 1000).toFixed(1), err: e.message })).finally(() => setBusy(false));
  };
  const tag = (yes, a, b) => <span className={'badge badge--' + (yes ? 'norma' : 'neutral badge--plain')}>{yes ? a : b}</span>;
  return (
    <div className="card">
      <div className="list">
        <div className="row row--wrap"><div><div className="aa-body-medium">Расселение по спискам</div>
          <div className="cap" style={{ marginTop: 4 }}>Людей по местам распределяют правила, а не ИИ: результат одинаковый при каждом запуске, каждое решение можно объяснить, интернет не нужен</div></div>
          <span className="badge badge--norma">правила, работает всегда</span></div>
        <div className="row row--wrap"><div><div className="aa-body-medium">Помощник коменданта и фразы жильца «своими словами»</div>
          <div className="cap" style={{ marginTop: 4 }}>{state.assistAi ? 'Свободную фразу разбирает модель Gemini, команду проверяют правила, данные меняются только после подтверждения человеком'
            : 'Сейчас работают по ключевым словам: понимают типовые команды и фразы, незнакомую формулировку просят уточнить'}</div></div>
          {tag(state.assistAi, 'ИИ подключён', 'без ИИ, по ключевым словам')}</div>
        <div className="row row--wrap"><div><div className="aa-body-medium">Совет по фото поломки</div>
          <div className="cap" style={{ marginTop: 4 }}>{state.photoAi ? 'Модель подсказывает вид работ по фото, решение о службе остаётся за комендантом' : 'Сейчас вид работ жилец выбирает сам, служба определяется по правилам'}</div></div>
          {tag(state.photoAi, 'ИИ подключён', 'без ИИ')}</div>
        <div className="row row--wrap"><div><div className="aa-body-medium">База знаний: ответы по документам</div>
          <div className="cap" style={{ marginTop: 4 }}>{state.assistAi ? 'Поиск находит фрагменты документов без интернета, модель отвечает только по ним и называет источник'
            : 'Сейчас работает поиск по документам: показывается найденный фрагмент слово в слово, без пересказа'}</div></div>
          {tag(state.assistAi, 'ИИ подключён', 'без ИИ, поиск по словам')}</div>
      </div>
      <div className="aa-body-medium" style={{ marginTop: 20 }}>Почему ИИ может не работать</div>
      <ul className="asst__why">
        <li>Ключ не задан: в файле <b>.env</b> нет строки <b>GEMINI_API_KEY</b>. Сейчас ключ {state.assistAi ? 'задан' : 'не задан'}</li>
        <li>Нет интернета: модель работает в облаке, в закрытой сети без выхода наружу она недоступна</li>
        <li>Ключ отозван или исчерпан лимит запросов</li>
        <li>В любом из этих случаев система не останавливается: расселение, спорт, заявки и помощник по ключевым словам работают как обычно</li>
      </ul>
      <div className="aa-body-medium" style={{ marginTop: 12 }}>Как подключить</div>
      <ol className="nextlist">
        <li>Получите ключ Gemini в Google AI Studio (aistudio.google.com)</li>
        <li>Рядом с файлом docker-compose.yml создайте файл .env со строкой GEMINI_API_KEY=ваш_ключ. Образец — файл .env.example</li>
        <li>Перезапустите систему командой docker compose up -d. Данные при этом сохраняются</li>
        <li>Нажмите «Проверить ИИ сейчас»</li>
      </ol>
      <div className="row row--wrap" style={{ marginTop: 12 }}>
        <div className="cap">{!res ? 'Проверка отправляет модели одну пробную фразу. В данных ничего не создаётся и не меняется'
          : res.ok ? <b>ИИ ответил за {res.sec} с: подключён и работает</b>
          : <b>ИИ не ответил ({res.sec} с). {state.assistAi ? 'Ключ задан, значит нет интернета, ключ недействителен или исчерпан лимит' : 'Ключ не задан'}. Система работает по правилам</b>}</div>
        <button className="btn btn--outline btn--small" disabled={busy} onClick={check}>{busy ? 'Проверяю…' : 'Проверить ИИ сейчас'}</button>
      </div>
    </div>);
}
