import L from "leaflet";
import { Megaphone, Thermometer } from "lucide-react";
import { getAvisosVigentes, getLatido } from "@/lib/queries";
import { fechaPeru } from "@/lib/tiempo";
import { dentroDe } from "@/lib/geo";
import { fechaDeOpcion } from "@/lib/pronostico";
import { claveAviso, glifoAviso, temaAviso, tooltipAviso } from "@/lib/avisoTexto";
import { iconoInsignia } from "../marcadores";
import { opcionesPopup, popupAvisos } from "../popups";
import { AVISO_ARO } from "../palette";
import { FUENTE_SENAMHI } from "../senamhi";
import { avisosSinConfirmar, fallasCapa, notaCapa, notaConFallas, notaSinAvisos } from "../saludCapas";

// Avisos oficiales de SENAMHI como áreas sombreadas, en dos capas con la misma carga y el mismo dibujo:
//   avisos       los de lluvia (también el de lluvia acumulada en 24 h) y los de tipo desconocido;
//                encendida de entrada
//   avisosClima  los de calor, frío (heladas, friaje) y viento; apagada de entrada, para que sus
//                áreas no tapen las de lluvia. El nivel de tu zona no los mira: de los avisos, solo
//                cuentan los de lluvia (lib/zonaAhora.js).
// Los trae el worker (tarea 'avisos') a la tabla aviso_senamhi; los polígonos van simplificados, así
// que se rotulan como "basado en el aviso de SENAMHI" y enlazan al aviso original (lo piden sus
// términos de uso).
//
// El relleno va en un pane por nivel (aviso2, aviso3, aviso4) con la transparencia en el pane y
// no en cada área: dos avisos amarillos que se superponen no se ven naranja. Encima, el borde de
// 1,5 px del color del nivel y, por cada parte grande de cada aviso, una insignia (cuadrado del color
// del nivel con el glifo del fenómeno) que acomoda map/acomodo.js; sin la migración de íconos
// (anclas) no hay insignias. Los colores son los de la paleta (map/palette.js AVISO_ARO).
const NIVELES = {
  2: { nombre: "amarillo", label: "Amarillo (nivel 2 de 4)" },
  3: { nombre: "naranja", label: "Naranja (nivel 3 de 4)" },
  4: { nombre: "rojo", label: "Rojo (nivel 4 de 4, el más grave)" },
};

// Selector de día compartido con el pronóstico (vinculo "dia": elegir uno cambia los dos).
export const OPCIONES_DIA = {
  etiqueta: "Día",
  valores: [
    { valor: "ahora", etiqueta: "Hoy" },
    { valor: "manana", etiqueta: "Mañana" },
    { valor: "pasado", etiqueta: "Pasado mañana" },
  ],
  defecto: "ahora",
  vinculo: "dia",
};
const PARA = { ahora: "hoy", manana: "mañana", pasado: "pasado mañana" };

// Un aviso de varios días trae un mapa por día: se muestran los que rigen en algún momento del
// día elegido (en hora de Perú) desde ahora. "Hoy" incluye uno que empieza más tarde hoy.
function ventana(opcion, ahora = Date.now()) {
  const inicio = Date.parse(`${fechaDeOpcion(opcion, ahora)}T00:00:00-05:00`);
  return { desde: Math.max(inicio, ahora), hasta: inicio + 86_400_000 };
}

const TEMAS = { lluvia: "de lluvia", calor: "de calor", frio: "de frío", viento: "de viento", otro: "de otro tipo" };

// Qué insignia gana un lugar: el nivel más alto; en el mismo nivel, la de lluvia antes que las de
// temperatura y viento (con las dos capas encendidas la lluvia no queda tapada), el aviso
// meteorológico antes que el de 24 h y la parte más grande primero.
const BASE_PRIORIDAD = { 4: 1000, 3: 900, 2: 800 };
const prioridad = (a, ancla) =>
  BASE_PRIORIDAD[a.nivel] +
  (temaAviso(a) === "lluvia" ? 50 : 0) +
  (a.tipo === "lluvia24h" ? 0 : 25) +
  Math.min(24, Math.log10(1 + (ancla.km2 ?? 0)) * 4);

// Borde exterior de la parte `parte` (desde 1) del MultiPolygon, en el mismo orden que las anclas.
function anilloDe(g, parte) {
  if (g?.type === "MultiPolygon") return g.coordinates[parte - 1]?.[0] ?? null;
  if (g?.type === "Polygon" && parte === 1) return g.coordinates[0];
  return null;
}

