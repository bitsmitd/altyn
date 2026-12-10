import React, { useEffect, useMemo, useRef, useState } from 'react';
import { get, post, del, dl, upload, ruDate, ruTime, shiftName } from '../api.js';
import { createSheet, googleReady } from '../google.js';
import { BedPicker, Confirm, Empty, Icon, I, Loading, ShiftTag, Stat, fail, toast, useLoad } from '../ui.jsx';

const statusBadge = (it) => {
  if (it.status === 'PLACED') return it.warnings.length ? ['pending', 'Проверить'] : ['norma', 'Размещён'];
  if (it.status === 'NEEDS_DECISION') return ['pending', 'Решение'];
  if (it.status === 'NO_PLACE') return ['avariya', 'Нет места'];
  return ['neutral', 'Пропущен'];
};

/** Расселение на дату: файл → проверка → предпросмотр → применение. */
export default function Settlement({ state, onChanged, runId }) {
  // Открытый список хранится в адресе: после обновления страницы комендант остаётся в том же предпросмотре.
  const setRunId = (id) => { location.hash = id ? '#/settlement/' + id : '#/settlement'; };
  return runId
    ? <Run id={runId} state={state} onBack={() => setRunId(null)} onChanged={onChanged} />
    : <Start state={state} onOpen={setRunId} onChanged={onChanged} />;
}

function Start({ state, onOpen, onChanged }) {
  const [runs, reloadRuns] = useLoad(() => get('/settlement/runs'), []);
  const [unres, reloadUnres] = useLoad(() => get('/settlement/unresolved'), []);
  const [stuck, reloadStuck] = useLoad(() => get('/rooms-stranded'), []);
  const [movePick, setMovePick] = useState(null);
  const [mode, setMode] = useState('RULES');
  const [date, setDate] = useState('');
  const [busy, setBusy] = useState(false);
  const [drag, setDrag] = useState(false);
  const [pick, setPick] = useState(null);
  const [how, setHow] = useState(() => { try { return localStorage.getItem('altyn.how') !== 'off'; } catch { return true; } });
  const toggleHow = (v) => { try { localStorage.setItem('altyn.how', v ? 'on' : 'off'); } catch { /* без сохранения */ } setHow(v); };
  const guests = () => post('/settlement/guests', { date: date || state.today }).then((r) => onOpen(r.id)).catch(fail);
  const input = useRef();

  const send = async (file) => {
    if (!file) return;
    if (!/\.xlsx?$/i.test(file.name)) { toast('Нужен файл Excel (.xlsx)', 'err'); return; }
    setBusy(true);
    try {
      const f = new FormData();
      f.append('file', file);
      if (date) f.append('date', date);
      f.append('mode', mode);
      const r = await upload('/settlement/upload', f);
      onOpen(r.id);
    } catch (e) { fail(e); } finally { setBusy(false); if (input.current) input.current.value = ''; }
  };

  return (
    <>
      <div className="head">
        <div>
          <h1>Расселение</h1>
          <div className="head__sub">Здесь вы заселяете людей, которые приезжают на вахту. Система делает это сама, вы проверяете и подтверждаете</div>
        </div>
        {!how && <button className="link" onClick={() => toggleHow(true)}>Как это работает</button>}
      </div>

      {how && <>
        <div className="howbar"><div className="sec" style={{ flex: 1 }}><span className="sec__t">Как это работает</span><span className="sec__line"><i className="cross" /><i className="cross" /><i className="cross" /></span></div>
          <button className="link" onClick={() => toggleHow(false)}>Скрыть подсказку</button></div>
        <div className="how">
          <div className="how__i how__i--on"><span className="how__n">1</span><h3>Загрузите список</h3><p>Файл Excel от отдела кадров: кто заезжает и кто выезжает. Ничего перепечатывать не нужно.</p></div>
          <div className="how__i"><span className="how__n">2</span><h3>Проверьте, кто куда</h3><p>Система покажет место для каждого и объяснит почему. Спорные случаи вынесет отдельно, с вариантами.</p></div>
          <div className="how__i"><span className="how__n">3</span><h3>Примените</h3><p>До этого шага ничего не меняется. После — люди заселены, каждому пришло сообщение, итог можно выгрузить в Excel.</p></div>
        </div>
      </>}

      <Folder onOpen={onOpen} />

      <div className="card">
        <div className="mode" style={{ marginTop: 0, marginBottom: 16 }}>
          <span className="cap">Режим</span>
          <div className="tabs tabs--box">
            <button className={'tab' + (mode === 'RULES' ? ' tab--on' : '')} onClick={() => setMode('RULES')}>По правилам</button>
            <button className={'tab' + (mode === 'AI' ? ' tab--on' : '')} disabled={!state.ai} onClick={() => setMode('AI')}
              title={state.ai ? '' : 'В этой версии места назначают только правила'}>ИИ-распределение</button>
          </div>
          <span className="cap">{mode === 'AI'
            ? 'Модель предлагает места новым сотрудникам и спорным случаям. Каждое предложение проверяется правилами и ждёт подтверждения'
            : state.ai ? 'Работает без интернета' : 'Работает без интернета. ИИ-распределение в этой версии не включено: места назначают правила, каждое решение объяснено'}</span>
        </div>
        <label className={'drop' + (drag ? ' drop--on' : '')}
          onDragOver={(e) => { e.preventDefault(); setDrag(true); }} onDragLeave={() => setDrag(false)}
          onDrop={(e) => { e.preventDefault(); setDrag(false); send(e.dataTransfer.files[0]); }}>
          <input ref={input} type="file" accept=".xlsx,.xls" hidden onChange={(e) => send(e.target.files[0])} />
          <Icon d={I.upload} size={28} />
          <div className="aa-body-medium">{busy ? 'Читаю файл…' : 'Перетащите сюда список на вахту или нажмите, чтобы выбрать файл'}</div>
          <div className="cap">Excel с листами «Заезд» и «Выезд». Дата расселения берётся из файла</div>
        </label>
        <div className="row" style={{ marginTop: 12, justifyContent: 'flex-start' }}>
          <span className="cap">Дата расселения, если в файле её нет:</span>
          <input className="inp inp--date" type="date" value={date} onChange={(e) => setDate(e.target.value)} />
        </div>
        <div className="row row--wrap guestsrow">
          <span><b style={{ fontWeight: 500 }}>Сегодня приезжают только гости?</b> <span className="muted">Список не нужен: система возьмёт брони на {date ? ruDate(date) : 'дату в системе, ' + ruDate(state.today)}.</span></span>
          <button className="btn btn--outline btn--small" onClick={guests}>Заселить гостей по броням</button>
        </div>
      </div>

      {unres && unres.length > 0 && (
        <div className="card">
          <div className="card__head"><div className="card__title">Ждут решения после применённых расселений</div>
            <span className="badge badge--avariya badge--plain num">{unres.length}</span></div>
          {unres.map((u) => (
            <div className="case" key={u.item.key}>
              <div className="case__top"><span className="case__name">{u.item.fio}</span>
                <span className="case__meta num">{u.item.key} · {u.item.department} · список на {ruDate(u.date)}</span></div>
              <div className="case__reason">{u.item.reason}</div>
              <div className="case__actions"><button className="btn btn--inverted btn--small" onClick={() => setPick(u.item)}>Выбрать место</button></div>
            </div>
          ))}
        </div>
      )}

      {stuck && stuck.length > 0 && (
        <div className="card">
          <div className="card__head"><div><div className="card__title">Живут в комнатах на ремонте</div>
            <div className="cap" style={{ marginTop: 4 }}>По правилам места им не нашлось. Выберите место — система покажет, какое правило придётся нарушить</div></div>
            <span className="badge badge--avariya badge--plain num">{stuck.length}</span></div>
          {stuck.map((u) => (
            <div className="case" key={u.id}>
              <div className="case__top"><span className="case__name">{u.fio}</span><span className="case__meta num">{u.id} · {u.bed} · до {ruDate(u.plannedOut)}</span></div>
              <div className="case__actions"><button className="btn btn--inverted btn--small" onClick={() => setMovePick(u)}>Выбрать место</button></div>
            </div>))}
        </div>
      )}

      <div className="card card--flush">
        <div className="filebar"><b style={{ fontWeight: 500 }}>Загруженные списки</b></div>
        {!runs ? <Loading /> : runs.length === 0 ? <Empty>Списков пока нет. Перетащите файл отдела кадров — после первого расселения здесь появится история: дата, файл, сколько человек заселено</Empty> : (
          <div className="tblwrap"><table className="tbl">
            <thead><tr><th>Дата расселения</th><th>Файл</th><th>Режим</th><th>Загружен</th><th>Состояние</th><th /></tr></thead>
            <tbody>{runs.map((r) => (
              <tr key={r.id} className="click" onClick={() => onOpen(r.id)}>
                <td className="place">{ruDate(r.date)}</td><td>{r.fileName}</td><td>{r.mode === 'AI' ? 'ИИ-распределение' : 'По правилам'}</td>
                <td className="num">{ruTime(r.createdAt)}</td>
                <td>{r.status === 'APPLIED' ? <span className="badge badge--norma">Применён {ruTime(r.appliedAt)}</span>
                  : r.appliedRunId ? <span className="badge badge--neutral">Дата уже расселена</span>
                    : <span className="badge badge--pending">Предпросмотр</span>}</td>
                <td style={{ textAlign: 'right' }}><span className="link">Открыть</span></td>
              </tr>
            ))}</tbody>
          </table></div>
        )}
      </div>
      {movePick && <BedPicker personId={movePick.id} fio={movePick.fio} title="Переселение из комнаты на ремонте" onClose={() => setMovePick(null)}
        onPick={async (bed) => { const r = await post('/stays/move', { personId: movePick.id, bed }); toast('Переселён на место ' + r.bed); reloadStuck(); onChanged(); }} />}
      {pick && <BedPicker personId={pick.key} fio={pick.fio} onClose={() => setPick(null)}
        onPick={async (bed) => { const r = await post('/stays/place', { personId: pick.key, bed, plannedOut: pick.dateOut });
          toast('Заселён на место ' + r.bed); reloadUnres(); reloadRuns(); onChanged(); }} />}
    </>
  );
}

