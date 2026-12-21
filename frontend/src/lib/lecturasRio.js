// Ayudantes puros para el historial de ANA de un río (tabla lectura_caudal): lib/consultasRio.js
// los usa para el medidor de "Tu zona ahora" cuando caudal_actual no trae nada, y node --test los
// prueba (consultasRio.js no se puede cargar en node: necesita el cliente de Supabase).
import { claveNombre } from "./zonaRio.js";

// "2026-12-01 19:00": se ordena como texto (la hora "7:00" se completa a "07:00").
const momento = (c) => `${c?.fecha ?? ""} ${String(c?.hora ?? "").padStart(5, "0")}`;

// Las filas vienen de la más nueva a la más vieja: la primera de cada estación es su última lectura.
// Las estaciones se comparan sin tildes ni mayúsculas.
export function ultimaDeCadaEstacion(lecturas = []) {
  const vistas = new Set();
  const out = [];
  for (const c of lecturas ?? []) {
    const k = claveNombre(c?.estacion);
    if (!k || vistas.has(k)) continue;
    vistas.add(k);
    out.push(c);
  }
  return out;
}

// Las estaciones del trazo del río (lib/cauces.js: rio.estaciones) que no aparecen en esas filas. La
// consulta del río trae a lo más 500 filas: un río con varias estaciones que publican cada hora llena
// ese tope en una semana, y la que calló hace diez días (justo la de tu tramo) quedaba fuera.
export function estacionesQueFaltan(unicas = [], estaciones = []) {
  const hay = new Set((unicas ?? []).map((c) => claveNombre(c?.estacion)));
  const out = [];
  for (const e of estaciones ?? []) {
    const k = claveNombre(e);
    if (!k || hay.has(k)) continue;
    hay.add(k);
    out.push(e);
  }
  return out;
}

// Junta las últimas lecturas de la consulta del río con las pedidas estación por estación (null si
// una nunca midió), sin repetir estaciones y de la más nueva a la más vieja. Las de antes de `desde`
// ("AAAA-MM-DD", la misma ventana de la consulta del río) no entran.
export function juntarUltimas(unicas = [], extra = [], desde = null) {
  const nuevas = (extra ?? []).filter((c) => c?.fecha && (!desde || String(c.fecha) >= desde));
  return ultimaDeCadaEstacion([...(unicas ?? []), ...nuevas]).sort((a, b) => momento(b).localeCompare(momento(a)));
}
