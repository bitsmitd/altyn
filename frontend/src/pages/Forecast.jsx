import React, { useState } from 'react';
import { get, enc, ruDate, shiftName } from '../api.js';
import { Empty, Loading, Stat, fail } from '../ui.jsx';

const short = (d) => { const [, m, day] = String(d).split('-'); return day + '.' + m; };

/**
 * Прогноз по будущим спискам и песочница «что если».
 * Система прогоняет все будущие списки по тем же правилам, но ничего не сохраняет:
 * комендант заранее видит, в какой день и где не хватит мест, и может проверить сценарий.
 */
export default function Forecast({ canEdit = true }) {
  const [data, setData] = useState(null);
  const [busy, setBusy] = useState(false);
  const [close, setClose] = useState('');
  const [add, setAdd] = useState('');
  const [camp, setCamp] = useState('');
  const [shift, setShift] = useState('DAY');
  const [open, setOpen] = useState(null);
  const [dec, setDec] = useState(null);
  const [basis, setBasis] = useState(false);

  const load = (c, a, cm, sh) => {
    setBusy(true);
    const q = [];
    if (c && c.trim()) q.push('close=' + enc(c.trim()));
    if (Number(a) > 0) { q.push('add=' + Number(a)); if (cm) q.push('camp=' + enc(cm)); q.push('shift=' + sh); }
    get('/forecast/lists' + (q.length ? '?' + q.join('&') : ''))
      .then((d) => { setData(d); setOpen(null); if (!cm && d.camps.length) setCamp(d.camps[0]); })
      .catch(fail).finally(() => setBusy(false));
  };
  React.useEffect(() => { load('', 0, '', 'DAY'); get('/forecast/decisions').then(setDec).catch(() => setDec({ decisions: [], basis: [], why: [] })); }, []);
  if (!data) return <><div className="head"><div><h1>Прогноз</h1><div className="head__sub">Считаю прогноз по всем будущим спискам. Это занимает несколько секунд…</div></div></div><Loading /></>;

  const run = (e) => { e.preventDefault(); load(close, add, camp, shift); };
  const reset = () => { setClose(''); setAdd(''); load('', 0, camp, shift); };
  const sc = data.plan, rep = sc && sc.repair;
  const diff = data.unplaced - data.baseUnplaced;
  // Что комендант может сделать уже сейчас: считаем по первому дню нехватки.
  const firstStep = data.firstShortage && data.steps.find((s) => s.date === data.firstShortage);
  const short1 = firstStep ? firstStep.unplaced.filter((u) => u.status === 'NO_PLACE') : [];
  const days = data.firstShortage ? Math.round((new Date(data.firstShortage) - new Date(data.today)) / 86400000) : 0;
  const campOf = short1[0] && short1[0].camp;
  const sameCamp = firstStep ? firstStep.buildings.filter((b) => b.camp === campOf) : [];
  const repairBeds = sameCamp.reduce((n, b) => n + (b.repair || 0), 0);
  const freeElse = sameCamp.filter((b) => b.free > 0);
  const withOption = short1.filter((u) => u.option).length;

  return (
    <>
      <div className="head"><div><h1>Прогноз</h1>
        <div className="head__sub">Система заранее прогоняет все будущие списки по тем же правилам и показывает, в какой день и где не хватит мест. Это черновик: в базу ничего не записывается</div></div></div>

      <div className={'card todo' + (data.firstShortage ? ' todo--warn' : '')}>
        <div className="card__title">{data.scenario ? 'Сценарий «что если»: это не настоящие данные' : canEdit ? 'Что делать по этому прогнозу' : 'Что видно по прогнозу'}</div>
        {data.scenario && <div className="alert">Цифры ниже посчитаны для вашего сценария. В лагере ничего не изменилось. <button type="button" className="plain plain--line" onClick={reset}>Вернуть настоящий прогноз</button></div>}
        {!data.firstShortage ? <div className="todo__ok">До {ruDate(data.to)} мест хватает всем: {data.arrivals} заездов по {data.lists} спискам расселяются по правилам. Делать ничего не нужно. Перед ремонтом проверьте его в блоке «Что если…» ниже.</div> : <>
          <div className="todo__lead">Первая нехватка — <b>{ruDate(data.firstShortage)}</b>, через <b className="num">{days}</b> дн.: {short1.length} чел. {short1.length === 1 ? 'не получит' : 'не получат'} места{campOf ? ' (' + campOf + ')' : ''}. {short1[0] ? short1[0].why + '.' : ''}</div>
          {!data.scenario && dec && dec.why.length > 0 && <div className="fcwhy"><b>Почему так получается.</b> {dec.why.join('. ')}.</div>}
          {!data.scenario && dec && dec.decisions.length > 0 && <>
            <div className="card__title" style={{ marginTop: 8 }}>Варианты решения</div>
            <div className="cap">Каждый вариант система уже прогнала по всем будущим спискам теми же правилами: справа итог, а не предположение</div>
            <div className="decs">{dec.decisions.map((x) => (
              <div key={x.key} className={'dec' + (x.recommended ? ' dec--rec' : '')}>
                <div className="dec__main">
                  <div className="dec__title">{x.title}{x.recommended && <span className="tag tag--ai" style={{ marginLeft: 8, background: 'var(--corp-norma)' }}>советует система</span>}</div>
                  <div className="dec__row"><span>Почему</span>{x.why}</div>
                  {canEdit && <div className="dec__row"><span>Как сделать</span>{x.how}</div>}
                  <div className="dec__row"><span>Цена</span><div>{x.cost.map((c, i) => <div key={i}>{c}</div>)}</div></div>
                </div>
                <div className="dec__res">
                  <div className={'dec__num' + (x.unplaced ? ' dec__num--bad' : '')}>{x.unplaced}</div>
                  <div className="cap">{x.unplaced ? 'останется без места' : 'без места никого'}</div>
                  {x.saved > 0 && <div className="cap">мест находится: <b>{x.saved}</b></div>}
                  {x.unplaced > 0 && x.firstShortage && x.firstShortage !== data.firstShortage && <div className="cap">первая нехватка сдвигается на {ruDate(x.firstShortage)}</div>}
                </div>
              </div>))}</div>
          </>}
          {canEdit && !data.scenario && (!dec || dec.decisions.length === 0) && <ol className="todo__list">
            {repairBeds > 0 && <li><b>Вернуть комнаты из ремонта.</b> В этом лагере на ремонте мест: <span className="num">{repairBeds}</span>. Если закончить ремонт до {ruDate(data.firstShortage)}, нехватка уменьшится. Откройте «Карту комнат» → «На ремонте».</li>}
            {freeElse.length > 0 && <li><b>Заселить в другой корпус лагеря.</b> В этот день свободно: {freeElse.map((b) => b.building + ' — ' + b.free).join(', ')}. Часть этих мест может быть в комнатах другой смены или в гостевом корпусе. Это отступление от правил: система покажет какое, решение за вами.</li>}
            {withOption > 0 && <li><b>Использовать резерв.</b> Для {withOption} чел. система уже нашла запасной вариант (например: {short1.find((u) => u.option).option}). Проверьте, не заняты ли эти места под гостей.</li>}
            <li><b>Проверить сценарий заранее.</b> В блоке «Что если…» ниже закройте комнату или добавьте новичков: увидите, станет ли лучше или хуже. Настоящие данные не изменятся.</li>
            <li><b>Сообщить в отдел кадров сейчас, а не в день заезда.</b> Список тех, кому не хватит места, раскрывается по нажатию на дату в таблице ниже.</li>
          </ol>}
          <div className="cap">Всего за период без места останутся: <b className="num">{data.unplaced}</b> чел. Прогноз пересчитывается сам после каждого применённого списка и каждой правки в таблице.
            {canEdit && ' Проверить свой сценарий можно в блоке «Что если…» ниже.'}</div>
        </>}
        {dec && dec.basis.length > 0 && <div className="fcbasis">
          <button type="button" className="plain plain--line" onClick={() => setBasis(!basis)}>{basis ? 'Скрыть' : 'На чём основан расчёт и где он может ошибаться'}</button>
          {basis && <ul className="asst__why">{dec.basis.map((b, i) => <li key={i}>{b}</li>)}
            <li>Где прогноз может ошибаться: кадры поменяют списки; человек не приедет или задержится с выездом; гость приедет между списками. После любой такой правки прогноз пересчитывается сам</li></ul>}
        </div>}
      </div>

      <form className="card whatif" onSubmit={run}>
        <div className="card__head"><div><div className="card__title">Что если…</div>
          <div className="cap">Проверьте сценарий до того, как он случится. Настоящие данные не изменятся</div></div></div>
        <div className="whatif__row">
          <label className="whatif__f whatif__f--wide"><span className="cap">Закрыть на ремонт: комнату, этаж или корпус</span>
            <input className="inp" value={close} onChange={(e) => setClose(e.target.value)} placeholder="Например: П2-214, П2 3 этаж, Л1" /></label>
          <label className="whatif__f whatif__f--num"><span className="cap">Добавить новичков</span>
            <input className="inp num" type="number" min="0" max="300" value={add} onChange={(e) => setAdd(e.target.value)} placeholder="0" /></label>
          <label className="whatif__f"><span className="cap">Лагерь</span>
            <select className="inp" value={camp} onChange={(e) => setCamp(e.target.value)}>{data.camps.map((c) => <option key={c}>{c}</option>)}</select></label>
          <label className="whatif__f"><span className="cap">Смена</span>
            <select className="inp" value={shift} onChange={(e) => setShift(e.target.value)}><option value="DAY">Дневная</option><option value="NIGHT">Ночная</option></select></label>
          <button className="btn btn--primary" disabled={busy}>{busy ? 'Считаю…' : 'Посчитать'}</button>
          {data.scenario && <button type="button" className="btn btn--outline" onClick={reset} disabled={busy}>Сбросить</button>}
        </div>

        {sc && <div className="whatif__res">
          {sc.unknown.length > 0 && <div className="alert">Не понял: «{sc.unknown.join('», «')}». Пишите так: П2-214 (комната), П2 3 этаж, П2 (корпус)</div>}
          {rep && <>
            <div className="whatif__title">Закрываем на ремонт: {sc.closed.join('; ')}</div>
            <div className="stats stats--5">
              <Stat label="Комнат закрыто" value={rep.rooms} unit={'мест ' + rep.beds} tone="ink" />
              <Stat label="Затронуто человек" value={rep.affected} tone="ink" />
              <Stat label="Переселены по правилам" value={rep.moved} tone="ink" cls="stat--yellow" />
              <Stat label="Останутся без места" value={rep.left} tone={rep.left ? 'alarm' : 'ink'} />
              <Stat label="Куда переедут" value={Object.keys(rep.toBuilding).length ? Object.entries(rep.toBuilding).map(([b, n]) => b + ' ' + n).join(' · ') : '—'} tone="ink" cls="stat--text" />
            </div>
            <div className="cap">В счёт идут и жильцы, которые сейчас в комнате, и их сменщики на межвахте: место у пары общее.</div>
            {rep.leftPeople.length > 0 && <table className="tbl" style={{ marginTop: 12 }}><thead><tr><th>Кому не хватит места</th><th>Сейчас</th><th>Почему</th></tr></thead>
              <tbody>{rep.leftPeople.slice(0, 12).map((p) => (
                <tr key={p.id + p.bed} className="warn"><td>{p.fio}<small>{p.here ? 'живёт сейчас' : 'на межвахте, место закреплено'}</small></td><td className="place">{p.bed}</td><td className="why">{p.why}</td></tr>))}</tbody></table>}
            {rep.left > 12 && <div className="cap" style={{ marginTop: 8 }}>и ещё {rep.left - 12} чел.</div>}
          </>}
          {sc.added && (sc.added.count > 0
            ? <div className="whatif__title">Если {ruDate(sc.added.date)} приедут ещё {sc.added.count} новичков: {sc.added.camp}, {shiftName(sc.added.shift).toLowerCase()} смена <span className="cap">(считаю как «{sc.added.as}» — самые частые для этого лагеря и смены)</span></div>
            : <div className="alert">В лагере «{sc.added.camp}» нет сотрудников этой смены: не с кого взять подразделение для новичков</div>)}
          {data.lists > 0 && <div className={'whatif__sum' + (diff > 0 ? ' whatif__sum--bad' : '')}>
            По будущим спискам без места останутся: <b className="num">{data.unplaced}</b> чел.
            {diff === 0 ? ' — столько же, сколько без этого сценария' : diff > 0 ? ' — на ' + diff + ' больше, чем без этого сценария (' + data.baseUnplaced + ')' : ' — на ' + (-diff) + ' меньше, чем без этого сценария (' + data.baseUnplaced + ')'}
          </div>}
        </div>}
      </form>

      {data.lists === 0 ? <div className="card"><Empty>Будущих списков нет. Положите файлы отдела кадров в папку data или загрузите их в разделе «Расселение», не применяя, — они попадут в прогноз</Empty></div> : <>
        <div className="stats stats--5">
          <Stat cls="stat--dark" label="Списков в прогнозе" value={data.lists} />
          <Stat label="Период" value={short(data.from) + ' – ' + short(data.to)} tone="ink" cls="stat--text" />
          <Stat label="Заездов всего" value={data.arrivals} tone="ink" />
          <Stat label="Останутся без места" value={data.unplaced} tone={data.unplaced ? 'alarm' : 'ink'} cls={data.unplaced ? '' : 'stat--yellow'} />
          <Stat label="Первая нехватка" value={data.firstShortage ? short(data.firstShortage) : 'нет'} tone={data.firstShortage ? 'alarm' : 'ink'} cls="stat--text" />
        </div>

        <Heat data={data} open={open} setOpen={setOpen} />

        <div className="card card--flush">
          <div className="card__head" style={{ padding: 'var(--sp-5) var(--sp-6) 0' }}><div><div className="card__title">По датам заезда</div>
            <div className="cap">Нажмите на дату, чтобы увидеть корпуса на этот день и людей, которым не хватит места. Спорные случаи считаются нерешёнными: их решит комендант в день заезда</div></div></div>
          <table className="tbl fc"><thead><tr><th>Дата</th><th>Заезд</th><th>Выезд</th><th>Гости</th><th>Заселятся</th><th>Без места</th><th>Свободно после заезда</th></tr></thead>
            <tbody>{data.steps.map((s) => {
              const on = open === s.date, bad = s.unplacedTotal > 0;
              const delta = data.scenario ? s.unplacedTotal - s.baseUnplaced : 0;
              return (<React.Fragment key={s.date}>
                <tr className={'click' + (bad ? ' warn' : '') + (on ? ' fc__on' : '')} onClick={() => setOpen(on ? null : s.date)}>
                  <td className="num"><b>{ruDate(s.date)}</b><small>{s.file}</small></td>
                  <td className="num">{s.arrivals}{s.newTotal > 0 && <small>новичков {s.newTotal}</small>}</td>
                  <td className="num">{s.departures}</td>
                  <td className="num">{s.guests || '—'}</td>
                  <td className="num">{s.placed}</td>
                  <td className="num">{bad ? <b className="fc__bad">{s.unplacedTotal}</b> : '0'}{delta !== 0 && <small className={delta > 0 ? 'fc__bad' : ''}>{delta > 0 ? '+' + delta : delta} к обычному</small>}</td>
                  <td><span className="fc__free">{s.buildings.map((b) => <span key={b.building} className={'fc__b' + (b.free === 0 ? ' fc__b--0' : '')}>{b.building} <b className="num">{b.free}</b></span>)}</span></td>
                </tr>
                {on && <tr className="fc__open"><td colSpan="7">
                  <div className="fc__bars">{s.buildings.map((b) => (
                    <div key={b.building} className="fc__bar"><div className="row"><b>{b.building}</b><span className="cap num">{b.occupied} из {b.beds}{b.repair ? ' · ремонт ' + b.repair : ''}</span></div>
                      <div className="fc__track"><i style={{ width: Math.min(100, Math.round(100 * b.occupied / Math.max(1, b.beds))) + '%' }} className={b.free === 0 ? 'full' : ''} /></div>
                      <div className="cap">{b.camp} · свободно {b.free}</div></div>))}</div>
                  {s.unplaced.length > 0 ? <table className="tbl" style={{ marginTop: 16 }}><thead><tr><th>Кому не хватит места</th><th>Откуда</th><th>Почему</th><th>Что можно сделать</th></tr></thead>
                    <tbody>{s.unplaced.map((p) => (
                      <tr key={p.id}><td>{p.fio}<small className="num">{p.kind === 'GUEST' ? 'гость' : p.id}{p.status === 'NEEDS_DECISION' ? ' · нужно решение' : ''}</small></td>
                        <td>{p.department || '—'}<small>{p.camp}{p.shift ? ' · ' + shiftName(p.shift).toLowerCase() : ''}</small></td>
                        <td className="why">{p.why}</td><td className="why">{p.option ? 'Вариант: ' + p.option : 'Свободных мест нет ни в одном корпусе'}</td></tr>))}</tbody></table>
                    : <div className="cap" style={{ marginTop: 12 }}>Все приезжающие в этот день получают место по правилам.</div>}
                  {s.unplacedTotal > s.unplaced.length && <div className="cap" style={{ marginTop: 8 }}>и ещё {s.unplacedTotal - s.unplaced.length} чел.</div>}
                </td></tr>}
              </React.Fragment>);
            })}</tbody></table>
        </div>
      </>}
    </>
  );
}