// Uno por aviso (el de nivel más alto), del más alto al más bajo; en el mismo nivel, primero la
// lluvia (como en la maqueta) y el meteorológico (que trae más detalle) antes que el de 24 h.
const es24h = (a) => (a.tipo === "lluvia24h" ? 1 : 0);
const noEsLluvia = (a) => (temaAviso(a) === "lluvia" ? 0 : 1);
function unoPorAviso(filas) {
  const porClave = new Map();
  for (const a of filas) {
    const k = claveAviso(a);
    if (!porClave.has(k) || porClave.get(k).nivel < a.nivel) porClave.set(k, a);
  }
  return [...porClave.values()].sort((x, y) => y.nivel - x.nivel || noEsLluvia(x) - noEsLluvia(y) || es24h(x) - es24h(y));
}

// Lo que dejó dibujado cada capa de avisos, por mapa: al tocar un área se listan los avisos de las
// dos capas encendidas que cubren ese punto (como cuando eran una sola), con sus días.
const dibujado = new WeakMap(); // map -> Map(id de la capa -> { group, lista, mapas })
function aLaVista(map) {
  const capas = [...(dibujado.get(map)?.values() ?? [])].filter((d) => map.hasLayer(d.group));
  return { lista: capas.flatMap((d) => d.lista), mapas: new Map(capas.flatMap((d) => [...d.mapas])) };
}

// Una sola consulta para las dos capas (lib/queries.js la guarda: la segunda recibe la misma
// promesa), y cada capa se queda con sus temas: así la huella de MapView no cambia por los avisos de
// la otra. Con el latido del worker: si el lector de avisos falló, la nota no dice "No hay avisos"
// (las fallas son textos cortos: la huella cambia solo si cambia lo que dicen); sin latido de los
// avisos (no se pudo pedir o la tarea no corrió), tampoco lo afirma. `fuentes`: la clave de
// map/saludCapas.js (la capa de temperatura y viento no repite la falla del aviso de 24 h).
const cargar = (fuentes, temas) => () =>
  Promise.all([getAvisosVigentes(), getLatido().catch(() => null)]).then(([avisos, latido]) => ({
    avisos: (avisos ?? []).filter((a) => temas.includes(temaAviso(a))),
    fallas: fallasCapa(latido, fuentes),
    sinConfirmar: avisosSinConfirmar(latido),
  }));

// El dibujo de una capa de avisos; `de` dice de qué son en la nota sin avisos ("de lluvia").
const dibujar = (id, { temas, de }) =>
  function render(group, { avisos, fallas = [], sinConfirmar = false }, { opcion, map, acomodo }) {
    const hoy = fechaPeru();
    const { desde, hasta } = ventana(opcion);
    const lista = avisos.filter(
      (a) => a.geojson && NIVELES[a.nivel] && Date.parse(a.inicio) < hasta && Date.parse(a.fin) > desde
    );
    // cuántos días (mapas) tiene cada aviso, para "(día 1 de 2)"
    const mapas = new Map();
    for (const a of avisos) mapas.set(claveAviso(a), Math.max(mapas.get(claveAviso(a)) ?? 0, a.mapa ?? 1));
    if (!dibujado.has(map)) dibujado.set(map, new Map());
    dibujado.get(map).set(id, { group, lista, mapas });
    const abrir = (latlng, filas, offset) => {
      const todos = aLaVista(map).mapas;
      const ctx = { hoy, mapasDe: (a) => todos.get(claveAviso(a)) ?? mapas.get(claveAviso(a)) ?? 1 };
      L.popup({ ...opcionesPopup(map, { acento: filas[0].nivel }), ...(offset ? { offset } : {}) })
        .setLatLng(latlng)
        .setContent(popupAvisos(filas, ctx))
        .openOn(map);
    };

    for (const a of lista) {
      const color = AVISO_ARO[a.nivel];
      L.geoJSON(a.geojson, {
        pane: `aviso${a.nivel}`,
        attribution: FUENTE_SENAMHI,
        style: { stroke: false, fillColor: color, fillOpacity: 1 },
      })
        // en el punto tocado: todos los avisos a la vista (de las dos capas) que lo cubren
        .on("click", (e) => {
          const aqui = unoPorAviso(aLaVista(map).lista.filter((x) => dentroDe(e.latlng.lng, e.latlng.lat, x.geojson)));
          abrir(e.latlng, aqui.length ? aqui : [a]);
        })
        .addTo(group);
      L.geoJSON(a.geojson, { pane: "avisoBorde", interactive: false, style: { color, weight: 1.5, opacity: 1, fill: false } }).addTo(group);
    }

    for (const a of lista) {
      const glifo = glifoAviso(a);
      if (!glifo || !Array.isArray(a.anclas)) continue;
      const tooltip = tooltipAviso(a, { hoy });
      const chip = a.tipo === "lluvia24h" ? "24 h" : "";
      for (const ancla of a.anclas) {
        if (ancla?.lat == null || ancla?.lon == null) continue;
        const meta = {
          tipo: "insignia",
          prioridad: prioridad(a, ancla),
          clave: claveAviso(a),
          fila: a,
          anillo: anilloDe(a.geojson, ancla.parte),
          radioKm: ancla.radio_km ?? 0,
          mayor: Boolean(ancla.mayor),
          chip,
          tooltip,
          juntos: [],
        };
        // aria-label y no title: el title del navegador se encimaría con el tooltip
        const m = L.marker([ancla.lat, ancla.lon], {
          icon: iconoInsignia({ glifo, nivel: a.nivel, chip }),
          keyboard: true,
          zIndexOffset: 800 + a.nivel * 10,
        })
          .bindTooltip(tooltip, { className: "tip", direction: "top", offset: [0, -26] })
          .on("add", (e) => e.target.getElement()?.setAttribute("aria-label", e.target.getTooltip()?.getContent() ?? tooltip))
          .on("click", (e) => {
            // el popup sale sobre la insignia, también si el acomodo la corrió
            const { dx = 0, dy = 0 } = meta.corrido ?? {};
            const p = map.latLngToContainerPoint(e.target.getLatLng()).add([dx, dy]);
            const otros = unoPorAviso(meta.juntos.map((j) => j.fila)).filter((f) => claveAviso(f) !== meta.clave);
            abrir(map.containerPointToLatLng(p), [a, ...otros], [0, -20]);
          })
          .addTo(group);
        acomodo?.registrar(m, meta);
      }
    }

    const para = PARA[opcion] ?? "hoy";
    if (!lista.length) return notaCapa(notaSinAvisos(para, fallas, { sinConfirmar, de }), fallas);
    // por tema: el rojo de la costa puede ser de temperatura y no de lluvia
    const partes = temas.flatMap((clave) => {
      const deTema = lista.filter((a) => temaAviso(a) === clave);
      if (!deTema.length) return [];
      const n = new Set(deTema.map(claveAviso)).size;
      const peor = NIVELES[Math.max(...deTema.map((a) => a.nivel))].nombre;
      return [`${n} ${TEMAS[clave]} (el más alto, ${peor})`];
    });
    const enTemas = partes.length > 1 ? `${partes.slice(0, -1).join(", ")} y ${partes[partes.length - 1]}` : partes[0];
    return notaCapa(notaConFallas(`Avisos para ${para}: ${enTemas}. Toca un área o un ícono para ver de qué trata.`, fallas), fallas);
  };

