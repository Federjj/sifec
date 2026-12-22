import L from "leaflet";
import { tintaSobre } from "../lib/reportTypes.js";

// Íconos de los marcadores redondos (estaciones de SENAMHI: estilos/mapa.css .mk) y de las gotas de
// los reportes de vecinos (.mkpin), y el HTML de los popups simples. Los SVG son constantes internas,
// nunca datos: todo lo que venga de una fuente o de un usuario pasa por escapeHtml(). El trazo es
// currentColor: markerIcon pone el color que más contrasta con el relleno (blanco, o #1F2937 sobre los
// rellenos claros: el celeste de las estaciones de lluvia y el verde, el amarillo, el naranja y el gris
// de los niveles, donde el blanco queda en 3,2:1 o menos y el gris oscuro pasa de 4,6:1).
const svg = (d) =>
  `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${d}</svg>`;

export const SVG = {
  station: svg('<circle cx="12" cy="10" r="3"/><path d="M12 21s7-6 7-11a7 7 0 1 0-14 0c0 5 7 11 7 11z"/>'),
  wave: svg('<path d="M3 12c3 3 5-2 9 0s5 2 9 0"/>'),
  // reportes ciudadanos (ids de lib/reportTypes.js)
  inundacion: svg('<path d="M12 22a7 7 0 0 0 7-7c0-5-7-13-7-13S5 10 5 15a7 7 0 0 0 7 7z"/>'),
  huayco: svg('<path d="M3 20h18L14 6l-4 7-3-3z"/>'),
  lluvia_intensa: svg('<path d="M8 19v2m4-3v3m4-4v2M18 15a4 4 0 0 0-1-7.9A6 6 0 1 0 6 13"/>'),
  via_bloqueada: svg('<path d="M4 19 20 5M4 5l16 14"/>'),
  atasco: svg('<path d="M5 17h14v-4l-2-5H7l-2 5z"/><circle cx="8" cy="17" r="1.5"/><circle cx="16" cy="17" r="1.5"/>'),
  bache: svg('<ellipse cx="12" cy="14" rx="8" ry="4"/><path d="M8 13l2 1 3-2 3 2"/>'),
  accidente: svg('<path d="M12 3 2 20h20z"/><path d="M12 10v4m0 3h.01"/>'),
  otro: svg('<path d="M12 5v9m0 4h.01"/>'),
};

const ESCAPES = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };

export function escapeHtml(valor) {
  return String(valor ?? "").replace(/[&<>"']/g, (c) => ESCAPES[c]);
}

// Marcador redondo con ícono (estaciones, 24 px; con el mapa alejado el CSS lo achica, el mismo
// factor que map/acomodo.js ESCALA_MK) o gota (reportes), con el ícono en el color que más contrasta
// con `color` (lib/reportTypes.js tintaSobre). El tamaño lo pone el CSS; aquí, el mismo para Leaflet.
export function markerIcon(color, icono, { forma = "circulo" } = {}) {
  const html = (clase) => `<div class="${clase}" style="background:${color};color:${tintaSobre(color)}">${icono}</div>`;
  if (forma === "gota") {
    // un cuadrado de 28 px con la esquina de abajo a la izquierda en punta, girado -45 grados: la
    // punta queda 20 px debajo de su centro, justo sobre el punto
    return L.divIcon({ className: "", html: html("mkpin"), iconSize: [28, 28], iconAnchor: [14, 34], popupAnchor: [0, -30] });
  }
  return L.divIcon({ className: "", html: html("mk"), iconSize: [24, 24], iconAnchor: [12, 12], popupAnchor: [0, -12] });
}

// Solo enlaces https (los que vienen de una fuente, p. ej. la página de un aviso).
export function enlaceSeguro(href) {
  try {
    return new URL(href).protocol === "https:" ? href : null;
  } catch {
    return null;
  }
}

// Popup con título, contexto, una frase en lenguaje claro, filas etiqueta/valor, una
// nota (qué hacer; o varias, como lista) y un enlace opcional a la fuente. Todo se escapa.
export function popupHtml({ title, meta = [], resumen, filas = [], nota, enlace }) {
  const m = meta.filter(Boolean).map(escapeHtml).join(" · ");
  const f = filas
    .filter(([, v]) => v != null && v !== "")
    .map(([k, v]) => `<dt>${escapeHtml(k)}</dt><dd>${escapeHtml(v)}</dd>`)
    .join("");
  return (
    `<div class="pop"><h4>${escapeHtml(title)}</h4>` +
    (m ? `<div class="meta">${m}</div>` : "") +
    (resumen ? `<p class="resumen">${escapeHtml(resumen)}</p>` : "") +
    (f ? `<dl class="filas">${f}</dl>` : "") +
    [nota].flat().filter(Boolean).map((n) => `<p class="nota">${escapeHtml(n)}</p>`).join("") +
    (enlace && enlaceSeguro(enlace.href)
      ? `<p class="nota"><a href="${escapeHtml(enlace.href)}" target="_blank" rel="noopener noreferrer">${escapeHtml(enlace.texto)}</a></p>`
      : "") +
    `</div>`
  );
}
