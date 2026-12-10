import React, { useEffect, useState } from 'react';
import { get, ruTime } from '../api.js';
import { Empty, Loading, Stat, useLoad } from '../ui.jsx';

const KIND = { ticket: 'Поломки', request: 'Просьбы', move: 'Переселения', repair: 'Ремонт комнат', settlement: 'Расселение', other: 'Прочее' };

/** Лента событий для руководителя: всё, что происходит в лагерях, по времени. Сверху — что сейчас не закрыто. */
export default function Events() {
  const [type, setType] = useState('');
  const [data, reload] = useLoad(() => get('/events' + (type ? '?type=' + type : '')), [type]);
  useEffect(() => { const id = setInterval(reload, 30000); return () => clearInterval(id); }, [type]);
  if (!data) return <Loading />;
  const n = data.now;
  const quiet = !n.ticketsNew && !n.ticketsWork && !n.ticketsOverdue && !n.ticketsNotFixed && !n.requestsNew;
  const dayOf = (ts) => { const d = new Date(ts), t = new Date(), y = new Date(Date.now() - 86400000); const k = (x) => x.toDateString(); return k(d) === k(t) ? 'Сегодня' : k(d) === k(y) ? 'Вчера' : ruTime(ts).slice(0, 5); };
  let lastDay = null;
  return (
    <>
      <div className="head"><div><h1>События</h1>
        <div className="head__sub">Всё, что происходит в лагерях: кто что сделал и когда. Сверху — то, что сейчас не закрыто</div></div></div>
      {quiet ? <div className="verdict verdict--ok"><b>Открытых вопросов нет.</b> Заявки о поломках и просьбы жильцов закрыты{n.repairRooms ? '. Комнат на ремонте: ' + n.repairRooms : ''}.</div> : (
      <div className="stats stats--6">
        <Stat cls={n.ticketsNew ? 'stat--yellow' : ''} label="Новые заявки о поломках" value={n.ticketsNew} tone="ink" unit="ждут передачи службе" />
        <Stat label="Заявки в работе" value={n.ticketsWork} tone="ink" unit="у служб" />
        <Stat label="Висят дольше двух дней" value={n.ticketsOverdue} tone={n.ticketsOverdue ? 'alarm' : 'ink'} />
        <Stat label="Не устранено после ремонта" value={n.ticketsNotFixed} tone={n.ticketsNotFixed ? 'alarm' : 'ink'} />
        <Stat cls={n.requestsNew ? 'stat--yellow' : ''} label="Просьбы жильцов" value={n.requestsNew} tone="ink" unit="ждут ответа" />
        <Stat label="Комнат на ремонте" value={n.repairRooms} tone="ink" />
      </div>)}
      <div className="cap" style={{ margin: '0 0 8px' }}>Лента: что и когда сделано. Цифра у раздела — сколько записей в ленте</div>
      <div className="tabs tabs--box">
        <button className={'tab' + (type === '' ? ' tab--on' : '')} onClick={() => setType('')}>Все</button>
        {Object.keys(KIND).map((k) => (
          <button key={k} className={'tab' + (type === k ? ' tab--on' : '')} onClick={() => setType(k)} style={data.counts[k] ? null : { opacity: 0.5 }}>{KIND[k]}{data.counts[k] > 0 && <span className="num"> {data.counts[k]}</span>}</button>))}
      </div>
      <div className="card card--flush">
        {data.events.length === 0 ? <Empty>{type ? 'В разделе «' + KIND[type] + '» событий нет' : 'Событий пока нет'}</Empty> : (
          <div className="feed">{data.events.map((e) => { const day = dayOf(e.ts), head = day !== lastDay; lastDay = day; return (<React.Fragment key={e.id}>
            {head && <div className="feed__day">{day}</div>}
            <div className={'feed__i feed__i--' + e.tone}>
              <span className="feed__t num">{ruTime(e.ts).slice(6)}</span>
              <span className={'feed__k feed__k--' + e.kind}>{KIND[e.kind]}</span>
              <span className="feed__b"><b>{e.action}</b><span>{e.details}</span></span>
              <span className="feed__a">{e.actor}</span>
            </div></React.Fragment>); })}</div>)}
      </div>
    </>
  );
}
