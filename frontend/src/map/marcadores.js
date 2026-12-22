import L from "leaflet";
import { glifoClave, svgDataUri } from "./iconos.js";
import { escapeHtml } from "./markers.js";
import { AVISO_ARO, NIVEL_HEX, PRONOSTICO_HEX, RIO_HEX, SOBRE_HEX, TINTA_HEX } from "./palette.js";
import { cifra } from "../lib/formato.js";

// Marcadores de las insignias de los avisos, de los discos del pronóstico y de los ríos (y los
// rombos de los desbordes pasados y los lugares de los avisos hidrológicos). Cada uno arma el HTML que
// dibuja estilos/mapa.css: las clases y las variables (--c, --g, --sobre) son las de ahí. El ícono de
// Leaflet de los .mkr mide 0x0 y el CSS dibuja alrededor del punto: así un cambio de tamaño por escala
// o un corrimiento del acomodo (map/acomodo.js: --dx, --dy) no descuadra el anclaje.
// El glifo va como imagen (<i class="glifo-img" data-g="lluvia">, map/iconos.js ESTILO_GLIFOS), no
// como SVG en línea: con ~380 marcadores a la vez, el navegador decodifica cada glifo una vez y lo
// reusa, en vez de volver a pintar cientos de trazos en cada zoom.
// `arriba`: dónde apunta el popup, justo encima del dibujo a escala local.
const icono = (html, arriba) => L.divIcon({ className: "", iconSize: [0, 0], iconAnchor: [0, 0], popupAnchor: [0, -arriba], html });
// .glifo-mono: el glifo de una sola tinta, la del texto (una máscara: estilos/mapa.css)
const glifoImg = (glifo, mono = false) => `<i class="glifo-img${mono ? " glifo-mono" : ""}" data-g="${glifoClave(glifo)}"></i>`;

// Nivel de un aviso de SENAMHI (2 amarillo, 3 naranja, 4 rojo) en la paleta (map/palette.js)
const NIVEL_AVISO = { 2: "aviso", 3: "alerta", 4: "emergencia" };

// Insignia: cuadrado de esquinas redondas del color del nivel con el glifo del fenómeno en la tinta
// que se lee encima (SOBRE_HEX: casi negro sobre el amarillo y el naranja, blanco sobre el rojo).
// Debajo, el chip ("24 h"; "2 avisos" si map/acomodo.js junta dos); vacío no se ve.
export function iconoInsignia({ glifo, nivel, chip = "" }) {
  const n = NIVEL_AVISO[nivel] ?? "sin_dato";
  return icono(
    `<div class="mkr mk-ins" style="--c:${AVISO_ARO[nivel] ?? NIVEL_HEX.sin_dato};--sobre:${SOBRE_HEX[n]}">` +
      `<div class="ins-cuerpo">${glifoImg(glifo, true)}</div><span class="ins-chip">${escapeHtml(chip)}</span></div>`,
    18
  );
}

// Disco de una localidad: blanco con el glifo del tiempo (punteado si SENAMHI dice "tendencia a");
// cuando no cabe es un punto del color de su clase (--c). clase: lluvia | tormenta | nieve | seco.
export function iconoLocalidad({ glifo, clase, tono = clase, posible = false, nombre, temps }) {
  return icono(
    `<div class="mkr mk-loc loc-${clase}${posible ? " posible" : ""}" style="--c:${PRONOSTICO_HEX[tono] ?? PRONOSTICO_HEX.seco}">` +
      `<div class="loc-cuerpo">${glifoImg(glifo)}</div>` +
      `<span class="loc-rot">${escapeHtml(nombre)}<span class="t">${escapeHtml(temps)}</span></span></div>`,
    16
  );
}

// ---------------------------------------------------------------------------
// Ríos (layers/rios.js): disco blanco con aro del color del estado y una ola doble (lleno en alerta o
// emergencia), y un rótulo de dos líneas: el río; debajo su estado y, a escala local, su medida
// («Mashcón» / «Tranquilo 0,13 m³/s»). Mismo sistema que las insignias: ícono 0x0, el CSS dibuja
// alrededor del punto y el acomodo lo corre (--dx, --dy), lo deja como punto o le pone el rótulo.
// ---------------------------------------------------------------------------

