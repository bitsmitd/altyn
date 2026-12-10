import React, { useEffect, useRef, useState } from 'react';
import { useLang } from '../i18n.js';
import { get, post, addDays, enc, ruDate, ruDay, ruTime, shiftName, weekDay } from '../api.js';
import { Empty, Icon, I, Loading, fail, toast, useLoad } from '../ui.jsx';
import logo from '../ds/assets/logo-color-black.svg';
import Kern from '../Kern.jsx';
import { ProfileHead, RoleProfile } from './Profile.jsx';
import { SupplyCard, StoreStock, StoreTasks } from './Supply.jsx';

const CHAT = 'M4 5h16v11H10l-5 4v-4H4z|M8 9h8|M8 12h5';

/** Переключатель окон для человека с несколькими ролями: жильё, занятия, заявки службы. */
const Win = React.createContext(null);

/** Порядок слов зависит от языка: «место 2» по-русски и «2-орун» по-кыргызски. */
const ord = (lang, n, w) => (lang === 'ky' ? n + '-' + w : w + ' ' + n);

const Shell = ({ title, sub, onExit, nav, tab, setTab, children, noWin }) => {
  const sw = React.useContext(Win);
  return (
  <div className="mob">
    <header className="mob__bar"><img src={logo} alt="Альянс Алтын" />
      {onExit && <button className="mob__exit" onClick={onExit} aria-label="Выйти"><Icon d={I.out} /></button>}</header>
    {!noWin && sw}
    <main className="mob__body">
      <div><h2>{title}</h2>{sub && <div className="cap" style={{ marginTop: 4 }}>{sub}</div>}</div>
      {children}
    </main>
    {nav && <nav className="mob__nav">{nav.map(([k, name, icon, cnt]) => (
      <button key={k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}><Icon d={icon} size={22} />{name}{cnt > 0 && <i className="cnt">{cnt}</i>}</button>))}</nav>}
  </div>
  );
};

const DayStrip = ({ days, value, onChange, today, t }) => (
  <div className="daystrip">{days.map((d) => (
    <button key={d} className={'day' + (d === value ? ' day--on' : '') + (d === today ? ' day--today' : '')} onClick={() => onChange(d)}>
      {d === today ? t('today') : t('wd')[new Date(d + 'T00:00:00Z').getUTCDay()]}<b>{d.slice(8, 10)}</b></button>))}</div>
);

/** Выбор языка для тех, у кого нет окна «Жильё» с профилем. */
const LangPick = ({ lang, setLang, t }) => (
  <div className="slot"><div className="cap">{t('language')}</div>
    <div className="langs">{[['ky', 'Кыргызча'], ['ru', 'Русский'], ['en', 'English']].map(([k, n]) => (
      <button key={k} className={'langs__i' + (lang === k ? ' langs__i--on' : '')} onClick={() => setLang(k)}>{n}</button>))}</div></div>
);

/** Вахтовик: моё место, спорт, сообщение о поломке. Два языка, крупные кнопки, печатать не нужно. */
export function Worker({ me, onExit }) {
  const [tab, setTab] = useState('home');
  const [lang, setLang, t] = useLang();
  const [p, reloadP, err] = useLoad(() => get('/people/' + enc(me.id)), [me.id]);
  const [my, reloadMy] = useLoad(() => get('/sport/my?person=' + enc(me.id)), [me.id]);
  const [tickets, reloadT] = useLoad(() => get('/tickets?person=' + enc(me.id)), [me.id]);
  // Ответы коменданта на просьбы: пока жилец не нажал «Понятно», они стоят первыми на главной и горят красным в меню.
  const [asks, reloadAsks] = useLoad(() => get('/requests/my?person=' + enc(me.id)), [me.id]);
  const seenKey = 'altyn.seen.' + me.id;
  const [seen, setSeen] = useState(() => { try { return JSON.parse(localStorage.getItem(seenKey) || '[]'); } catch (x) { return []; } });
  // Заезд, выезд, записка сменщика: всё, что вахтовик делает сам.
  const [wh, reloadWh] = useLoad(() => get('/worker/home?person=' + enc(me.id)).catch(() => null), [me.id]);
  useEffect(() => { const id = setInterval(() => { reloadAsks(); reloadP(); reloadWh(); }, 20000); return () => clearInterval(id); }, []);
  const news = ((asks && asks.list) || []).filter((r) => (r.status === 'APPROVED' || r.status === 'REJECTED') && !seen.includes(r.id));
  const markSeen = (id) => { const next = [...seen, id]; setSeen(next); localStorage.setItem(seenKey, JSON.stringify(next)); };
  if (!p) return <Shell title={me.name} onExit={onExit}><Loading error={err} /></Shell>;
  const e = p.employee || {};
  const waiting = (tickets || []).filter((x) => x.status === 'DONE' && x.confirmed == null).length;
  const asked = ((asks && asks.list) || []).filter((r) => r.waiting === 'worker').length;
  const nav = [['home', t('home'), I.home, news.length + asked + (wh && wh.noteForMe ? 1 : 0)], ['sport', t('sport'), I.sport], ['ticket', t('ticket'), I.wrench, waiting], ['chat', t('chat'), CHAT, asked], ['profile', t('profile'), I.user]];
  return (
    <Shell title={tab === 'home' ? e.fio || me.name : tab === 'sport' ? t('sport') : tab === 'profile' ? t('profile') : tab === 'chat' ? t('chat') : t('whatBroke')}
      sub={tab === 'home' ? [e.department, e.position].filter(Boolean).join(' · ') || t('tab') + ' ' + me.id : tab === 'sport' ? t('sportSub') : tab === 'profile' ? null : tab === 'chat' ? t('chatSub') : t('pickKind')}
      nav={nav} tab={tab} setTab={setTab}>
      {tab === 'home' && <div className="who"><span>{t('tab')} <b className="num">{me.id}</b></span>{e.shift && <span>{t(e.shift)} {t('shift').toLowerCase()}</span>}{e.camp && <span>{e.camp}</span>}{e.crew && <span>{t('crew')}: {e.crew}</span>}{(me.roles || []).includes('service') && me.service && me.service !== e.department && <span>{me.service}</span>}</div>}
      {tab === 'home' && <Home news={news} markSeen={markSeen} lang={lang} p={p} t={t} my={my} me={me} wh={wh} reloadWh={reloadWh} reloadAsks={reloadAsks} moveOpen={((asks && asks.list) || []).some((r) => r.status === 'NEW' && r.kind === 'MOVE')} onChanged={() => { reloadMy(); reloadP(); }} onTicket={() => { reloadT(); reloadP(); }} goTicket={() => setTab('ticket')} goSport={() => setTab('sport')} />}
      {tab === 'sport' && <Sport me={me} onChanged={reloadMy} t={t} />}
      {tab === 'chat' && <MoveAsk me={me} t={t} p={p} goTicket={() => setTab('ticket')} mode="profile" reloadAsks={reloadAsks} />}
      {tab === 'profile' && <><Profile me={me} e={e} t={t} lang={lang} setLang={setLang} onExit={onExit} reloadAsks={reloadAsks} /></>}
      {tab === 'ticket' && <TicketTab me={me} p={p} t={t} tickets={tickets} reload={() => { reloadT(); reloadP(); }} />}
    </Shell>
  );
}

/** Профиль: кто я, язык приложения, выход. Язык выбирается здесь, чтобы не занимать место на рабочих экранах. */
function Profile({ me, e, t, lang, setLang, onExit, reloadAsks }) {
  const [fix, setFix] = useState(null);
  const [busy, setBusy] = useState(false);
  // Бланк исправления: что записано сейчас и как должно быть. Комендант читает по-русски, поэтому текст просьбы собирается на русском.
  const FIELDS = [['fio', t('fioLabel'), 'ФИО', e.fio || me.name], ['department', t('department'), 'Подразделение', e.department], ['position', t('position'), 'Должность', e.position],
    ['shift', t('shift'), 'Смена', e.shift ? t(e.shift) : ''], ['camp', t('camp'), 'Лагерь', e.camp], ['other', t('fixOther'), 'Другое', '']];
  const sendFix = () => {
    const f = FIELDS.find((x) => x[0] === fix.field); if (!f || !fix.value.trim() || busy) return;
    const text = (f[0] === 'other' ? 'Исправить данные: ' + fix.value.trim() : 'Исправить «' + f[2] + '»: сейчас «' + (f[3] || 'не указано') + '», должно быть «' + fix.value.trim() + '»')
      + (fix.note.trim() ? '. Пояснение: ' + fix.note.trim() : '');
    setBusy(true);
    post('/requests', { person: me.id, kind: 'DATA', text }).then(() => { toast(t('fixSent')); setFix(null); reloadAsks && reloadAsks(); }).catch(fail).finally(() => setBusy(false));
  };
  const cur = fix && FIELDS.find((x) => x[0] === fix.field);
  return (
    <>
      <div className="slot">
        <ProfileHead name={e.fio || me.name} role={e.position || t('role_worker')} sub={e.department} />
        <div className="list" style={{ marginTop: 12 }}>
          <div className="row"><span className="muted">{t('tab')}</span><b className="num">{me.id}</b></div>
          {e.crew && <div className="row"><span className="muted">{t('crew')}</span><b>{e.crew}</b></div>}
          <div className="row"><span className="muted">{t('camp')}</span><b>{e.camp || '—'}</b></div>
          {e.shift && <div className="row"><span className="muted">{t('shift')}</span><b>{t(e.shift)}</b></div>}
        </div>
        <button className="btn btn--outline btn--block prof__fix" onClick={() => setFix({ field: 'fio', value: '', note: '' })}>{t('fixAsk')}</button>
      </div>
      <div className="slot"><Kern tab={me.id} lang={lang} /></div>
      {fix && <div className="sheet" onClick={(ev) => ev.target === ev.currentTarget && setFix(null)}><div className="sheet__box sheet__box--tall">
        <h3>{t('fixTitle')}</h3>
        <div className="cap">{t('fixWho')}</div>
        <div className="reasons2" style={{ margin: '12px 0' }}>{FIELDS.map(([k, n]) => (
          <button key={k} className={'tab' + (fix.field === k ? ' tab--on' : '')} onClick={() => setFix({ ...fix, field: k })}>{n}</button>))}</div>
        {cur && cur[0] !== 'other' && <div className="list" style={{ marginBottom: 12 }}><div className="row"><span className="muted">{t('fixNow')}</span><b style={{ textAlign: 'right' }}>{cur[3] || t('fixEmpty')}</b></div></div>}
        <input className="inp" maxLength={160} placeholder={t('fixNew')} value={fix.value} onChange={(ev) => setFix({ ...fix, value: ev.target.value })} />
        <input className="inp" style={{ marginTop: 8 }} maxLength={200} placeholder={t('fixNote')} value={fix.note} onChange={(ev) => setFix({ ...fix, note: ev.target.value })} />
        <div className="sheet__foot">
          <button className="btn btn--primary btn--block" disabled={busy || !fix.value.trim()} onClick={sendFix}>{t('fixSend')}</button>
          <button className="btn btn--outline btn--block" onClick={() => setFix(null)}>{t('cancel')}</button>
        </div>
      </div></div>}
      <div className="slot">
        <div className="cap">{t('language')}</div>
        <div className="langs">{[['ky', 'Кыргызча'], ['ru', 'Русский'], ['en', 'English']].map(([k, n]) => (
          <button key={k} className={'langs__i' + (lang === k ? ' langs__i--on' : '')} onClick={() => setLang(k)}>{n}</button>))}</div>
      </div>
      <button className="btn btn--outline btn--block" onClick={onExit}>{t('exit')}</button>
    </>
  );
}

