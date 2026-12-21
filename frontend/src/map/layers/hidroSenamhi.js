import L from "leaflet";
import { Gauge } from "lucide-react";
import { getLatido } from "@/lib/queries";
import {
  FRESCO_SENAMHI_H, estadoHidroSenamhi, etiquetaHidroSenamhi, fichaHidroSenamhi, getHidroSenamhiActual, notaHidroSenamhi,
} from "@/lib/hidroSenamhi";
import { NIVEL_HEX } from "../palette";
import { SVG, markerIcon, popupHtml } from "../markers";
import { FUENTE_SENAMHI } from "../senamhi";
import { fallaPrincipal, fallasHidroSenamhi, notaCapa, notaConFallas } from "../saludCapas";

// Estaciones de río de SENAMHI (red hidrométrica, vista hidro_senamhi_actual; lib/hidroSenamhi.js): un
// disco por estación con el color del nivel que SENAMHI le da (normal, amarillo, naranja o rojo) si su
// lectura es de las últimas FRESCO_SENAMHI_H horas; si no (o si SENAMHI no da nivel), gris. No son
// alertas: en SIFEC solo hacen las veces de ANA cuando ANA no tiene una lectura fresca
// (backend/ingesta/titular.py). El popup dice la lectura con su unidad y su hora (o "solo nivel de
// alerta"), la tendencia, el umbral rojo, la anomalía, la fuente y el enlace al observatorio. Con el
// latido 'hidrometria' (map/saludCapas.js fallasHidroSenamhi) la nota dice si SIFEC no pudo leer la red.

// La estación que SENAMHI marca (con lectura fresca) va encima de las demás; las grises, debajo.
const Z_MARCA = { amarillo: 300, naranja: 400, rojo: 500 };
const Z_GRIS = -100;

export default {
  id: "hidroSenamhi",
  grupo: "Ríos y estaciones",
  label: "Estaciones de SENAMHI (ríos)",
  Icon: Gauge,
  defaultVisible: false,
  refreshMs: 5 * 60_000, // la red se lee cada hora; una lectura pasa a gris a las 3 h
  legend: [
    { color: NIVEL_HEX.normal, label: "Nivel normal según SENAMHI" },
    { color: NIVEL_HEX.aviso, label: "SENAMHI la marca en amarillo" },
    { color: NIVEL_HEX.alerta, label: "SENAMHI la marca en naranja" },
    { color: NIVEL_HEX.emergencia, label: "SENAMHI la marca en rojo" },
    { color: NIVEL_HEX.sin_dato, label: `Sin datos de las últimas ${FRESCO_SENAMHI_H} horas, o sin nivel de alerta` },
  ],
  fuente:
    "SENAMHI, red hidrométrica: el color es el nivel que SENAMHI le da a cada estación frente a sus umbrales. " +
    "No es un aviso hidrológico ni una alerta de SIFEC.",
  async load() {
    const [filas, latido] = await Promise.all([getHidroSenamhiActual(), getLatido().catch(() => null)]);
    const ahora = Date.now();
    return {
      // `fresca` va en los datos: cuando una lectura cumple 3 horas cambia la huella (MapView) y el
      // disco se vuelve a dibujar en gris
      estaciones: filas.map((f) => ({ ...f, fresca: estadoHidroSenamhi(f, ahora).fresca })),
      fallas: fallasHidroSenamhi(latido, { ahora }),
    };
  },
  render(group, { estaciones = [], fallas = [] } = {}) {
    const ahora = Date.now();
    for (const f of estaciones) {
      if (f.lat == null || f.lon == null) continue;
      const e = estadoHidroSenamhi(f, ahora);
      const etiqueta = etiquetaHidroSenamhi(f, ahora);
      L.marker([f.lat, f.lon], {
        icon: markerIcon(e.color, SVG.wave),
        keyboard: true,
        zIndexOffset: e.fresca ? Z_MARCA[e.nivel] ?? 0 : Z_GRIS,
        attribution: FUENTE_SENAMHI,
      })
        // el popup se arma al abrirlo, con la hora de ese momento ("de las 10:00", "sin datos recientes")
        .bindPopup(() => popupHtml(fichaHidroSenamhi(f, Date.now())))
        .on("add", (ev) => ev.target.getElement()?.setAttribute("aria-label", etiqueta))
        .addTo(group);
    }
    // con solo fallas menores (sin los valores de la hora, un nivel raro) la nota las dice, pero la
    // capa no se marca como caída: los niveles siguen valiendo
    return notaCapa(notaConFallas(notaHidroSenamhi(estaciones, ahora), fallas), fallaPrincipal(fallas) ? fallas : []);
  },
};