/**
 * График прогноза: сколько свободных мест останется в каждом корпусе после каждого списка.
 * Сверху — линия по лагерям (видно, что места только убывают), ниже — сетка «корпус × дата»:
 * красная клетка — мест нет. Нажатие на дату открывает людей и корпуса на этот день.
 */
function Heat({ data, open, setOpen }) {
  const steps = data.steps;
  if (!steps.length) return null;
  const guest = data.guestBuildings || [];
  const blds = steps[0].buildings;
  const free = (s, b) => { const x = s.buildings.find((y) => y.building === b); return x ? x.free : 0; };
  const tone = (n) => n === 0 ? ' heat--0' : n <= 2 ? ' heat--low' : n <= 5 ? ' heat--mid' : '';
  // Линии: свободные места в рабочих корпусах каждого лагеря (гостевой корпус — резерв, он показан отдельно в сетке).
  const camps = [...new Set(blds.filter((b) => !guest.includes(b.building)).map((b) => b.camp))];
  const series = camps.map((c) => ({ camp: c, pts: steps.map((s) => s.buildings.filter((b) => b.camp === c && !guest.includes(b.building)).reduce((n, b) => n + b.free, 0)) }));
  const max = Math.max(1, ...series.flatMap((x) => x.pts));
  const W = 1000, H = 190, L = 44, Rr = 150, T = 16, Bm = 30;
  const x = (i) => L + (steps.length === 1 ? 0 : i * (W - L - Rr) / (steps.length - 1));
  const y = (v) => T + (H - T - Bm) * (1 - v / max);
  const COL = ['var(--ink)', 'var(--corp-orange)', 'var(--corp-norma)'];
  return (
    <div className="card card--flush">
      <div className="card__head" style={{ padding: 'var(--sp-5) var(--sp-6) 0' }}><div><div className="card__title">Свободные места по корпусам и датам</div>
        <div className="cap">Сколько мест останется свободно после каждого списка. Красное — мест нет. Нажмите на дату, чтобы увидеть людей и корпуса на этот день</div></div></div>
      <div className="heatwrap">
        <svg className="trend" viewBox={'0 0 ' + W + ' ' + H} role="img" aria-label="Свободные места в рабочих корпусах по датам заезда">
          {[0, 0.5, 1].map((k) => <g key={k}><line x1={L} x2={W - Rr} y1={y(max * k)} y2={y(max * k)} stroke="var(--corp-gray-200)" />
            <text x={L - 8} y={y(max * k) + 4} textAnchor="end" className="trend__ax">{Math.round(max * k)}</text></g>)}
          {steps.map((s, i) => s.unplacedTotal > 0 && <g key={s.date}><line x1={x(i)} x2={x(i)} y1={T} y2={H - Bm} stroke="var(--corp-avariya)" strokeDasharray="3 4" />
            <text x={x(i)} y={T - 4} textAnchor="middle" className="trend__bad">−{s.unplacedTotal}</text></g>)}
          {series.map((sr, k) => <g key={sr.camp}>
            <polyline fill="none" stroke={COL[k % 3]} strokeWidth="2.5" strokeLinejoin="round" points={sr.pts.map((v, i) => x(i) + ',' + y(v)).join(' ')} />
            {sr.pts.map((v, i) => <circle key={i} cx={x(i)} cy={y(v)} r="3.5" fill={COL[k % 3]}><title>{sr.camp + ', ' + ruDate(steps[i].date) + ': свободно ' + v}</title></circle>)}
            <text x={W - Rr + 10} y={y(sr.pts[sr.pts.length - 1]) + 4} className="trend__lab" fill={COL[k % 3]}>{sr.camp + ' · ' + sr.pts[sr.pts.length - 1]}</text></g>)}
          {steps.map((s, i) => (i % 2 === 0 || steps.length <= 9) && <text key={s.date} x={x(i)} y={H - 8} textAnchor="middle" className="trend__ax">{short(s.date)}</text>)}
        </svg>
        <div className="cap" style={{ margin: '0 0 12px' }}>Линии — свободные места в рабочих корпусах лагеря (без гостевого). Красный пунктир — дни, когда кому-то не хватит места</div>
        <table className="heat"><thead><tr><th>Корпус</th>{steps.map((s) => (
          <th key={s.date} className={'heat__d' + (open === s.date ? ' heat__d--on' : '')} onClick={() => setOpen(open === s.date ? null : s.date)}>{short(s.date)}</th>))}</tr></thead>
          <tbody>{blds.map((b) => (<tr key={b.building}>
            <th><b>{b.building}</b><small>{guest.includes(b.building) ? 'гостевой · ' : ''}мест {b.beds}</small></th>
            {steps.map((s) => { const n = free(s, b.building); return <td key={s.date} className={'num' + tone(n)} title={b.building + ', ' + ruDate(s.date) + ': свободно ' + n}>{n}</td>; })}</tr>))}
            <tr className="heat__sum"><th>Без места</th>{steps.map((s) => <td key={s.date} className={'num' + (s.unplacedTotal ? ' heat--bad' : '')}>{s.unplacedTotal || '·'}</td>)}</tr>
          </tbody></table>
      </div>
    </div>
  );
}
