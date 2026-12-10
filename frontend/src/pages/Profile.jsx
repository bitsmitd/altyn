import React from 'react';
import { ruDate } from '../api.js';

const initials = (name) => String(name || '?').trim().split(/\s+/).slice(0, 2).map((w) => w[0]).join('').toUpperCase();

/** Шапка профиля: кто вошёл и в какой роли. Одинаковая у всех ролей. */
export function ProfileHead({ name, role, sub }) {
  return (
    <div className="prof__head">
      <div className="prof__ava" aria-hidden="true">{initials(name)}</div>
      <div style={{ minWidth: 0 }}><div className="prof__name">{name}</div><div className="cap">{[role, sub].filter(Boolean).join(' · ')}</div></div>
    </div>);
}

/** Профиль роли: шапка, сведения об учётной записи, что доступно этой роли, выход. Данных профиль не меняет. */
export function RoleProfile({ name, role, sub, rows = [], canTitle = 'Что доступно в этой роли', can = [], box = 'slot', onExit, exitText = 'Выйти', children }) {
  return (
    <>
      <div className={box}>
        <ProfileHead name={name} role={role} sub={sub} />
        <div className="list" style={{ marginTop: 12 }}>
          {rows.filter((r) => r && r[1]).map(([k, v]) => <div className="row" key={k}><span className="muted">{k}</span><b style={{ textAlign: 'right' }}>{v}</b></div>)}
        </div>
      </div>
      {can.length > 0 && <div className={box}>
        <div className="cap">{canTitle}</div>
        <ul className="prof__can">{can.map((c) => <li key={c}>{c}</li>)}</ul>
      </div>}
      {children}
      {onExit && <button className="btn btn--outline btn--block prof__exit" onClick={onExit}>{exitText}</button>}
    </>);
}

const DESK = {
  commandant: ['Комендант', ['Расселять людей по спискам на вахту и менять расселение вручную', 'Закрывать комнаты на ремонт и открывать после него',
    'Отвечать на просьбы жильцов и передавать заявки о поломках службам', 'Смотреть прогноз мест, журнал правок, 3D-модель и базу знаний']],
  manager: ['Руководитель', ['Смотреть обзор лагерей, события, прогноз, карту комнат и жильцов', 'Задавать вопросы помощнику и базе знаний',
    'Изменять данные эта роль не может: расселение ведёт комендант']],
};

/** Профиль коменданта и руководителя на большом экране. */
export default function ProfilePage({ me, state, onExit }) {
  const [role, can] = DESK[me.role] || [me.role, []];
  return (
    <>
      <div className="head"><div><h1>Профиль</h1><div className="head__sub">Кто вошёл в систему и что доступно этой роли</div></div></div>
      <div className="prof__desk">
        <RoleProfile box="card" name={me.name} role={role} rows={[['Логин', me.login], ['Роль', role], ['Дата в системе', state && state.today ? ruDate(state.today) : '']]} can={can} onExit={onExit} />
      </div>
    </>);
}