// Estado de un río en el mapa (lib/lenguaje.js textoRio) en la paleta: "atento" es el amarillo
const NIVEL_RIO = { normal: "normal", atento: "aviso", alerta: "alerta", emergencia: "emergencia", sd: "sin_dato" };
const estadoValido = (estado) => (typeof NIVEL_RIO[estado] === "string" ? estado : "sd");
// La ola doble como imagen, una por estado, en la tinta del nivel (TINTA_HEX: se lee sobre el disco
// blanco; una imagen no puede usar currentColor). La comparten los ~130 discos de río en vez de
// llevar cada uno sus dos <path>.
const ola = (color) =>
  svgDataUri(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="${color}" stroke-width="2.4" stroke-linecap="round">` +
      '<path d="M3 9c3 3 5-2 9 0s5 2 9 0"/><path d="M3 15c3 3 5-2 9 0s5 2 9 0"/></svg>'
  );
export const OLA_URI = Object.fromEntries(Object.entries(NIVEL_RIO).map(([estado, nivel]) => [estado, ola(TINTA_HEX[nivel])]));
// La del disco lleno de un río fuerte, en lo que se lee sobre el relleno (SOBRE_HEX): la tinta naranja
// sobre el naranja no llega a 1,5:1.
export const OLA_SOBRE_URI = Object.fromEntries(Object.entries(NIVEL_RIO).map(([estado, nivel]) => [estado, ola(SOBRE_HEX[nivel])]));
// etiqueta corta del rótulo (lib/lenguaje.js textoRio da `estado`, `bajo` y `etiqueta`)
export const CORTA = { normal: "Tranquilo", atento: "Cerca de alerta", alerta: "En alerta", emergencia: "En emergencia", sd: "Sin nivel de alerta" };

const sinTildes = (s) => (s ?? "").normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
// "Mashcón" (la estación ya nombra al río) o "Marañón en Balsas"
export function nombreRio(c) {
  if (!c.rio) return c.estacion;
  return sinTildes(c.estacion).includes(sinTildes(c.rio)) ? c.estacion : `${c.rio} en ${c.estacion}`;
}

// Partes del rótulo de una estación (t = textoRio(c)): el valor solo se ve a escala local (CSS). El
// valor con coma decimal (lib/formato.js): { nombre: "Mashcón", estado: "Tranquilo", valor: "0,13 m³/s" }.
export function textoRotulo(c, t) {
  const estado =
    t.bajo && (t.estado === "alerta" || t.estado === "emergencia")
      ? "Río muy bajo"
      : t.estado === "sd" && c.valor == null
        ? "Sin medición"
        : CORTA[t.estado];
  const valor = c.valor != null ? `${cifra(c.valor, 2)} ${c.unidad}` : "";
  return { nombre: nombreRio(c), estado, valor };
}

// fuerte = en alerta o emergencia por crecida: el disco se llena del color del estado (con la ola en
// --sobre), el aro late tres veces y el rótulo va en una placa del mismo color, con el texto en --sobre.
// --g es la tinta del estado sobre blanco: la de la palabra del rótulo y la de la ola del disco blanco.
export function iconoRio({ estado, fuerte, rotulo }) {
  const e = estadoValido(estado);
  const nivel = NIVEL_RIO[e];
  return icono(
    `<div class="mkr mk-rio${fuerte ? " fuerte" : ""}" style="--c:${RIO_HEX[e]};--g:${TINTA_HEX[nivel]};--sobre:${SOBRE_HEX[nivel]}">` +
      `<div class="rio-cuerpo"><i class="glifo-img" style="background-image:url('${(fuerte ? OLA_SOBRE_URI : OLA_URI)[e]}')"></i></div>` +
      `<span class="rio-rot"><b>${escapeHtml(rotulo.nombre)}</b><span class="e">${escapeHtml(rotulo.estado)}` +
      (rotulo.valor ? ` <span class="v">${escapeHtml(rotulo.valor)}</span>` : "") +
      `</span></span></div>`,
    16
  );
}

// Desborde o daño pasado (layers/desbordes.js): rombo hueco en grafito con, al lado, cuántos junta
// ("×2") o, si es uno solo, su año ("’14", desde zoom 14). Mide 24x24; el contenido va en .inc, que el
// acomodo corre (--dx/--dy) si el rombo quedaría tapado, con una línea fina hasta su punto
// (.inc-linea). La clase va en el ícono para ocultarlo entero con el mapa alejado (estilos/mapa.css).
export function iconoIncidente({ anio, n = 1 }) {
  return L.divIcon({
    className: "mk-inc",
    iconSize: [24, 24],
    iconAnchor: [12, 12],
    popupAnchor: [0, -10],
    html:
      `<div class="inc"><span class="inc-linea"></span><span class="inc-rombo"></span>` +
      (n > 1 ? `<span class="inc-n">×${escapeHtml(n)}</span>` : `<span class="inc-anio">${escapeHtml(anio)}</span>`) +
      `</div>`,
  });
}

// Lugar que SENAMHI nombra en sus avisos del río (layers/zonasRio.js): punto oscuro con aro blanco
// y su nombre (desde zoom 14, estilos/mapa.css).
export function iconoLugar(nombre) {
  return L.divIcon({
    className: "mk-lugar",
    iconSize: [12, 12],
    iconAnchor: [6, 6],
    popupAnchor: [0, -8],
    html: `<span class="lug-punto"></span><span class="lug-rot">${escapeHtml(nombre)}</span>`,
  });
}
