import React, { useEffect, useState } from 'react';
import { get, post, ruDate, ruTime } from '../api.js';
import { Empty, Loading, Stat, fail, toast, useLoad } from '../ui.jsx';

/** Названия исходных вещей на кыргызском и английском. Новые вещи кладовщик вводит сам, они показываются как введены. */
const NAMES = {
  'Набор при заезде (мыло, зубная паста, щётка)': ['Келгендеги топтом (самын, тиш пастасы, щётка)', 'Arrival kit (soap, toothpaste, brush)'],
  'Зубная паста': ['Тиш пастасы', 'Toothpaste'], 'Зубная щётка': ['Тиш щёткасы', 'Toothbrush'], 'Мыло': ['Самын', 'Soap'], 'Шампунь': ['Шампунь', 'Shampoo'],
  'Бритвенный станок': ['Сакал алгыч', 'Razor'], 'Стиральный порошок': ['Кир жуугуч порошок', 'Washing powder'], 'Туалетная бумага': ['Даарат кагазы', 'Toilet paper'],
};
const nm = (name, lang) => (lang === 'ru' || !NAMES[name] ? name : NAMES[name][lang === 'ky' ? 0 : 1]);
const TONE = { NEW: 'pending', APPROVED: 'norma', ISSUED: 'neutral badge--plain', REJECTED: 'avariya', CANCELLED: 'neutral badge--plain' };

/** Жилец: заказать вещь со склада, попросить завезти то, чего нет, увидеть, что уже можно забрать. */
export function SupplyCard({ me, t, lang }) {
  const [d, reload] = useLoad(() => get('/supply?person=' + me.id), [me.id]);
  const [open, setOpen] = useState(false);
  const [own, setOwn] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => { const id = setInterval(reload, 30000); return () => clearInterval(id); }, []);
  if (!d || !d.living) return null;
  const run = (p, ok) => { if (busy) return; setBusy(true); p.then((r) => { toast(typeof ok === 'function' ? ok(r) : ok); reload(); }).catch((e) => { fail(e); reload(); }).finally(() => setBusy(false)); };
  const order = (i) => run(post('/supply/orders', { person: me.id, item: String(i.id) }), (r) => (r.status === 'APPROVED' ? t('sup_kitOk') : t('sup_sent')));
  const wish = (body) => run(post('/supply/wishes', { person: me.id, ...body }), t('sup_wishOk'));
  const cancel = (o) => run(post('/supply/orders/' + o.id + '/cancel'), t('sup_cancelled'));
  const ready = d.orders.filter((o) => o.status === 'APPROVED'), fresh = d.orders.filter((o) => o.status === 'NEW');
  const past = d.orders.filter((o) => o.status !== 'APPROVED' && o.status !== 'NEW').slice(0, 4);
  return (
    <div className="slot">
      <div><div className="slot__name">{t('sup_title')}</div><div className="cap" style={{ marginTop: 4 }}>{t('sup_sub')}</div></div>
      {ready.map((o) => (
        <div className="permit" key={o.id}>
          <div className="cap">{t('sup_take')}</div>
          <div className="permit__n num">№ {o.id}</div>
          <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{nm(o.item, lang)}</b><br />{t('sup_say')}</div>
          <button className="btn btn--outline btn--small" disabled={busy} onClick={() => cancel(o)}>{t('sup_cancel')}</button>
        </div>))}
      {fresh.length > 0 && <div className="list">{fresh.map((o) => (
        <div className="row" key={o.id}><span>{nm(o.item, lang)}<br /><span className="cap">{t('sup_no')} {o.id} · <button className="plain" disabled={busy} onClick={() => cancel(o)}>{t('sup_cancel')}</button></span></span>
          <span className="badge badge--pending">{t('sup_st_NEW')}</span></div>))}</div>}
      <button className="btn btn--outline btn--block" onClick={() => setOpen(true)}>{t('sup_open')}</button>
      {open && <div className="sheet" onClick={(ev) => ev.target === ev.currentTarget && setOpen(false)}><div className="sheet__box sheet__box--tall">
        <h3>{t('sup_title')}</h3>
        <div className="list">{d.items.map((i) => (
          <div className="row" key={i.id}>
            <span style={{ minWidth: 0 }}>{nm(i.name, lang)}{i.kit && <><br /><span className="cap">{t('sup_kit')}</span></>}
              {!i.available && <><br /><span className="cap">{i.asked ? t('sup_wished') : t('sup_none')}</span></>}</span>
            {i.open ? <span className={'badge badge--' + (ready.some((o) => o.itemId === i.id) ? 'norma' : 'pending')}>{t(ready.some((o) => o.itemId === i.id) ? 'sup_st_APPROVED' : 'sup_st_NEW')}</span>
              : i.available ? <button className="btn btn--primary btn--small" disabled={busy} onClick={() => order(i)}>{t('sup_order')}</button>
                : i.asked ? <span className="badge badge--neutral badge--plain">{t('sup_asked')}</span>
                  : <button className="btn btn--outline btn--small" disabled={busy} onClick={() => wish({ item: String(i.id) })}>{t('sup_wish')}</button>}
          </div>))}</div>
        <div className="cap" style={{ marginTop: 4 }}>{t('sup_own')}</div>
        <div className="sup__add">
          <input className="inp" maxLength={60} placeholder={t('sup_ownPh')} value={own} onChange={(ev) => setOwn(ev.target.value)} />
          <button className="btn btn--outline" disabled={busy || own.trim().length < 2} onClick={() => { wish({ name: own.trim() }); setOwn(''); }}>{t('sup_wish')}</button>
        </div>
        {d.ownWishes.length > 0 && <div className="cap">{t('sup_wished')}: {d.ownWishes.join(', ')}</div>}
        {past.length > 0 && <><div className="cap" style={{ marginTop: 8 }}>{t('sup_my')}</div>
          <div className="list">{past.map((o) => (
            <div className="row" key={o.id}><span>{nm(o.item, lang)}<br /><span className="cap">{t('sup_no')} {o.id}{o.status === 'REJECTED' && o.answer ? ' · ' + o.answer : ''}</span></span>
              <span className={'badge badge--' + TONE[o.status]}>{t('sup_st_' + o.status)}</span></div>))}</div></>}
        <div className="sheet__foot"><button className="btn btn--outline btn--block" onClick={() => setOpen(false)}>{t('close')}</button></div>
      </div></div>}
    </div>
  );
}

