import { cifra } from "../lib/formato.js";
import { estacionesDelRio, etiquetaHidroSenamhi, estadoHidroSenamhi, fichaHidroSenamhi } from "../lib/hidroSenamhi.js";
import { unidadRio } from "../lib/lenguaje.js";

// Cómo se ve el trazo de un río (layers/rios.js; estilos/mapa.css: .rio-luz y .rio-cauce). Módulo puro:
// luzRio.test.js.
//
// La luz va debajo del halo y toma el color del nivel de la zona del río (lib/zonaRio.js estadoZona:
// atentos, alerta, emergencia; sin señales no hay luz). Solo late mientras el río tiene un aviso vigente
// (un aviso hidrológico de SENAMHI o un aviso de lluvia sobre su cuenca): eso es lo "vivo". Con señales
// que no son avisos (lluvia ya medida, el río cerca de su nivel de alerta según ANA) queda quieta, del
// mismo color, con la clase `sin-aviso` (mapa.css: opacidad fija de 0,4; con prefers-reduced-motion
// todas quedan quietas en 0,45).
const AVISOS = new Set(["hidro", "aviso_lluvia"]);

export const conAvisoVigente = (senales) => (senales ?? []).some((s) => AVISOS.has(s?.clave));

// "rio-luz n-alerta" (+ " sin-aviso") (+ " " + extra), o null si la zona no tiene señales.
export function claseLuz(nivel, senales, extra = "") {
  if (!nivel || nivel === "sin_senales") return null;
  return ["rio-luz", `n-${nivel}`, conAvisoVigente(senales) ? null : "sin-aviso", extra || null].filter(Boolean).join(" ");
}

// El estado con que se pinta el cauce (map/palette.js CAUCE_HEX): el de su estación o su aviso
// (lib/zonaRio.js estadoCauce), salvo que la última lectura de ANA sea vieja (estadoZona.vieja: de hace
// más de VENTANA_CON_DATO_H horas, ya no dice cómo está el río): entonces "sd", gris. Una lectura vieja de
// alerta o de emergencia y un aviso hidrológico conservan su color: un naranja o un rojo no se apaga sin
// decir nada (el tooltip y el popup dicen de cuándo es la lectura).
export function estadoTrazo(cauce, vieja = false) {
  const estado = cauce?.estado ?? "sd";
  if (!vieja || cauce?.porAviso || estado === "alerta" || estado === "emergencia") return estado;
  return "sd";
}

// ---------------------------------------------------------------------------
// Ríos sin estación de ANA medidos por SENAMHI (rio_cauce_mapa.estaciones_senamhi): el trazo va en gris
// (el nivel de la red hidrométrica de SENAMHI no es una alerta, lib/hidroSenamhi.js) y lleva la lectura
// de su estación en el nombre sobre la línea y en el tooltip.
// ---------------------------------------------------------------------------

const MARGEN_CAJA = 0.1; // grados (~11 km): una estación junto a la punta del trazo queda dentro
const codigo = (c) => String(c ?? "").trim().toUpperCase();
const enCaja = (f, [o, s, e, n]) => {
  if (f?.lat == null || f?.lon == null) return false;
  const lat = Number(f.lat);
  const lon = Number(f.lon);
  return lon >= o - MARGEN_CAJA && lon <= e + MARGEN_CAJA && lat >= s - MARGEN_CAJA && lat <= n + MARGEN_CAJA;
};

// Las estaciones de la red hidrométrica (filas de hidro_senamhi_actual) que miden el trazo: las de
// fila.estaciones_senamhi, por código; si ninguna está en la red, las del mismo río dentro de la caja del
// trazo [oeste, sur, este, norte] (el código del catálogo no siempre es el de la red: el Pampas). [] si no hay.
// Las usa también la capa de zonas (lib/zonaAhora.js senamhiDeZona).
export function estacionesSenamhiDelTrazo(fila, filasHidro = [], caja = null) {
  const filas = (filasHidro ?? []).filter(Boolean);
  const codigos = new Set((fila?.estaciones_senamhi ?? []).map(codigo));
  const cand = filas.filter((f) => codigos.has(codigo(f.codigo)));
  if (!cand.length && caja && fila?.rio) return estacionesDelRio(filas, fila.rio).filter((f) => enCaja(f, caja));
  return cand;
}

// La estación que mide el trazo (estacionesSenamhiDelTrazo): de varias, la de lectura más nueva; null si no hay.
export function estacionSenamhiDelTrazo(fila, filasHidro = [], caja = null) {
  const cand = estacionesSenamhiDelTrazo(fila, filasHidro, caja);
  if (!cand.length) return null;
  const t = (f) => Date.parse(f.fecha_hora ?? "") || 0;
  return cand.reduce((a, b) => (t(b) > t(a) ? b : a));
}

// Tooltip del trazo: «Río Pampas · SENAMHI, Puente Pampas: 45,2 m³/s, hoy 10:00 · nivel normal según
// SENAMHI» (o «… · sin datos recientes», «… · SENAMHI la marca en amarillo»). Sin lectura en la red:
// «Río Vichaycocha · SIFEC no tiene una lectura reciente de su estación de SENAMHI».
export function tooltipSoloSenamhi(fila, filaHidro, ahora = new Date()) {
  const nombre = fila?.nombre || "Este río";
  if (!filaHidro) return `${nombre} · SIFEC no tiene una lectura reciente de su estación de SENAMHI`;
  const ficha = fichaHidroSenamhi(filaHidro, ahora);
  const lectura = ficha.filas.find(([k]) => k === "Lectura")?.[1];
  // lo que marca SENAMHI, con las mismas palabras que el marcador de la estación (va después de ": ")
  const etiqueta = etiquetaHidroSenamhi(filaHidro, ahora);
  const estado = etiqueta.slice(etiqueta.lastIndexOf(": ") + 2);
  return `${nombre} · SENAMHI, ${ficha.title}${lectura ? `: ${lectura}` : ""} · ${estado}`;
}

// El nombre sobre la línea: «Río Pampas · 45,2 m³/s (SENAMHI)» con una lectura fresca y con valor; si
// no, solo el nombre (una cifra vieja escrita en el mapa se leería como de ahora).
export function rotuloSoloSenamhi(fila, filaHidro, ahora = new Date()) {
  const nombre = fila?.nombre || "";
  if (!filaHidro || filaHidro.valor == null || !estadoHidroSenamhi(filaHidro, ahora).fresca) return nombre;
  const u = unidadRio(filaHidro.unidad);
  return `${nombre} · ${cifra(filaHidro.valor, 2)}${u ? ` ${u}` : ""} (SENAMHI)`;
}