const daysBetween = (a, b) => Math.round((new Date(b + 'T00:00:00Z') - new Date(a + 'T00:00:00Z')) / 86400000);

function Home({ p, t, my, me, onChanged, goTicket, goSport, lang, news = [], markSeen, wh, reloadWh, moveOpen, reloadAsks, onTicket }) {
  const s = p.stay, e = p.employee;
  const [note, setNote] = useState(null);
  const [chk, setChk] = useState({ linen: false, things: false });
  const [noisy, setNoisy] = useState(false);
  const [askKey, setAskKey] = useState(0);
  // Двойное касание не должно отправить одно и то же дважды: пока запрос идёт, второй не уходит.
  const lock = useRef(false);
  const once = (fn) => { if (lock.current) return Promise.resolve(false); lock.current = true; return fn().finally(() => { lock.current = false; }); };
  const [sureB, setSureB] = useState(null);
  const act = (path, body, msg) => once(() => post(path, { person: me.id, ...body }).then(() => { msg && toast(msg); reloadWh(); onChanged(); return true; }).catch((x) => { fail(x); return false; }));
  const dTo = (n) => (n <= 0 ? t('today') : n === 1 ? t('tomorrow') : t('daysTo')[0] + n + t('daysTo')[1]);
  const sendNoisy = () => once(() => post('/requests', { person: me.id, kind: 'MOVE', reason: 'SHIFT', text: 'Мешают спать: сосед работает в другую смену' })
    .then(() => { toast(t('noisySent')); setNoisy(false); setAskKey(askKey + 1); reloadAsks && reloadAsks(); }).catch((x) => { fail(x); setNoisy(false); }));
  const dep = s && wh && wh.departure;
  const up = (my || []).filter((b) => !b.past);
  // Отмена записи вторым касанием: место сразу уходит следующему в очереди, вернуть его нельзя.
  const cancel = (b) => {
    if (sureB !== b.bookingId) { setSureB(b.bookingId); setTimeout(() => setSureB(null), 4000); return; }
    setSureB(null);
    once(() => post('/sport/cancel', { bookingId: String(b.bookingId), person: me.id }).then(() => { toast(t('cancelled')); onChanged(); }).catch(fail));
  };
  const total = s && s.plannedOut ? daysBetween(s.dateIn, s.plannedOut) : 0;
  const day = s ? Math.min(total, Math.max(1, daysBetween(s.dateIn, p.today) + 1)) : 0;
  const wd = t('wd');
  return (
    <>
      {news.map((r) => (<div key={r.id} className={'slot slot--news' + (r.status === 'APPROVED' ? ' slot--news-ok' : '')}>
        <div className="row"><span className="badge badge--alarm">{t('newsNew')}</span><span className="cap num">{ruTime(r.decidedAt)}</span></div>
        <div><span className="cap">{r.kind === 'MOVE' ? t('k_MOVE') + ': ' + t('r_' + r.reason) : t('k_' + r.kind)}</span><br />
          <b style={{ fontSize: 'var(--fs-h3)', fontWeight: 500 }}>{r.status === 'REJECTED' ? t('q_REJECTED') : r.kind === 'MOVE' ? t('q_APPROVED') + '. ' + t('newPlace') + ': ' + r.toBed : t('q_DONE')}</b></div>
        {r.answer && <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{r.status === 'APPROVED' && r.kind !== 'MOVE' ? t('answer') : t('newsWhy')}:</b> {r.answer}</div>}
        <Permit r={r} t={t} title={r.kind === 'MOVE' ? t('k_MOVE') : t('k_' + r.kind)} />
        {r.decidedBy && <div className="cap">{t('newsBy')}: {r.decidedBy}</div>}
        <button className="btn btn--inverted btn--block" onClick={() => markSeen(r.id)}>{t('newsOk')}</button>
      </div>))}
      {wh && wh.noteForMe && <div className="slot slot--news slot--news-ok">
        <div className="row"><b style={{ fontWeight: 500 }}>{t('noteFrom')}</b><span className="cap num">{ruTime(wh.noteForMe.createdAt)}</span></div>
        <div className="notetext">«{wh.noteForMe.text}»</div>
        <div className="cap">{wh.noteForMe.from}</div>
        <button className="btn btn--inverted btn--block" onClick={() => act('/worker/note/seen', { id: String(wh.noteForMe.id) })}>{t('noteRead')}</button>
      </div>}
      {dep && <div className="slot slot--hot">
        <div className="bigline">{dep.days <= 0 ? t('outToday') : t('outTomorrow')} · <span className="num">{ruDay(dep.date)}</span></div>
        {dep.next && <div className="aa-body-sm">{t('nextOnBed')}: <b style={{ fontWeight: 500 }}>{dep.next}</b></div>}
        {wh.leftAt ? <div><span className="badge badge--norma">{t('bedGiven')}</span></div> : <>
          <label className="chk"><input type="checkbox" checked={chk.linen} onChange={(x) => setChk({ ...chk, linen: x.target.checked })} /><span>{t('chkLinen')}</span></label>
          <label className="chk"><input type="checkbox" checked={chk.things} onChange={(x) => setChk({ ...chk, things: x.target.checked })} /><span>{t('chkThings')}</span></label>
          <button className="btn btn--primary btn--block" disabled={!chk.linen || !chk.things} onClick={() => act('/worker/leaving', { linen: 'true', things: 'true' }, t('bedGiven'))}>{t('giveBed')}</button>
        </>}
      </div>}
      {s ? (
        <div className="panel-y">
          <div><div className="cap">{t('myPlace')}</div><div className="big">{s.roomCode}</div>
            <div className="aa-body-sm" style={{ marginTop: 6 }}>{ord(lang, s.bedCode.split('-').pop(), t('bed'))} · {t('building')} {s.building}{p.room ? ', ' + ord(lang, p.room.floor, t('floor')) : ''} · {s.camp}</div></div>
          <div className="kv">
            <div><span className="cap">{t('rotation')}</span><b className="num">{ruDay(s.dateIn)} – {ruDay(s.plannedOut)}</b></div>
            {e && e.shift && <div><span className="cap">{t('shift')}</span><b>{t(e.shift)}, <span className="num">{e.shift === 'DAY' ? '08:00–20:00' : '20:00–08:00'}</span></b></div>}
          </div>
          {total > 0 && <div>
            <div className="row" style={{ fontSize: 'var(--fs-caption)', marginBottom: 8 }}><span>{t('dayOf')}</span><b className="num">{day} {t('of')} {total}</b></div>
            <div className="bar" style={{ background: 'rgba(18,18,18,.16)' }}><span className="dark" style={{ width: (100 * day / total) + '%' }} /></div>
          </div>}
        </div>
      ) : (
        <div className="slot"><div className="slot__name">{t('notHere')}</div>
          {wh && wh.arrival ? <>
            <div className="bigline">{t('soonIn')}: <span className="num">{ruDay(wh.arrival.date)}</span> · {dTo(wh.arrival.days)}</div>
            {wh.arrival.bed ? <>
              <div className="aa-body-sm">{t('yourBed')}: <b className="num" style={{ fontWeight: 500 }}>{wh.arrival.bed}</b></div>
              {wh.arrival.now && <div className="cap">{t('nowThere')}: {wh.arrival.now}{wh.arrival.nowLeaves ? ' · ' + t('leavesThatDay') : ''}</div>}
              <div className="cap">{t('prelim')}</div>
            </> : <div className="cap">{t('willAssign')}</div>}
          </> : <div className="cap">{p.ownBed ? t('ownBed') + ': ' + p.ownBed.code : t('willAssign')}</div>}</div>
      )}
      {s && wh && wh.canArrive && <button className="btn btn--inverted btn--block" style={{ minHeight: 56 }} onClick={() => act('/worker/arrived', {}, t('arrivedOk'))}>{t('iArrived')}</button>}
      {s && <div className="row" style={{ justifyContent: 'flex-start', gap: 8, flexWrap: 'wrap' }}><span className={'badge badge--' + (s.linen ? 'norma' : 'pending')}>{s.linen ? t('linenYes') : t('linenNo')}</span>
        {wh && wh.arrivedAt && <span className="badge badge--norma">{t('arrivedOk')}</span>}</div>}
      {s && <div className="tiles">
        <button className="tile" onClick={() => { const el = document.getElementById('myroom'); el && el.scrollIntoView({ behavior: 'smooth', block: 'start' }); }}><Icon d={I.home} size={28} />{t('tileRoom')}</button>
        <button className="tile" onClick={goTicket}><Icon d={I.wrench} size={28} />{t('ticket')}</button>
        <button className="tile" onClick={goSport}><Icon d={I.sport} size={28} />{t('tileSport')}</button>
      </div>}
      {s && <div className="slot" id="myroom">
        <div className="cap">{t('inRoom')}</div>
        <div className="list">
          {(p.roommates || []).length === 0 && <div className="row"><span className="muted">{t('alone')}</span></div>}
          {(p.roommates || []).map((m) => (<div className="row" key={m.id}><span>{m.fio}<br /><span className="cap">{ord(lang, m.bed.split('-').pop(), t('bed'))}{m.plannedOut ? ' · ' + (lang === 'ky' ? ruDay(m.plannedOut) + ' ' + t('until') : t('until') + ' ' + ruDay(m.plannedOut)) : ''}</span></span></div>))}
          {p.partner && <div className="row"><span>{t('partner')}: {p.partner.fio || p.partner.tab}<br /><span className="cap">{p.partner.here ? t('onShift') : t('atHome')}</span></span></div>}
        </div>
        {p.partner && wh && wh.myNote && note === null && <div className="cap">{t('noteTo')}: «{wh.myNote.text}» · {wh.myNote.seenAt ? t('noteSeen') : t('noteNotSeen')}</div>}
        {p.partner && wh && wh.partner && (note === null
          ? <button className="btn btn--outline btn--block" onClick={() => setNote(wh && wh.myNote && !wh.myNote.seenAt ? wh.myNote.text : '')}>{t('noteTo')}</button>
          : <>
            <textarea className="inp" rows={3} maxLength={380} autoFocus placeholder={t('noteHint')} value={note} onChange={(x) => setNote(x.target.value)} />
            <div style={{ display: 'grid', gap: 8 }}>
              <button className="btn btn--primary" style={{ flex: 1 }} disabled={!note.trim()} onClick={() => act('/worker/note', { text: note }, t('noteSaved')).then((ok) => ok && setNote(null))}>{t('noteSend')}</button>
              <button className="btn btn--outline" onClick={() => setNote(null)}>{t('close')}</button></div>
          </>)}
        {(p.roommates || []).length > 0 && !moveOpen && (noisy
          ? <div className="slot--ask" style={{ padding: 12, borderRadius: 12 }}>
            <div className="aa-body-sm">{t('noisySure')}</div>
            <div style={{ display: 'grid', gap: 8 }}>
              <button className="btn btn--primary" style={{ flex: 1 }} onClick={sendNoisy}>{t('send')}</button>
              <button className="btn btn--outline" onClick={() => setNoisy(false)}>{t('close')}</button></div></div>
          : <button className="btn btn--outline btn--block" onClick={() => setNoisy(true)}>{t('noisyBtn')}</button>)}
      </div>}
      {s && <MoveAsk key={askKey} me={me} t={t} p={p} goTicket={goTicket} skip={news.map((r) => r.id)} reloadAsks={reloadAsks} onTicket={onTicket} />}
      {s && <SupplyCard me={me} t={t} lang={lang} />}
      <div className="slot">
        <div className="cap">{t('myBookings')}</div>
        {up.length === 0 ? <div className="cap" style={{ marginTop: 8 }}>{t('noBookings')}</div> : (
          <div className="list">{up.map((b) => (
            <div className="row" key={b.bookingId}><span><b className="num">{wd[new Date(b.date + 'T00:00:00Z').getUTCDay()]} {ruDay(b.date)}, {b.start}</b><br /><span className="cap">{b.object} · {b.type}</span></span>
              <button className={'btn btn--small ' + (sureB === b.bookingId ? 'btn--inverted' : 'btn--outline')} onClick={() => cancel(b)}>{sureB === b.bookingId ? t('cancelSure') : t('cancel')}</button></div>))}</div>)}
      </div>
      {p.notifications.length > 0 && <>
        <div className="aa-label">{t('messages')}</div>
        {p.notifications.slice(0, 6).map((n) => (<div key={n.id} className="msg"><div className="cap num">{ruTime(n.ts)}</div><div className="aa-body-sm">{n.text}</div></div>))}
      </>}
    </>
  );
}

