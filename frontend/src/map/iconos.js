// Glifos del tiempo, en línea y a dos tintas: la nube en gris pizarra, el agua en azul, el sol y el rayo
// en ámbar. Los usan las insignias de los avisos, los discos del pronóstico, la franja de 3 días, los
// popups y las leyendas. Son constantes: nunca llevan datos de una fuente. Trazos de Lucide 0.454 (ISC),
// los mismos íconos del resto de la web, con el color por partes. Módulo puro: lo lee node --test.
//
// Tres formas de usar un glifo:
//   - glifoSvg(k): el SVG en línea, para los popups, la franja y las leyendas (pocos a la vez);
//   - como imagen (clase .glifo-img con data-g="<k>", map/marcadores.js): un data: URI que montarGlifos
//     deja una sola vez por glifo en una hoja de estilos (ESTILO_GLIFOS). Con ~380 marcadores a la vez,
//     el navegador decodifica cada glifo una vez y lo reusa;
//   - de un solo color (además .glifo-mono): el mismo dibujo como máscara, del color del texto; es el de
//     la insignia de un aviso, sobre el relleno de su nivel.
import { AGUA_HEX, PRONOSTICO_HEX } from "./palette.js";

export const ESTILO_ID = "sifec-estilo-glifos";

// el agua y el hielo, de la paleta (sigue siendo puro: palette.js no importa nada); la pizarra y el
// ámbar del trazo fino no tienen par en ella
const PIZARRA = "#5B6B7E"; // 5,5:1 sobre blanco
const AGUA = AGUA_HEX.base;
const AMBAR = "#C98A00"; // 3:1 sobre blanco: el amarillo de los niveles no se lee en un trazo fino
const HIELO = PRONOSTICO_HEX.nieve;

const s = (inner) =>
  `<svg viewBox="0 0 24 24" fill="none" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${inner}</svg>`;
const t = (color, ...trazos) => trazos.map((d) => `<path stroke="${color}" d="${d}"/>`).join("");

const NUBE_ABIERTA = "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242";
const GOTA = "M12 22a7 7 0 0 0 7-7c0-2-1-3.9-3-5.5s-3.5-4-4-6.5c-.5 2.5-2 4.9-4 6.5C6 11.1 5 13 5 15a7 7 0 0 0 7 7z";
const TERMOMETRO = "M20 4v10.54a4 4 0 1 1-4 0V4a2 2 0 0 1 4 0Z";

export const GLIFOS = {
  // avisos
  gota: s(t(AGUA, GOTA)),
  gota_rayo: s(t(AGUA, GOTA) + t(AMBAR, "m13 10.5-2.6 4h3.2L11 18.5")),
  copo: s(t(HIELO, "M12 2v20", "M2 12h20", "m20 16-4-4 4-4", "m4 8 4 4-4 4", "m16 4-4 4-4-4", "m8 20 4-4 4 4")),
  termometro: s(t(AMBAR, "M12 9a4 4 0 0 0-2 7.5", "M12 3v2", "m6.6 18.4-1.4 1.4", "M4 13H2", "M6.34 7.34 4.93 5.93") + t(PIZARRA, TERMOMETRO)),
  termometro_frio: s(t(HIELO, "M2 12h10", "M9 4v16", "m3 9 3 3-3 3", "M12 6 9 9 6 6", "m6 18 3-3 1.5 1.5") + t(PIZARRA, TERMOMETRO)),
  viento: s(t(PIZARRA, "M17.7 7.7a2.5 2.5 0 1 1 1.8 4.3H2", "M9.6 4.6A2 2 0 1 1 11 8H2", "M12.6 19.4A2 2 0 1 0 14 16H2")),
  // pronóstico por localidad
  sol: s(
    t(
      AMBAR, "M8 12a4 4 0 1 0 8 0a4 4 0 1 0-8 0", "M12 2v2", "M12 20v2", "m4.93 4.93 1.41 1.41", "m17.66 17.66 1.41 1.41", "M2 12h2", "M20 12h2",
      "m6.34 17.66-1.41 1.41", "m19.07 4.93-1.41 1.41"
    )
  ),
  sol_nube: s(
    t(AMBAR, "M12 2v2", "m4.93 4.93 1.41 1.41", "M20 12h2", "m19.07 4.93-1.41 1.41", "M15.947 12.65a4 4 0 0 0-5.925-4.128") +
      t(PIZARRA, "M13 22H7a5 5 0 1 1 4.9-6H13a3 3 0 0 1 0 6Z")
  ),
  nube: s(t(PIZARRA, "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z")),
  tendencia: s(t(PIZARRA, NUBE_ABIERTA) + t(AGUA, "M12 15v1", "M12 20v1")),
  lluvia: s(t(PIZARRA, NUBE_ABIERTA) + t(AGUA, "M16 14v6", "M8 14v6", "M12 16v6")),
  tormenta: s(t(PIZARRA, "M6 16.326A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 .5 8.973") + t(AMBAR, "m13 12-3 5h4l-3 5")),
  nieve: s(t(PIZARRA, NUBE_ABIERTA) + `<g stroke-width="2.4">${t(HIELO, "M8 15h.01", "M8 19h.01", "M12 17h.01", "M12 21h.01", "M16 15h.01", "M16 19h.01")}</g>`),
};

export const glifoSvg = (k) => GLIFOS[k] ?? GLIFOS.nube;
// la clave de un glifo que existe (para data-g del marcador)
export const glifoClave = (k) => (k in GLIFOS ? k : "nube");

// Un SVG suelto como data: URI para background-image. encodeURIComponent deja ' sin codificar; se
// codifica a mano para poder ir entre comillas en CSS.
export function svgDataUri(svg) {
  return `data:image/svg+xml;utf8,${encodeURIComponent(svg).replace(/'/g, "%27")}`;
}

// El glifo `k` como imagen (el mismo dibujo que glifoSvg, con el xmlns que pide un SVG suelto).
const imagenes = new Map();
export function glifoDataUri(k) {
  const clave = glifoClave(k);
  if (!imagenes.has(clave)) imagenes.set(clave, svgDataUri(GLIFOS[clave].replace("<svg ", '<svg xmlns="http://www.w3.org/2000/svg" ')));
  return imagenes.get(clave);
}

// Hoja de estilos con una línea por glifo: como imagen y, con .glifo-mono, como máscara.
export const ESTILO_GLIFOS = Object.keys(GLIFOS)
  .map((k) => {
    const url = `url("${glifoDataUri(k)}")`;
    return `.glifo-img[data-g="${k}"]{background-image:${url}}.glifo-mono[data-g="${k}"]{-webkit-mask-image:${url};mask-image:${url}}`;
  })
  .join("\n");

// Monta esa hoja una vez, antes de dibujar cualquier marcador (main.jsx).
export function montarGlifos(doc = document) {
  if (doc.getElementById(ESTILO_ID)) return;
  const estilo = doc.createElement("style");
  estilo.id = ESTILO_ID;
  estilo.textContent = ESTILO_GLIFOS;
  doc.head.appendChild(estilo);
}