const WHY = ['Недавно уже получали эту вещь', 'Вещь закончилась, ждём завоз', 'Уточните у коменданта'];
const arrival = (n) => (n.lack > 0
  ? 'Ближайший заезд ' + ruDate(n.date) + ': ' + n.people + ' чел. Наборов при заезде ' + n.kits + ', не хватает ' + n.lack
  : 'Ближайший заезд ' + ruDate(n.date) + ': ' + n.people + ' чел. Наборов при заезде хватает: ' + n.kits);

/** Кладовщик: что сделать сейчас. Одобрить или отказать, выдать одобренное. */
export function StoreTasks({ d, reload, permits, goIssue, goStock }) {
  const [busy, setBusy] = useState(false);
  const [no, setNo] = useState(null);
  const run = (p, ok) => { if (busy) return; setBusy(true); p.then(() => { toast(ok); setNo(null); reload(); }).catch((e) => { fail(e); reload(); }).finally(() => setBusy(false)); };
  const decide = (o, ok, answer) => run(post('/supply/orders/' + o.id + '/decide', { ok: String(ok), answer: answer || '' }), ok ? 'Одобрено: вещь отложена, жилец получил сообщение' : 'Отказано: жилец увидит причину');
  const issue = (o) => run(post('/supply/orders/' + o.id + '/issue'), 'Выдано. Жилец получил сообщение');
  const none = d.fresh.length === 0 && d.ready.length === 0;
  return (
    <>
      <div className="sup__todo">
        <div className={'sup__t' + (d.todo.approve ? ' sup__t--hot' : '')}><b className="num">{d.todo.approve}</b><span>одобрить заказ</span></div>
        <div className={'sup__t' + (d.todo.issue ? ' sup__t--hot' : '')}><b className="num">{d.todo.issue}</b><span>выдать по заказу</span></div>
        <button className="sup__t" onClick={goIssue}><b className="num">{permits}</b><span>выдать по разрешению коменданта</span></button>
        <button className="sup__t" onClick={goStock}><b className="num">{d.todo.low}</b><span>вещей заканчивается</span></button>
      </div>
      {d.next && <div className={'alert' + (d.next.lack > 0 ? ' alert--warn' : '')}>{arrival(d.next)}</div>}
      {d.todo.wishes > 0 && <button className="btn btn--outline btn--block" onClick={goStock}>Жильцы просят завезти: {d.todo.wishes}</button>}
      {none && <Empty>Сейчас заказов нет. Новые появятся здесь сами</Empty>}
      {d.fresh.length > 0 && <div className="slot">
        <div className="cap">Ждут вашего решения</div>
        {d.fresh.map((o) => (
          <div className="sup__o" key={o.id}>
            <div className="row"><b style={{ fontWeight: 500 }}>{o.item}</b><span className="cap num">№ {o.id}</span></div>
            <div className="aa-body-sm">{o.fio} · таб. <span className="num">{o.personId}</span> · место <span className="num">{o.bed}</span></div>
            <div className="cap">Заказано <span className="num">{ruTime(o.createdAt)}</span> · {o.lastIssuedAt ? <>эту вещь получал(а) <span className="num">{ruTime(o.lastIssuedAt)}</span></> : 'раньше эту вещь не получал(а)'} · на складе <span className="num">{o.stock}</span></div>
            {no === o.id ? <div className="sup__why">
              <div className="cap">Причина отказа: жилец её увидит</div>
              {WHY.map((w) => <button key={w} className="btn btn--outline btn--small" disabled={busy} onClick={() => decide(o, false, w)}>{w}</button>)}
              <button className="plain" onClick={() => setNo(null)}>Не отказывать</button>
            </div> : <div className="sup__btns">
              <button className="btn btn--primary" disabled={busy || o.stock <= 0} onClick={() => decide(o, true)}>Одобрить</button>
              <button className="btn btn--outline" disabled={busy} onClick={() => setNo(o.id)}>Отказать</button>
            </div>}
            {o.stock <= 0 && <div className="cap">На складе этой вещи нет: внесите завоз во вкладке «Остатки» или откажите</div>}
          </div>))}
      </div>}
      {d.ready.length > 0 && <div className="slot">
        <div className="cap">Одобрены, ждут выдачи</div>
        {d.ready.map((o) => (
          <div className="sup__o" key={o.id}>
            <div className="row"><b style={{ fontWeight: 500 }}>{o.item}</b><span className="permit__n num sup__no">№ {o.id}</span></div>
            <div className="aa-body-sm">{o.fio} · таб. <span className="num">{o.personId}</span> · место <span className="num">{o.bed}</span></div>
            <button className="btn btn--inverted btn--block" disabled={busy} onClick={() => issue(o)}>Выдать и отметить</button>
          </div>))}
      </div>}
      {d.done.length > 0 && <details className="slot sup__hist"><summary className="cap">Закрытые заказы: {d.done.length}</summary>
        <div className="list">{d.done.map((o) => (
          <div className="row" key={o.id}><span>№ <span className="num">{o.id}</span> · {o.item}<br /><span className="cap">{o.fio}{o.answer ? ' · ' + o.answer : ''}</span></span>
            <span className={'badge badge--' + TONE[o.status]}>{o.status === 'ISSUED' ? 'выдано' : o.status === 'REJECTED' ? 'отказ' : 'отменён'}</span></div>))}</div></details>}
    </>
  );
}