const readData = (blob) => new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(r.result); r.onerror = () => no(new Error('Не удалось прочитать запись')); r.readAsDataURL(blob); });

/** Запись голосового: микрофон в браузере на защищённой странице, иначе диктофон телефона. */
function useVoice(t, setAudio) {
  const [rec, setRec] = useState(null);
  const input = useRef();
  const onFile = (e) => { const f = e.target.files[0]; if (f) (f.size > 2500000 ? Promise.reject(new Error(t('voiceBig'))) : readData(f)).then(setAudio).catch(fail); e.target.value = ''; };
  const start = async () => {
    if (rec) { rec.stop(); return; }
    if (!window.isSecureContext || !navigator.mediaDevices || !window.MediaRecorder) { input.current.click(); return; }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const mr = new MediaRecorder(stream);
      const parts = [];
      const stopAt = setTimeout(() => mr.state !== 'inactive' && mr.stop(), 60000);
      mr.ondataavailable = (e) => e.data.size && parts.push(e.data);
      mr.onstop = () => { clearTimeout(stopAt); stream.getTracks().forEach((x) => x.stop()); setRec(null); readData(new Blob(parts, { type: mr.mimeType || 'audio/webm' })).then(setAudio).catch(fail); };
      mr.start(); setRec(mr);
    } catch (e) { toast(t('micDenied')); }
  };
  return { rec, start, input, onFile };
}

/**
 * Просьба о переселении.
 * Главный экран отвечает на вопрос «где я живу», поэтому там нет большой кнопки: только тихая ссылка
 * и — если просьба подана — её статус. Сама просьба идёт тремя шагами: что не так → подробности → проверка.
 * Если дело в поломке, система сначала предлагает заявку о поломке: её чинят, и переезжать не нужно.
 */
/** Разрешение коменданта: жилец показывает этот экран на складе. */
const Permit = ({ r, t, title }) => (r.permit ? (
  <div className="permit">
    <div className="cap">{t('permit')}</div>
    <div className="permit__n num">№ {r.permit}</div>
    <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{title}</b><br />{r.fio} · {t('tab')} <span className="num">{r.personId}</span></div>
    <div className="cap">{t('permitBy')}: {r.decidedBy} · <span className="num">{ruTime(r.decidedAt)}</span></div>
    {r.permitUsedAt ? <div><span className="badge badge--norma">{t('permitUsed')}</span> <span className="cap num">{ruTime(r.permitUsedAt)}</span></div> : <div className="cap">{t('permitShow')}</div>}
  </div>) : null);

