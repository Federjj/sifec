// Topes de tiempo de las peticiones a Supabase, con el cuerpo de la respuesta incluido. Módulo puro
// (node --test: redTope.test.js); lib/supabaseClient.js lo usa como global.fetch del cliente.
//
// db.timeout de supabase-js (y lib/red.js fetchConTope) solo cubría hasta que llegaban las cabeceras:
// el cuerpo de una respuesta grande (los ~750 KB de los cauces) podía quedarse bajando para siempre
// si la conexión se caía a mitad, y la hoja seguía en "Consultando…". Aquí cada petición tiene hasta
// tres topes:
//   primeraMs   hasta que llegan las cabeceras (el servidor no contesta)
//   inactivoMs  entre dos trozos del cuerpo (la descarga se quedó quieta)
//   totalMs     la petición entera, cuerpo incluido (una descarga que gotea)
// El cuerpo se lee aquí completo y se entrega en una Response nueva ya descargada: quien la lee
// (postgrest-js, auth-js, storage-js) ya no puede quedarse esperando. Al cumplirse un tope la
// petición se cancela con un AbortError: postgrest-js no reintenta un AbortError (sí un
// TimeoutError, que multiplicaría la espera por cuatro) y lo devuelve como { error } con el hint
// "Request was aborted"; lib/red.js esErrorDeRed lo reconoce como falla de red.
import { TOPE_LECTURA_MS, TOPE_SUBIDA_MS } from "./red.js";

// PostgREST (lecturas, escrituras y rpc): las cabeceras siguen con el tope de siempre (10 s,
// TOPE_LECTURA_MS); el cuerpo no puede quedarse quieto más de 15 s y la petición entera no pasa de
// 45 s (los cauces por datos móviles lentos bajan en unos 15 s).
export const TOPE_INACTIVO_MS = 15_000;
export const TOPE_TOTAL_MS = 45_000;
// Auth (entrar, crear la cuenta, renovar la sesión): la petición entera. Sin tope, una renovación de
// sesión colgada frenaba todas las consultas de quien tiene sesión (supabase-js pide el token antes
// de cada una).
export const TOPE_AUTH_MS = 30_000;
// Lo más que un botón ("Reintentar", "Volver a intentar") se queda ocupado esperando: después vuelve
// a estar disponible aunque alguna consulta siga en camino (su resultado se aplica igual al llegar).
export const TOPE_BOTON_MS = 20_000;

// Los topes de cada petición del cliente de Supabase según su URL; null para las demás (pasan sin
// cambios). Storage no tiene tope de cabeceras: el servidor contesta recién al recibir la foto entera.
export function topeSupabase(url) {
  const u = String(url ?? "");
  if (u.includes("/rest/v1/")) return { primeraMs: TOPE_LECTURA_MS, inactivoMs: TOPE_INACTIVO_MS, totalMs: TOPE_TOTAL_MS };
  if (u.includes("/storage/v1/")) return { primeraMs: 0, inactivoMs: TOPE_INACTIVO_MS, totalMs: TOPE_SUBIDA_MS };
  if (u.includes("/auth/v1/")) return { primeraMs: 0, inactivoMs: TOPE_INACTIVO_MS, totalMs: TOPE_AUTH_MS };
  return null;
}

// Respuestas que no llevan cuerpo (la Response nueva no admite uno).
const SIN_CUERPO = new Set([101, 103, 204, 205, 304]);
const segundos = (ms) => `${Math.round(ms / 1000)} s`;

// El error con que se corta una petición por tiempo: un AbortError (ver arriba por qué no TimeoutError).
export function errorDeTope(mensaje) {
  return new DOMException(mensaje, "AbortError");
}