/** Кладовщик: остатки, завоз, пожелания жильцов, новая вещь в списке. */
export function StoreStock({ d, reload }) {
  const [busy, setBusy] = useState(false);
  const [add, setAdd] = useState(null);
  const [nw, setNw] = useState({ name: '', stock: '' });
  const run = (p, ok) => { if (busy) return; setBusy(true); p.then((r) => { toast(ok(r)); setAdd(null); setNw({ name: '', stock: '' }); reload(); }).catch((e) => { fail(e); reload(); }).finally(() => setBusy(false)); };
  const told = (r) => (r.told > 0 ? '. Сообщение получили: ' + r.told : '');
  const arrive = () => run(post('/supply/stock', { item: String(add.id), add: add.n }), (r) => 'Завоз внесён: ' + r.name + ', стало ' + r.stock + told(r));
  const create = () => run(post('/supply/items', { name: nw.name.trim(), stock: nw.stock || '0' }), (r) => 'Добавлено в список: ' + r.name + told(r));
  return (
    <>
      {d.wishes.length > 0 && <div className="slot">
        <div className="cap">Жильцы просят завезти</div>
        <div className="list">{d.wishes.map((w) => (
          <div className="row" key={w.name}><span>{w.name}<br /><span className="cap">{w.itemId ? 'есть в списке, остаток 0' : 'в списке этой вещи нет'}</span></span>
            <span style={{ display: 'flex', gap: 8, alignItems: 'center' }}><span className="badge badge--pending badge--plain">просят: {w.count}</span>
              {!w.itemId && <button className="btn btn--outline btn--small" onClick={() => setNw({ name: w.name, stock: '' })}>В список</button>}</span></div>))}</div>
        <div className="cap">Когда внесёте завоз, все просившие получат сообщение</div>
      </div>}
      <div className="slot">
        <div className="cap">Остатки · «мало» при остатке {d.lowAt} и меньше</div>
        <div className="list">{d.items.map((i) => (
          <div key={i.id}>
            <div className="row" style={{ padding: '12px 0' }}>
              <span style={{ minWidth: 0 }}>{i.name}<br /><span className="cap">выдано <span className="num">{i.issued}</span>{i.held > 0 && <> · отложено <span className="num">{i.held}</span></>}{i.wishes > 0 && <> · просят <span className="num">{i.wishes}</span></>}</span></span>
              <span style={{ display: 'flex', gap: 8, alignItems: 'center', flexShrink: 0 }}>
                {i.stock === 0 ? <span className="badge badge--avariya badge--plain">нет</span> : i.low ? <span className="badge badge--pending badge--plain">мало</span> : null}
                <b className="num" style={{ fontSize: 'var(--fs-h3)' }}>{i.stock}</b>
                <button className="btn btn--outline btn--small" onClick={() => setAdd(add && add.id === i.id ? null : { id: i.id, n: '' })}>Завоз</button></span>
            </div>
            {add && add.id === i.id && <div className="sup__add" style={{ paddingBottom: 12 }}>
              <input className="inp num" inputMode="numeric" placeholder="Сколько привезли" value={add.n} onChange={(e) => setAdd({ ...add, n: e.target.value.replace(/\D/g, '').slice(0, 5) })} />
              <button className="btn btn--primary" disabled={busy || !Number(add.n)} onClick={arrive}>Внести</button>
            </div>}
          </div>))}</div>
      </div>
      <div className="slot">
        <div className="cap">Новая вещь в списке</div>
        <input className="inp sup__inp" maxLength={60} placeholder="Название" value={nw.name} onChange={(e) => setNw({ ...nw, name: e.target.value })} />
        <div className="sup__add">
          <input className="inp num" inputMode="numeric" placeholder="Остаток" value={nw.stock} onChange={(e) => setNw({ ...nw, stock: e.target.value.replace(/\D/g, '').slice(0, 5) })} />
          <button className="btn btn--primary" disabled={busy || nw.name.trim().length < 2} onClick={create}>Добавить</button>
        </div>
      </div>
    </>
  );
}