/** Склад: кладовщик вводит номер разрешения с экрана жильца, видит, кому и на что оно выдано, и отмечает выдачу. */
export function Store({ me, onExit, onSession }) {
  const [tab, setTab] = useState('todo');
  const [desk, reloadDesk, deskErr] = useLoad(() => get('/supply/desk'), []);
  useEffect(() => { const id = setInterval(() => { reloadDesk(); reload(); }, 20000); return () => clearInterval(id); }, []);
  const [no, setNo] = useState('');
  const [found, setFound] = useState(null);
  const [busy, setBusy] = useState(false);
  const [list, reload] = useLoad(() => get('/permits'), []);
  const check = () => { setBusy(true); get('/permits/' + enc(no.replace(/\D/g, ''))).then(setFound).catch((e) => { setFound(null); fail(e); }).finally(() => setBusy(false)); };
  const give = () => { if (busy) return; setBusy(true); post('/permits/' + enc(found.permit) + '/use').then((r) => { setFound(r); toast('Отмечено: выдано. Жилец получил сообщение'); reload(); }).catch((e) => { fail(e); reload(); }).finally(() => setBusy(false)); };
  const wait = (list || []).filter((x) => !x.usedAt).length;
  return (
    <Shell title={TITLE[tab]} sub={SUB[tab] ? me.name + ' · ' + SUB[tab] : null} onExit={onExit}
      nav={[['todo', 'Задачи', I.bell, desk ? desk.todo.approve + desk.todo.issue : 0], ['work', 'Выдача', I.grid, wait], ['stock', 'Остатки', I.chart, desk ? desk.todo.wishes : 0], ['profile', 'Профиль', I.user]]} tab={tab} setTab={setTab}>
      {tab === 'todo' && (!desk ? <Loading error={deskErr} /> : <StoreTasks d={desk} reload={reloadDesk} permits={wait} goIssue={() => setTab('work')} goStock={() => setTab('stock')} />)}
      {tab === 'stock' && (!desk ? <Loading error={deskErr} /> : <StoreStock d={desk} reload={reloadDesk} />)}
      {tab === 'profile' && <RoleProfile name={me.name} role="Кладовщик" rows={[['Логин', me.login], ['Роль', 'Кладовщик'], ['Табельный номер', me.id]]}
        can={['Одобрять заказы жильцов или отказывать с причиной', 'Выдавать вещи по заказу и по разрешению коменданта', 'Вести остатки, вносить завоз и добавлять вещи в список', 'Расселение и данные жильцов этой роли недоступны']} onExit={onExit}>
        {!me.id && onSession && <LinkTab onSession={onSession} other="Склад" />}</RoleProfile>}
      {tab === 'work' && <>
      <div className="slot">
        <div className="cap">Номер разрешения с экрана жильца</div>
        <input className="inp num" inputMode="numeric" placeholder="0012-345" value={no} onChange={(e) => setNo(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && no.replace(/\D/g, '').length >= 4 && check()} />
        <button className="btn btn--primary btn--block" disabled={busy || no.replace(/\D/g, '').length < 4} onClick={check}>Проверить</button>
      </div>
      {found && <div className="permit">
        <div className="cap">Разрешение коменданта</div>
        <div className="permit__n num">№ {found.permit}</div>
        <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{found.kindName}</b><br />{found.fio} · таб. <span className="num">{found.personId}</span> · место <span className="num">{found.bed}</span></div>
        {found.text && <div className="aa-body-sm">«{found.text}»</div>}
        <div className="cap">Выдал: {found.decidedBy} · <span className="num">{ruTime(found.decidedAt)}</span></div>
        {found.usedAt
          ? <div><span className="badge badge--neutral badge--plain">Уже выдано</span> <span className="cap num">{ruTime(found.usedAt)}{found.usedBy ? ' · ' + found.usedBy : ''}</span></div>
          : <button className="btn btn--inverted btn--block" disabled={busy} onClick={give}>Выдать и отметить</button>}
      </div>}
      <div className="slot">
        <div className="cap">Последние разрешения{wait > 0 ? ' · ждут выдачи: ' + wait : ''}</div>
        {!list ? <Loading /> : list.length === 0 ? <div className="cap" style={{ marginTop: 8 }}>Комендант ещё не выдавал разрешений</div> : (
          <div className="list">{list.map((x) => (
            <button key={x.permit} className="row" style={{ width: '100%', textAlign: 'left', background: 'none' }} onClick={() => { setFound(x); setNo(x.permit); window.scrollTo({ top: 0, behavior: 'smooth' }); }}>
              <span><b className="num" style={{ fontWeight: 500 }}>№ {x.permit}</b> · {x.kindName}<br /><span className="cap">{x.fio} · <span className="num">{ruTime(x.decidedAt)}</span></span></span>
              <span className={'badge badge--' + (x.usedAt ? 'neutral badge--plain' : 'pending')}>{x.usedAt ? 'выдано' : 'ждёт'}</span></button>))}</div>)}
      </div>
      </>}
    </Shell>
  );
}

const TITLE = { todo: 'Задачи', work: 'Выдача', stock: 'Остатки', profile: 'Профиль' };
const SUB = { todo: 'что сделать сейчас', work: 'проверка разрешений коменданта', stock: 'что есть на складе' };

/** Переписка по просьбе: комендант уточняет, жилец отвечает. */
function AskThread({ r, t, reload }) {
  const [txt, setTxt] = useState('');
  const [busy, setBusy] = useState(false);
  const [open, setOpen] = useState(false);
  const th = r.thread || [];
  const canWrite = r.status === 'NEW' || (r.status !== 'CANCELLED' && r.decidedAt && Date.now() - new Date(r.decidedAt) < 3 * 86400000);
  if (!th.length && !canWrite) return null;
  const send = () => { setBusy(true); post('/requests/' + r.id + '/say', { text: txt }).then(() => { setTxt(''); toast(t('thrSent')); reload(); }).catch(fail).finally(() => setBusy(false)); };
  return (<div className="thr">
    {r.waiting === 'worker' && <div><span className="badge badge--alarm">{t('thrAsked')}</span></div>}
    {th.map((m, i) => (<div key={i} className={'thr__m' + (m.from === 'worker' ? ' thr__m--me' : '')}>
      <div className="cap">{m.from === 'worker' ? t('you') : t('commandant')} · <span className="num">{ruTime(m.ts)}</span></div>{m.text}</div>))}
    {canWrite && (r.status === 'NEW' || th.length > 0 || open ? <>
      <input className="inp" value={txt} maxLength={400} placeholder={t('thrReply')} onChange={(e) => setTxt(e.target.value)} />
      {txt.trim() && <button className="btn btn--primary btn--block" disabled={busy} onClick={send}>{t('thrSend')}</button>}
    </> : <button className="quiet" style={{ textAlign: 'left' }} onClick={() => setOpen(true)}><b>{t('thrReply')}</b> →</button>)}
  </div>);
}

function MoveAsk({ me, t, p, goTicket, mode = 'home', skip = [], reloadAsks, onTicket }) {
  const [data, reload0] = useLoad(() => get('/requests/my?person=' + enc(me.id)), [me.id]);
  // Счётчик в меню и карточки на главной берутся из общего списка: он обновляется вместе с этим.
  const reload = () => { reload0(); reloadAsks && reloadAsks(); };
  // «Своими словами»: жилец пишет фразу, система говорит, что это, и отправляет только после подтверждения.
  const [sayTxt, setSayTxt] = useState('');
  const [und, setUnd] = useState(null);
  const [sayBusy, setSayBusy] = useState(false);
  // Шаги: 1 — о чём просьба, 2 — причина (только переселение), 3 — подробности, 4 — проверка.
  const [step, setStep] = useState(0);
  const [kind, setKind] = useState(null);
  const [reason, setReason] = useState(null);
  const [text, setText] = useState('');
  const [wish, setWish] = useState('');
  const [audio, setAudio] = useState(null);
  const [editing, setEditing] = useState(null);
  const [busy, setBusy] = useState(false);
  const v = useVoice(t, setAudio);
  const [sureCancel, setSureCancel] = useState(null);
  if (!data) return null;
  const left = Math.max(0, data.limit - data.used);
  const curs = data.list.filter((r) => r.status === 'NEW');
  const openKind = (k) => curs.some((r) => r.kind === k);
  const fresh = data.list.find((r) => !skip.includes(r.id) && r.status !== 'NEW' && r.status !== 'CANCELLED' && r.decidedAt && Date.now() - new Date(r.decidedAt) < 3 * 86400000);
  const move = kind === 'MOVE';
  const close = () => { setStep(0); setEditing(null); setKind(null); setReason(null); setText(''); setWish(''); setAudio(null); };
  const start = () => { close(); setStep(1); };
  const understand = () => { setSayBusy(true); post('/worker/understand', { person: me.id, text: sayTxt.trim() }).then(setUnd).catch(fail).finally(() => setSayBusy(false)); };
  const sayTicket = () => { if (sayBusy) return; setSayBusy(true); post('/tickets', { person: me.id, category: und.category, text: sayTxt.trim() }).then(() => { toast(t('sent')); setUnd(null); setSayTxt(''); onTicket && onTicket(); }).catch(fail).finally(() => setSayBusy(false)); };
  const sayAsk = () => {
    if (openKind(und.kind)) { toast(t('askKindOpen')); return; }
    const u = und, words = sayTxt.trim();
    close(); setKind(u.kind); setReason(u.reason || null); setText(words); setStep(u.kind === 'MOVE' && !u.reason ? 2 : 3); setUnd(null); setSayTxt('');
  };
  const startEdit = (r) => { setEditing(r); setKind(r.kind); setReason(r.reason); setText(r.text || ''); setWish(r.wish || ''); setAudio(null); setStep(r.kind === 'MOVE' ? 2 : 3); };
  const cancel = (r) => { if (sureCancel !== r.id) { setSureCancel(r.id); setTimeout(() => setSureCancel(null), 4000); return; } setSureCancel(null); post('/requests/' + r.id + '/cancel').then(() => { toast(t('askWithdrawn')); reload(); }).catch(fail); };
  const send = async () => {
    setBusy(true);
    try {
      if (editing) await post('/requests/' + editing.id + '/edit', { reason, text, wish, ...(audio ? { audio } : {}) });
      else await post('/requests', { person: me.id, kind, reason, text, wish, audio });
      toast(editing ? t('saved') : t('askSent')); close(); reload();
    } catch (e) { fail(e); }
    setBusy(false);
  };
  const hasVoice = audio || (editing && editing.audio);
  const needWords = ((move && reason === 'OTHER') || kind === 'OTHER' || kind === 'STAY') && !text.trim() && !hasVoice;
  const blocked = (k) => left === 0 && k !== 'HEALTH' && !(editing && editing.reason !== 'HEALTH');
  const myShift = p && p.employee && p.employee.shift;
  const mates = (p && p.roommates) || [];
  const otherShift = mates.filter((m) => m.shift && myShift && m.shift !== myShift);
  const name = (r) => (r.kind === 'MOVE' ? t('k_MOVE') + ': ' + t('r_' + r.reason) : t('k_' + r.kind));
  const badge = (r) => <span className={'badge badge--' + (r.status === 'APPROVED' ? 'norma' : r.status === 'NEW' ? 'pending' : 'neutral badge--plain')}>{r.status === 'APPROVED' && r.kind !== 'MOVE' ? t('q_DONE') : t('q_' + r.status)}</span>;
  const body = (r) => (<>
    {r.text && <div className="aa-body-sm">{r.text}</div>}
    {r.audio && <audio controls preload="none" src={r.audio} style={{ width: '100%' }} />}
    {r.transcript && <div className="said">«{r.transcript}»</div>}
    {r.wish && <div className="cap">{t('askWishIs')}: {r.wish}</div>}
  </>);
  const dots = move || !kind ? [1, 2, 3, 4] : [1, 3, 4];
  const firstStep = editing && step === (move ? 2 : 3);

  const sheet = step > 0 && (
    <div className="sheet" onClick={(e) => e.target === e.currentTarget && close()}><div className="sheet__box sheet__box--tall">
      <div className="steps">{dots.map((n) => <i key={n} className={n <= step ? 'on' : ''} />)}</div>
      {step === 1 && <>
        <h3>{t('askKind')}</h3>
        <div className="cap">{t('askKindSub')}</div>
        <div className="reasons">{Object.keys(data.kinds).map((k) => (
          <button key={k} className={'reason' + (kind === k ? ' reason--on' : '')} disabled={openKind(k)} onClick={() => { setKind(k); setReason(null); }}>
            {t('k_' + k)}<small>{openKind(k) ? t('askKindOpen') : t('ks_' + k)}</small></button>))}</div>
        <div className="sheet__gap"><b style={{ fontWeight: 500 }}>{t('askRoomTip')}</b>
          {goTicket && <button className="btn btn--inverted btn--small" style={{ marginTop: 8 }} onClick={() => { close(); goTicket(); }}>{t('askRoomGo')}</button>}</div>
        <div className="sheet__foot">
        <button className="btn btn--primary btn--block" disabled={!kind} onClick={() => setStep(move ? 2 : 3)}>{t('next')}</button>
        <button className="btn btn--outline btn--block" onClick={close}>{t('askClose')}</button>
        </div>
      </>}
      {step === 2 && <>
        <h3>{editing ? t('editAsk') : t('askWhat')}</h3>
        <div className="cap">{t('askWhatSub')}</div>
        <div className="reasons">{Object.keys(data.reasons).map((k) => (
          <button key={k} className={'reason' + (reason === k ? ' reason--on' : '')} disabled={blocked(k)} onClick={() => setReason(k)}>{t('r_' + k)}</button>))}</div>
        {left === 0 && !editing && <div className="sheet__gap">{t('askNoLeft')}</div>}
        {reason === 'SHIFT' && (otherShift.length > 0
          ? <div className="sheet__gap">{t('askShiftYes')}: {otherShift.map((m) => m.fio).join(', ')}</div>
          : mates.length === 0 ? <div className="sheet__gap">{t('askShiftAlone')}</div>
          : <div className="sheet__gap">{t('askShiftNo')}</div>)}
        {reason === 'ROOM' && <div className="sheet__gap">
          <b style={{ fontWeight: 500 }}>{t('askRoomTip')}</b><div className="aa-body-sm" style={{ marginTop: 4 }}>{t('askRoomTipSub')}</div>
          {goTicket && <button className="btn btn--inverted btn--small" style={{ marginTop: 8 }} onClick={() => { close(); goTicket(); }}>{t('askRoomGo')}</button>}</div>}
        {reason === 'HEALTH' && <div className="sheet__gap">{t('askHealthTip')}</div>}
        <div className="sheet__foot">
        <button className="btn btn--primary btn--block" disabled={!reason} onClick={() => setStep(3)}>{t('next')}</button>
        <button className="btn btn--outline btn--block" onClick={firstStep ? close : () => setStep(1)}>{firstStep ? t('cancelEdit') : t('backStep')}</button>
        </div>
      </>}
      {step === 3 && <>
        <h3>{move ? t('askTell') : t('k_' + kind)}</h3>
        <div className="cap">{needWords || kind === 'OTHER' || kind === 'STAY' || (move && reason === 'OTHER') ? t('otherNeed') : move ? t('askTellSub') : t('kt_' + kind)}</div>
        <textarea className="inp inp--area" rows={3} placeholder={move ? t('askWords') : t('kp_' + kind)} value={text} onChange={(e) => setText(e.target.value)} />
        <input ref={v.input} type="file" accept="audio/*" capture hidden onChange={v.onFile} />
        {audio ? <div className="photo"><audio controls src={audio} style={{ width: '100%' }} /><button className="btn btn--outline btn--small" onClick={() => setAudio(null)}>{t('removeVoice')}</button></div>
          : <button className={'photo__add' + (v.rec ? ' photo__add--rec' : '')} onClick={v.start}><Icon d={I.mic} size={26} />{v.rec ? t('stopVoice') : editing && editing.audio ? t('replaceVoice') : t('askVoice')}</button>}
        {move && <input className="inp" placeholder={t('wish')} value={wish} onChange={(e) => setWish(e.target.value)} />}
        <div className="sheet__foot">
        <button className="btn btn--primary btn--block" disabled={needWords || !!v.rec} onClick={() => setStep(4)}>{t('next')}</button>
        <button className="btn btn--outline btn--block" onClick={firstStep ? close : () => setStep(move ? 2 : 1)}>{firstStep ? t('cancelEdit') : t('backStep')}</button>
        </div>
      </>}
      {step === 4 && <>
        <h3>{t('askCheck')}</h3>
        <div className="list">
          <div className="row"><span className="muted">{t('askAbout')}</span><b style={{ textAlign: 'right' }}>{t('k_' + kind)}</b></div>
          <div className="row"><span className="muted">{t('askNow')}</span><b className="num">{p && p.stay ? p.stay.bedCode : ''}</b></div>
          {move && <div className="row"><span className="muted">{t('askReason')}</span><b style={{ textAlign: 'right' }}>{t('r_' + reason)}</b></div>}
          {text.trim() && <div className="row"><span className="muted">{t('askText')}</span><span style={{ textAlign: 'right' }}>{text.trim()}</span></div>}
          {hasVoice && <div className="row"><span className="muted">{t('voice')}</span><b>{t('askHasVoice')}</b></div>}
          {move && wish.trim() && <div className="row"><span className="muted">{t('askWishIs')}</span><b className="num">{wish.trim()}</b></div>}
        </div>
        <div className="sheet__gap"><b style={{ fontWeight: 500 }}>{t('askNext')}</b>
          {move ? <ol className="nextlist"><li>{t('askNext1')}</li><li>{t('askNext2')}</li><li>{t('askNext3')}</li></ol>
            : <ol className="nextlist"><li>{t('askNextA')}</li><li>{t('askNextB')}</li></ol>}</div>
        {!editing && move && <div className="cap">{reason === 'HEALTH' ? t('askHealth') : t('askLeftAfter') + ': ' + Math.max(0, left - 1) + ' ' + t('of') + ' ' + data.limit}</div>}
        <div className="sheet__foot">
        <button className="btn btn--primary btn--block" disabled={busy} onClick={send}>{editing ? t('saveEdit') : t('sendAsk')}</button>
        <button className="btn btn--outline btn--block" onClick={() => setStep(3)}>{t('backStep')}</button>
        </div>
      </>}
    </div></div>);

  if (mode === 'profile') return (
    <div className="slot">
      <div className="cap">{t('myAsks')}</div>
      {data.list.length === 0 ? <div className="cap" style={{ marginTop: 8 }}>{t('askNone')}</div> : data.list.map((r) => (
        <div key={r.id} className="ask">
          <div className="row"><span><b style={{ fontWeight: 500 }}>{name(r)}</b><br /><span className="cap num">{ruTime(r.createdAt)} · {r.fromBed}{r.toBed ? ' → ' + r.toBed : ''}</span></span>{badge(r)}</div>
          {body(r)}
          {r.answer && <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{t('answer')}:</b> {r.answer}</div>}
          <Permit r={r} t={t} title={name(r)} />
          <AskThread r={r} t={t} reload={reload} />
        </div>))}
      <div className="cap" style={{ marginTop: 8 }}>{t('askRule')}</div>
      {p && p.stay && <button className="btn btn--outline btn--block" style={{ marginTop: 8 }} onClick={start}>{t('askMove')}</button>}
      {sheet}
    </div>);

  return (<>
    {curs.map((cur) => (<div className="slot slot--ask" key={cur.id}>
      <div className="row"><span><span className="cap">{t('askTitle')}</span><br /><b style={{ fontWeight: 500 }}>{name(cur)}</b></span>{badge(cur)}</div>
      {body(cur)}
      <AskThread r={cur} t={t} reload={reload} />
      <div className="cap">{t('askWait')}{cur.editedAt ? ' · ' + t('edited').toLowerCase() + ' ' + ruTime(cur.editedAt) : ''}</div>
      <div style={{ display: 'flex', gap: 8, justifyContent: 'space-between', flexWrap: 'wrap' }}><button className="btn btn--outline btn--small" onClick={() => startEdit(cur)}>{t('edit')}</button>
        <button className={'btn btn--small ' + (sureCancel === cur.id ? 'btn--inverted' : 'btn--outline')} onClick={() => cancel(cur)}>{sureCancel === cur.id ? t('askCancelSure') : t('askCancel')}</button></div>
    </div>))}
    {fresh && <div className={'slot slot--ask' + (fresh.status === 'APPROVED' ? ' slot--mine' : '')}>
      <div className="row"><span><span className="cap">{t('askTitle')}</span><br /><b style={{ fontWeight: 500 }}>{fresh.status === 'APPROVED' && fresh.kind === 'MOVE' && fresh.toBed ? t('newPlace') + ': ' + fresh.toBed : name(fresh)}</b></span>{badge(fresh)}</div>
      {fresh.answer && <div className="aa-body-sm"><b style={{ fontWeight: 500 }}>{t('answer')}:</b> {fresh.answer}</div>}
      <Permit r={fresh} t={t} title={name(fresh)} />
      <AskThread r={fresh} t={t} reload={reload} />
    </div>}
    {p && p.stay && <div className="slot">
      <div className="cap">{t('sayTitle')}</div>
      {!und ? <>
        <textarea className="inp" rows={2} maxLength={400} placeholder={t('sayHint')} value={sayTxt} onChange={(e) => setSayTxt(e.target.value)} />
        {sayTxt.trim().length >= 3 && <button className="btn btn--primary btn--block" disabled={sayBusy} onClick={understand}>{t('next')}</button>}
      </> : <>
        <div className="said">«{sayTxt.trim()}»</div>
        {und.type === 'TICKET' && <>
          <div>{t('sayTicket')}: <b style={{ fontWeight: 500 }}>{t(und.category)}</b></div>
          <button className="btn btn--primary btn--block" disabled={sayBusy} onClick={sayTicket}>{t('saySendTicket')}</button></>}
        {und.type === 'REQUEST' && <>
          <div>{t('sayRequest')}: <b style={{ fontWeight: 500 }}>{t('k_' + und.kind)}{und.reason ? ' · ' + t('r_' + und.reason) : ''}</b></div>
          <button className="btn btn--primary btn--block" onClick={sayAsk}>{t('sayOpenAsk')}</button></>}
        {und.type === 'NONE' && <>
          <div>{t('sayNone')}</div>
          {und.note && <div className="cap">{und.note}</div>}
          <button className="btn btn--inverted btn--block" onClick={goTicket}>{t('ticket')}</button></>}
        {und.by === 'ai' && und.type !== 'NONE' && <div className="cap">{t('sayAi')}</div>}
        <button className="btn btn--outline btn--block" onClick={() => setUnd(null)}>{t('sayNo')}</button>
      </>}
      <button className="btn btn--outline btn--block" onClick={start}>{t('askMove')}</button>
    </div>}
    {sheet}
  </>);
}

const mins = (hm) => { const [h, m] = String(hm).split(':').map(Number); return h * 60 + m; };

function Sport({ me, onChanged, t }) {
  const [ask, setAsk] = useState(null);
  const [date, setDate] = useState(null);
  const [sch, setSch] = useState(null);
  const [busy, setBusy] = useState(null);
  const [sureC, setSureC] = useState(null);
  const load = (d) => get('/sport/schedule?person=' + enc(me.id) + (d ? '&date=' + d : '')).then((r) => {
    setSch(r);
    if (!d) setDate(r.from && r.from > r.date ? r.from : r.date);
  }).catch(fail);
  useEffect(() => { load(date); /* eslint-disable-next-line */ }, [date]);
  if (!sch) return <Loading />;
  if (!sch.from) return <Empty>{t('onlyOnShift')}</Empty>;
  const days = [];
  for (let d = sch.from, n = 0; d <= (sch.to || sch.from) && n < 21; d = addDays(d, 1), n++) days.push(d);
  const book = async (slot, sure) => {
    // Второе занятие за день: предупреждаем и показываем, сколько времени между ними.
    if (!slot.bookingId && !sure) {
      const other = sch.slots.find((x) => x.bookingId && x.slotId !== slot.slotId);
      if (other) {
        const gap = mins(slot.start) >= mins(other.end) ? mins(slot.start) - mins(other.end) : mins(other.start) - mins(slot.end);
        setAsk({ slot, other, gap }); return;
      }
    }
    setAsk(null);
    setBusy(slot.slotId);
    try {
      if (slot.bookingId) { await post('/sport/cancel', { bookingId: String(slot.bookingId), person: me.id }); toast(t('cancelled')); }
      else { await post('/sport/book', { person: me.id, slotId: String(slot.slotId), date }); toast(t('booked') + ': ' + slot.object + ', ' + ruDay(date) + ' · ' + slot.start); }
    } catch (e) { fail(e); }
    await load(date); onChanged(); setBusy(null);
  };
  const wait = async (slot, join) => {
    setBusy(slot.slotId);
    try {
      const r = await post(join ? '/sport/wait' : '/sport/unwait', { person: me.id, slotId: String(slot.slotId), date });
      toast(!join ? t('queueLeft') : r.booked ? t('booked') + ': ' + slot.object + ', ' + ruDay(date) + ' · ' + slot.start : t('queued') + ': № ' + r.position);
    } catch (e) { fail(e); }
    await load(date); onChanged(); setBusy(null);
  };
  const wd = t('wd');
  return (
    <>
      {(sch.now || []).length === 0
        ? <div className="now now--idle"><span>{t('nowIn')}<small>{t('nowNone')}</small></span></div>
        : sch.now.map((n, i) => (<div className="now" key={i}><span>{t('nowIn')}: {n.object}<small>{n.start}–{n.end} · {t('byMarks')}</small></span><b>{n.inside} {t('of')} {n.capacity}</b></div>))}
      <div className="daystrip">{days.map((d) => (
        <button key={d} className={'day' + (d === date ? ' day--on' : '')} onClick={() => setDate(d)}>
          {d === sch.today ? t('today') : wd[new Date(d + 'T00:00:00Z').getUTCDay()]}<b>{d.slice(8, 10)}</b></button>))}</div>
      {ask && <div className="sheet" onClick={(e) => e.target === e.currentTarget && setAsk(null)}><div className="sheet__box">
        <h3>{t('twoSport')}</h3>
        <div className="aa-body-sm">{t('alreadyAt')}: <b>{ask.other.object}</b>, <span className="num">{ask.other.start}–{ask.other.end}</span></div>
        <div className={'sheet__gap' + (ask.gap < 30 ? ' sheet__gap--bad' : '')}>{t('twoGap')}: <b className="num">{ask.gap >= 60 ? Math.floor(ask.gap / 60) + ' ' + t('hours') + (ask.gap % 60 ? ' ' + ask.gap % 60 + ' ' + t('minutes') : '') : Math.max(0, ask.gap) + ' ' + t('minutes')}</b></div>
        <div className="aa-body-sm">{ask.gap < 30 ? t('twoTight') : t('twoOk')}</div>
        <button className="btn btn--primary btn--block" onClick={() => book(ask.slot, true)}>{t('bookAnyway')}: {ask.slot.start}</button>
        <button className="btn btn--outline btn--block" onClick={() => setAsk(null)}>{t('notNow')}</button>
      </div></div>}
      <div className="cap">{sch.camp} · {ruDate(date)}</div>
      {sch.slots.length === 0 ? <Empty>{t('noSlots')}</Empty> : sch.slots.map((s) => {
        const pct = s.capacity ? Math.min(100, 100 * s.booked / s.capacity) : 0;
        return (
          <div key={s.slotId} className={'slot' + (s.bookingId ? ' slot--mine' : s.blocked ? ' slot--off' : '')}>
            <div className="row">
              <div><div className="slot__time">{s.start}–{s.end}</div><div className="slot__name" style={{ marginTop: 6 }}>{s.object} · {s.type}</div></div>
              {s.bookingId ? <span className="badge badge--norma">{t('booked')}</span> : s.blocked ? <span className="badge badge--neutral badge--plain">{s.full ? t('full') : s.blockedCode ? t('blk_' + s.blockedCode) : s.blocked}</span> : null}
            </div>
            <div className="cnt-row"><div className="bar" style={s.bookingId ? { background: 'var(--corp-white)' } : null}><span className={s.full ? 'rep' : ''} style={{ width: pct + '%' }} /></div>
              <span>{t('taken')} <b>{s.booked}</b> {t('of')} <b>{s.capacity}</b></span></div>
            {s.bookingId ? <button className={'btn btn--block ' + (sureC === s.slotId ? 'btn--inverted' : 'btn--outline')} disabled={busy === s.slotId}
              onClick={() => { if (sureC !== s.slotId) { setSureC(s.slotId); setTimeout(() => setSureC(null), 4000); return; } setSureC(null); book(s); }}>{sureC === s.slotId ? t('cancelSure') : t('cancel')}</button>
              : !s.blocked && <button className="btn btn--primary btn--block" disabled={busy === s.slotId} onClick={() => book(s)}>{t('book')}</button>}
            {!s.bookingId && s.canWait && (s.myWait > 0 ? <>
              <div className="aa-body-sm">{t('queueMine')}: <b className="num">№ {s.myWait}</b></div>
              <div className="cap">{t('queueHint')}</div>
              <button className="btn btn--outline btn--block" disabled={busy === s.slotId} onClick={() => wait(s, false)}>{t('queueLeave')}</button>
            </> : <>
              <button className="btn btn--inverted btn--block" disabled={busy === s.slotId} onClick={() => wait(s, true)}>{t('queueJoin')}</button>
              <div className="cap">{s.waiting > 0 ? t('queueCount') + ': ' + s.waiting + ' · ' : ''}{t('queueHint')}</div>
            </>)}
          </div>
        );
      })}
    </>
  );
}

const KINDS = [['PLUMBING', 'M12 3c3 4 5 6.5 5 9.5a5 5 0 0 1-10 0C7 9.5 9 7 12 3z'], ['ELECTRIC', 'M13 2L5 13h6l-1 9 8-11h-6z'],
  ['HEATING', 'M7 4v16|M12 4v16|M17 4v16|M4 8h16|M4 16h16'], ['TECH', 'M3 5h18v12H3z|M8 21h8|M12 17v4'],
  ['FURNITURE', 'M3 18v-6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v6|M3 15h18|M5 10V7a1 1 0 0 1 1-1h12a1 1 0 0 1 1 1v3|M5 18v2|M19 18v2'],
  ['OTHER', 'M5 12h.01|M12 12h.01|M19 12h.01']];

/** Фото уменьшается на телефоне до 1000 точек: так оно быстро уходит по сети лагеря. */
export const shrink = (file) => new Promise((ok, no) => {
  const img = new Image(), url = URL.createObjectURL(file);
  img.onload = () => {
    const k = Math.min(1, 1000 / Math.max(img.width, img.height));
    const c = document.createElement('canvas');
    c.width = Math.round(img.width * k); c.height = Math.round(img.height * k);
    c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
    URL.revokeObjectURL(url);
    ok(c.toDataURL('image/jpeg', 0.72));
  };
  img.onerror = () => { URL.revokeObjectURL(url); no(new Error('Не удалось прочитать фото')); };
  img.src = url;
});

const minsAgo = (ts) => (ts ? Math.max(0, Math.floor((Date.now() - new Date(ts).getTime()) / 60000)) : 1e9);
const ageOf = (ts, t) => { const m = minsAgo(ts); return m < 60 ? m + ' ' + t('minutes') : m < 48 * 60 ? Math.floor(m / 60) + ' ' + t('hours') : Math.floor(m / 1440) + ' ' + t('daysShort'); };
// Напомнить можно, когда по заявке час ничего не происходило, и не чаще раза в 12 часов: так же считает сервер.
const canRemind = (x) => Math.min(minsAgo(x.createdAt), minsAgo(x.assignedAt), minsAgo(x.takenAt), minsAgo(x.editedAt)) >= 60 && minsAgo(x.remindedAt) >= 720;

function TicketTab({ me, p, t, tickets, reload }) {
  const [kind, setKind] = useState(null);
  const [photo, setPhoto] = useState(null);
  const [audio, setAudio] = useState(null);
  const [rec, setRec] = useState(null);
  const voiceFile = useRef();
  const [text, setText] = useState('');
  const [bad, setBad] = useState(false);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState(null);
  const [hist, setHist] = useState(null);
  const [sureT, setSureT] = useState(null);
  const cancelT = (x) => { if (sureT !== x.id) { setSureT(x.id); setTimeout(() => setSureT(null), 4000); return; } setSureT(null); post('/tickets/' + x.id + '/cancel').then(() => { toast(t('tk_cancelled')); reload(); }).catch(fail); };
  const file = useRef();
  const room = p.stay ? p.stay.roomCode : null;
  const send = async () => {
    setBusy(true);
    try {
      if (editing) await post('/tickets/' + editing.id + '/edit', { category: kind, text: text.trim() || null, photo, audio, unlivable: bad });
      else await post('/tickets', { person: me.id, category: kind, text: text.trim() || null, photo, audio, unlivable: bad });
      toast(editing ? t('saved') : t('sent')); setEditing(null); setKind(null); setPhoto(null); setAudio(null); setText(''); setBad(false); reload();
    } catch (e) { fail(e); }
    setBusy(false);
  };
  const asData = (blob) => new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(r.result); r.onerror = () => no(new Error('Не удалось прочитать запись')); r.readAsDataURL(blob); });
  // Запись голоса. Браузер даёт микрофон только защищённой странице; иначе открываем диктофон телефона.
  const voice = async () => {
    if (rec) { rec.stop(); return; }
    if (!window.isSecureContext || !navigator.mediaDevices || !window.MediaRecorder) { voiceFile.current.click(); return; }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const mr = new MediaRecorder(stream);
      const parts = [];
      const stopAt = setTimeout(() => mr.state !== 'inactive' && mr.stop(), 60000);
      mr.ondataavailable = (e) => e.data.size && parts.push(e.data);
      mr.onstop = () => {
        clearTimeout(stopAt); stream.getTracks().forEach((x) => x.stop()); setRec(null);
        asData(new Blob(parts, { type: mr.mimeType || 'audio/webm' })).then(setAudio).catch(fail);
      };
      mr.start(); setRec(mr);
    } catch (e) { toast(t('micDenied')); }
  };
  useEffect(() => { if (kind) setTimeout(() => { const b = document.querySelector('.sendbtn'); if (b) b.scrollIntoView({ block: 'center', behavior: 'smooth' }); }, 80); }, [kind]);
  const startEdit = (x) => { setEditing(x); setKind(x.category); setText(x.text || ''); setBad(!!x.unlivable); setPhoto(null); setAudio(null); window.scrollTo({ top: 0, behavior: 'smooth' }); };
  const stopEdit = () => { setEditing(null); setKind(null); setText(''); setBad(false); setPhoto(null); setAudio(null); };
  const histOf = (x) => { try { return JSON.parse(x.history || '[]'); } catch { return []; } };
  const remind = (x) => post('/tickets/' + x.id + '/remind', { person: me.id }).then(() => { toast(t('remindSent')); reload(); }).catch(fail);
  const confirm = (x, ok) => post('/tickets/' + x.id + '/confirm', { ok }).then(() => { toast(ok ? t('thanks') : t('back')); reload(); }).catch(fail);
  return (
    <>
      {room || editing ? <>
        {editing ? <div className="roomline roomline--edit"><span><span className="cap">{t('editing')} №{editing.id}</span><br /><b className="num">{editing.room}</b></span>
          <button className="btn btn--outline btn--small" onClick={stopEdit}>{t('cancelEdit')}</button></div>
          : <div className="roomline"><span><span className="cap">{t('yourRoom')}</span><br /><b className="num">{room}</b></span></div>}
        <div className="kinds">{KINDS.map(([k, d]) => (
          <button key={k} className={'kind' + (kind === k ? ' kind--on' : '')} onClick={() => setKind(k)}><Icon d={d} size={28} />{t(k)}</button>))}</div>
        {kind && <>
          <div className="cap">{t('photo')}</div>
          <input ref={file} type="file" accept="image/*" capture="environment" hidden
            onChange={(e) => e.target.files[0] && shrink(e.target.files[0]).then(setPhoto).catch(fail)} />
          {photo ? <div className="photo"><img src={photo} alt="" /><button className="btn btn--outline btn--small" onClick={() => setPhoto(null)}>{t('removePhoto')}</button></div>
            : <>{editing && editing.photo && <div className="photo"><img src={editing.photo} alt="" /></div>}
              <button className="photo__add" onClick={() => file.current.click()}><Icon d="M4 8h3l2-3h6l2 3h3v11H4z|M15.5 13a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0z" size={26} />{editing && editing.photo ? t('replacePhoto') : t('addPhoto')}</button></>}
          <div className="cap">{t('voice')}</div>
          <input ref={voiceFile} type="file" accept="audio/*" capture hidden
            onChange={(e) => { const f = e.target.files[0]; if (f) (f.size > 2500000 ? Promise.reject(new Error(t('voiceBig'))) : asData(f)).then(setAudio).catch(fail); e.target.value = ''; }} />
          {audio ? <div className="photo"><audio controls src={audio} style={{ width: '100%' }} /><button className="btn btn--outline btn--small" onClick={() => setAudio(null)}>{t('removeVoice')}</button></div>
            : <button className={'photo__add' + (rec ? ' photo__add--rec' : '')} onClick={voice}><Icon d={I.mic} size={26} />{rec ? t('stopVoice') : editing && editing.audio ? t('replaceVoice') : t('addVoice')}</button>}
          <input className="inp" placeholder={t('words')} value={text} onChange={(e) => setText(e.target.value)} />
          <button className={'toggle' + (bad ? ' toggle--on' : '')} onClick={() => setBad(!bad)}><i />{t('unlivable')}</button>
          <button className="btn btn--primary btn--block sendbtn" disabled={busy} onClick={send}>{editing ? t('saveEdit') : t('send')}</button>
        </>}
      </> : <Empty>{t('notHere')}</Empty>}
      <div className="aa-label">{t('myTickets')}</div>
      {!tickets ? <Loading /> : tickets.length === 0 ? <div className="cap">{t('noTickets')}</div> : tickets.map((x) => (
        <div className="slot" key={x.id}>
          <div className="row"><span><b style={{ fontWeight: 500 }}>{t(x.category)}{x.text ? ' · ' + x.text : ''}</b><br /><span className="cap num">{x.room} · {ruTime(x.createdAt)}{x.editedAt ? ' · ' + t('edited').toLowerCase() + ' ' + ruTime(x.editedAt) : ''}</span></span>
            <span className={'badge badge--' + (x.status === 'DONE' ? 'norma' : 'pending')}>{t(x.status)}</span></div>
          <div className="track">
            <div className="track__i track__i--done"><span className="track__d" /><span>{t('stSent')}<br /><span className="cap num">{ruTime(x.createdAt)}</span></span></div>
            <div className={'track__i ' + (x.assignedAt ? (x.status === 'DONE' ? 'track__i--done' : 'track__i--now') : 'track__i--wait')}><span className="track__d" />
              <span>{t('stAssigned')}{x.service ? ': ' + x.service : ''}{x.assignedAt && <><br /><span className="cap num">{ruTime(x.assignedAt)}</span></>}{x.workerName && <><br /><span className="cap">{t('inWork')}: {x.workerName}</span></>}</span></div>
            <div className={'track__i ' + (x.status === 'DONE' ? 'track__i--done' : 'track__i--wait')}><span className="track__d" /><span>{t('stDone')}{x.doneAt && <><br /><span className="cap num">{ruTime(x.doneAt)}</span></>}</span></div>
          </div>
          {x.status !== 'DONE' && <div className="row"><span className="cap">{t('waits')} <b className="num">{ageOf(x.createdAt, t)}</b>{x.reminds > 0 ? ' · ' + t('reminded') + ' ' + ruTime(x.remindedAt) : ''}</span>
            {canRemind(x) && <button className="btn btn--inverted btn--small" onClick={() => remind(x)}>{t('remind')}</button>}</div>}
          {x.status !== 'DONE' && <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button className="btn btn--outline btn--small" onClick={() => startEdit(x)}>{t('edit')}</button>
            <button className="btn btn--outline btn--small" onClick={() => setHist(hist === x.id ? null : x.id)}>{t('history')}</button>
            {x.status === 'NEW' && !x.service && <button className={'btn btn--small ' + (sureT === x.id ? 'btn--inverted' : 'btn--outline')} style={{ marginLeft: 'auto' }} onClick={() => cancelT(x)}>{sureT === x.id ? t('askCancelSure') : t('askCancel')}</button>}</div>}
          {hist === x.id && <ul className="hist">{histOf(x).map((h, i) => <li key={i}><span className="cap num">{ruTime(h.ts)}</span> {h.who}: {h.what}</li>)}</ul>}
          {x.status === 'DONE' && x.confirmed == null && <div className="row"><span className="muted">{t('allOk')}</span>
            <span style={{ display: 'flex', gap: 8 }}><button className="btn btn--inverted btn--small" onClick={() => confirm(x, true)}>{t('yes')}</button>
              <button className="btn btn--outline btn--small" onClick={() => confirm(x, false)}>{t('noAgain')}</button></span></div>}
        </div>))}
    </>
  );
}

