import React, { useState } from 'react';
import { get, enc } from '../api.js';
import { Loading, Sec, fail, useLoad } from '../ui.jsx';

const EXAMPLES = ['Можно ли селить дневную и ночную смену вместе', 'Что делать, если мест не хватает', 'Как жильцу попросить о переселении',
  'Сколько человек работает на Джеруе', 'Как подключить ИИ', 'Какой распорядок столовой'];

/** База знаний: вопрос, ответ по найденным фрагментам документов и источник ответа. Данные лагеря экран не меняет. */
export default function Knowledge() {
  const [info] = useLoad(() => get('/knowledge'), []);
  const [q, setQ] = useState('');
  const [res, setRes] = useState(null);
  const [busy, setBusy] = useState(false);
  if (!info) return <Loading />;
  const ask = (text) => {
    const t = (text || '').trim(); if (!t || busy) return;
    setQ(t); setBusy(true);
    get('/knowledge/ask?q=' + enc(t)).then(setRes).catch(fail).finally(() => setBusy(false));
  };
  const used = res ? res.sources.filter((s) => s.used) : [];
  const rest = res ? res.sources.filter((s) => !s.used) : [];
  const mine = info.docs.filter((d) => !d.builtIn).length;
  return (
    <>
      <div className="head"><div><h1>База знаний</h1>
        <div className="head__sub">Ответы на вопросы по документам. Система находит подходящие фрагменты и отвечает только по ним, с указанием источника</div></div></div>
      <div className="card">
        <form className="kb__form" onSubmit={(e) => { e.preventDefault(); ask(q); }}>
          <input className="inp" value={q} maxLength={300} onChange={(e) => setQ(e.target.value)} placeholder="Спросите о правилах расселения, работе системы или о компании" aria-label="Вопрос к базе знаний" />
          <button className="btn btn--primary" disabled={busy || !q.trim()}>{busy ? 'Ищу…' : 'Спросить'}</button>
        </form>
        <div className="kb__ex">{EXAMPLES.map((e) => <button key={e} type="button" className="kb__chip" onClick={() => ask(e)}>{e}</button>)}</div>
      </div>

      {res && (
        <div className="card kb__ans" key={res.q + res.ms}>
          <div className="row row--wrap">
            <div className="cap">Вопрос: {res.q}</div>
            <span className={'badge ' + (!res.found ? 'badge--neutral badge--plain' : res.by === 'ai' ? 'badge--norma' : 'badge--pending')}>
              {!res.found ? 'В базе знаний ответа нет' : res.by === 'ai' ? 'Ответ ИИ по документам' : 'Найдено поиском, без ИИ'}</span>
          </div>
          {res.found ? <div className="kb__text">{res.answer}</div>
            : <div className="kb__text kb__text--none">В документах базы знаний нет ответа на этот вопрос. Система не отвечает по памяти и не додумывает: добавьте документ в папку {info.folder}, и ответ появится</div>}
          {res.note && <div className="cap" style={{ marginTop: 8 }}>{res.note}</div>}
          {used.length > 0 && <>
            <div className="aa-body-medium" style={{ marginTop: 20 }}>Откуда ответ</div>
            {used.map((s) => <Src key={s.n} s={s} open={res.by === 'ai'} />)}
          </>}
          {rest.length > 0 && <>
            <div className="aa-body-medium" style={{ marginTop: 20 }}>{res.found ? 'Другие найденные фрагменты' : 'Ближайшие фрагменты: ответа в них нет'}</div>
            {rest.map((s) => <Src key={s.n} s={s} />)}
          </>}
          <div className="cap" style={{ marginTop: 16 }}>Поиск и ответ заняли {(res.ms / 1000).toFixed(1)} с</div>
        </div>
      )}

      <Sec>Как это работает</Sec>
      <div className="kb__steps">
        <div className="card kb__step"><div className="kb__num">1</div><div className="aa-body-medium">Документы разрезаны на фрагменты</div>
          <div className="cap">Сейчас в базе документов: {info.docs.length}, фрагментов: {info.fragments}. Один раздел — один фрагмент</div></div>
        <div className="card kb__step"><div className="kb__num">2</div><div className="aa-body-medium">Поиск находит подходящие фрагменты</div>
          <div className="cap">По словам вопроса, на сервере лагеря. Интернет для этого шага не нужен</div></div>
        <div className="card kb__step"><div className="kb__num">3</div><div className="aa-body-medium">Ответ только по найденному</div>
          <div className="cap">{info.ai ? 'ИИ подключён: он пересказывает фрагменты и называет источник. Если ответа в них нет, так и говорит'
            : 'ИИ не подключён: показывается сам найденный фрагмент, слово в слово. Как подключить ИИ — «Журнал правок», блок «ИИ в системе»'}</div></div>
      </div>

      <Sec>Документы в базе</Sec>
      <div className="card">
        <div className="list">
          {info.docs.map((d) => (
            <div className="row row--wrap" key={d.file}>
              <div><div className="aa-body-medium">{d.title}</div>
                <div className="cap" style={{ marginTop: 4 }}>{d.sections.join(' · ')}</div></div>
              <span className="badge badge--neutral badge--plain">{d.builtIn ? 'встроенный' : 'из папки ' + info.folder}</span>
            </div>))}
        </div>
        <div className="cap" style={{ marginTop: 16 }}>Чтобы пополнить базу, положите файл .md или .txt в папку {info.folder}: система увидит его в течение минуты, перезапуск не нужен.
          {mine === 0 ? ' Своих документов в папке пока нет.' : ''} Внутренних регламентов компании в открытом доступе нет, поэтому в базе их нет, пока вы их не добавите</div>
      </div>
    </>);
}

function Src({ s, open }) {
  return (
    <details className="kb__src" open={open}>
      <summary><b>{s.doc}</b>{s.section ? ' · ' + s.section : ''}</summary>
      <div className="kb__quote">{s.text}</div>
      {s.source && <div className="cap">Источник: {s.url ? <a href={s.url} target="_blank" rel="noreferrer">{s.source}</a> : s.source}</div>}
    </details>);
}