/** Комендант и руководитель: сводка склада. Заказы одобряет и выдаёт кладовщик. */
export default function SupplyPage() {
  const [d, reload, err] = useLoad(() => get('/supply/desk'), []);
  useEffect(() => { const id = setInterval(reload, 30000); return () => clearInterval(id); }, []);
  if (!d) return <Loading error={err} />;
  return (
    <>
      <div className="head"><div><h1>Склад</h1><div className="head__sub">Заказы жильцов одобряет и выдаёт кладовщик. Здесь видно, что на складе и чего не хватает</div></div></div>
      <div className="stats stats--4">
        <Stat cls="stat--dark" label="Ждут решения кладовщика" value={d.todo.approve} />
        <Stat label="Одобрены, ждут выдачи" value={d.todo.issue} tone="ink" cls={d.todo.issue ? 'stat--yellow' : ''} />
        <Stat label="Вещей заканчивается" value={d.todo.low} tone={d.todo.low ? 'alarm' : 'ink'} />
        <Stat label="Просят завезти" value={d.todo.wishes} tone="ink" />
      </div>
      {d.next && <div className={'alert' + (d.next.lack > 0 ? ' alert--warn' : '')} style={{ marginTop: 16 }}>{arrival(d.next)}</div>}
      <div className="sup__desk">
        <div className="card">
          <div className="cap">Остатки</div>
          <table className="tbl"><thead><tr><th>Вещь</th><th className="r">Остаток</th><th className="r">Отложено</th><th className="r">Выдано</th><th className="r">Просят</th></tr></thead>
            <tbody>{d.items.map((i) => (
              <tr key={i.id}><td>{i.name}{i.kit && <span className="cap"> · один на заезд</span>}</td>
                <td className="r num">{i.stock === 0 ? <span className="badge badge--avariya badge--plain">нет</span> : i.low ? <><span className="badge badge--pending badge--plain">мало</span> {i.stock}</> : i.stock}</td>
                <td className="r num">{i.held}</td><td className="r num">{i.issued}</td><td className="r num">{i.wishes}</td></tr>))}</tbody></table>
        </div>
        <div style={{ display: 'grid', gap: 16, alignContent: 'start' }}>
          <div className="card">
            <div className="cap">Жильцы просят завезти</div>
            {d.wishes.length === 0 ? <div className="cap" style={{ marginTop: 8 }}>Пожеланий нет</div> : <div className="list">{d.wishes.map((w) => (
              <div className="row" key={w.name}><span>{w.name}{!w.itemId && <span className="cap"> · нет в списке</span>}</span><b className="num">{w.count}</b></div>))}</div>}
          </div>
          <div className="card">
            <div className="cap">Заказы в работе</div>
            {d.fresh.length + d.ready.length === 0 ? <div className="cap" style={{ marginTop: 8 }}>Открытых заказов нет</div> : <div className="list">{[...d.fresh, ...d.ready].map((o) => (
              <div className="row" key={o.id}><span>№ <span className="num">{o.id}</span> · {o.item}<br /><span className="cap">{o.fio} · место <span className="num">{o.bed}</span></span></span>
                <span className={'badge badge--' + TONE[o.status]}>{o.status === 'NEW' ? 'ждёт решения' : 'ждёт выдачи'}</span></div>))}</div>}
          </div>
        </div>
      </div>
    </>
  );
}