/** Инструктор: занятия на день и отметка пришедших. */
/** Инструктор, который сам живёт в лагере, привязывает свой табельный номер — и получает окно жильца. */
function LinkTab({ onSession, other = 'Занятия' }) {
  const [open, setOpen] = useState(false);
  const [tab, setTab] = useState('');
  const [pass, setPass] = useState('');
  const go = () => post('/me/link', { tab, password: pass }).then((s) => { toast('Готово: теперь у вас есть окно «Жильё»'); onSession(s); }).catch(fail);
  if (!open) return <button className="btn btn--outline btn--block" onClick={() => setOpen(true)}>Я живу в лагере: привязать табельный номер</button>;
  return (
    <div className="slot askform">
      <div className="cap">После привязки вверху появится переключатель: «Жильё» и «{other}». Вход остаётся один</div>
      <input className="inp" placeholder="Табельный номер" value={tab} onChange={(e) => setTab(e.target.value)} />
      <input className="inp" type="password" placeholder="Пароль вахтовика" value={pass} onChange={(e) => setPass(e.target.value)} />
      <button className="btn btn--primary btn--block" disabled={!tab || !pass} onClick={go}>Привязать</button>
    </div>
  );
}

/** Работник службы: заявки, переданные его службе. Берёт в работу и отмечает, что сделано. */
export function ServiceDesk({ me, onExit }) {
  const [tab, setTab] = useState('work');
  const [lang, setLang, t] = useLang();
  const [data, reload, err] = useLoad(() => get('/service/tickets'), []);
  const [big, setBig] = useState(null);
  const [lock, setLock] = useState(false);
  const [sure, setSure] = useState(null);
  useEffect(() => { const id = setInterval(reload, 20000); return () => clearInterval(id); }, []);
  if (!data) return <Shell title={t('svc_title')} onExit={onExit}><Loading error={err} /></Shell>;
  const mine = (x) => x.workerId && x.workerId === me.id;
  const back = (x) => x.confirmed === false && x.status !== 'DONE';
  // Сначала то, что вернул жилец, потом мои в работе, потом «нельзя жить», потом остальные — старые выше.
  const rank = (x) => (back(x) ? 0 : mine(x) ? 1 : x.unlivable ? 2 : x.workerName ? 4 : 3);
  const open = data.tickets.filter((x) => x.status !== 'DONE').sort((a, b) => rank(a) - rank(b) || a.id - b.id), done = data.tickets.filter((x) => x.status === 'DONE');
  const where = (x) => { const p = String(x.room || '').split('-'); const fl = p[1] ? p[1][0] : ''; return t('building') + ' ' + p[0] + (fl ? ', ' + ord(lang, fl, t('floor')) : '') + (x.camp ? ' · ' + x.camp : ''); };
  // После нажатия кнопки ненадолго блокируются: «Сделано» появляется на месте «Взял в работу», и второе касание закрыло бы заявку.
  const act = (x, what) => {
    if (lock) return; setLock(true); setTimeout(() => setLock(false), 2000);
    post('/tickets/' + x.id + '/' + what).then(() => { toast(t(what === 'take' ? 'svc_tookMsg' : what === 'untake' ? 'svc_returned' : 'svc_doneMsg')); reload(); }).catch(fail);
  };
  const giveBack = (x) => { if (sure !== x.id) { setSure(x.id); setTimeout(() => setSure(null), 4000); return; } setSure(null); act(x, 'untake'); };
  const card = (x) => (
    <div key={x.id} className={'slot' + ((x.unlivable || back(x)) && x.status !== 'DONE' ? ' slot--alarm' : '')}>
      <div className="row"><b className="num" style={{ fontSize: 'var(--fs-h3)' }}>{x.room}</b>
        {back(x) ? <span className="badge badge--alarm">{t('svc_back')}</span> : x.unlivable && x.status !== 'DONE' ? <span className="badge badge--alarm">{t('svc_urgent')}</span>
          : <span className={'badge badge--' + (x.status === 'DONE' ? 'norma' : x.workerName ? 'pending' : 'neutral badge--plain')}>{x.status === 'DONE' ? t('svc_done') : mine(x) ? t('svc_me') : x.workerName ? t('svc_work') : t('svc_new')}</span>}</div>
      <div className="cap">{where(x)}</div>
      <div><b style={{ fontWeight: 500 }}>{t(x.category)}</b>{x.text ? <div className="aa-body-sm">{x.text}</div> : null}</div>
      <div className="cap">{t('svc_from')} {x.fio} · <span className="num">{ruTime(x.createdAt)}</span>{x.editedAt ? ' · ' + t('edited').toLowerCase() + ' ' + ruTime(x.editedAt) : ''}</div>
      {x.photo && <button className="svc__ph" onClick={() => setBig(x.photo)}><img src={x.photo} alt="" /></button>}
      {x.audio && <audio controls preload="none" src={x.audio} style={{ width: '100%' }} />}
      {x.transcript && <div className="said">«{x.transcript}»</div>}
      {x.photoNote && x.photoCategoryName && x.photoCategoryName !== 'Другое' && <div className="said">{t('svc_photo')}: {x.photoNote}</div>}
      {x.workerName && x.status !== 'DONE' && !mine(x) && <div className="cap">{t('svc_taken')}: {x.workerName} · <span className="num">{ruTime(x.takenAt)}</span></div>}
      {x.status !== 'DONE' && (!x.workerName
        ? <button className="btn btn--primary btn--block" disabled={lock} onClick={() => act(x, 'take')}>{t('svc_take')}</button>
        : mine(x) ? <>
          <button className="btn btn--inverted btn--block" disabled={lock} onClick={() => act(x, 'service-done')}>{t('svc_done')}</button>
          <button className="quiet" disabled={lock} onClick={() => giveBack(x)}>{sure === x.id ? <b>{t('svc_sure')}</b> : t('svc_giveBack')}</button></>
        : <div className="cap">{t('svc_other')}</div>)}
      {x.status === 'DONE' && <div className="cap">{x.confirmed === true ? t('svc_ok') : t('svc_waitAns')}</div>}
    </div>);
  return (
    <Shell title={tab === 'work' ? t('svc_title') : t('profile')} sub={tab === 'work' ? data.service + ' · ' + me.name : null} onExit={onExit}
      nav={[['work', t('win_service'), I.wrench], ['profile', t('profile'), I.user]]} tab={tab} setTab={setTab}>
      {tab === 'profile' ? <RoleProfile name={me.name} role={t('role_service')} sub={data.service} rows={[[t('prof_login'), me.login], [t('prof_role'), t('role_service')], [t('prof_service'), data.service]]}
        canTitle={t('prof_can')} can={[t('prof_svc1'), t('prof_svc2')]} onExit={onExit} exitText={t('exit')}><LangPick lang={lang} setLang={setLang} t={t} /></RoleProfile> : <>
      <div className="rowstat"><span>{t('svc_wait')}: <b className="num">{open.filter((x) => !x.workerName).length}</b></span><span>{t('svc_mine')}: <b className="num">{open.filter(mine).length}</b></span></div>
      {open.length === 0 ? <Empty>{t('svc_empty')}</Empty> : open.map(card)}
      {done.length > 0 && <><div className="aa-label">{t('svc_recent')}</div>{done.map(card)}</>}
      {big && <div className="sheet" onClick={() => setBig(null)}><img src={big} alt="" style={{ maxWidth: '100%', maxHeight: '90vh', borderRadius: 12 }} /></div>}
      </>}
    </Shell>
  );
}

