import React, { useEffect, useRef, useState } from 'react';
import { get, enc, shiftName } from '../api.js';
import { Loading, fail } from '../ui.jsx';
import { energyDue, energyCount, ENERGY_NOTE } from '../energy.js';

const TILE = 24, GAP = 4, LIFT = 64, PAD = 8, HALL = 14;
const STATE = { OCCUPIED: 'занято', AWAY: 'жилец на межвахте', FREE: 'свободно', REPAIR: 'ремонт' };
const toneOf = (r) => (r.status === 'REPAIR' ? 'rep' : r.free === 0 ? 'occ' : r.free === r.beds.length ? 'free' : 'part');

/** Раскладка: лагеря рядами, корпуса в ряду, этажи корпуса друг над другом. */
function layout(data) {
  const camps = [...new Set(data.map((b) => b.camp))];
  const items = [], boxes = [];
  let y = 0, W = 0;
  camps.forEach((camp) => {
    let x = 0, depth = 0;
    data.filter((b) => b.camp === camp).forEach((b) => {
      const floors = {};
      b.list.forEach((r) => { (floors[r.floor] = floors[r.floor] || []).push(r); });
      const keys = Object.keys(floors).sort((a, c) => Number(a) - Number(c));
      const cols = Math.max(1, ...keys.map((k) => Math.ceil(floors[k].length / 2)));
      const w = cols * (TILE + GAP) - GAP + PAD * 2, d = 2 * TILE + HALL + PAD * 2;
      items.push({ b, keys, floors, x, y, w, d });
      x += w + 64; depth = Math.max(depth, d);
    });
    boxes.push({ camp, y, w: Math.max(0, x - 64), d: depth });
    W = Math.max(W, x - 64); y += depth + 120;
  });
  return { items, boxes, W, H: Math.max(0, y - 120) };
}

/**
 * Трёхмерная модель лагерей: корпуса, этажи и комнаты из тех же данных, что «Карта комнат».
 * Рисуется средствами браузера без сторонних библиотек, поэтому работает без интернета.
 * Перед показом предупреждаем о расходе энергии: модель рисует видеокарта.
 */