// Leyenda: el área por nivel (con el borde de 1,5 px del mapa) y la insignia de cada fenómeno (de
// muestra, en amarillo).
const AREAS = [2, 3, 4].map((n) => ({ color: AVISO_ARO[n], label: NIVELES[n].label, zona: true, ancho: 1.5 }));
const muestraInsignia = (glifo, label) => ({ forma: "insignia", glifo, color: AVISO_ARO[2], label });

const TEMAS_LLUVIA = ["lluvia", "otro"];
const TEMAS_CLIMA = ["calor", "frio", "viento"];

export default {
  id: "avisos",
  grupo: "Alertas y avisos",
  label: "Avisos de lluvia de SENAMHI",
  Icon: Megaphone,
  insignia: "Oficial",
  defaultVisible: true,
  refreshMs: 15 * 60_000,
  opciones: OPCIONES_DIA,
  legend: [
    ...AREAS,
    muestraInsignia("gota", "Lluvia: puede llover en algún momento en la zona"),
    muestraInsignia("gota_rayo", "Lluvia con rayos en toda la zona (habitual en sierra y selva)"),
    muestraInsignia("copo", "Nevada en las partes altas"),
  ],
  fuente:
    "Áreas basadas en los avisos oficiales de SENAMHI (simplificadas). El ícono marca la zona del aviso, no el lugar " +
    "exacto donde lloverá; si solo ves la gota, abre el aviso: puede mencionar rayos para una parte. Los avisos de " +
    "calor, frío y viento están en «Avisos de temperatura y viento».",
  load: cargar("avisos", TEMAS_LLUVIA),
  render: dibujar("avisos", { temas: TEMAS_LLUVIA, de: "de lluvia" }),
};

export const avisosClima = {
  id: "avisosClima",
  grupo: "Alertas y avisos",
  label: "Avisos de temperatura y viento",
  Icon: Thermometer,
  insignia: "Oficial",
  defaultVisible: false,
  refreshMs: 15 * 60_000,
  opciones: OPCIONES_DIA,
  legend: [
    ...AREAS,
    muestraInsignia("termometro", "Calor"),
    muestraInsignia("termometro_frio", "Frío o heladas"),
    muestraInsignia("viento", "Viento"),
  ],
  fuente:
    "Áreas basadas en los avisos oficiales de SENAMHI de calor, frío (heladas o friaje) y viento (simplificadas). " +
    "El ícono marca la zona del aviso. No cambian el nivel de tu zona: de los avisos de SENAMHI, ese nivel solo usa " +
    "los de lluvia.",
  load: cargar("avisosClima", TEMAS_CLIMA),
  render: dibujar("avisosClima", { temas: TEMAS_CLIMA, de: "de calor, frío ni viento" }),
};
