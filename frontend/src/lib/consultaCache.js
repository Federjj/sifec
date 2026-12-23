// Ayudantes de lib/queries.js que no tocan la red ni el cliente de Supabase (módulo puro: lo leen
// también las pruebas con node --test).
//   cached(key, fn, ttl)  una sola promesa por clave mientras dure el TTL: si el panel y dos capas
//                         piden lo mismo a la vez, sale una sola consulta; un error no se queda, y una
//                         promesa que no termina en COLGADA_MS tampoco (la siguiente vuelve a pedir).
//   olvidar(clave)        borra una clave (botones "Reintentar": la próxima vez se pide de nuevo).
//   filas(query)          desenvuelve {data, error} de PostgREST.
//   todas(armar)          pide por páginas de 1000 (el Data API corta ahí sin avisar).
//   siExiste(fn)          null si la vista o la tabla aún no existe (migración pendiente).

import { TOPE_TOTAL_MS } from "./redTope.js";

// Exportada para que queries.js pueda olvidar una clave al escribir (p. ej. tras votar un reporte).
export const cache = new Map();

// Una consulta sin respuesta después de esto se da por colgada: no se le sigue sirviendo a quien
// pida la misma clave (antes una promesa colgada se servía todo su TTL: 60 min o la sesión entera).
// Cada petición ya termina, con su cuerpo, antes de TOPE_TOTAL_MS (lib/redTope.js): esto es solo una
// red de seguridad y va 15 s por encima, para que una descarga lenta pero viva (los ~750 KB de los
// cauces) no se pida dos veces a la vez.
export const COLGADA_MS = TOPE_TOTAL_MS + 15_000;

// Si cached() todavía serviría lo guardado en `clave`: dentro del TTL y no colgado.
export function vigente(clave, ttlMs) {
  const hit = cache.get(clave);
  const edad = Date.now() - (hit?.t ?? 0);
  return Boolean(hit) && edad < ttlMs && (hit.listo || edad <= COLGADA_MS);
}

export function cached(key, fn, ttlMs = 60_000) {
  if (vigente(key, ttlMs)) return cache.get(key).p;
  const entrada = { t: Date.now(), listo: false, p: null };
  entrada.p = Promise.resolve()
    .then(fn)
    .then(
      (v) => {
        entrada.listo = true;
        return v;
      },
      (e) => {
        // un error no se queda cacheado (solo si la clave sigue siendo de esta consulta: una que
        // reemplazó a una colgada no se borra cuando la colgada por fin falla)
        if (cache.get(key) === entrada) cache.delete(key);
        throw e;
      }
    );
  cache.set(key, entrada);
  return entrada.p;
}

// Borra una clave: la próxima consulta va a la red (botones "Reintentar", vuelta de la conexión).
export function olvidar(clave) {
  cache.delete(clave);
}

// Solo para las pruebas (y para el modo de simulación): vacía la caché.
export function olvidarCache() {
  cache.clear();
}

export async function filas(query) {
  const { data, error } = await query;
  if (error) throw error;
  return data ?? [];
}

// El Data API corta cada respuesta en 1000 filas sin avisar: las tablas que pueden
// pasar de eso se piden por páginas (con un orden fijo, para no repetir ni saltar filas).
const PAGINA = 1000;
export async function todas(armar) {
  const out = [];
  for (let desde = 0; ; desde += PAGINA) {
    const pagina = await filas(armar().range(desde, desde + PAGINA - 1));
    out.push(...pagina);
    if (pagina.length < PAGINA) return out;
  }
}

// Una vista o columna que aún no existe en la base (migración pendiente): la app sigue sin ella.
export const faltaVista = (e) => e?.code === "PGRST205" || e?.code === "42P01";
export const faltaColumna = (e) => e?.code === "42703";
// Pide `columnas` más una columna `extra` que trae una migración que puede no estar aplicada todavía
// (pedir(cols) hace la consulta): si la base no la tiene, pide sin ella y, en el resto de la sesión, ya
// no la intenta (una vez por `clave`). Otro error no se tapa.
const sinColumna = new Set();
export async function conColumnaOpcional(clave, pedir, columnas, extra) {
  if (sinColumna.has(clave)) return pedir(columnas);
  try {
    return await pedir(`${columnas},${extra}`);
  } catch (e) {
    if (!faltaColumna(e)) throw e;
    sinColumna.add(clave);
    return pedir(columnas);
  }
}

// null si la vista aún no existe (la capa lo dice y el panel no muestra esa parte)
export async function siExiste(fn) {
  try {
    return await fn();
  } catch (e) {
    if (faltaVista(e)) return null;
    throw e;
  }
}
