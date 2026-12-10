import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './mock.css';
import './app.css';
import { get, post, session, setSession, ruDate } from './api.js';
import { Icon, I, Loading, Toasts, toast, useLoad } from './ui.jsx';
import Settlement from './pages/Settlement.jsx';
import Rooms from './pages/Rooms.jsx';
import { Journal, Overview, People } from './pages/Desk.jsx';
import { MobileApp } from './pages/Mobile.jsx';
import SupplyPage from './pages/Supply.jsx';
import Requests from './pages/Requests.jsx';
import Events from './pages/Events.jsx';
import Tickets from './pages/Tickets.jsx';
import Forecast from './pages/Forecast.jsx';
import Todo from './pages/Todo.jsx';
import Knowledge from './pages/Knowledge.jsx';
import ProfilePage from './pages/Profile.jsx';
import Model3D from './pages/Model3D.jsx';
import Assistant from './Assistant.jsx';
import logoWhite from './ds/assets/logo-mono-white.svg';
import logoBlack from './ds/assets/logo-color-black.svg';

const BOOK = 'M5 4h11a3 3 0 0 1 3 3v13H8a3 3 0 0 1-3-3z|M5 17a3 3 0 0 1 3-3h11|M9 8h6';
const BOX = 'M4 8l8-4 8 4v9l-8 4-8-4z|M4 8l8 4 8-4|M12 12v9|M8 6l8 4';
const CUBE = 'M12 3l8 4.5v9L12 21l-8-4.5v-9z|M12 12l8-4.5|M12 12v9|M12 12L4 7.5';
const NAV = {
  commandant: [['todo', 'Дела', I.bell], ['settlement', 'Расселение', I.upload], ['rooms', 'Карта комнат', I.grid], ['people', 'Жильцы', I.people],
    ['forecast', 'Прогноз', I.chart], ['tickets', 'Поломки', I.wrench], ['requests', 'Просьбы', I.send], ['supply', 'Склад', BOX], ['journal', 'Журнал правок', I.log], ['model', '3D-модель', CUBE], ['kb', 'База знаний', BOOK], ['profile', 'Профиль', I.user]],
  manager: [['overview', 'Обзор', I.home], ['events', 'События', I.bell], ['forecast', 'Прогноз', I.chart], ['rooms', 'Карта комнат', I.grid], ['people', 'Жильцы', I.people], ['supply', 'Склад', BOX], ['model', '3D-модель', CUBE], ['kb', 'База знаний', BOOK], ['profile', 'Профиль', I.user]],
};
const ROLE = { commandant: 'Комендант', manager: 'Руководитель' };