// fetch con los topes que `elegir(url, init)` da para cada petición ({ primeraMs, inactivoMs, totalMs };
// 0 o ausente = sin ese tope; null = la petición pasa sin cambios). Si la petición ya traía una
// señal, se respeta: cancelarla cancela también esta, con su propio motivo.
export function fetchConTopes(base, elegir = topeSupabase) {
  const llamar = (input, init) => (base ?? globalThis.fetch)(input, init);
  return (input, init = {}) => {
    const url = typeof input === "string" ? input : input?.url ?? String(input);
    const tope = elegir(url, init);
    if (!tope) return llamar(input, init);
    const externa = init?.signal;
    if (externa?.aborted) return llamar(input, init);

    const ctrl = new AbortController();
    let corte = null; // el error del tope que se cumplió (null si no se cumplió ninguno)
    const cortar = (mensaje) => {
      if (ctrl.signal.aborted) return;
      corte = errorDeTope(mensaje);
      ctrl.abort(corte);
    };
    const alCancelar = () => ctrl.abort(externa.reason);
    externa?.addEventListener?.("abort", alCancelar, { once: true });
    // se rechaza apenas se corta: así ni un fetch ni un cuerpo que ignoren la señal dejan esperando
    const cortada = new Promise((_, rechazar) => {
      ctrl.signal.addEventListener(
        "abort",
        () => rechazar(corte ?? ctrl.signal.reason ?? errorDeTope("La petición se canceló.")),
        { once: true }
      );
    });
    cortada.catch(() => {});

    const total = tope.totalMs ? setTimeout(() => cortar(`Sin respuesta completa en ${segundos(tope.totalMs)}.`), tope.totalMs) : null;
    const primera = tope.primeraMs ? setTimeout(() => cortar(`Sin respuesta en ${segundos(tope.primeraMs)}.`), tope.primeraMs) : null;
    let quieto = null;
    const vigilarCuerpo = () => {
      if (!tope.inactivoMs) return;
      clearTimeout(quieto);
      quieto = setTimeout(() => cortar(`La respuesta dejó de llegar por ${segundos(tope.inactivoMs)}.`), tope.inactivoMs);
    };

    return (async () => {
      let lector = null;
      try {
        const r = await Promise.race([llamar(input, { ...init, signal: ctrl.signal }), cortada]);
        clearTimeout(primera);
        // sin cuerpo que leer (HEAD, 204) o una respuesta que no se puede rehacer: tal cual
        if (!r.body || SIN_CUERPO.has(r.status) || r.status < 200 || r.status > 599) return r;
        lector = r.body.getReader();
        const trozos = [];
        let largo = 0;
        vigilarCuerpo();
        for (;;) {
          const { done, value } = await Promise.race([lector.read(), cortada]);
          if (done) break;
          trozos.push(value);
          largo += value.byteLength;
          vigilarCuerpo();
        }
        const cuerpo = new Uint8Array(largo);
        let i = 0;
        for (const t of trozos) {
          cuerpo.set(t, i);
          i += t.byteLength;
        }
        const nueva = new Response(cuerpo, { status: r.status, statusText: r.statusText, headers: r.headers });
        try {
          Object.defineProperty(nueva, "url", { value: r.url });
        } catch {
          // sin url: nadie la lee
        }
        return nueva;
      } catch (e) {
        lector?.cancel(e).catch(() => {});
        throw corte ?? e;
      } finally {
        clearTimeout(total);
        clearTimeout(primera);
        clearTimeout(quieto);
        externa?.removeEventListener?.("abort", alCancelar);
      }
    })();
  };
}

// Una promesa que se resuelve con `p` o, si tarda más de `ms`, con `siTarda` (nunca se rechaza por
// tiempo). Para que un botón no quede ocupado: lo que siga en camino se aplica igual al llegar.
export function aLoSumo(p, ms = TOPE_BOTON_MS, siTarda = undefined) {
  let reloj = null;
  const tarde = new Promise((ok) => {
    reloj = setTimeout(() => ok(siTarda), ms);
  });
  return Promise.race([Promise.resolve(p), tarde]).finally(() => clearTimeout(reloj));
}
