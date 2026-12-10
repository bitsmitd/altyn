import React, { useEffect, useState } from 'react';
import { get, post, ruTime } from '../api.js';
import { Empty, Loading, Modal, RepairModal, Stat, ctx, fail, toast, useLoad } from '../ui.jsx';

const SERVICES = ['Хозслужба', 'Ремонтная служба', 'Энергетика'];

/** Заявки о поломках: что сломалось, в какой комнате, кому передать. Комнату можно сразу закрыть на ремонт. */
export default function Tickets({ onChanged, canEdit = true }) {
  const [list, reload] = useLoad(() => get('/tickets'), []);
  const [tab, setTab] = useState('open');
  const [other, setOther] = useState(null);
  const [repair, setRepair] = useState(null);
  const [photo, setPhoto] = useState(null);
  // Заявка, на которую привёл помощник: прокручиваем к ней и выделяем.
  const [focus, setFocus] = useState(ctx.ticket);
  useEffect(() => {
    const on = (e) => { setFocus(e.detail); setTab('open'); reload(); };
    window.addEventListener('altyn:ticket', on);
    return () => window.removeEventListener('altyn:ticket', on);
  }, []);
  useEffect(() => {
    if (!focus || !list) return;
    ctx.ticket = null;
    const el = document.getElementById('ticket-' + focus);
    if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' });
    const tm = setTimeout(() => setFocus(null), 6000);
    return () => clearTimeout(tm);
  }, [focus, list]);
  if (!list) return <Loading />;
  // Сверху то, что требует вмешательства: жилец напомнил или заявка застряла.
  const hot = (t) => (t.reminds > 0 ? 2 : 0) + (t.control && t.control.stuck ? 1 : 0);
  const open = list.filter((t) => t.status !== 'DONE').sort((a, b) => hot(b) - hot(a)), done = list.filter((t) => t.status === 'DONE');
  const stuck = open.filter((t) => t.control && t.control.stuck).length;
  const shown = tab === 'open' ? open : done;
  const refresh = () => { reload(); onChanged && onChanged(); };
  const assign = (t, service) => post('/tickets/' + t.id + '/assign', { service }).then(() => { toast('Передано: ' + (service || t.recommend)); refresh(); }).catch(fail);
  const nudge = (t) => post('/tickets/' + t.id + '/nudge').then(() => { toast('Службе «' + t.service + '» отправлено напоминание'); refresh(); }).catch(fail);
  const finish = (t) => post('/tickets/' + t.id + '/done').then(() => { toast('Заявка закрыта, жилец получил сообщение'); refresh(); }).catch(fail);
  return (
    <>
      <div className="head"><div><h1>Поломки</h1>
        <div className="head__sub">Жилец присылает фото или пару слов. Система разбирает, что случилось, и советует, кого отправить. Вы нажимаете «Да» и дальше следите за исполнением здесь же</div></div></div>
      <div className="stats stats--5">
        <Stat cls="stat--dark" label="Открытых заявок" value={open.length} />
        <Stat label="Ждут передачи в службу" value={open.filter((t) => t.status === 'NEW').length} tone="ink" cls="stat--yellow" />
        <Stat label="В работе у служб" value={open.filter((t) => t.status === 'ASSIGNED').length} tone="ink" />
        <Stat label="Требуют вмешательства" value={stuck} tone={stuck ? 'alarm' : 'ink'} />
        <Stat label="Устранено" value={done.length} tone="ink" />
      </div>
      <div className="tabs tabs--box">
        <button className={'tab' + (tab === 'open' ? ' tab--on' : '')} onClick={() => setTab('open')}>Открытые <span className="num">{open.length}</span></button>
        <button className={'tab' + (tab === 'done' ? ' tab--on' : '')} onClick={() => setTab('done')}>Устранённые <span className="num">{done.length}</span></button>
      </div>
      {shown.length === 0 ? <div className="card"><Empty>{tab === 'open'
        ? 'Открытых заявок нет. Жильцы сообщают о поломке с телефона: вкладка «Поломка», вид поломки кнопкой и фото'
        : 'Устранённых заявок пока нет'}</Empty></div> : (
        <div className="tickets">{shown.map((t) => (
          <div key={t.id} id={'ticket-' + t.id} className={'ticket' + (focus === t.id ? ' ticket--focus' : '') + (t.unlivable && t.status !== 'DONE' ? ' ticket--alarm' : '') + (t.overdue ? ' ticket--late' : '')}>
            <div className="ticket__top">
              {t.photo ? <button className="ticket__ph" onClick={() => setPhoto(t.photo)} aria-label="Открыть фото"><img src={t.photo} alt="" /></button>
                : <span className="ticket__ph ticket__ph--no">без фото</span>}
              <div style={{ flex: 1, minWidth: 0 }}>
                <div className="row"><b className="ticket__t">{t.categoryName}{t.text ? ' · ' + t.text : ''}</b>
                  <span className="cap num">{ruTime(t.createdAt)}{t.editedAt && <span className="badge badge--pending" style={{ marginLeft: 8 }}>изменена {ruTime(t.editedAt)}</span>}</span></div>
                <div className="cap"><span className="num">{t.room}</span> · {t.fio}{t.roomRepair ? ' · комната на ремонте' : ''}</div>
                {t.audio && <audio className="ticket__au" controls preload="none" src={t.audio} />}
                {t.transcript && <div className="said">«{t.transcript}»<small>расшифровано локальной моделью{t.heard && t.heard.length > 0 ? ' · звучит: ' + t.heard.join(', ').toLowerCase() : ''}</small></div>}
                {t.status === 'NEW' && t.heardServices && t.heardServices.length > 1 && <div className="ticket__two">В голосовом две темы: {t.heard.join(' и ').toLowerCase()}. Возможно, нужны обе службы: {t.heardServices.join(' и ')}</div>}
                {t.audio && !t.transcript && t.sttState === 'OFF' && <div className="cap">Расшифровка выключена: локальная модель речи не запущена</div>}
                {t.reminds > 0 && t.status !== 'DONE' && <div className="ticket__late">Жилец напомнил о заявке{t.reminds > 1 ? ' ' + t.reminds + ' раза' : ''} · {ruTime(t.remindedAt)}</div>}
                {t.status === 'NEW' && t.advice && <dl className="tadv">
                  <dt>Что произошло</dt><dd>{t.advice.what.map((w, i) => <div key={i}>{w}</div>)}</dd>
                  <dt>Кого отправить</dt><dd className="tadv__do"><b>{t.advice.service}</b><span>{t.advice.why}</span></dd>
                  {t.advice.first && <><dt>Что сделать сразу</dt><dd>{t.advice.first}</dd></>}
                  {t.advice.urgent && <><dt>Срочно</dt><dd className="tadv__alarm">{t.advice.urgentWhy}</dd></>}
                  <dd className="tadv__by">{t.advice.by === 'ai' ? 'Фото разобрала онлайн-модель, службу подобрали правила. Решение за вами' : 'Совет по правилам: фото не разбиралось. Решение за вами'}</dd>
                </dl>}
                {t.status !== 'NEW' && t.control && <div className={'tctl' + (t.control.stuck ? ' tctl--stuck' : '') + (t.status === 'DONE' ? ' tctl--done' : '')}>
                  <span className="tctl__h">Контроль</span>
                  <div className="tctl__steps">
                    <span className="on">Передана{t.assignedAt ? ' ' + ruTime(t.assignedAt) : ''}</span>
                    <span className={t.workerName || t.status === 'DONE' ? 'on' : ''}>{t.workerName ? 'Взял: ' + t.workerName : 'Взята в работу'}</span>
                    <span className={t.status === 'DONE' ? 'on' : ''}>Сделано</span>
                    <span className={t.confirmed === true ? 'on' : ''}>Жилец подтвердил</span>
                  </div>
                  <div className="tctl__t">{t.control.text}</div>
                  {t.control.hint && <div className="tctl__hint">{t.control.hint}</div>}
                  {t.nudgedAt && t.status === 'ASSIGNED' && <div className="cap">Вы напомнили службе {ruTime(t.nudgedAt)}</div>}
                </div>}
                {t.history && <details className="ticket__hist"><summary>История: {((n) => n + (n % 10 === 1 && n % 100 !== 11 ? ' запись' : n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14) ? ' записи' : ' записей'))(JSON.parse(t.history).length)}</summary>
                  <ul className="hist">{JSON.parse(t.history).map((h, i) => <li key={i}><span className="cap num">{ruTime(h.ts)}</span> {h.who}: {h.what}</li>)}</ul></details>}
                {t.status !== 'NEW' && t.photoNote && <div className="said">На фото: {t.photoNote}<small>подсказка онлайн-модели · похоже на: {(t.photoCategoryName || '').toLowerCase()}{t.photoUrgent ? ' · выглядит срочно' : ''}</small></div>}
                {t.status === 'NEW' && t.photoState === 'WAIT' && <div className="cap">Фото ещё разбирается: совет уточнится через несколько секунд</div>}
              </div>
            </div>
            {canEdit && t.status !== 'DONE' && <div className="ticket__act">
              {t.status === 'NEW' && <button className="btn btn--inverted btn--small" onClick={() => assign(t)}>Да, отправить: {t.recommend}</button>}
              {t.status === 'NEW' && t.advice && t.advice.also.map((s) => <button key={s} className="btn btn--outline btn--small" onClick={() => assign(t, s)}>Отправить: {s}</button>)}
              {t.status === 'NEW' && <button className="btn btn--outline btn--small" onClick={() => setOther(t)}>Другая служба</button>}
              {t.status === 'ASSIGNED' && <button className={'btn btn--small ' + (t.control && t.control.stuck ? 'btn--primary' : 'btn--outline')} onClick={() => nudge(t)}>Напомнить службе</button>}
              {t.status === 'ASSIGNED' && <button className="btn btn--outline btn--small" onClick={() => setOther(t)}>Передать другой службе</button>}
              {!t.roomRepair && <button className={'btn btn--small ' + (t.unlivable ? 'btn--primary' : 'btn--outline')} onClick={() => setRepair(t)}>Закрыть комнату и переселить</button>}
              {t.status === 'ASSIGNED' && <button className="btn btn--inverted btn--small" onClick={() => finish(t)}>Отметить «Устранена»</button>}
            </div>}
          </div>))}</div>
      )}
      {other && <Modal title="Кому передать заявку" sub={other.categoryName + ' · ' + other.room} onClose={() => setOther(null)}>
        <div className="opts">{SERVICES.map((s) => (
          <button key={s} className={'opt' + (s === other.recommend ? ' opt--rec' : '')} onClick={() => { assign(other, s); setOther(null); }}>
            <span className="opt__bed">{s}</span><span className="opt__note">{s === other.service && other.status === 'ASSIGNED' ? 'Заявка сейчас у этой службы' : s === other.recommend ? 'Совет системы' : ''}</span></button>))}</div>
      </Modal>}
      {repair && <RepairModal code={repair.room} onClose={() => setRepair(null)} onDone={refresh} />}
      {photo && <Modal title="Фото поломки" wide onClose={() => setPhoto(null)}><img src={photo} alt="Фото поломки" style={{ width: '100%', borderRadius: 12 }} /></Modal>}
    </>
  );
}