function App() {
  const [me, setMe] = useState(session());
  const [state, reloadState, err] = useLoad(() => get('/state'), []);
  const [page, setPage] = useState(location.hash.replace('#/', '') || '');
  const [unres, setUnres] = useState(0);
  const [openT, setOpenT] = useState(0);
  const [openR, setOpenR] = useState(0);
  const [todoN, setTodoN] = useState(0);
  const [tick, setTick] = useState(0);
  useEffect(() => {
    const on = () => setPage(location.hash.replace('#/', ''));
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  // Правки из Google Таблицы или из файла Excel внесены в базу: комендант видит уведомление на любом экране.
  const syncSeen = useRef(null);
  const syncNews = (fo) => {
    const files = (fo && fo.files) || [], cur = {};
    files.forEach((f) => { if (f.synced) cur[f.name] = f.synced.at; });
    const was = syncSeen.current; syncSeen.current = cur;
    if (!was) return;
    files.forEach((f) => {
      if (!f.synced || was[f.name] === f.synced.at) return;
      const all = [...f.synced.done, ...f.synced.asked];
      if (!all.length) return;
      toast((f.google ? 'Google Таблица' : 'Список Excel') + ': ' + all[0] + (all.length > 1 ? ' и ещё ' + (all.length - 1) : '')
        + (f.synced.asked.length ? '. Нужно решение: откройте «Дела»' : ''), f.synced.asked.length ? 'err' : 'ok', 10000);
    });
  };
  const refresh = () => {
    reloadState(); setTick((n) => n + 1);
    Promise.all([get('/settlement/unresolved'), get('/rooms-stranded'), get('/settlement/folder').catch(() => ({ attention: 0 }))]).then(([u, st, fo]) => { setUnres(u.length + st.length + fo.attention); if (me && me.role === 'commandant') syncNews(fo); }).catch(() => {});
    get('/tickets').then((t) => setOpenT(t.filter((x) => x.status === 'NEW').length)).catch(() => {});
    get('/requests').then((r) => setOpenR(r.filter((x) => x.status === 'NEW').length)).catch(() => {});
    if (me && me.role === 'commandant') get('/todo').then((t) => setTodoN(t.count)).catch(() => {});
  };
  useEffect(() => { if (me && NAV[me.role]) refresh(); /* eslint-disable-next-line */ }, [me]);
  // Комендант узнаёт об изменённом списке Excel, на каком бы экране ни был: счётчик у «Расселения» обновляется сам.
  useEffect(() => {
    if (!me || me.role !== 'commandant') return undefined;
    const id = setInterval(() => Promise.all([get('/settlement/unresolved'), get('/rooms-stranded'), get('/settlement/folder')])
      .then(([u, st, fo]) => { setUnres(u.length + st.length + fo.attention); syncNews(fo); return get('/todo'); }).then((t) => setTodoN(t.count)).catch(() => {}), 10000);
    return () => clearInterval(id);
  }, [me]);
  const login = (s) => { setSession(s); setMe(s); location.hash = '#/'; };
  const exit = () => { post('/logout').catch(() => {}); setSession(null); setMe(null); location.hash = '#/'; };

  if (!state) return <div className="login"><Loading error={err} /></div>;
  if (!me || !me.token) return <Login onLogin={login} state={state} />;
  if (!NAV[me.role]) return <MobileApp me={me} onExit={exit} onSession={(s) => { setSession(s); setMe(s); }} />;

  const nav = NAV[me.role];
  const [seg, arg] = page.split('/');
  const cur = nav.some((n) => n[0] === seg) ? seg : nav[0][0];
  const edit = me.role === 'commandant';
  return (
    <div className="app">
      <aside className="side">
        <img className="side__logo" src={logoWhite} alt="Альянс Алтын" />
        <nav className="side__nav">
          <div className="side__label">{ROLE[me.role]}</div>
          {nav.map(([k, name, icon]) => (
            <a key={k} href={'#/' + k} className={'side__item' + (cur === k ? ' side__item--on' : '')}>
              <Icon d={icon} />{name}{k === 'settlement' && unres > 0 && <span className="cnt">{unres}</span>}
              {k === 'todo' && todoN > 0 && <span className="cnt">{todoN}</span>}
              {k === 'tickets' && openT > 0 && <span className="cnt">{openT}</span>}
              {k === 'requests' && openR > 0 && <span className="cnt">{openR}</span>}</a>))}
        </nav>
        <div className="side__user">
          <div className="cap" style={{ color: 'var(--corp-light-gray)', marginBottom: 8 }}>Дата в системе: <span className="num">{ruDate(state.today)}</span></div>
          {me.name}<small>{ROLE[me.role]}</small>
          <button className="side__exit" onClick={exit}><Icon d={I.out} size={16} />Выйти</button>
        </div>
      </aside>
      <main className="main" key={cur}>
        {cur === 'todo' && <Todo key={'t' + tick} onChanged={refresh} />}
        {cur === 'settlement' && <Settlement state={state} onChanged={refresh} runId={arg ? Number(arg) : null} />}
        {cur === 'rooms' && <Rooms key={'r' + tick} canEdit={edit} />}
        {cur === 'people' && <People key={'p' + tick} canEdit={edit} />}
        {cur === 'tickets' && <Tickets onChanged={refresh} />}
        {cur === 'overview' && <Overview />}
        {cur === 'events' && <Events />}
        {cur === 'requests' && <Requests onChanged={refresh} />}
        {cur === 'forecast' && <Forecast key={'f' + tick} canEdit={me.role === 'commandant'} />}
        {cur === 'journal' && <Journal state={state} onChanged={refresh} />}
        {cur === 'model' && <Model3D />}
        {cur === 'kb' && <Knowledge />}
        {cur === 'supply' && <SupplyPage />}
        {cur === 'profile' && <ProfilePage me={me} state={state} onExit={exit} />}
      </main>
      <Assistant canEdit={edit} onChanged={refresh} />
    </div>
  );
}

/** Вход по логину и паролю. Роль определяется учётной записью: каждый видит только свои экраны. */
function Login({ onLogin, state }) {
  const [login, setLogin] = useState('');
  const [pass, setPass] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState(null);
  const [demo, setDemo] = useState(null);
  useEffect(() => { get('/demo-accounts').then(setDemo).catch(() => setDemo([])); }, []);
  const enter = async (l, p) => {
    setBusy(true); setErr(null);
    try { onLogin(await post('/login', { login: l, password: p })); } catch (e) { setErr(e.message); setBusy(false); }
  };
  const ROLE_ICON = { commandant: I.upload, manager: I.chart, instructor: I.sport, worker: I.home, service: I.wrench || I.home, store: I.check || I.home };
  const ROLE_NAME = { commandant: 'Комендант', manager: 'Руководитель', instructor: 'Инструктор', worker: 'Вахтовик', store: 'Кладовщик' };
  return (
    <div className="login">
      <div className="login__box">
        <img src={logoBlack} alt="Альянс Алтын" className="login__logo" />
        <h1>Вахтовые лагеря</h1>
        <div className="head__sub">Расселение и спорт · Пионерский лагерь и Лагерь 2700</div>
        {state.empty && <div className="alert" style={{ marginTop: 16 }}>Исходные данные не загружены: проверьте папку data.</div>}
        <form className="login__form" onSubmit={(e) => { e.preventDefault(); enter(login, pass); }}>
          <label className="cap" htmlFor="lg">Логин или табельный номер · Логин же табелдик номер</label>
          <input id="lg" className="inp" autoFocus autoComplete="username" value={login} onChange={(e) => setLogin(e.target.value)} />
          <label className="cap" htmlFor="pw">Пароль · Сырсөз</label>
          <input id="pw" className="inp" type="password" autoComplete="current-password" value={pass} onChange={(e) => setPass(e.target.value)} />
          {err && <div className="alert">{err}</div>}
          <button className="btn btn--primary btn--block" disabled={busy || !login.trim() || !pass}>Войти · Кирүү</button>
        </form>
        {demo && demo.length > 0 && <>
          <div className="grp"><span>Доступы для проверки</span><span className="cap">нажмите, чтобы войти</span></div>
          <div className="demo">{demo.map((d) => (
            <button key={d.login} className="free" disabled={busy} onClick={() => enter(d.login, d.password)}>
              <span className="demo__who"><Icon d={ROLE_ICON[d.role]} /><span><b>{d.title ? 'Служба: ' + d.title : ROLE_NAME[d.role]}</b><small className="cap">{d.name}{d.note ? ' · ' + d.note : ''}</small></span></span>
              <span className="cap num">{d.login} / {d.password}</span></button>))}</div>
          <div className="cap" style={{ marginTop: 12 }}>Вахтовик и работник службы входят по табельному номеру, пароль — тот же номер. Работник службы видит заявки только своей службы. У каждой роли свои экраны; чужие запросы сервер отклоняет.</div>
        </>}
      </div>
    </div>
  );
}

/** Если экран упал с ошибкой, показываем сообщение и кнопку возврата, а не белую страницу. */
class Guard extends React.Component {
  constructor(p) { super(p); this.state = { err: null }; }
  static getDerivedStateFromError(err) { return { err }; }
  componentDidCatch(err) { console.error(err); }
  render() {
    if (!this.state.err) return this.props.children;
    return (
      <div className="login"><div className="login__box">
        <h1>Экран не открылся</h1>
        <div className="head__sub" style={{ margin: '12px 0 20px' }}>На этом экране произошла ошибка. Данные не потеряны: откройте экран заново</div>
        <button className="btn btn--primary btn--block" onClick={() => { location.hash = '#/'; location.reload(); }}>Открыть заново</button>
      </div></div>);
  }
}

createRoot(document.getElementById('root')).render(<><Guard><App /></Guard><Toasts /></>);
