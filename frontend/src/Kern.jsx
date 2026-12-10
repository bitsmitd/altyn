import React, { useState } from 'react';

/**
 * «Керн времени» в профиле сотрудника: награда за стаж, одно кольцо за каждый год, каждый пятый год — юбилейный знак.
 * Концепция и 3D-модель — проект направления «Дизайн» (см. README). Просмотрщик лежит в public/kern/3d.html и работает без интернета.
 *
 * Стаж условный: в данных кейса нет даты приёма на работу. Он вычисляется из табельного номера и не меняется от запуска к запуску.
 * Верхняя граница — 11 лет: компания учреждена в июне 2015 года. Большинство — до 6 лет: производство запущено в 2021 году.
 */
const CUT = [18, 34, 48, 60, 70, 78, 84, 89, 93, 97];
export function tenureOf(tab) {
  let h = 7;
  for (const ch of String(tab)) h = (h * 31 + ch.charCodeAt(0)) % 9973;
  const x = h % 100;
  let y = 1;
  while (y <= 10 && x >= CUT[y - 1]) y++;
  return y;
}

/** Просмотрщик рисует через WebGL. Если браузер его не даёт, вместо чёрного окна показывается пояснение. */
const canGl = () => { try { const c = document.createElement('canvas'); return !!(c.getContext('webgl') || c.getContext('experimental-webgl')); } catch (e) { return false; } };

const pl = (n, a, b, c) => { const m = n % 100, k = n % 10; return m > 10 && m < 20 ? c : k === 1 ? a : k >= 2 && k <= 4 ? b : c; };
const T = {
  ru: {
    title: 'Керн времени', sub: 'Награда за стаж: каждый год — новое кольцо, каждый пятый — юбилейный знак',
    years: (n) => n + ' ' + pl(n, 'год', 'года', 'лет'), tenure: 'Стаж в компании', made: 'Собрано',
    rings: (n) => n + ' ' + pl(n, 'годовое кольцо', 'годовых кольца', 'годовых колец'), marks: (n) => n + ' ' + pl(n, 'юбилейный знак', 'юбилейных знака', 'юбилейных знаков'),
    next: 'До юбилейного знака', nextV: (at, left) => left + ' ' + pl(left, 'год', 'года', 'лет') + ' (знак за ' + at + ' лет)',
    soon: 'Ближайшая награда', ring: (n) => 'кольцо за ' + n + '-й год', mark: (n) => 'юбилейный знак за ' + n + ' лет', when: 'вручается в годовщину приёма на работу',
    show: 'Показать в 3D', hide: 'Скрыть 3D', hint: 'Зажмите и ведите, чтобы повернуть', noGl: 'На этом устройстве 3D недоступно: браузер не поддерживает WebGL. Состав керна показан полосой выше',
    note: 'Стаж условный: в данных кейса нет даты приёма на работу. Когда отдел кадров добавит её в список, здесь будет настоящий стаж',
    credit: 'Концепция и 3D-модель: проект «Керн времени», направление «Дизайн»',
  },
  ky: {
    title: 'Убакыт керни', sub: 'Стаж үчүн сыйлык: ар бир жыл — жаңы шакек, ар бир бешинчи жыл — юбилейлик белги',
    years: (n) => n + ' жыл', tenure: 'Компаниядагы стаж', made: 'Чогултулду',
    rings: (n) => n + ' жылдык шакек', marks: (n) => n + ' юбилейлик белги',
    next: 'Юбилейлик белгиге чейин', nextV: (at, left) => left + ' жыл (' + at + ' жылдык белги)',
    soon: 'Жакынкы сыйлык', ring: (n) => n + '-жыл үчүн шакек', mark: (n) => n + ' жылдык юбилейлик белги', when: 'ишке кирген күндүн жылдыгында тапшырылат',
    show: '3D көрсөтүү', hide: '3D жашыруу', hint: 'Буруш үчүн басып туруп жылдырыңыз', noGl: 'Бул түзмөктө 3D жеткиликсиз: браузер WebGL колдобойт. Керндин курамы жогорудагы тилкеде көрсөтүлгөн',
    note: 'Стаж шарттуу: маалыматта ишке кирген күн жок',
    credit: 'Идея жана 3D-модель: «Убакыт керни» долбоору, «Дизайн» багыты',
  },
  en: {
    title: 'Core of Time', sub: 'Service award: a new ring every year, a jubilee disc every fifth year',
    years: (n) => n + (n === 1 ? ' year' : ' years'), tenure: 'Years with the company', made: 'Assembled',
    rings: (n) => n + (n === 1 ? ' year ring' : ' year rings'), marks: (n) => n + (n === 1 ? ' jubilee disc' : ' jubilee discs'),
    next: 'Until the jubilee disc', nextV: (at, left) => left + (left === 1 ? ' year' : ' years') + ' (disc for ' + at + ' years)',
    soon: 'Next award', ring: (n) => 'ring for year ' + n, mark: (n) => 'jubilee disc for ' + n + ' years', when: 'presented on the hire anniversary',
    show: 'Show in 3D', hide: 'Hide 3D', hint: 'Press and drag to rotate', noGl: '3D is not available on this device: the browser does not support WebGL. The strip above shows the same core',
    note: 'The tenure is illustrative: the case data has no hire date',
    credit: 'Concept and 3D model: the "Core of Time" project, Design track',
  },
};