/** Итоги инструктора за 7 дней: сколько записалось и пришло, какие занятия остались без отметок. */
function Week({ me, today, t }) {
  const [w, setW] = useState(null);
  useEffect(() => {
    let off = false;
    Promise.all([0, 1, 2, 3, 4, 5, 6].map((n) => get('/sport/instructor?name=' + enc(me.name) + '&date=' + addDays(today, -n)).catch(() => null))).then((ds) => {
      if (off) return;
      const days = ds.filter(Boolean);
      const ses = days.flatMap((d) => d.sessions.map((s) => ({ ...s, date: d.date })));
      const booked = days.reduce((n, d) => n + d.booked, 0), attended = days.reduce((n, d) => n + d.attended, 0);
      setW({ n: ses.length, booked, attended, cap: ses.reduce((n, s) => n + s.capacity, 0), unmarked: ses.filter((s) => s.booked > 0 && s.marked < s.booked && s.date < today).length });
    });
    return () => { off = true; };
  }, [me.name, today]);
  if (!w) return null;
  if (w.booked === 0 && w.attended === 0) return <div className="slot"><div className="cap">{t('wk_title')}</div><div className="cap" style={{ marginTop: 8 }}>{t('wk_zero')} ({t('wk_n').toLowerCase()}: {w.n})</div></div>;
  return (
    <div className="slot">
      <div className="cap">{t('wk_title')}</div>
      <div className="list">
        <div className="row"><span>{t('wk_n')}</span><b className="num">{w.n}</b></div>
        <div className="row"><span>{t('ins_booked')}</span><b className="num">{w.booked} {t('of')} {w.cap} {t('wk_places')}</b></div>
        <div className="row"><span>{t('ins_came')}</span><b className="num">{w.attended}{w.booked ? ' · ' + Math.round(100 * w.attended / w.booked) + '% ' + t('wk_ofBooked') : ''}</b></div>
        {w.unmarked > 0 && <div className="row"><span style={{ color: 'var(--corp-avariya)' }}>{t('wk_unmarked')}</span><b className="num">{w.unmarked}</b></div>}
      </div>
      <div className="cap" style={{ marginTop: 8 }}>{t('wk_hint')}</div>
    </div>
  );
}

