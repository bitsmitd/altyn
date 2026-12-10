import React, { useRef, useState } from 'react';
import { get, post, ruDate, ruTime, shiftName } from '../api.js';
import { BedPicker, Confirm, Empty, Loading, Modal, Stat, fail, toast, useLoad } from '../ui.jsx';

/** Просьбы жильцов о переселении. Система сразу показывает варианты мест и правило, от которого придётся отступить. */
export default function Requests({ onChanged }) {
  const [list, reload] = useLoad(() => get('/requests'), []);
  const [pick, setPick] = useState(null);
  const [deny, setDeny] = useState(null);
  const [answer, setAnswer] = useState('');
  const [sure, setSure] = useState(null);
  const [fin, setFin] = useState(null);
  const [kind, setKind] = useState('');
  const [newOut, setNewOut] = useState('');
  const [permit, setPermit] = useState(false);
  const [say, setSay] = useState({});
  const telling = useRef(false);
  if (!list) return <Loading />;
  const shown = list.filter((r) => !kind || r.kind === kind);
  // Жилец написал после решения: такая просьба снова требует внимания, хотя и закрыта.
  // Сервер принимает ответы три дня после решения: дольше карточку наверху не держим, иначе на неё нельзя ответить.
  const back = (r) => r.status !== 'NEW' && r.status !== 'CANCELLED' && r.waiting === 'commandant' && r.decidedAt && Date.now() - new Date(r.decidedAt) < 3 * 86400000;
  const open = shown.filter((r) => r.status === 'NEW' || back(r)).sort((a, b) => (b.waiting === 'commandant') - (a.waiting === 'commandant')), closed = shown.filter((r) => r.status !== 'NEW');
  const ASK = { LINEN: 'Что именно нужно: комплект целиком или что-то одно?', CLEAN: 'В какое время вам удобно, чтобы пришли убрать?', STAY: 'На сколько дней и по какой причине?', MOVE: 'Уточните, что именно мешает и в какое время', OTHER: 'Уточните, пожалуйста, подробнее' };
  const tell = (r) => { if (telling.current) return; telling.current = true; post('/requests/' + r.id + '/say', { text: say[r.id] }).then(() => { toast('Отправлено жильцу. Просьба остаётся открытой'); setSay({ ...say, [r.id]: '' }); reload(); }).catch(fail).finally(() => { telling.current = false; }); };
  const KINDS = [['', 'Все'], ['MOVE', 'Переселение'], ['LINEN', 'Бельё и постель'], ['CLEAN', 'Уборка'], ['STAY', 'Сроки проживания'], ['DATA', 'Данные'], ['OTHER', 'Другое']];
  const waiting = (k) => list.filter((r) => r.status === 'NEW' && (!k || r.kind === k)).length;
  const finish = () => post('/requests/' + fin.id + '/decide', { done: 'true', answer, ...(permit ? { permit: 'true' } : {}), ...(fin.kind === 'STAY' && newOut && newOut !== fin.plannedOut ? { date: newOut } : {}) }).then(() => { toast(fin.kind === 'MOVE' ? 'Просьба закрыта. Жилец получил ваш ответ' : 'Отмечено: выполнено. Жилец получил сообщение'); setFin(null); setAnswer(''); done(); }).catch(fail);
  const done = () => { reload(); onChanged && onChanged(); };
  const approve = (r, bed, why) => post('/requests/' + r.id + '/decide', { bed, ...(why && why.trim() ? { answer: why.trim() } : {}) }).then(() => { toast(r.fio + ' переселён на место ' + bed + ', сообщение отправлено'); done(); });
  const reject = () => post('/requests/' + deny.id + '/decide', { answer }).then(() => { toast('Отказ отправлен жильцу'); setDeny(null); setAnswer(''); done(); }).catch(fail);
  const NAME = { APPROVED: 'Одобрено', REJECTED: 'Отказано', CANCELLED: 'Отозвано жильцом' };
  const stName = (r) => (r.status === 'APPROVED' && r.kind !== 'MOVE' ? 'Выполнено' : r.status === 'APPROVED' && !r.toBed ? 'Решено иначе' : NAME[r.status]);
  return (
    <>
      <div className="head"><div><h1>Просьбы жильцов</h1>
        <div className="head__sub">Жильцы пишут с телефона: переселение, бельё, уборка, сроки проживания, другое. Решение за вами, жилец получит ответ</div></div></div>
      <div className="stats stats--5">
        <Stat cls={waiting('') ? 'stat--dark' : ''} label="Ждут решения" value={waiting('')} tone={waiting('') ? undefined : 'ink'} />
        <Stat label="Из них переселение" value={waiting('MOVE')} tone="ink" />
        <Stat label="Выполнено и одобрено" value={list.filter((r) => r.status === 'APPROVED').length} tone="ink" />
        <Stat label="Отказано" value={list.filter((r) => r.status === 'REJECTED').length} tone="ink" />
        <Stat label="Лимит на переселение" value="2 просьбы за 30 дней" tone="ink" cls="stat--text" />
      </div>
      <div className="tabs tabs--box" style={{ marginBottom: 16 }}>{KINDS.map(([k, n]) => (
        <button key={k} className={'tab' + (kind === k ? ' tab--on' : '')} onClick={() => setKind(k)}>{n}{waiting(k) > 0 && <span className="num"> {waiting(k)}</span>}</button>))}</div>
      {open.length === 0 ? <div className="card"><Empty>{kind ? 'Новых просьб этого вида нет' : 'Новых просьб нет. Жилец отправляет просьбу с телефона на главной вкладке: выбирает, о чём она, и добавляет пару слов или голосовое'}</Empty></div> : (
        <div className="tickets">{open.map((r) => (
          <div key={r.id} className={'ticket' + (r.reason === 'HEALTH' ? ' ticket--alarm' : '')}>
            <div className="row"><b className="ticket__t">{r.fio}</b><span className="cap num">{ruTime(r.createdAt)}</span></div>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}><span className={'badge badge--' + (r.kind === 'MOVE' ? 'pending' : 'neutral badge--plain')}>{r.kindName}</span>
              {r.waiting === 'commandant' && <span className="badge badge--alarm">жилец ответил</span>}
              {r.waiting === 'worker' && <span className="badge badge--neutral badge--plain">ждём ответа жильца</span>}
              {back(r) && <span className="badge badge--neutral badge--plain">уже {r.status === 'APPROVED' ? 'выполнена' : 'отказано'}</span>}</div>
            <div className="cap"><span className="num">{r.personId}</span> · сейчас <b className="num">{r.fromBed}</b>{r.department ? ' · ' + r.department : ''}{r.shift ? ' · ' + shiftName(r.shift).toLowerCase() + ' смена' : ''}</div>
            <div className="ticket__rec">{r.kind === 'MOVE' ? <>Причина: <b>{r.reasonName}</b>{r.text ? ' — ' + r.text : ''}</> : (r.text || (r.audio ? 'Жилец оставил голосовое' : 'Без пояснения'))}{r.editedAt && <span className="badge badge--pending" style={{ marginLeft: 8 }}>изменена {ruTime(r.editedAt)}</span>}</div>
            {r.audio && <audio className="ticket__au" controls preload="none" src={r.audio} />}
            {r.transcript && <div className="said">«{r.transcript}»<small>расшифровано локальной моделью</small></div>}
            {r.check && <div className={'ticket__two' + (r.checkOk ? '' : ' ticket__two--calm')}>{r.check}</div>}
            {r.kind === 'DATA' && r.status === 'NEW' && <div className="cap">Справочник сотрудников ведёт отдел кадров: передайте правку туда и напишите жильцу, что сделано. В системе данные обновятся со следующим списком на вахту</div>}
            {r.kind === 'STAY' && r.plannedOut && <div className="cap">Сейчас выезд: <b className="num">{ruDate(r.plannedOut)}</b>. Новую дату можно поставить сразу при выполнении</div>}
            {r.wish && <div className="cap">Хочет: {r.wish}</div>}
            {r.earlier > 0 && <div className="cap">Раньше подавал просьб: {r.earlier}</div>}
            {r.kind === 'MOVE' && r.status === 'NEW' && <div className="grp" style={{ marginTop: 12 }}><span>Варианты системы</span></div>}
            {r.kind !== 'MOVE' || r.status !== 'NEW' ? null : (!r.options || r.options.length === 0) ? <div className="cap">По правилам свободных мест для него нет. Можно выбрать место вручную</div> : (
              <div className="opts">{r.options.map((o) => (
                <button key={o.bed} className={'opt' + (o.violations.length === 0 ? ' opt--rec' : '')} onClick={() => { setSure({ r, o }); setAnswer(o.violations.length ? 'Свободного места строго по правилам нет, это ближайшее подходящее.' : 'Место по правилам: ваш корпус и ваша смена.'); }}>
                  <span className="opt__bed num">{o.bed}</span>
                  <span className="opt__note">{o.note}{o.violations.length > 0 ? <small>Отступление от правил: {o.violations.join('; ')}</small> : <small className="ok">Правила не нарушаются</small>}</span><span className="opt__go">Переселить сюда</span></button>))}</div>)}
            {r.thread && r.thread.length > 0 && <div className="thr">{r.thread.map((m, i) => (
              <div key={i} className={'thr__m' + (m.from === 'commandant' ? ' thr__m--me' : '')}><div className="cap">{m.from === 'commandant' ? 'Вы' + (m.name ? ' · ' + m.name : '') : 'Жилец'} · <span className="num">{ruTime(m.ts)}</span></div>{m.text}</div>))}</div>}
            <div className="thr__in">
              <input className="inp" placeholder="Уточнить или ответить, не закрывая просьбу" maxLength={400} value={say[r.id] || ''} onChange={(e) => setSay({ ...say, [r.id]: e.target.value })} onKeyDown={(e) => e.key === 'Enter' && (say[r.id] || '').trim() && tell(r)} />
              <button className="btn btn--outline btn--small" disabled={!(say[r.id] || '').trim()} onClick={() => tell(r)}>Отправить</button></div>
            {!(say[r.id] || '').trim() && r.status === 'NEW' && <button className="hintlink" onClick={() => setSay({ ...say, [r.id]: ASK[r.kind] || ASK.OTHER })}>Подсказка: «{ASK[r.kind] || ASK.OTHER}»</button>}
            {r.status === 'NEW' && <div className="ticket__act">
              {r.kind === 'MOVE' ? <><button className="btn btn--outline btn--small" onClick={() => setPick(r)}>Выбрать другое место</button>
                <button className="btn btn--outline btn--small" onClick={() => { const th = r.thread || []; const mine = [...th].reverse().find((m) => m.from === 'commandant'); setFin(r); setAnswer(mine ? mine.text : ''); setNewOut(''); setPermit(false); }}>Решено иначе</button></>
                : <button className="btn btn--primary btn--small" onClick={() => { setFin(r); setAnswer(''); setNewOut(r.plannedOut || ''); setPermit(r.kind === 'LINEN'); }}>{r.kind === 'STAY' ? 'Изменить дату выезда' : 'Выполнено'}</button>}
              <button className="btn btn--outline btn--small" onClick={() => { setDeny(r); setAnswer(''); }}>Отказать</button>
            </div>}
          </div>))}</div>)}
      {closed.length > 0 && <div className="card card--flush" style={{ marginTop: 20 }}>
        <div className="card__head" style={{ padding: 'var(--sp-5) var(--sp-6) 0' }}><div className="card__title">Решённые</div></div>
        <table className="tbl"><thead><tr><th>Когда</th><th>Кто</th><th>Просьба</th><th>Решение</th><th>Ответ</th></tr></thead>
          <tbody>{closed.map((r) => (
            <tr key={r.id}><td className="num">{ruTime(r.createdAt)}</td><td>{r.fio}<small className="num">{r.fromBed}{r.toBed ? ' → ' + r.toBed : ''}</small></td>
              <td>{r.kindName}{r.reasonName ? ': ' + r.reasonName.toLowerCase() : ''}{r.text && <small>{r.text}</small>}</td>
              <td><span className={'badge badge--' + (r.status === 'APPROVED' ? 'norma' : 'neutral badge--plain')}>{stName(r)}</span>{r.decidedBy && <small>{r.decidedBy} · {ruTime(r.decidedAt)}</small>}</td>
              <td className="why">{r.answer || '—'}{r.thread && r.thread.length > 0 && <small>сообщений в переписке: {r.thread.length}</small>}</td></tr>))}</tbody></table></div>}
      {sure && <Modal title={'Переселить: ' + sure.r.fio + '?'} sub={sure.r.fromBed + ' → ' + sure.o.bed + ' · ' + (sure.o.violations.length ? 'Отступление от правил: ' + sure.o.violations.join('; ') : 'Правила не нарушаются')} onClose={() => setSure(null)}>
        <div className="cap" style={{ marginBottom: 8 }}>Почему это место. Жилец увидит ответ у себя в телефоне — текст можно изменить</div>
        <input className="inp" autoFocus value={answer} onChange={(e) => setAnswer(e.target.value)} />
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
          <button className="btn btn--outline" onClick={() => setSure(null)}>Отмена</button>
          <button className="btn btn--primary" disabled={!answer.trim()} onClick={() => approve(sure.r, sure.o.bed, answer).then(() => { setSure(null); setAnswer(''); }).catch((e) => { fail(e); reload(); })}>Переселить</button></div>
      </Modal>}
      {pick && <BedPicker personId={pick.personId} fio={pick.fio} title="Куда переселить" onClose={() => setPick(null)} onPick={(bed) => approve(pick, bed)} />}
      {fin && <Modal title={fin.kind === 'MOVE' ? 'Вопрос решён иначе' : 'Просьба выполнена'} sub={fin.fio + ' · ' + fin.kindName + ' · ' + fin.fromBed} onClose={() => setFin(null)}>
        {fin.kind === 'STAY' && fin.plannedOut && <div style={{ marginBottom: 16 }}>
          <div className="cap" style={{ marginBottom: 8 }}>Новая дата выезда. Сейчас: {ruDate(fin.plannedOut)}. Оставьте как есть, если дату менять не нужно</div>
          <input className="inp" type="date" value={newOut} onChange={(e) => setNewOut(e.target.value)} /></div>}
        <div className="cap" style={{ marginBottom: 8 }}>{fin.kind === 'MOVE' ? 'Напишите, как решён вопрос: жилец получит этот текст, просьба закроется. Само переселение здесь не выполняется' : 'Жилец получит сообщение с вашим ответом. Если оставить пустым, уйдёт «Просьба выполнена»'}</div>
        <input className="inp" autoFocus maxLength={400} placeholder={fin.kind === 'MOVE' ? 'Например: поговорили с соседом, ночью обещал не шуметь' : 'Например: бельё можно забрать на вахте до 20:00'} value={answer} onChange={(e) => setAnswer(e.target.value)} />
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
          <button className="btn btn--outline" onClick={() => setFin(null)}>Отмена</button>
          <button className="btn btn--primary" disabled={fin.kind === 'MOVE' && !answer.trim()} onClick={finish}>{fin.kind === 'MOVE' ? 'Закрыть просьбу и отправить ответ' : 'Отметить выполненной'}</button></div>
        {fin.kind !== 'STAY' && fin.kind !== 'MOVE' && <label className="chk" style={{ marginTop: 12, order: -1 }}><input type="checkbox" checked={permit} onChange={(e) => setPermit(e.target.checked)} /><span>Выдать разрешение с номером: жилец покажет его на складе</span></label>}
      </Modal>}
      {deny && <Modal title={deny.kind === 'MOVE' ? 'Отказать в переселении' : 'Отказать в просьбе'} sub={deny.fio + ' · ' + (deny.reasonName || deny.kindName)} onClose={() => setDeny(null)}>
        <div className="cap" style={{ marginBottom: 8 }}>Жилец увидит этот ответ у себя в телефоне</div>
        <input className="inp" autoFocus placeholder="Например: свободных мест дневной смены в корпусе нет до 27.12" value={answer} onChange={(e) => setAnswer(e.target.value)} />
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 16 }}>
          <button className="btn btn--outline" onClick={() => setDeny(null)}>Отмена</button>
          <button className="btn btn--primary" disabled={!answer.trim()} onClick={reject}>Отправить отказ</button></div>
      </Modal>}
    </>
  );
}
