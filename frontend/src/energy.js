/**
 * Предупреждение о расходе энергии перед 3D: при первом открытии и затем на каждое пятое.
 * Счёт общий для 3D-модели лагерей и 3D-графика прогноза, хранится в браузере этого устройства.
 */
const KEY = 'altyn.3d.n';
const n = () => { try { return Number(localStorage.getItem(KEY) || 0) || 0; } catch (e) { return 0; } };
export const energyDue = () => n() % 5 === 0;
export const energyCount = () => { try { localStorage.setItem(KEY, String(n() + 1)); } catch (e) { /* без сохранения: предупреждение будет каждый раз */ } };
export const ENERGY_NOTE = 'Предупреждение показывается при первом открытии 3D и затем на каждое пятое';