/** Одно приложение для человека с несколькими ролями: вверху переключатель окон. */
export function MobileApp({ me, onExit, onSession }) {
  const [, , t] = useLang();
  const wins = ['worker', 'instructor', 'service', 'store'].filter((r) => (me.roles || [me.role]).includes(r));
  const main = wins.includes(me.role) && me.role !== 'worker' ? me.role : wins[0];
  const [win, setWin] = useState(() => { const w = localStorage.getItem('altyn.win.' + me.login); return wins.includes(w) ? w : main; });
  const [wait, setWait] = useState(0);
  useEffect(() => {
    if (!wins.includes('service')) return undefined;
    const load = () => get('/service/tickets').then((d) => setWait(d.tickets.filter((x) => x.status !== 'DONE' && (!x.workerName || x.confirmed === false)).length)).catch(() => {});
    load(); const id = setInterval(load, 20000); return () => clearInterval(id);
  }, [me.login]);
  const pick = (w) => { setWin(w); localStorage.setItem('altyn.win.' + me.login, w); };
  const cur = wins.includes(win) ? win : wins[0];
  const sw = wins.length > 1 ? <div className="wins">{wins.map((w) => (
    <button key={w} className={'wins__i' + (cur === w ? ' wins__i--on' : '')} onClick={() => pick(w)}>{me.role === 'store' ? (w === 'store' ? 'Склад' : 'Жильё') : t('win_' + w)}{w === 'service' && wait > 0 && <i className="cnt">{wait}</i>}</button>))}</div> : null;
  return (
    <Win.Provider value={sw}>
      {cur === 'worker' && <Worker me={me} onExit={onExit} />}
      {cur === 'instructor' && <Instructor me={me} onExit={onExit} onSession={onSession} />}
      {cur === 'service' && <ServiceDesk me={me} onExit={onExit} />}
      {cur === 'store' && <Store me={me} onExit={onExit} onSession={onSession} />}
    </Win.Provider>
  );
}

