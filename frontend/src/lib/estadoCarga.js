// Funciones puras del kit de estados (components/EstadoCarga.jsx, Esqueleto.jsx, ErrorBoundary.jsx
// y AvisoConexion.jsx): el texto de la franja de conexión, la hora de los datos dicha en palabras,
// si un error es de un módulo que no se pudo descargar y los títulos sin punto final.
// Regla de voz: nunca decir "tranquilo" ni "no hay datos" cuando lo cierto es "no hay red" o
// "la consulta falló"; se dice qué pasó y de cuándo es lo que se ve.
import { MESES_CORTOS, fechaPeru, hhmmPeru } from "./tiempo.js";

const DIA_MS = 86_400_000;

// Fecha (Date, ISO o milisegundos) -> "de las 19:11", "de ayer a las 19:11" o "del 16 dic a las
// 19:11", en hora de Perú. La una lleva artículo singular: "de la 01:05". Null si no hay fecha.
export function momentoDatos(fecha, ahora = Date.now()) {
  if (fecha == null || fecha === "") return null;
  const d = new Date(fecha);
  if (Number.isNaN(d.getTime())) return null;
  const hhmm = hhmmPeru(d);
  const las = hhmm.startsWith("01:") ? "la" : "las";
  const dia = fechaPeru(d);
  if (dia === fechaPeru(ahora)) return `de ${las} ${hhmm}`;
  if (dia === fechaPeru(Number(new Date(ahora)) - DIA_MS)) return `de ayer a ${las} ${hhmm}`;
  const [, m, dd] = dia.split("-").map(Number);
  return `del ${dd} ${MESES_CORTOS[m - 1]} a ${las} ${hhmm}`;
}

// Qué dice la franja de conexión (AvisoConexion):
//   sin red (enLinea === false)       "Sin conexión. Se muestra lo último que se recibió, de las 19:11."
//   con red, el último ciclo falló     "No se pudo actualizar. Datos de las 19:11."
//   todo bien                          null (no se muestra nada)
// `ultimoOk` es cuándo llegaron bien los datos por última vez (usePanorama); sin él no se inventa
// una hora. `enLinea` sin dar cuenta como con red: solo false es "sin red".
export function textoConexion({ enLinea, ultimoOk, fallando, ahora = Date.now() } = {}) {
  const momento = momentoDatos(ultimoOk, ahora);
  if (enLinea === false) {
    return {
      tipo: "sin_red",
      texto: momento
        ? `Sin conexión. Se muestra lo último que se recibió, ${momento}.`
        : "Sin conexión. Los datos se cargarán cuando vuelva la red.",
    };
  }
  if (fallando) {
    return {
      tipo: "fallo",
      texto: momento ? `No se pudo actualizar. Datos ${momento}.` : "No se pudieron cargar los datos.",
    };
  }
  return null;
}

// Error de un import() perezoso o de un chunk que no se pudo bajar: sin red al abrir una página
// que no se había visitado, o un despliegue nuevo con la pestaña abierta (el chunk viejo da 404).
// Mensajes de Chrome, Firefox, Safari, webpack y el precargador de Vite.
const RE_MODULO =
  /Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed|Loading (CSS )?chunk [\w-]+ failed|ChunkLoadError|Unable to preload CSS/i;

export function esErrorDeModulo(error) {
  if (!error) return false;
  const texto = typeof error === "string" ? error : `${error.name ?? ""} ${error.message ?? ""}`;
  return RE_MODULO.test(texto);
}

// Títulos y rótulos van sin punto final ("No hay reportes vigentes ahora"); los puntos
// suspensivos ("…" o "...") se quedan. Lo que no es texto pasa igual.
export function sinPuntoFinal(texto) {
  if (typeof texto !== "string") return texto;
  const t = texto.trimEnd();
  return /[^.]\.$/.test(t) ? t.slice(0, -1) : t;
}
