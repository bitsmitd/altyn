import React, { useEffect, useRef, useState } from 'react';
import { post, ruDate } from './api.js';
import { shrink } from './pages/Mobile.jsx';
import { Icon, I, PersonCard, ShiftTag, ctx, fail, toast } from './ui.jsx';

const EXAMPLES = ['Найди Иванова', 'Кто живёт в П2-310', 'Сколько свободных мест в Л1', 'Закрой комнату П2-214 на ремонт, прорвало трубу', 'Почему Иванов живёт в этой комнате', 'Кто выезжает завтра', 'Покажи заявки о поломках', 'Прикрепи фото к П2-214, течёт труба',
  'Высели Иванова, конец вахты', 'Продли Иванову проживание на 3 дня', 'Открой комнату П2-214 после ремонта', 'Когда не хватит мест', 'Отмени последнее действие'];
const Rec = typeof window !== 'undefined' ? (window.SpeechRecognition || window.webkitSpeechRecognition) : null;

/**
 * Помощник коменданта: одна строка на всех экранах, команду можно напечатать или сказать.
 * Понимает, какая комната или человек открыты сейчас. Ничего не меняет без подтверждения.
 */
export default function Assistant({ canEdit, onChanged }) {
  const [open, setOpen] = useState(false);
  const [text, setText] = useState('');
  const [listening, setListening] = useState(false);
  const [busy, setBusy] = useState(false);
  const [res, setRes] = useState(null);
  const [said, setSaid] = useState('');
  const [person, setPerson] = useState(null);
  const [look, setLook] = useState({ room: null, person: null, personName: null });
  const [photo, setPhoto] = useState(null);
  const file = useRef(null);
  const rec = useRef(null);
  const input = useRef(null);

  // Контекст экрана снимается в момент открытия: окно помощника не должно его затирать.
  const show = () => { setLook({ room: ctx.room, person: ctx.person, personName: ctx.personName }); setOpen(true); };
  useEffect(() => { if (open && input.current) input.current.focus(); }, [open]);
  useEffect(() => {
    const onKey = (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); open ? setOpen(false) : show(); }
      if (e.key === 'Escape' && open && !person) setOpen(false);
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  });

  const ask = async (q) => {
    const phrase = (q || text).trim();
    if (!phrase && !photo) return;
    setBusy(true); setSaid(phrase);
    try { setRes(await post('/assistant', { text: phrase, room: look.room, person: look.person, photo: photo ? 'true' : 'false' })); setText(''); }
    catch (e) { fail(e); }
    setBusy(false);
  };

  const listen = () => {
    if (!Rec) { toast('Этот браузер не распознаёт речь. Команду можно напечатать', 'err'); return; }
    if (listening && rec.current) { rec.current.stop(); return; }
    const r = new Rec();
    r.lang = 'ru-RU'; r.interimResults = true; r.maxAlternatives = 1;
    let final = '';
    r.onresult = (e) => {
      let s = '';
      for (let i = 0; i < e.results.length; i++) s += e.results[i][0].transcript;
      final = s; setText(s);
    };
    r.onerror = (e) => { setListening(false); toast(e.error === 'not-allowed' ? 'Нет доступа к микрофону' : e.error === 'network' ? 'Распознавание речи недоступно без интернета. Команду можно напечатать' : 'Не удалось распознать речь', 'err'); };
    r.onend = () => { setListening(false); if (final.trim()) ask(final); };
    rec.current = r; setListening(true); setRes(null);
    try { r.start(); } catch { setListening(false); }
  };

  const run = async (action) => {
    setBusy(true);
    try {
      const withPhoto = action.type === 'attachPhoto' || action.type === 'newTicket';
      if (withPhoto && !photo) { toast('Сначала приложите фото кнопкой с камерой', 'err'); setBusy(false); return; }
      const r = await post('/assistant/do', { ...action, said, by: res && res.by, ...(withPhoto ? { photo } : {}) });
      if (withPhoto) {
        toast(action.type === 'newTicket' ? 'Заявка №' + r.ticket + ' заведена, фото прикреплено' : 'Фото прикреплено к заявке №' + r.ticket);
        setPhoto(null); setRes(null); setOpen(false); onChanged && onChanged();
        goTicket(r.ticket); setBusy(false); return;
      }
      const extra = action.type === 'repair' && r.left ? '. Без места: ' + r.left : r.violations && r.violations.length ? '. Отступления: ' + r.violations.join('; ') : '';
      toast((r.message || 'Готово') + extra);
      setRes({ kind: 'text', title: 'Готово: ' + (r.message || 'действие выполнено') + extra + '. Запись в журнале правок сделана от вашего имени.', canUndo: r.canUndo });
      onChanged && onChanged();
    } catch (e) { fail(e); }
    setBusy(false);
  };

  // Открыть раздел «Поломки» на нужной заявке: она будет выделена.
  const goTicket = (id) => {
    ctx.ticket = id;
    if (location.hash === '#/tickets') window.dispatchEvent(new CustomEvent('altyn:ticket', { detail: id }));
    else location.hash = canEdit ? '#/tickets' : '#/events';
  };

  const fab = (
    <button className={'fab' + (listening ? ' fab--live' : '')} onClick={show} aria-label="Открыть помощника">
      <i><Icon d={I.mic} size={22} /></i><span>Помощник<small>скажите или напишите · Ctrl+K</small></span></button>);
  if (!open) return fab;

  const r = res;
  return (
    <div className="asst" onMouseDown={(e) => { if (e.target === e.currentTarget) setOpen(false); }}>
      <div className="asst__box" role="dialog" aria-modal="true" aria-label="Помощник">
        <div className="asst__bar">
          <button className={'asst__mic' + (listening ? ' asst__mic--on' : '')} onClick={listen} aria-label={listening ? 'Остановить запись' : 'Сказать команду'}><Icon d={I.mic} size={24} /></button>
          <form style={{ flex: 1, minWidth: 0 }} onSubmit={(e) => { e.preventDefault(); ask(); }}>
            <div className="asst__state">{listening ? 'Слушаю…' : busy ? 'Думаю…' : 'Скажите или напишите команду'}</div>
            <input ref={input} className="asst__inp" value={text} onChange={(e) => setText(e.target.value)} placeholder={canEdit ? 'Например: закрой комнату П2-214 на ремонт' : 'Например: сколько свободных мест в Л1'} />
          </form>
          <input ref={file} type="file" accept="image/*" hidden
            onChange={(e) => { const f = e.target.files[0]; e.target.value = ''; if (f) shrink(f).then((d) => { setPhoto(d); setRes(null); }).catch(fail); }} />
          {canEdit && <button className={'asst__cam' + (photo ? ' asst__cam--on' : '')} onClick={() => file.current.click()} aria-label="Приложить фото" title="Приложить фото поломки">
            <Icon d="M4 8h3l2-3h6l2 3h3v11H4z|M15.5 13a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0z" size={22} /></button>}
          {(look.room || look.person) && <span className="asst__ctx">Вы смотрите: <b>{look.person ? (look.personName || look.person) : 'комната ' + look.room}</b></span>}
          {listening && <span className="wave" aria-hidden="true"><i /><i /><i /><i /><i /></span>}
          <button className="asst__x" onClick={() => setOpen(false)} aria-label="Закрыть">×</button>
        </div>
        {photo && <div className="asst__photo"><img src={photo} alt="Приложенное фото" />
          <span>Фото приложено. Скажите или напишите, к какой комнате оно относится{look.room ? ', или отправьте пустую команду — возьму комнату ' + look.room : ''}.</span>
          <button className="btn btn--outline btn--small" onClick={() => { setPhoto(null); setRes(null); }}>Убрать</button></div>}
        <div className="asst__chips">{EXAMPLES.filter((x) => canEdit || !/^(Закрой|Прикрепи|Пересели|Засели|Верни|Передай|Высели|Продли|Открой|Отмени)/.test(x)).map((x) => <button key={x} onClick={() => ask(x)}>{x}</button>)}</div>

        {r && <div className="asst__res">
          {said && <div className="cap">Вы сказали: «{said}»</div>}
          {r.understood && <div className="cap" style={{ marginTop: 4 }}>Я понял так: «{r.understood}» <span className="tag tag--ai" style={{ marginLeft: 6 }}>фразу разобрал ИИ</span></div>}
          {r.aiNote && <div className="cap" style={{ marginTop: 4 }}>{r.aiNote}</div>}
          <div className={'asst__title' + (r.kind === 'unknown' ? ' asst__title--no' : '')}>{r.title}
            {(r.kind === 'repair' || r.kind === 'move' || r.kind === 'attach' || r.kind === 'confirm') && <span> Данные ещё не изменены.</span>}</div>

          {(r.kind === 'confirm' || r.kind === 'nav') && r.lines && <ul className="asst__why">{r.lines.map((l, i) => <li key={i}>{l}</li>)}</ul>}
          {r.canUndo && canEdit && <button className="btn btn--outline btn--small" style={{ marginTop: 12 }} disabled={busy} onClick={() => ask('Отмени последнее действие')}>Вернуть назад</button>}

          {r.kind === 'repair' && <>
            {r.preview.moves.length === 0 ? <div className="cap">В комнате никто не живёт и места ни за кем не закреплены.</div> : (
              <table className="tbl"><thead><tr><th>Место</th><th>Кого касается</th><th>Новое место</th><th>Почему</th></tr></thead>
                <tbody>{r.preview.moves.map((m) => (
                  <tr key={m.fromBed} className={m.toBed ? '' : 'warn'}><td className="place">{m.fromBed}</td>
                    <td>{m.people.map((p) => <div key={p.id}>{p.fio}{p.here ? '' : <small>на межвахте</small>}</div>)}</td>
                    <td className={m.toBed ? 'place' : 'muted'}>{m.toBed || 'нет'}</td><td className="why">{m.note}</td></tr>))}</tbody></table>)}
            {r.preview.left > 0 && <div className="alert" style={{ marginTop: 12 }}>По правилам мест хватило не всем: {r.preview.left} чел. останутся ждать вашего решения.</div>}
          </>}

          {r.kind === 'move' && <>
            <div className="cap">{r.note}</div>
            {r.violations.length > 0 && <div className="alert" style={{ marginTop: 8 }}>Отступление от правил: {r.violations.join('; ')}</div>}
          </>}

          {r.kind === 'moveOptions' && (r.options.length === 0 ? <div className="cap">Подходящих свободных мест система не нашла.</div> : (
            <div className="opts">{r.options.slice(0, 6).map((o) => (
              <button key={o.bed} className={'opt' + (o.recommended ? ' opt--rec' : '')} disabled={!canEdit || busy}
                onClick={() => run({ type: r.do || 'move', person: r.person, bed: o.bed, reason: r.reason })}>
                <span className="opt__bed num">{o.bed}</span>
                <span className="opt__note">{o.note}{o.violations.length > 0 && <small>Отступление от правил: {o.violations.join('; ')}</small>}</span></button>))}</div>))}

          {(r.kind === 'people' || r.kind === 'person') && r.people && r.people.length > 0 && (
            <div className="freelist" style={{ maxHeight: 320 }}>{r.people.map((p) => (
              <button key={p.id} className="free" onClick={() => setPerson(p.id)}>
                <b>{p.fio}</b><span className="cap num">{p.kind === 'GUEST' ? 'гость' : p.id}{p.department ? ' · ' + p.department : ''} · {p.bed ? 'живёт ' + p.bed : 'не проживает'}</span></button>))}</div>)}

          {r.kind === 'room' && <>
            <div className="cap">{r.room.camp} · {r.room.floor} этаж · мест {r.room.capacity} {r.room.shift && <ShiftTag shift={r.room.shift} />}{r.room.status === 'REPAIR' ? ' · на ремонте' : ''}</div>
            <table className="tbl"><tbody>{r.room.beds.map((b) => (
              <tr key={b.code}><td className="place">{b.code}</td>
                <td>{b.occupant ? <button className="plain" onClick={() => setPerson(b.occupant.id)}>{b.occupant.fio}</button> : <span className="muted">{b.state === 'FREE' ? 'свободно' : b.state === 'REPAIR' ? 'ремонт' : 'жилец на межвахте'}</span>}</td>
                <td className="num">{b.occupant ? 'до ' + ruDate(b.occupant.plannedOut) : ''}</td></tr>))}</tbody></table>
          </>}

          {r.kind === 'free' && <div className="asst__free">{r.buildings.map((b) => (
            <div key={b.code}><b className="num">{b.code}</b><span className="big">{b.free}</span><span className="cap">из {b.beds}</span></div>))}</div>}

          {r.kind === 'why' && <>
            <ul className="asst__why">{r.lines.map((l, i) => <li key={i}>{l}</li>)}</ul>
            <div style={{ display: 'flex', gap: 8, marginTop: 12 }}>
              {r.person && <button className="btn btn--outline btn--small" onClick={() => setPerson(r.person)}>Открыть карточку</button>}
              {r.go && <button className="btn btn--inverted btn--small" onClick={() => { location.hash = '#/' + r.go; setOpen(false); }}>Перейти к расселению</button>}
            </div>
          </>}
          {r.kind === 'attach' && photo && <img className="asst__big" src={photo} alt="Фото поломки" />}
          {r.kind === 'nav' && <button className="btn btn--inverted btn--small" onClick={() => { if (r.focus) goTicket(r.focus); else location.hash = '#/' + r.go; setOpen(false); }}>{r.focus ? 'Открыть заявку' : 'Открыть раздел'}</button>}

          {r.action && <div className="asst__act">
            <span className="cap">{canEdit ? (r.kind === 'attach' ? 'Запись попадёт в журнал правок от вашего имени.' : 'Помощник ждёт вашего подтверждения. Запись попадёт в журнал правок от вашего имени, действие можно вернуть назад.') : 'Изменять данные может только комендант.'}</span>
            <button className="btn btn--outline btn--small" onClick={() => setRes(null)}>Отмена</button>
            <button className="btn btn--primary btn--small" disabled={!canEdit || busy} onClick={() => run(r.action)}>{r.yes || 'Подтвердить'}</button>
          </div>}
        </div>}
        <div className="asst__foot">{r && r.aiOn ? 'Свободную фразу разбирает ИИ, команду проверяют правила. ' : 'Помощник понимает набор команд. '}Ничего не меняется без вашего подтверждения. {Rec ? 'Голос распознаёт браузер.' : 'В этом браузере нет распознавания речи: команды печатаются.'}</div>
      </div>
      {person && <PersonCard id={person} canEdit={canEdit} onClose={() => setPerson(null)} onChanged={onChanged} />}
    </div>
  );
}
