// Red: topes de tiempo, cómo reconocer una falla de red y cómo saber si una escritura llegó a la BD
// aunque su respuesta no volviera. Módulo puro (node --test); lo usan lib/supabaseClient.js y
// lib/queries.js.
//
// Sin tope, una conexión colgada (datos móviles débiles, portal cautivo) dejaba una consulta pendiente
// para siempre: la hoja quedaba en "Consultando…" y el botón de enviar en "Enviando…".

// PostgREST (lecturas y escrituras): tiempo máximo hasta que llega la respuesta (db.timeout de
// supabase-js; el cuerpo de una respuesta grande puede seguir bajando después).
export const TOPE_LECTURA_MS = 10_000;
// Storage: subir la foto de un reporte (ya reducida) por datos móviles lentos puede tardar.
export const TOPE_SUBIDA_MS = 45_000;
// Después de un tope, cuánto esperar antes de revisar si la escritura llegó igual (el servidor pudo
// seguir procesándola después de que el navegador dejó de esperar).
export const ESPERA_VERIFICAR_MS = 1_500;
// Margen para la diferencia entre el reloj del celular y el de la BD al buscar lo recién enviado.
export const MARGEN_RELOJ_MS = 10 * 60_000;

export const espera = (ms) => new Promise((ok) => setTimeout(ok, ms));

// fetch con tope para las peticiones cuya URL cumple `aplica` (las demás pasan sin cambios). Si la
// petición ya traía una señal, se respeta: cancelarla cancela también esta.
export function fetchConTope(base, { ms, aplica = () => true } = {}) {
  const llamar = (input, init) => (base ?? globalThis.fetch)(input, init);
  return (input, init = {}) => {
    const url = typeof input === "string" ? input : input?.url ?? String(input);
    if (!ms || !aplica(url)) return llamar(input, init);
    const externa = init.signal;
    if (externa?.aborted) return llamar(input, init);
    const ctrl = new AbortController();
    const reloj = setTimeout(() => ctrl.abort(), ms);
    const alCancelar = () => ctrl.abort();
    externa?.addEventListener?.("abort", alCancelar, { once: true });
    return Promise.resolve()
      .then(() => llamar(input, { ...init, signal: ctrl.signal }))
      .finally(() => {
        clearTimeout(reloj);
        externa?.removeEventListener?.("abort", alCancelar);
      });
  };
}

// Si un error es de red (sin respuesta del servidor: tope cumplido, sin conexión) y no uno de la BD
// (permiso, límite, dato inválido). Reconoce los de postgrest-js ({ message, details, hint, code }),
// los de storage-js (StorageUnknownError) y los de fetch de Chrome, Firefox y Safari.
export function esErrorDeRed(e) {
  if (!e) return false;
  const nombres = [e.name, e.originalError?.name, e.cause?.name].map((n) => String(n ?? ""));
  if (nombres.some((n) => n === "AbortError" || n === "TimeoutError")) return true;
  if (e.code === "ABORT_ERR" || e.code === 20) return true;
  const texto = `${e.message ?? ""} ${e.details ?? ""} ${e.hint ?? ""}`.toLowerCase();
  return /aborterror|aborted|timed? ?out|failed to fetch|networkerror|network request failed|load failed|fetch failed/.test(texto);
}

const nulo = (v) => (v == null || v === "" ? null : v);

// "SRID=4326;POINT(-78.5 -7.16)" (lib/comunidad.js ewkt) -> { lat, lon }; null si no se entiende.
export function puntoDeEwkt(ewkt) {
  const m = /POINT\s*\(\s*(-?[\d.]+)\s+(-?[\d.]+)\s*\)/i.exec(String(ewkt ?? ""));
  return m ? { lon: Number(m[1]), lat: Number(m[2]) } : null;
}

// La fila que se mandó, si ya está en `filas` (leídas después del tope): mismos `campos` (null y ""
// cuentan igual), creada desde `desdeMs` (menos el margen de reloj) y, si se da `punto`, en el mismo
// lugar. null si no está. Así "Reintentar" no duplica un reporte, un comentario o un mensaje.
export function buscarEnviado(filas, campos = {}, { desdeMs = 0, margenMs = MARGEN_RELOJ_MS, punto = null } = {}) {
  for (const f of filas ?? []) {
    const t = Date.parse(f?.creado_en);
    if (!Number.isFinite(t) || t < desdeMs - margenMs) continue;
    if (Object.entries(campos).some(([k, v]) => nulo(f[k]) !== nulo(v))) continue;
    if (punto && !(Math.abs(f.lat - punto.lat) < 1e-5 && Math.abs(f.lon - punto.lon) < 1e-5)) continue;
    return f;
  }
  return null;
}