export default function Model3D() {
  const [okd, setOkd] = useState(() => !energyDue());
  // Открытие без предупреждения тоже считается: на пятое предупреждение появится снова.
  useEffect(() => { if (okd) energyCount(); /* eslint-disable-next-line */ }, []);
  const [data, setData] = useState(null);
  const [sel, setSel] = useState(null);
  const [detail, setDetail] = useState(null);
  const [show, setShow] = useState('all');
  const [zoom, setZoom] = useState(0.72);
  const scene = useRef(null);
  const viewEl = useRef(null);
  const fit = useRef(0.72);
  const view = useRef({ rx: 58, rz: -32 });
  const drag = useRef(null);
  const moved = useRef(false);

  const apply = (z) => {
    if (scene.current) scene.current.style.transform = 'rotateX(' + view.current.rx + 'deg) rotateZ(' + view.current.rz + 'deg) scale3d(' + z + ',' + z + ',' + z + ')';
  };
  useEffect(() => {
    if (!okd) return undefined;
    let off = false;
    get('/buildings').then((bs) => Promise.all(bs.map((b) => get('/buildings/' + enc(b.code) + '/rooms').then((list) => ({ ...b, list })))))
      .then((d) => { if (!off) setData(d); }).catch(fail);
    return () => { off = true; };
  }, [okd]);
  useEffect(() => {
    setDetail(null);
    if (!sel) return undefined;
    let off = false;
    get('/rooms/' + enc(sel.code)).then((d) => { if (!off) setDetail(d); }).catch(() => {});
    return () => { off = true; };
  }, [sel]);
  useEffect(() => { apply(zoom); }, [zoom, data]);
  // Масштаб по ширине окна: вся модель видна сразу, без обрезанных корпусов.
  useEffect(() => {
    if (!data || !viewEl.current) return;
    const L0 = layout(data);
    fit.current = Math.max(0.35, Math.min(1, +(viewEl.current.clientWidth / (0.85 * L0.W + 0.53 * L0.H + 120)).toFixed(2)));
    setZoom(fit.current);
  }, [data]);

  const open = () => { energyCount(); setOkd(true); };
  const down = (e) => { drag.current = { x: e.clientX, y: e.clientY, rx: view.current.rx, rz: view.current.rz }; moved.current = false; };
  const move = (e) => {
    const d = drag.current; if (!d) return;
    const dx = e.clientX - d.x, dy = e.clientY - d.y;
    if (Math.abs(dx) + Math.abs(dy) > 5) moved.current = true;
    view.current = { rx: Math.max(18, Math.min(82, d.rx - dy * 0.3)), rz: d.rz - dx * 0.4 };
    apply(zoom);
  };
  const up = () => { drag.current = null; };
  const reset = () => { view.current = { rx: 58, rz: -32 }; setZoom(fit.current); apply(fit.current); };

  const head = (
    <div className="head"><div><h1>3D-модель</h1>
      <div className="head__sub">Оба лагеря целиком: корпуса, этажи и комнаты. Цвет комнаты — есть ли в ней свободные места. Данные те же, что на «Карте комнат»</div></div></div>);

  if (!okd) return (<>
    {head}
    <div className="card todo todo--warn">
      <div className="card__title">Модель расходует больше энергии, чем обычные экраны</div>
      <div className="todo__lead">Трёхмерную модель рисует видеокарта. Пока вы её вращаете или приближаете, устройство тратит больше энергии: на ноутбуке от батареи заряд уходит быстрее, корпус может нагреться.</div>
      <ul className="asst__why">
        <li>Когда модель стоит на месте, она не перерисовывается и дополнительной энергии не требует</li>
        <li>Точный расход зависит от устройства, поэтому цифру в ваттах система не называет</li>
        <li>{ENERGY_NOTE}</li>
        <li>На слабом компьютере или при низком заряде те же данные есть на «Карте комнат»: она ничего не нагружает</li>
      </ul>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 12 }}>
        <button className="btn btn--primary" onClick={open}>Показать 3D-модель</button>
        <a className="btn btn--outline" href="#/rooms">Открыть обычную карту комнат</a>
      </div>
    </div>
  </>);
  if (!data) return <>{head}<Loading /></>;

  const L = layout(data);
  const total = data.reduce((a, b) => ({ rooms: a.rooms + b.list.length, beds: a.beds + b.beds, free: a.free + b.free, repair: a.repair + b.repair }), { rooms: 0, beds: 0, free: 0, repair: 0 });
  const dim = (r) => (show === 'free' ? !(r.free > 0 && r.status !== 'REPAIR') : show === 'repair' ? r.status !== 'REPAIR' : false);
  const beds = detail ? detail.beds : sel ? sel.beds : [];

  return (<>
    {head}
    <div className="m3d">
      <div className="card card--flush m3d__card">
        <div className="m3d__bar">
          <div className="tabs tabs--box">
            {[['all', 'Все комнаты'], ['free', 'Со свободными местами'], ['repair', 'На ремонте']].map(([k, n]) => (
              <button key={k} className={'tab' + (show === k ? ' tab--on' : '')} onClick={() => setShow(k)}>{n}</button>))}
          </div>
          <div className="m3d__zoom">
            <button className="btn btn--outline btn--small" onClick={() => setZoom((z) => Math.max(0.4, +(z - 0.12).toFixed(2)))} aria-label="Отдалить">−</button>
            <button className="btn btn--outline btn--small" onClick={() => setZoom((z) => Math.min(1.6, +(z + 0.12).toFixed(2)))} aria-label="Приблизить">+</button>
            <button className="btn btn--outline btn--small" onClick={reset}>Сбросить вид</button>
          </div>
        </div>
        <div className="m3d__view" ref={viewEl} onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerLeave={up}>
          <div className="m3d__scene" ref={scene} style={{ width: L.W, height: L.H, marginLeft: -L.W / 2, marginTop: -L.H / 2 }}>
            {L.boxes.map((c) => (
              <div key={c.camp} className="m3d__camp" style={{ left: -28, top: c.y - 44, width: c.w + 56, height: c.d + 96 }}><span>{c.camp}</span></div>))}
            {L.items.map((it, n) => (<React.Fragment key={it.b.code}>
              {it.keys.map((k, i) => {
                const list = it.floors[k], half = Math.ceil(list.length / 2);
                return (
                  <div key={k} className="m3d__fl" style={{ left: it.x, top: it.y, width: it.w, height: it.d, '--z': i * LIFT + 'px', '--i': n + i }}>
                    <span className="m3d__fn">{k}</span>
                    {[list.slice(0, half), list.slice(half)].map((row, ri) => (
                      <div key={ri} className="m3d__row">{row.map((r) => (
                        <button key={r.code} title={r.code} aria-label={'Комната ' + r.code}
                          className={'m3d__r m3d__r--' + toneOf(r) + (sel && sel.code === r.code ? ' m3d__r--on' : '') + (dim(r) ? ' m3d__r--dim' : '')}
                          onClick={() => { if (!moved.current) setSel(r); }} />))}</div>))}
                  </div>);
              })}
              <div className="m3d__name" style={{ left: it.x, top: it.y + it.d + 8, width: it.w }}>
                <b>{it.b.code}</b>{it.b.guest ? ' · гостевой' : ''}<br />свободно {it.b.free} из {it.b.beds}</div>
            </React.Fragment>))}
          </div>
        </div>
        <div className="legend m3d__legend">
          <span><i className="dot dot--occ" />мест нет</span><span><i className="dot dot--away" />есть свободные</span>
          <span><i className="dot dot--free" />пустая</span><span><i className="dot dot--rep" />ремонт</span>
          <span className="muted">Тяните мышью, чтобы повернуть. Нажмите на комнату, чтобы увидеть жильцов. В покое модель не перерисовывается</span>
        </div>
      </div>

      <div className="card m3d__side">
        {!sel ? <>
          <div className="card__title">В модели</div>
          <div className="list">
            <div className="row"><span className="muted">Корпусов</span><b className="num">{data.length}</b></div>
            <div className="row"><span className="muted">Комнат</span><b className="num">{total.rooms}</b></div>
            <div className="row"><span className="muted">Мест</span><b className="num">{total.beds}</b></div>
            <div className="row"><span className="muted">Свободно</span><b className="num">{total.free}</b></div>
            <div className="row"><span className="muted">На ремонте</span><b className="num">{total.repair}</b></div>
          </div>
          <div className="cap">Нажмите на комнату в модели: здесь появятся её места и жильцы</div>
        </> : <>
          <div className="row"><div className="card__title">Комната <span className="num">{sel.code}</span></div>
            <button className="plain plain--line" onClick={() => setSel(null)}>Закрыть</button></div>
          <div className="cap">{sel.floor} этаж{sel.femaleFloor ? ' · женский' : ''}{sel.status === 'REPAIR' ? ' · на ремонте' : sel.shift === 'DAY' || sel.shift === 'NIGHT' ? ' · ' + shiftName(sel.shift).toLowerCase() + ' смена' : sel.shift === 'MIXED' ? ' · смены смешаны' : ''}</div>
          <div className="list">{beds.map((bd) => (
            <div key={bd.code} className="row"><span className="num">{bd.code}</span>
              <span style={{ textAlign: 'right' }}>{bd.occupant ? bd.occupant.fio : <span className="muted">{STATE[bd.state] || '—'}</span>}</span></div>))}</div>
          <div className="cap">Мест {sel.beds.length}, свободно {sel.status === 'REPAIR' ? 0 : sel.free}. Заселить или переселить можно на «Карте комнат»</div>
          <a className="btn btn--outline btn--small" href="#/rooms">Открыть карту комнат</a>
        </>}
      </div>
    </div>
  </>);
}