function Run({ id, state, onBack, onChanged }) {
  const [fold] = useLoad(() => get('/settlement/folder').catch(() => null), [id]);
  const [run, setRun] = useState(null);
  const [tab, setTab] = useState('all');
  const [pick, setPick] = useState(null);
  const [confirm, setConfirm] = useState(null);
  const [showIssues, setShowIssues] = useState(false);
  const [q, setQ] = useState('');
  // Правила этого расселения: что комендант написал и что система поняла.
  const [ruleText, setRuleText] = useState('');
  const [ruleAsk, setRuleAsk] = useState(null);
  const [ruleBusy, setRuleBusy] = useState(false);
  useEffect(() => { get('/settlement/runs/' + id).then(setRun).catch(fail); }, [id]);

  const plan = run && run.plan;
  const items = plan ? plan.items : [];
  const groups = useMemo(() => ({
    all: items,
    fixed: items.filter((i) => i.source === 'FIXED'),
    fresh: items.filter((i) => i.isNew && i.kind !== 'GUEST'),
    guests: items.filter((i) => i.kind === 'GUEST'),
    check: items.filter((i) => i.status === 'PLACED' && i.warnings.length > 0),
    needs: items.filter((i) => i.status === 'NEEDS_DECISION'),
    noplace: items.filter((i) => i.status === 'NO_PLACE'),
    skipped: items.filter((i) => i.status === 'SKIPPED'),
  }), [items]);
  if (!run) return <Loading />;

  const s = plan.stats;
  const preview = run.status === 'PREVIEW';
  const locked = preview && run.appliedRunId != null;
  // Более ранние списки, которые ещё не применены: план по этому списку предварительный, а применять лучше по порядку.
  const files = (fold && fold.files) || [];
  const lastApplied = files.filter((f) => f.status === 'APPLIED' && f.date).map((f) => f.date).sort().pop();
  const earlier = [...new Set(files.filter((f) => f.date && f.date < run.date && !f.applied && !['APPLIED', 'REPLACED', 'ERROR'].includes(f.status)
    && (!lastApplied || f.date > lastApplied)).map((f) => f.date))].sort();
  const earlierText = earlier.map((x) => ruDate(x)).join(', ');
  const editable = preview && !locked;
  const decide = async (key, bed, source) => {
    const r = await post('/settlement/runs/' + id + '/decision', { key, bed: bed || '', source: source || 'MANUAL' });
    setRun(r);
  };
  const decided = (it) => run.decisions && run.decisions[it.key];
  const relaxed = run.relaxed || [];
  const soft = run.softRules || {};
  const setRules = (next) => { setRuleBusy(true); return post('/settlement/runs/' + id + '/rules', { relaxed: next }).then((r) => { setRun(r); setRuleAsk(null); setRuleText(''); toast(next.length ? 'План пересчитан без отключённых правил' : 'Снова действуют все правила'); }).catch(fail).finally(() => setRuleBusy(false)); };
  const parseRule = () => { setRuleBusy(true); post('/settlement/runs/' + id + '/rules/parse', { text: ruleText }).then(setRuleAsk).catch(fail).finally(() => setRuleBusy(false)); };
  const left = (st) => (st ? (st.noPlace || 0) + (st.needsDecision || 0) : 0);
  const outside = items.filter((i) => i.relaxed && i.relaxed.length > 0).length;
  const k = q.trim().toLowerCase();
  const rows = groups[tab].filter((i) => !k || i.key.toLowerCase().includes(k) || (i.fio || '').toLowerCase().includes(k) || (i.bed || '').toLowerCase().includes(k));
  const TABS = [['all', 'Все'], ['fixed', 'Закреплённые места'], ['fresh', 'Новые'], ['guests', 'Гости'], ['check', 'Проверить'],
    ['needs', 'Требует решения'], ['noplace', 'Не хватило места'], ['skipped', 'Пропущены']].filter(([key]) => key === 'all' || groups[key].length > 0);
  const open = groups.needs.length + groups.noplace.length;
  const recommendable = [...groups.needs, ...groups.noplace].filter((i) => i.options.some((o) => o.recommended)).length;
  const errors = plan.issues.filter((i) => i.level === 'ERROR').length;

  return (
    <>
      <div className="head">
        <div>
          <button className="back" onClick={onBack}>← Все списки</button>
          <h1>Расселение на {ruDate(run.date)}</h1>
          <div className="head__sub">Список отдела кадров и брони гостей с заездом на эту дату · режим «{run.mode === 'AI' ? 'ИИ-распределение' : 'По правилам'}»</div>
        </div>
        <div className="steps">
          <span className="step step--done"><i>1</i>Файл</span><hr />
          <span className="step step--done"><i>2</i>Проверка</span><hr />
          <span className={'step ' + (preview ? 'step--on' : 'step--done')}><i>3</i>Предпросмотр</span><hr />
          <span className={'step ' + (preview ? '' : 'step--done')}><i>4</i>Применено</span>
        </div>
      </div>

      {preview && !locked && (run.basedOn || []).length > 0 && <div className="alert">
        <b>План предварительный.</b> Перед этим списком ещё не {run.basedOn.length === 1 ? 'применён список' : 'применены списки'} на {run.basedOn.map((x) => ruDate(x)).join(', ')}.
        План их уже учитывает: система сама прошла эти списки по правилам и знает, кто к {ruDate(run.date)} выедет и какие места освободятся.
        Точным он станет, когда вы примените более ранние списки. Если применить этот список первым, более ранние система уже не примет.</div>}
      {preview && !locked && (run.basedOn || []).length === 0 && earlier.length > 0 && <div className="alert">
        <b>План предварительный.</b> Перед этим списком не {earlier.length === 1 ? 'применён список' : 'применены списки'} на {earlierText}.
        Если применить этот список первым, более ранние система уже не примет.</div>}
      {locked && <div className="alert">Список на {ruDate(run.date)} уже применён. Повторное применение запрещено, чтобы никого не заселить дважды.
        Этот файл можно только просмотреть.</div>}
      {run.aiNote && <div className="alert alert--info">{run.aiNote}</div>}
      {(editable || relaxed.length > 0) && <div className="card rulebox">
        <div className="row row--wrap"><div className="card__title">Правила этого расселения</div>
          {relaxed.length > 0 && editable && <button className="link" disabled={ruleBusy} onClick={() => setRules([])}>Вернуть все правила</button>}</div>
        <div className="cap" style={{ marginTop: 4 }}>{editable ? 'Если для этого заезда какое-то правило не важно, отключите его кнопкой или напишите словами. Система пересчитает план и покажет, что изменилось. Отключённое правило применяется только когда по обычным правилам места нет'
          : 'При этом расселении комендант отключил часть правил'}</div>
        <div className="rulechips">{Object.keys(soft).map((k) => (
          <button key={k} className={'rulechip' + (relaxed.includes(k) ? ' rulechip--off' : '')} disabled={!editable || ruleBusy}
            onClick={() => setRules(relaxed.includes(k) ? relaxed.filter((x) => x !== k) : [...relaxed, k])}>
            <b>{relaxed.includes(k) ? 'Не учитывается' : 'Действует'}</b>{soft[k]}</button>))}
          <span className="rulechip rulechip--hard"><b>Не отключаются</b>мужчины и женщины раздельно, закреплённые места, ремонт</span></div>
        {editable && <div className="thr__in" style={{ marginTop: 12 }}>
          <input className="inp" style={{ background: 'var(--corp-white)' }} placeholder="Например: смена не важна · можно в любой корпус · верни все правила" value={ruleText} maxLength={300}
            onChange={(e) => { setRuleText(e.target.value); setRuleAsk(null); }} onKeyDown={(e) => e.key === 'Enter' && ruleText.trim() && parseRule()} />
          <button className="btn btn--outline btn--small" disabled={!ruleText.trim() || ruleBusy} onClick={parseRule}>Понять</button></div>}
        {ruleAsk && <div className={'ruleask' + (ruleAsk.ok ? '' : ' ruleask--no')}>
          <div>{ruleAsk.say}{ruleAsk.ok && !ruleAsk.changed ? '. Это уже так и есть' : ''}</div>
          {ruleAsk.ok && ruleAsk.changed && <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
            <button className="btn btn--primary btn--small" disabled={ruleBusy} onClick={() => setRules(ruleAsk.relaxed)}>Да, пересчитать</button>
            <button className="btn btn--outline btn--small" onClick={() => setRuleAsk(null)}>Отмена</button></div>}
          {ruleAsk.by === 'ai' && <div className="cap" style={{ marginTop: 6 }}>Фразу разобрала онлайн-модель; план считают правила</div>}
        </div>}
        {relaxed.length > 0 && run.strictStats && <div className="rulecmp">
          <span>По всем правилам без места: <b className="num">{left(run.strictStats)}</b></span>
          <span>→ с вашими условиями: <b className="num">{left(s)}</b></span>
          <span>Размещено вне обычных правил: <b className="num">{outside}</b>{outside > 0 ? ' — вкладка «Проверить»' : ''}</span></div>}
      </div>}

      <div className="stats stats--6">
        <Stat label="Заезд" value={s.arrivals} unit={s.guests ? '+ ' + s.guests + ' гостей' : 'чел.'} tone="ink" />
        <Stat label="Выезд" value={s.departures} unit={s.guestDepartures ? '+ ' + s.guestDepartures + ' гостей' : 'чел.'} tone="ink" />
        <Stat label="На закреплённые места" value={s.fixed} />
        <Stat label="Новые сотрудники размещены" value={s.newPlaced} unit={'из ' + s.newTotal} />
        <Stat label="Требует решения" value={s.needsDecision} tone="ink" cls={s.needsDecision ? 'stat--yellow' : ''} />
        <Stat label="Не хватило места" value={s.noPlace} tone={s.noPlace ? 'alarm' : 'ink'} />
      </div>

      <div className={'cols' + (open ? '' : ' cols--one')}>
        <div className="card card--flush">
          <div className="filebar">
            <Icon d={I.file} size={20} />
            <span><b style={{ fontWeight: 500 }}>{run.fileName}</b>
              {run.arrivalsHeaderRow && <span className="muted"> · лист «{run.arrivalsSheet}», шапка в строке {run.arrivalsHeaderRow}</span>}</span>
            {plan.issues.length > 0
              ? <button className={'badge sp badge--' + (errors ? 'avariya' : 'pending')} onClick={() => setShowIssues(!showIssues)}>Замечаний к файлу: {plan.issues.length}</button>
              : <span className="badge badge--norma sp">Файл без замечаний</span>}
          </div>
          {showIssues && <div className="issues">{plan.issues.map((i, n) => (
            <div key={n} className={'issue' + (i.level === 'ERROR' ? ' issue--err' : '')}>
              <span className="num">{i.sheet ? '«' + i.sheet + '»' : ''}{i.rowNo ? ', строка ' + i.rowNo : ''}</span>{i.text}</div>
          ))}</div>}
          <div className="tblhead">
            <div className="tabs tabs--line">
              {TABS.map(([key, name]) => (
                <button key={key} className={'tab' + (tab === key ? ' tab--on' : '')} onClick={() => setTab(key)}>{name} <span className="num">{groups[key].length}</span></button>
              ))}
              <input className="inp inp--search" placeholder="Поиск: ФИО, таб. №, место" value={q} onChange={(e) => setQ(e.target.value)} />
            </div>
          </div>
          <div className="tblwrap">
            <table className="tbl tbl--plan">
              <thead><tr><th style={{ width: 62 }}>Таб. №</th><th style={{ width: '24%' }}>Сотрудник</th><th style={{ width: 88 }}>Смена</th>
                <th style={{ width: 100 }}>Место</th><th>Почему это место</th><th style={{ width: 118 }}>Статус</th></tr></thead>
              <tbody>
                {rows.length === 0 && <tr><td colSpan="6"><Empty>Никого нет</Empty></td></tr>}
                {rows.map((it) => {
                  const [tone, label] = statusBadge(it);
                  return (
                    <tr key={it.key} className={it.status === 'PLACED' && it.warnings.length ? 'warn' : ''}>
                      <td className="num">{it.kind === 'GUEST' ? 'гость' : it.key}</td>
                      <td>{it.fio}<small>{it.department}{it.sex === 'F' ? ' · жен.' : ''}</small></td>
                      <td>{it.kind === 'GUEST' ? <span className="tag tag--ghost">Гость</span> : <ShiftTag shift={it.shift} />}</td>
                      <td className={it.bed && it.status !== 'SKIPPED' ? 'place' : 'muted'}>{it.status === 'PLACED' ? it.bed : 'нет'}</td>
                      <td className="why">{it.reason}
                        {it.warnings.map((w, n) => <div key={n} className="why__warn">{w}</div>)}
                        {it.source === 'AI' && <span className="tag tag--ai">Предложено ИИ</span>}
                        {it.source === 'MANUAL' && <span className="tag tag--ghost">Решение коменданта</span>}
                      </td>
                      <td><span className={'badge badge--' + tone}>{label}</span>
                        {editable && it.status !== 'SKIPPED' && (decided(it)
                          ? <button className="mini" onClick={() => decide(it.key, '').catch(fail)}>Отменить решение</button>
                          : it.source !== 'FIXED' && <button className="mini" onClick={() => setPick(it)}>Изменить</button>)}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>

        {open > 0 && (
          <div className="card cases">
            {groups.needs.length > 0 && <div className="grp"><span>Требует решения</span><span className="badge badge--pending badge--plain num">{groups.needs.length}</span></div>}
            {groups.needs.map((it) => <Case key={it.key} it={it} editable={editable} onDecide={decide} onPick={setPick} />)}
            {groups.noplace.length > 0 && <div className="grp"><span>Не хватило места</span><span className="badge badge--avariya badge--plain num">{groups.noplace.length}</span></div>}
            {groups.noplace.map((it) => <Case key={it.key} it={it} alarm editable={editable} onDecide={decide} onPick={setPick} />)}
            {editable && recommendable > 0 && (
              <button className="btn btn--outline btn--small btn--block" style={{ marginTop: 16 }}
                onClick={() => post('/settlement/runs/' + id + '/accept-all').then((r) => { setRun(r); toast('Рекомендации приняты'); }).catch(fail)}>
                Принять все рекомендации ({recommendable})</button>
            )}
          </div>
        )}
      </div>

      <div className="card">
        <div className="card__head"><div className="card__title">Свободные места после расселения</div></div>
        <div className="bfree">{plan.buildings.map((b) => (
          <div key={b.building} className="bfree__i">
            <div className="row"><b className="num">{b.building}</b><span className="cap">{b.camp}</span></div>
            <div className="bar"><span style={{ width: (b.beds ? 100 * b.occupied / b.beds : 0) + '%' }} /><span className="rep" style={{ width: (b.beds ? 100 * b.repair / b.beds : 0) + '%' }} /></div>
            <div className="cap">свободно <b className="num">{b.free}</b> из {b.beds}{b.repair ? ' · на ремонте ' + b.repair : ''}</div>
          </div>
        ))}</div>
      </div>

      {preview ? (
        <div className="apply">
          <p><b>Предпросмотр: данные ещё не изменены.</b><br />
            Будут заселены {s.placed} из {s.arrivals + s.guests}.{open > 0 && ' Нерешённых случаев: ' + open + '. Они останутся в списке «Ждут решения».'}
            {' '}Повторно применить список на {ruDate(run.date)} будет нельзя.</p>
          <div className="head__actions">
            <button className="btn btn--outline" onClick={() => setConfirm('delete')}>Отменить</button>
            <button className="btn btn--primary" disabled={locked} onClick={() => setConfirm('apply')}>Применить расселение</button>
          </div>
        </div>
      ) : (
        <div className="apply"><p><b>Расселение применено {ruTime(run.appliedAt)}.</b><br />Заселено {s.placed}, выехало {s.departures + s.guestDepartures}. Изменения записаны в журнал правок, жильцам отправлены сообщения.</p>
          <div className="head__actions"><a className="btn btn--primary" href={dl('/export/run/' + id + '.xlsx')}>Выгрузить итог в Excel</a></div></div>
      )}

      {pick && <BedPicker personId={pick.key} fio={pick.fio + ' · ' + (pick.department || '') + (pick.shift ? ' · ' + shiftName(pick.shift).toLowerCase() + ' смена' : '')}
        options={pick.options} hints={pick.hints} onClose={() => setPick(null)} onPick={(bed) => decide(pick.key, bed)} />}
      {confirm === 'apply' && <Confirm title={'Применить расселение на ' + ruDate(run.date) + '?'} yes={earlier.length ? 'Применить не по порядку' : 'Применить'} danger={earlier.length > 0} onClose={() => setConfirm(null)}
        text={<>{earlier.length > 0 && <><b>Вы применяете список не по порядку.</b> Список на {earlierText} ещё не применён, и после этого шага применить его будет нельзя:
          люди из него останутся числиться по старым данным, их придётся заселять и выселять вручную. Надёжнее сначала применить более ранний список.<br /><br /></>}Будут выселены {s.departures + s.guestDepartures} и заселены {s.placed} человек. {open > 0 && <>Без места останутся {open}: их можно заселить позже вручную. </>}Отменить применение будет нельзя.</>}
        onYes={async () => { const r = await post('/settlement/runs/' + id + '/apply'); setRun(r); toast('Расселение применено'); onChanged(); }} />}
      {confirm === 'delete' && <Confirm title="Удалить предпросмотр?" yes="Удалить" danger onClose={() => setConfirm(null)}
        text="Загруженный список и принятые по нему решения будут удалены. Данные о проживании не изменятся."
        onYes={async () => { await del('/settlement/runs/' + id); onBack(); }} />}
    </>
  );
}

function Case({ it, alarm, editable, onDecide, onPick }) {
  const rec = it.options.find((o) => o.recommended);
  return (
    <div className={'case' + (alarm ? ' case--alarm' : '')}>
      <div className="case__top"><span className="case__name">{it.fio}</span>
        <span className="case__meta num">{it.kind === 'GUEST' ? 'гость' : it.key} · {it.department}{it.shift ? ' · ' + shiftName(it.shift).toLowerCase() : ''}</span></div>
      <div className="case__reason">{it.reason}</div>
      {it.hints.map((h, n) => <div key={n} className="case__hint">{h}</div>)}
      {editable && (
        <div className="case__actions">
          {rec && <button className="btn btn--inverted btn--small" onClick={() => onDecide(it.key, rec.bed).catch(fail)}>Поселить в {rec.bed}</button>}
          <button className={'btn btn--small ' + (rec ? 'btn--outline' : 'btn--inverted')} onClick={() => onPick(it)}>{rec ? 'Другое место' : 'Выбрать место'}</button>
        </div>
      )}
      {editable && rec && rec.note && <div className="cap">{rec.note}{rec.violations.length ? '. Отступление: ' + rec.violations.join('; ') : ''}</div>}
    </div>
  );
}

/**
 * Папка со списками отдела кадров. Приложение само замечает, что файл Excel изменили, и показывает, что именно поменялось.
 * Людей это не переселяет: комендант смотрит изменения и сам запускает расселение.
 */
function Folder({ onOpen }) {
  const [d, reload] = useLoad(() => get('/settlement/folder'), []);
  const [all, setAll] = useState(false);
  const [busy, setBusy] = useState(null);
  const [link, setLink] = useState(false);
  const [goo, setGoo] = useState(false);
  const [gurl, setGurl] = useState('');
  const [gbusy, setGbusy] = useState(false);
  const [cid, setCid] = useState(localStorage.getItem('altyn.gcid') || '');
  const [cidDraft, setCidDraft] = useState('');
  const [cidEdit, setCidEdit] = useState(false);
  const [gfile, setGfile] = useState('');
  const [mk, setMk] = useState(false);
  const [gAuto, setGAuto] = useState(localStorage.getItem('altyn.gauto') === '1');
  const [mkN, setMkN] = useState(0);
  const autoRun = useRef(null);
  const autoStop = useRef(false);
  useEffect(() => { const id = setInterval(reload, 8000); return () => clearInterval(id); }, []);
  useEffect(() => { if (autoRun.current) autoRun.current(); }, [d]);
  if (!d) return null;
  const take = (f) => { setBusy(f.name); post('/settlement/folder/take', { name: f.name }).then((r) => onOpen(r.id)).catch(fail).finally(() => setBusy(null)); };
  const seen = (f) => post('/settlement/folder/seen', { name: f.name }).then(() => { toast('Изменения отмечены как просмотренные. Прогноз уже посчитан по новому файлу'); reload(); }).catch(fail);
  const sheets = d.sheets || [];
  const addSheet = () => { setGbusy(true); post('/settlement/google', { url: gurl }).then(() => { toast('Таблица подключена. Правки в Google появятся здесь сами'); setGurl(''); reload(); }).catch(fail).finally(() => setGbusy(false)); };
  const setAuto = (on) => post('/settlement/autosync', { on }).then(() => { toast(on ? 'Правки из таблиц снова вносятся в базу сами' : 'Автоматическое внесение выключено: правки только показываются'); reload(); }).catch(fail);
  const dropSheet = (s) => post('/settlement/google/remove', { id: s.id }).then(() => { toast('Таблица отключена'); reload(); }).catch(fail);
  const clientId = cid || d.googleClientId || '';
  const cands = d.files.filter((f) => !f.google && f.status !== 'ERROR' && f.status !== 'APPLIED' && f.status !== 'REPLACED' && !f.past);
  const saveCid = () => { const v = cidDraft.trim(); localStorage.setItem('altyn.gcid', v); setCid(v); setCidEdit(false); toast(v ? 'Идентификатор сохранён в этом браузере' : 'Идентификатор убран'); };
  const make = async () => {
    const name = gfile || (cands[0] && cands[0].name);
    if (!name) return;
    setMk(true);
    try {
      const url = await createSheet(clientId, name);
      await post('/settlement/google', { url });
      toast('Таблица создана на вашем Google Диске и подключена');
      if (localStorage.getItem('altyn.gauto') === null) switchAuto(true);
      reload();
      window.open(url, '_blank', 'noopener');
    } catch (e) { fail(e); } finally { setMk(false); }
  };
  // Списки на ближайшие две недели, для которых Google Таблицы ещё нет.
  const soon = (f) => f.date && d.today && (new Date(f.date) - new Date(d.today)) / 86400000 <= 14;
  const hasSheet = (f) => sheets.some((s) => s.name.startsWith('Google · ' + f.name.replace(/\.xlsx?$/i, '')));
  const missing = cands.filter((f) => soon(f) && !hasSheet(f));
  const switchAuto = (on) => { localStorage.setItem('altyn.gauto', on ? '1' : '0'); setGAuto(on); autoStop.current = false; };
  const makeAll = async (list, quiet) => {
    if (!list.length || mk) return;
    setMk(true); setMkN(0);
    let n = 0;
    try {
      for (const f of list) {
        const url = await createSheet(clientId, f.name);
        await post('/settlement/google', { url });
        n += 1; setMkN(n);
      }
      autoStop.current = false;
      toast('Создано и подключено Google Таблиц: ' + n);
    } catch (e) { autoStop.current = true; if (!quiet || n === 0) fail(e); } finally { setMk(false); reload(); }
  };
  // После первого разрешения Google новые списки получают таблицу сами, без нажатий, пока разрешение действует.
  autoRun.current = () => { if (gAuto && clientId && !mk && !autoStop.current && missing.length && googleReady()) makeAll(missing.slice(0, 4), true); };
  const changed = d.files.filter((f) => f.status === 'CHANGED' || f.status === 'ERROR');
  const recent = d.files.filter((f) => f.synced).sort((a, b) => (a.synced.at < b.synced.at ? 1 : -1)).slice(0, 3);
  const next = d.files.find((f) => f.status === 'WAIT' && !f.past);
  const NAME = { WAIT: 'ждёт своей даты', DRAFT: 'загружен, не применён', APPLIED: 'расселение применено', CHANGED: 'изменён', ERROR: 'не читается', REPLACED: 'ведётся в Google Таблице' };
  const url = location.origin + '/api/open/living.csv?key=' + d.key;
  const copy = (t) => { try { navigator.clipboard.writeText(t).then(() => toast('Ссылка скопирована')); } catch (e) { toast('Выделите ссылку и скопируйте вручную'); } };
  return (
    <div className={'card folder' + (changed.length ? ' folder--hot' : '')}>
      <div className="row row--wrap">
        <div><div className="card__title">Папка со списками отдела кадров</div>
          <div className="cap" style={{ marginTop: 4 }}>{d.missing ? 'Папка ' + d.path + ' не найдена' : 'Кадры правят Excel в папке ' + d.path + ' — приложение видит изменения само. Файлов: ' + d.files.length + ' · проверено в ' + ruTime(d.checkedAt).slice(6)}</div></div>
        <span className={'badge badge--' + (changed.length ? 'alarm' : 'norma')}>{changed.length ? 'Изменено файлов: ' + changed.length : 'Изменений нет'}</span>
      </div>
      <div className="row row--wrap" style={{ marginTop: 10 }}>
        <span className="cap">{d.auto
          ? 'Правки в таблицах вносятся в базу сами: новые люди заселяются по правилам, данные обновляются. Выселяет только комендант'
          : 'Автоматическое внесение выключено: правки в таблицах только показываются, в базу их вносит комендант'}</span>
        <button className="btn btn--outline btn--small" onClick={() => setAuto(!d.auto)}>{d.auto ? 'Выключить' : 'Включить'}</button>
      </div>
      {recent.map((f) => (
        <div key={'s' + f.name} className="folder__i">
          <div className="row row--wrap"><b style={{ fontWeight: 500 }}>{f.name}</b>
            <span className="cap">правки внесены в базу в {ruTime(f.synced.at).slice(6)}</span></div>
          <ul className="folder__d">
            {f.synced.done.slice(0, 6).map((l, i) => <li key={i}>{l}</li>)}
            {f.synced.done.length > 6 && <li className="muted">и ещё {f.synced.done.length - 6}</li>}
            {f.synced.asked.slice(0, 6).map((l, i) => <li key={'a' + i} style={{ color: 'var(--corp-avariya)' }}>{l}</li>)}
          </ul>
          {f.synced.asked.length > 0 && <div><a className="link" href="#/todo">Открыть «Дела»: нужно решение коменданта</a></div>}
        </div>))}
      {changed.map((f) => (
        <div key={f.name} className="folder__i">
          <div className="row row--wrap"><b style={{ fontWeight: 500 }}>{f.name}</b>
            {f.google && <a className="link" href={f.url} target="_blank" rel="noreferrer">Открыть в Google</a>}
            <span className="cap">{f.status === 'ERROR' ? '' : 'список на ' + ruDate(f.date) + (f.changedAt ? ' · изменён в ' + ruTime(f.changedAt).slice(6) : '')}</span></div>
          {f.status === 'ERROR' ? <div className="cap" style={{ color: 'var(--corp-avariya)' }}>{f.error}</div> : <>
            <div className="cap">Добавлено: <b className="num">{f.diff.added}</b> · убрано: <b className="num">{f.diff.removed}</b> · изменено: <b className="num">{f.diff.changed}</b></div>
            <ul className="folder__d">{f.diff.lines.map((l, i) => <li key={i}>{l}</li>)}{f.diff.total > f.diff.lines.length && <li className="muted">и ещё {f.diff.total - f.diff.lines.length}</li>}</ul>
            {f.blocked && <div className="cap" style={{ color: 'var(--corp-avariya)' }}>{f.blocked}</div>}
            {f.auto && !f.blocked && <div className="cap">Вношу эти правки в базу…</div>}
            {f.applied && !f.auto && <div className="cap" style={{ color: 'var(--corp-avariya)' }}>По прежней версии этого списка расселение уже применено, повторно применить его нельзя. Внесите изменения вручную: добавленных заселите через «Жильцы», убранных выселите</div>}
            {f.runId && !f.applied && !f.auto && <div className="cap">Черновик расселения по прежней версии будет заменён; решения, принятые в нём вручную, придётся повторить</div>}
            <div className="ticket__act">
              {!f.applied && <button className="btn btn--primary btn--small" disabled={busy === f.name} onClick={() => take(f)}>{busy === f.name ? 'Читаю файл…' : 'Открыть расселение по новой версии'}</button>}
              {!f.runId && <button className="btn btn--outline btn--small" onClick={() => seen(f)}>Просмотрено, пока не расселять</button>}
            </div></>}
        </div>))}
      {!changed.length && next && <div className="row row--wrap" style={{ marginTop: 12 }}>
        <span>Ближайший список: <b style={{ fontWeight: 500 }}>{next.name}</b> <span className="muted">· заезд {next.arrivals}, выезд {next.departures}</span></span>
        <button className="btn btn--outline btn--small" disabled={busy === next.name} onClick={() => take(next)}>Расселить по этому списку</button></div>}
      <div className="row" style={{ marginTop: 12, justifyContent: 'flex-start', gap: 16 }}>
        <button className="link" onClick={() => setAll(!all)}>{all ? 'Скрыть файлы' : 'Все файлы в папке'}</button>
        <button className="link" onClick={() => setGoo(!goo)}>{goo ? 'Скрыть Google Таблицы' : 'Google Таблицы: править список онлайн' + (sheets.length ? ' (' + sheets.length + ')' : '')}</button>
        <button className="link" onClick={() => setLink(!link)}>{link ? 'Скрыть ссылку для Excel' : 'Обратная связь: Excel сам забирает проживание'}</button>
      </div>
      {goo && <div className="folder__i">
        <div className="cap">Список можно вести в Google Таблицах: правите таблицу — приложение через несколько секунд само вносит правку в базу и записывает её в журнал. Таблица остаётся у Google: приложение её только читает. Выселяет только комендант</div>
        {sheets.map((s) => (<div key={s.id} className="row row--wrap" style={{ marginTop: 10 }}>
          <span><b style={{ fontWeight: 500 }}>{s.name}</b>
            <span className="cap" style={{ display: 'block', color: s.error ? 'var(--corp-avariya)' : undefined }}>{s.error
              ? s.error + (s.fetchedAt ? ' · последняя версия получена в ' + ruTime(s.fetchedAt).slice(6) : '')
              : (s.date ? 'список на ' + ruDate(s.date) + ' · заезд ' + s.arrivals + ', выезд ' + s.departures + ' · ' : '') + 'получена в ' + (s.fetchedAt ? ruTime(s.fetchedAt).slice(6) : '—')}</span></span>
          <span style={{ display: 'flex', gap: 8 }}>
            <a className="btn btn--primary btn--small" href={s.url} target="_blank" rel="noreferrer">Открыть в Google</a>
            <button className="btn btn--outline btn--small" onClick={() => dropSheet(s)}>Отключить</button></span>
        </div>))}
        <div className="grp"><span>Создать таблицу автоматически</span>{clientId && !cidEdit && <button className="link" onClick={() => { setCidDraft(clientId); setCidEdit(true); }}>Идентификатор приложения Google</button>}</div>
        {clientId && !cidEdit ? (cands.length === 0 ? <div className="cap">В папке нет списков на сегодня и будущие даты, по которым ещё не расселяли</div> : <>
          <div className="row"><select className="inp" value={gfile || cands[0].name} onChange={(e) => setGfile(e.target.value)}>
            {cands.map((f) => <option key={f.name} value={f.name}>{f.name} · заезд {f.arrivals}, выезд {f.departures}</option>)}</select>
            <button className="btn btn--primary btn--small" disabled={mk} onClick={make}>{mk ? 'Создаю таблицу…' : 'Создать Google Таблицу'}</button></div>
          <div className="cap" style={{ marginTop: 6 }}>Приложение само загрузит этот список на ваш Google Диск, откроет доступ по ссылке на чтение, подключит таблицу и откроет её. В первый раз Google спросит разрешение</div>
          <label className="row" style={{ justifyContent: 'flex-start', gap: 8, marginTop: 10, cursor: 'pointer' }}>
            <input type="checkbox" checked={gAuto} onChange={(e) => switchAuto(e.target.checked)} />
            <span>Дальше создавать таблицы самому: для списков на ближайшие две недели</span></label>
          {gAuto && <div className="cap" style={{ marginTop: 4 }}>{mk && mkN >= 0 && missing.length > 0 ? 'Создаю таблицы… готово: ' + mkN
            : missing.length === 0 ? 'Для всех ближайших списков таблицы уже есть. Появится новый список в папке — таблица создастся сама, пока открыта эта страница'
              : googleReady() ? 'Без таблицы списков: ' + missing.length + '. Создаю…'
                : 'Без таблицы списков: ' + missing.length + '. Разрешение Google действует около часа и не переживает обновление страницы'}</div>}
          {gAuto && missing.length > 0 && !googleReady() && !mk && <div style={{ marginTop: 8 }}>
            <button className="btn btn--outline btn--small" onClick={() => makeAll(missing)}>Разрешить Google и создать таблицы: {missing.length}</button></div>}</>)
          : <>
            <div className="cap">Чтобы приложение создавало таблицу на вашем Google Диске одной кнопкой, один раз вставьте идентификатор приложения Google (Client ID). Это не пароль и не секрет</div>
            <div className="row" style={{ marginTop: 8 }}><input className="inp" placeholder="1234567890-abc….apps.googleusercontent.com" value={cidDraft} onChange={(e) => setCidDraft(e.target.value)} />
              <button className="btn btn--outline btn--small" onClick={saveCid}>Сохранить</button>
              {cidEdit && <button className="btn btn--outline btn--small" onClick={() => setCidEdit(false)}>Отмена</button>}</div>
            <ol className="cap" style={{ margin: '10px 0 0', paddingLeft: 18 }}>
              <li>Откройте console.cloud.google.com и создайте проект</li>
              <li>«APIs &amp; Services» → «Library» → включите Google Drive API</li>
              <li>«OAuth consent screen»: тип External, название и ваша почта; в «Test users» добавьте свой аккаунт</li>
              <li>«Credentials» → «Create credentials» → «OAuth client ID» → «Web application». В «Authorized JavaScript origins» укажите <span className="num">{location.origin}</span></li>
              <li>Скопируйте Client ID и вставьте сюда</li>
            </ol>
            <div className="cap" style={{ marginTop: 6 }}>Google принимает только адрес вида http://localhost и сайты с https: создавать таблицу нужно на компьютере, где приложение открыто как localhost</div></>}
        <div className="grp"><span>Или подключить готовую таблицу по ссылке</span></div>
        <div className="row"><input className="inp" placeholder="Ссылка на Google Таблицу: https://docs.google.com/spreadsheets/d/…" value={gurl} onChange={(e) => setGurl(e.target.value)} />
          <button className="btn btn--outline btn--small" disabled={gbusy || !gurl.trim()} onClick={addSheet}>{gbusy ? 'Проверяю…' : 'Подключить'}</button></div>
        <ol className="cap" style={{ margin: '10px 0 0', paddingLeft: 18 }}>
          <li>Загрузите файл списка на Google Диск и откройте его в Google Таблицах. Затем «Файл» → «Сохранить как таблицу Google». Листы «Заезд» и «Выезд» должны остаться</li>
          <li>В таблице: «Настройки доступа» → «Все, у кого есть ссылка» → «Читатель». Скопируйте ссылку и вставьте сюда</li>
          <li>Нужен интернет на компьютере с приложением. Без интернета работает папка со списками, как раньше</li>
        </ol>
        <div className="cap" style={{ marginTop: 6, color: 'var(--corp-avariya)' }}>Таблицу по ссылке может открыть любой, у кого есть ссылка. Для настоящих данных сотрудников согласуйте это со службой безопасности</div>
      </div>}
      {link && <div className="folder__i">
        <div className="cap">В Excel: «Данные» → «Из Интернета» → вставьте ссылку. Потом «Обновить всё» — и в таблице актуальное «кто где живёт». Работает в сети лагеря без интернета</div>
        <div className="row" style={{ marginTop: 8 }}><input className="inp" readOnly value={url} onFocus={(e) => e.target.select()} />
          <button className="btn btn--outline btn--small" onClick={() => copy(url)}>Копировать</button></div>
        <div className="cap" style={{ marginTop: 6 }}>Тот же файл в формате Excel: <span className="num">{url.replace('living.csv', 'living.xlsx')}</span>. Ссылка только для чтения</div>
      </div>}
      {all && <table className="tbl" style={{ marginTop: 8 }}><thead><tr><th>Файл</th><th>Дата</th><th>Заезд</th><th>Выезд</th><th>Изменён</th><th>Состояние</th><th /></tr></thead>
        <tbody>{d.files.map((f) => (<tr key={f.name}><td>{f.name}{f.google && <span className="cap"> · Google</span>}</td><td className="num">{f.date ? ruDate(f.date) : ''}</td><td className="num">{f.arrivals}</td><td className="num">{f.departures}</td>
          <td className="num">{f.modified ? ruTime(f.modified) : ''}</td><td>{NAME[f.status]}</td>
          <td>{f.status !== 'ERROR' && f.status !== 'APPLIED' && f.status !== 'REPLACED' && <button className="link" onClick={() => (f.runId && f.status === 'DRAFT' ? onOpen(f.runId) : take(f))}>{f.status === 'DRAFT' ? 'Открыть' : 'Расселить'}</button>}</td></tr>))}</tbody></table>}
    </div>
  );
}