export default function Kern({ tab, lang }) {
  const [open, setOpen] = useState(false);
  const t = T[lang] || T.ru;
  const y = tenureOf(tab), marks = Math.floor(y / 5), rings = y - marks, next = (marks + 1) * 5;
  return (
    <div className="kern">
      <div className="kern__head">
        <div><div className="aa-body-medium">{t.title}</div><div className="cap">{t.sub}</div></div>
        <button type="button" className="btn btn--outline btn--small" onClick={() => setOpen(!open)}>{open ? t.hide : t.show}</button>
      </div>
      <div className="kern__row" role="img" aria-label={t.tenure + ': ' + t.years(y)}>
        <i className="kern__cap" />
        {Array.from({ length: y }, (_, i) => i + 1).map((n) => (
          <i key={n} className={'kern__ring' + (n % 5 === 0 ? ' kern__ring--gold' : n % 2 ? ' kern__ring--wood' : '')} style={{ '--i': n, '--v': (38 + 16 * Math.sin(n * 0.9)).toFixed(0) + '%' }} title={t.years(n)} />))}
        <i className="kern__cap kern__cap--end" />
      </div>
      <div className="kv kv--4 kern__kv">
        <div><span className="cap">{t.tenure}</span><b className="num">{t.years(y)}</b></div>
        <div><span className="cap">{t.made}</span><b>{t.rings(rings)}{marks ? ' + ' + t.marks(marks) : ''}</b></div>
        <div><span className="cap">{t.soon}</span><b>{(y + 1) % 5 === 0 ? t.mark(y + 1) : t.ring(y + 1)}</b></div>
        <div><span className="cap">{t.next}</span><b>{t.nextV(next, next - y)}</b></div>
      </div>
      <div className="kern__bar" aria-hidden="true"><i style={{ transform: 'scaleX(' + (y - (next - 5)) / 5 + ')' }} /></div>
      <div className="cap">{t.soon}: {t.when}</div>
      {open && !canGl() && <div className="alert" style={{ marginTop: 12 }}>{t.noGl}</div>}
      {open && canGl() && <>
        <iframe className="kern__3d" title={t.title + ' 3D'} sandbox="allow-scripts" src={'/kern/3d.html?clean=1&y=' + y} />
        <div className="cap">{t.hint}</div>
      </>}
      <div className="cap kern__note">{t.note}. {t.credit}</div>
    </div>);
}
