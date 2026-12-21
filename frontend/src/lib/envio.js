// ¿Llegó lo que se mandó? Después de un corte de red (lib/queries.js comentar y enviarMensaje) se
// leen las filas recientes y se busca la propia. Módulo puro (node --test: envio.test.js).
//
// Buscar "el mismo texto, creado en los últimos 10 minutos" no alcanza: un "gracias" de otra persona
// (los comentarios no muestran su autor) o uno propio de hace un rato pasaba por el que se acaba de
// mandar, y la página lo daba por enviado aunque se hubiera perdido. Ahora solo cuenta como
// recuperado lo que es nuevo: una fila que no estaba entre las que ya se veían antes de enviar
// (`conocidos`, sus ids), creada desde que se envió y la única que cumple. Ante cualquier duda la
// respuesta es "no se sabe" (incierto): la página pide revisar la lista antes de enviar otra vez,
// nunca dice "enviado" ni "no se envió" sin saberlo.
import { MARGEN_RELOJ_MS } from "./red.js";

// Margen del reloj al buscar lo recién enviado: el celular y la BD casi nunca difieren en más de esto.
export const MARGEN_NUEVO_MS = 2 * 60_000;

const nulo = (v) => (v == null || v === "" ? null : v);

// Entre `filas`, la que se mandó con `campos` ({ texto } o { contenido }; null y "" cuentan igual).
//   conocidos  ids que ya estaban antes de enviar (los de la lista en pantalla). Sin ellos nunca se
//              da por recuperada: una igual puede ser de otra persona o un envío anterior.
//   desdeMs    cuándo se envió (reloj del celular)
// -> { fila, incierto }
//   fila      la nueva, si es una sola y se creó desde `desdeMs` (menos MARGEN_NUEVO_MS)
//   incierto  hay alguna que podría ser la enviada pero no se puede asegurar: dos o más nuevas, una
//             que llegó antes de lo esperado (el reloj del celular adelantado, hasta MARGEN_RELOJ_MS)
//             o cualquiera igual cuando no se dieron `conocidos`
// { fila: null, incierto: false } solo si no hay ninguna igual en los últimos MARGEN_RELOJ_MS.
export function buscarNuevo(filas, campos = {}, { conocidos = null, desdeMs = 0 } = {}) {
  const vistos = conocidos ? new Set(conocidos) : null;
  const iguales = (filas ?? []).filter((f) => {
    const t = Date.parse(f?.creado_en);
    if (!Number.isFinite(t) || t < desdeMs - MARGEN_RELOJ_MS) return false;
    if (vistos?.has(f.id)) return false;
    return Object.entries(campos).every(([k, v]) => nulo(f[k]) === nulo(v));
  });
  if (!iguales.length) return { fila: null, incierto: false };
  if (!vistos) return { fila: null, incierto: true };
  const recientes = iguales.filter((f) => Date.parse(f.creado_en) >= desdeMs - MARGEN_NUEVO_MS);
  if (recientes.length === 1 && iguales.length === 1) return { fila: recientes[0], incierto: false };
  return { fila: null, incierto: true };
}