export function Instructor({ me, onExit, onSession }) {
  const [lang, setLang, t] = useLang();
  const [date, setDate] = useState(null);
  const [day, setDay] = useState(null);
  const [open, setOpen] = useState(null);
  const [tab, setTab] = useState('work');
  const load = (d) => get('/sport/instructor?name=' + enc(me.name) + (d ? '&date=' + d : '')).then((r) => { setDay(r); if (!d) setDate(r.date); }).catch(fail);
  useEffect(() => { load(date); /* eslint-disable-next-line */ }, [date]);
  if (!day) return <Shell title={me.name} onExit={onExit}><Loading /></Shell>;
  if (open) return <Session slotId={open} date={date} today={day.today} t={t} onExit={onExit} onBack={() => { setOpen(null); load(date); }} />;
  const days = [-2, -1, 0, 1, 2, 3, 4].map((n) => addDays(day.today, n));
  // На сегодня выделяем занятие, которое идёт сейчас или начнётся ближайшим; прошедшие приглушены и уходят вниз.
  const hm = new Date().toTimeString().slice(0, 5), isToday = date === day.today;
  const st = (s) => (!isToday ? (date < day.today ? 'past' : 'plain') : s.end <= hm ? 'past' : s.start <= hm ? 'now' : 'future');
  const next = isToday && !day.sessions.some((s) => st(s) === 'now') ? day.sessions.find((s) => st(s) === 'future') : null;
  const order = { now: 0, future: 1, plain: 1, past: 2 };
  const list = [...day.sessions].sort((a, b) => order[st(a)] - order[st(b)] || (a.start < b.start ? -1 : 1));
  return (
    <Shell title={tab === 'work' ? t('ins_title') : t('profile')} sub={tab === 'work' ? me.name + ' · ' + t('ins_role') : null} onExit={onExit}
      nav={[['work', t('win_instructor'), I.sport], ['profile', t('profile'), I.user]]} tab={tab} setTab={setTab}>
      {tab === 'profile' ? <RoleProfile name={me.name} role={t('role_instructor')} rows={[[t('prof_login'), me.login], [t('prof_role'), t('role_instructor')]]}
        canTitle={t('prof_can')} can={[t('prof_ins1'), t('prof_ins2')]} onExit={onExit} exitText={t('exit')}><LangPick lang={lang} setLang={setLang} t={t} />{!me.id && onSession && <LinkTab onSession={onSession} />}</RoleProfile> : <>
      <DayStrip days={days} value={date} onChange={setDate} today={day.today} t={t} />
      <div className="rowstat"><span>{t('ins_booked')}: <b className="num">{day.booked}</b></span><span>{t('ins_came')}: <b className="num">{day.attended}</b></span>
        {isToday && <span>{t('ins_todo')}: <b className="num">{day.sessions.filter((s) => st(s) !== 'future' && s.booked > 0 && s.marked < s.booked).length}</b></span>}</div>
      {list.length === 0 ? <Empty>{t('ins_noday')}</Empty> : list.map((s) => { const k = st(s), hot = k === 'now' || s === next; return (
        <button key={s.slotId} className={'slot slot--btn' + (hot ? ' slot--hot' : '') + (k === 'past' && isToday ? ' slot--past' : '')} onClick={() => setOpen(s.slotId)}>
          {hot && <span className="badge badge--pending" style={{ alignSelf: 'flex-start', marginBottom: 8 }}>{k === 'now' ? t('ins_now') : t('ins_next')}</span>}
          <div className="row"><div><div className="slot__time">{s.start}–{s.end}</div><div className="slot__name" style={{ marginTop: 6 }}>{s.object}</div>
            <div className="cap">{s.type} · {s.camp}</div></div>
            <div style={{ textAlign: 'right' }}><div className="num" style={{ fontWeight: 700 }}>{s.booked} / {s.capacity}</div>
              <div className="cap">{s.booked === 0 ? t('ins_nobook') : t('ins_marked') + ' ' + s.marked + ' ' + t('of') + ' ' + s.booked}</div></div></div>
        </button>); })}
      <Week me={me} today={day.today} t={t} />
      </>}
    </Shell>
  );
}

function Session({ slotId, date, today, t, onBack, onExit }) {
  const [s, reload] = useLoad(() => get('/sport/session?slotId=' + slotId + '&date=' + date), [slotId, date]);
  const [q, setQ] = useState('');
  const [found, setFound] = useState(null);
  const [opt, setOpt] = useState({});
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const v = q.trim();
    if (v.length < 2 || /^\d+$/.test(v)) { setFound(null); return undefined; }
    const id = setTimeout(() => get('/sport/candidates?q=' + enc(v)).then(setFound).catch(() => setFound([])), 250);
    return () => clearTimeout(id);
  }, [q]);
  if (!s) return <Shell title={t('ses_title')} onExit={onExit} noWin><Loading /></Shell>;
  const val = (b) => (b.id in opt ? opt[b.id] : b.attended);
  // Кнопка меняет цвет сразу, не дожидаясь сервера: иначе на слабой сети человек нажмёт второй раз и снимет отметку.
  const mark = (b, v) => { const nv = val(b) === v ? null : v; setOpt((o) => ({ ...o, [b.id]: nv }));
    post('/sport/attendance', { bookingId: b.id, attended: nv }).then(reload).catch((e) => { setOpt((o) => { const c = { ...o }; delete c[b.id]; return c; }); fail(e); }); };
  const left = s.bookings.filter((b) => val(b) == null);
  const all = async () => { setBusy(true); const o = {}; left.forEach((b) => { o[b.id] = true; }); setOpt((p) => ({ ...p, ...o }));
    try { await Promise.all(left.map((b) => post('/sport/attendance', { bookingId: b.id, attended: true }))); toast(t('ses_allDone')); } catch (e) { fail(e); }
    await reload(); setBusy(false); };
  const walk = (person) => post('/sport/walkin', { slotId: String(slotId), date, person: String(person).trim() })
    .then(() => { toast(t('ses_added')); setQ(''); setFound(null); reload(); }).catch(fail);
  const free = Math.max(0, s.capacity - s.booked);
  return (
    <Shell title={s.object} sub={(date === today ? t('today') + ', ' : '') + ruDate(date) + ' · ' + s.start + '–' + s.end + ' · ' + s.type} onExit={onExit} noWin>
      <button className="back" onClick={onBack}>{t('ses_back')}</button>
      <div className="rowstat"><span>{t('ins_booked')}: <b className="num">{s.booked} / {s.capacity}</b></span><span>{t('ins_came')}: <b className="num">{s.bookings.filter((b) => val(b) === true).length}</b></span></div>
      {s.bookings.length === 0 ? <Empty>{t('ses_none')}</Empty> : <>
        {left.length > 1 && <button className="btn btn--primary btn--block" disabled={busy} onClick={all}>{t('ses_all')} ({left.length})</button>}
        <div className="list">{s.bookings.map((b) => (
          <div className="row" key={b.id}>
            <span>{b.fio}<small className="cap" style={{ display: 'block' }}>{t('ses_tab')} {b.personId}{b.walkIn ? ' · ' + t('ses_walk') : ''}</small></span>
            <span className="marks">
              <button className={'mark' + (val(b) === true ? ' mark--yes' : '')} onClick={() => mark(b, true)}>{t('ses_yes')}</button>
              <button className={'mark' + (val(b) === false ? ' mark--no' : '')} onClick={() => mark(b, false)}>{t('ses_no')}</button>
            </span>
          </div>))}</div></>}
      <div className="aa-label">{t('ses_walkTitle')}</div>
      <form className="row" onSubmit={(e) => { e.preventDefault(); if (/^\d+$/.test(q.trim())) walk(q); }}>
        <input className="inp" enterKeyHint="search" placeholder={t('ses_find')} value={q} onChange={(e) => setQ(e.target.value)} />
        {/^\d+$/.test(q.trim()) && <button className="btn btn--inverted btn--small">{t('ses_add')}</button>}
      </form>
      {found && (found.length === 0 ? <div className="cap">{t('ses_nofound')}</div> : <div className="list">{found.map((p) => (
        <div className="row" key={p.id}><span>{p.fio}<small className="cap" style={{ display: 'block' }}>{t('ses_tab')} {p.id} · {p.camp}</small></span>
          <button className="btn btn--inverted btn--small" disabled={free === 0} onClick={() => walk(p.id)}>{t('ses_add')}</button></div>))}</div>)}
      <div className="cap">{t('ses_free')}: {free}</div>
    </Shell>
  );
}
