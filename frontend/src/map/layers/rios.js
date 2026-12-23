import L from "leaflet";
import { Waves } from "lucide-react";
import {
  getCauceRio, getCaucesRios, getCaudales, getLatido, getRiosVigilados, getSenalesCauces, getSenalesRio, getUltimaLecturaCaudal, getZonasRio,
} from "@/lib/queries";
import { ultimaLecturaCaudal } from "@/lib/consultasRio";
import { DESDE_TELEFONOS, cuandoLectura, deTelefonos, etiquetaEstacion, fuenteLectura, lecturaRio, textoRio } from "@/lib/lenguaje";
import { avisoEsDeEstacion, caudalDelRio, diaHora, estacionDeAviso, estadoCauce, estadoZona, notaCuenca, ultimasSinFila } from "@/lib/zonaRio";
import {
  GEOMETRIAS, ROTULOS_DESDE, aLatLngs, aligerar, avisosDe, cajaConMargen, detallePorZoom, elegirRotulados, emparejarCauces,
  enVista, esFuerte, estadoRio, extenderTramo, guardarDetalle, latLngsTramo, lecturasDelCauce, licenciaCorta, lista, notaCauces,
  textosSinLectura, tramoCubre,
} from "@/lib/cauces";
import { NOTA_SIMULACION, conSimulacion, simularCauce } from "@/lib/simulacion";
import {
  estadoHidroSenamhi, fichaHidroSenamhi, fichaSinEstacion, getHidroSenamhiActual, notaSinEstacion, sinEstacionDeMedicion,
  tooltipSinEstacion,
} from "@/lib/hidroSenamhi";
import { cifra } from "@/lib/formato";
import { VENTANA_CON_DATO_H, capturaMasNueva } from "@/lib/salud";
import { diaLegible } from "@/lib/tiempo";
import { AGUA_HEX, CAUCE_HEX, RIO_HEX, ZONA_HEX } from "../palette";
import { enlaceSeguro, escapeHtml, popupHtml } from "../markers";
import { iconoRio, textoRotulo } from "../marcadores";
import { rotuloLinea } from "../rotuloLinea";
import { claseLuz, estacionSenamhiDelTrazo, estadoTrazo, rotuloSoloSenamhi, tooltipSoloSenamhi } from "../luzRio";
import { anaUltimaCapa, corteLargoCapa, fallasCapa, notaCapa, notaConFallas } from "../saludCapas";

// Estaciones de río de ANA (vista caudal_actual) como discos con rótulo «Mashcón · Tranquilo
// 0,13 m³/s» que acomoda map/acomodo.js (en alerta o emergencia el aro late y siempre se ven), y
// los ríos vigilados (vista rio_vigilado_mapa, primero el Mashcón) resaltados: una línea fina de
// tinta de agua (map/palette.js CAUCE_HEX: azul si está tranquilo; si no, el color de su estación)
// con un borde blanco de 1 px (el halo), afluentes más finos y claros, el nombre escrito sobre la
// línea (desde zoom 13) y el límite de la faja marginal de ANA (desde zoom 14). Los grosores por
// zoom los pone estilos/mapa.css ([data-zoom-banda], MapView; los de aquí son de respaldo). Sin las
// vistas de los ríos vigilados (migración pendiente) quedan solo las estaciones.
// Con la última lectura de ANA vieja (más de VENTANA_CON_DATO_H horas, lib/zonaRio.js estadoZona.vieja)
// el trazo va en gris, salvo que esa lectura sea de alerta o de emergencia o que rija un aviso
// hidrológico (map/luzRio.js estadoTrazo): el tooltip y el popup dicen de cuándo es la última.
// Con un aviso hidrológico de SENAMHI para un río vigilado (vista rio_senal) más alto que lo que
// mide ANA, el cauce y el disco toman el color del aviso y lo dicen, con la cifra de ANA y su hora
// al lado (lib/zonaRio.js estadoCauce): así no se ve la zona roja y el río "tranquilo".
// Su disco tiene más prioridad en el acomodo que el de una estación cualquiera (más aún con
// señales en su zona) y, si choca, se corre a un lado en vez de quedar como punto.
//
// Ríos del país (vista rio_cauce_mapa, ~100 ríos con trazo de ANA - GeoSNIRH; lib/cauces.js): cada
// río con estación de ANA va resaltado igual que el Mashcón (halo blanco y cauce del color de la
// peor de sus estaciones o, si es más alto, del aviso hidrológico de SENAMHI de rio_cauce_senal),
// con su popup y el nombre sobre la línea. El Mashcón no se dibuja dos veces (rio_vigilado manda)
// y un río sin trazo no se inventa (queda su disco; la nota lo cuenta). Por rendimiento:
//   - de una vez llega el trazo de ~50 m de todos (cauce_lejos, ~750 KB, 35 000 vértices); el fino
//     (~6 m) se pide por río solo para los que están a la vista desde zoom 13 (getCauceRio) y se
//     vuelve al de ~50 m al alejarse;
//   - las geometrías no viajan con los datos de la capa (lib/cauces.js aligerar: MapView saca una
//     huella JSON de ellos y los 750 KB la pasarían de largo);
//   - con el mapa en vista país (zoom 6 o menos, [data-escala="pais"]) los ríos que no están en alerta
//     ni emergencia van en una línea azul clara y fina, sin halo, y solo los demás conservan su color
//     (CSS);
//   - el nombre se escribe solo para los ríos a la vista, desde zoom 10 y hasta 8 a la vez (primero
//     los que están en alerta o emergencia, después los de tramo visible más largo), sobre el tramo
//     visible (no sobre los 1700 km del Marañón), y no se rehace si tras un arrastre el tramo
//     rotulado sigue cubriendo lo visible.
// Un río medido solo por SENAMHI (sin estación de ANA, con estación de SENAMHI: Chilete, Ocoña,
// Pampas...) siempre se dibuja: en gris, porque el nivel de la red hidrométrica de SENAMHI no es una
// alerta (lib/hidroSenamhi.js), con la lectura de su estación (vista hidro_senamhi_actual; map/luzRio.js
// estacionSenamhiDelTrazo) en el nombre sobre la línea (si es fresca), en el tooltip y en el popup. Con
// un aviso hidrológico vigente toma el color del aviso, como los demás.
// Un trazo sin ninguna estación de medición (ni de ANA ni de SENAMHI: el Moche para Trujillo, el Reque
// para Chiclayo, el Huatanay para el Cusco) va siempre en gris punteado (.sin-estacion, estilos/mapa.css),
// nunca del color de un nivel: se nombra y su popup dice que no tiene estación de medición, así que SIFEC
// no puede decir si está tranquilo o crecido (lib/hidroSenamhi.js fichaSinEstacion). Si igual rige un
// aviso hidrológico para el río, lo dicen la luz de su zona debajo de la línea, el tooltip y el popup.
// Un aviso hidrológico es de UNA estación (su título la nombra: "... - ESTACIÓN SAN REGIS"): el
// trazo del río lleva su color y lo explica, pero el disco y el rótulo de una estación de ANA solo
// dicen "Aviso" si el aviso es de esa misma estación (lib/zonaRio.js avisoEsDeEstacion). Antes el
// aviso de San Regis (Loreto) teñía también Balsas y Corral Quemado (Cajamarca, a cientos de km,
// tranquilos): 13 estaciones en naranja sin aviso propio.
// Medición y cuenca, sin confundirse: la medición de ANA se etiqueta como lo que es ("Estación
// Mashcón (ANA): río tranquilo", lib/lenguaje.js etiquetaEstacion) y, si la zona del río tiene
// señales de la cuenca (aviso de SENAMHI por lluvias en curso o de mañana, lluvia medida sobre la
// referencia), el popup del cauce, el de la estación y el tooltip llevan debajo de la medición la
// línea "Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy (...); el caudal puede subir."
// (lib/zonaRio.js notaCuenca) con el enlace al aviso. Las dos cosas son ciertas a la vez: el río
// está bajo ahora y puede subir. Y una luz suave que late debajo del halo (.rio-luz, estilos/mapa.css) del
// color del nivel de la zona (estadoZona.nivel: ámbar atentos, naranja alerta, rojo emergencia; nada
// sin señales): el cauce conserva el color de ANA. Late solo mientras el río tiene un aviso vigente
// (hidrológico o de lluvia sobre su cuenca); con lluvia medida o ANA cerca de su nivel de alerta queda
// quieta (map/luzRio.js). Quieta también con prefers-reduced-motion.
// (El halo de esta capa es el borde blanco del cauce; la luz es la que lleva el color de la zona.)
// Si SIFEC no pudo leer los avisos hidrológicos de SENAMHI o ANA no respondió (latido del worker,
// map/saludCapas.js), la nota de la capa lo dice.
const ATRIB_ANA = "Niveles de ríos: ANA";
const num = (v) => cifra(v, 2); // coma decimal, como en toda la web (lib/formato.js)
const minuscula = (t) => t.charAt(0).toLowerCase() + t.slice(1);
const NOTA_CAUCE =
  "Las franjas junto al río marcan la zona que podría afectar si se desborda (capa «Zonas que un río podría afectar»).";
// las zonas estimadas (si SIFEC las tiene para el río) y la franja de atención van en la otra capa
const SIN_ZONAS =
  "Si SIFEC estimó zonas que este río podría afectar (con el relieve; no es un mapa oficial) se ven en la capa «Zonas que un río podría afectar» al acercarse; la franja punteada junto al cauce, solo en alerta o emergencia, es referencial.";
const ESPERA_VISTA_MS = 150; // tras moveend, antes de revisar detalle y nombres
// Grosores de respaldo (estilos/mapa.css los pone por banda de zoom: el CSS le gana al atributo del
// SVG): cauce fino y un borde blanco de 1 px a cada lado.
const ANCHO_CAUCE = 3;
const HALO = { color: "#fff", weight: ANCHO_CAUCE + 2, opacity: 0.85 };
const PUNTEADO_SIN_ESTACION = "6 5"; // el de .rio-cauce.sin-estacion
const GUIA_PX = 6; // simplificación de la guía del nombre (píxeles con el zoom de ahora)
// "2021-01-11" -> "11 ene 2021" (lib/tiempo.js, como el resto de las fechas)
const fechaCorta = (f) => (/^\d{4}-\d{2}-\d{2}$/.test(f ?? "") ? diaLegible(f) : f);
const CORTA_AVISO = { amarillo: "Aviso amarillo", naranja: "Aviso naranja", rojo: "Aviso rojo" };
// enlace al histórico de la estación (/historico, pages/Historico.jsx); Mapa.jsx navega los
// <a data-ruta> de los popups sin recargar la página
const enlaceHistorico = (c) =>
  `<div class="pop"><p class="enl"><a class="enlace" data-ruta href="${escapeHtml(
    `/historico?tipo=rio&id=${encodeURIComponent(c.estacion)}${c.rio ? `&rio=${encodeURIComponent(c.rio)}` : ""}`
  )}">Ver histórico</a></p></div>`;

// Enlace al aviso de SENAMHI por lluvias de la cuenca cuando el lugar del enlace del popup ya lo
// ocupa el aviso hidrológico (popupHtml admite uno solo).
const ENLACE_LLUVIA = "Ver el aviso de SENAMHI por lluvias";
const enlaceLluvia = (cu) =>
  cu?.url && enlaceSeguro(cu.url)
    ? `<div class="pop"><p class="enl"><a class="enlace" href="${escapeHtml(cu.url)}" target="_blank" rel="noopener noreferrer">${ENLACE_LLUVIA}</a></p></div>`
    : "";

// La luz debajo del halo cuando la zona del río tiene señales (ninguna con sin_senales); late solo
// con un aviso vigente entre sus señales (map/luzRio.js). `clase` extra para los ríos del país
// (rio-nac y fuerte: en vista país se ocultan o afinan como el halo). Devuelve la capa o null.
function luzDe(group, latlngsOGeoJson, zona, clase = "") {
  const className = claseLuz(zona?.nivel, zona?.senales, clase);
  if (!className) return null;
  // ancho y opacidad (y el latido): estilos/mapa.css .rio-luz; estos, de respaldo
  const estilo = { className, color: ZONA_HEX[zona.nivel], weight: 16, opacity: 0.4 };
  const capa = Array.isArray(latlngsOGeoJson)
    ? L.polyline(latlngsOGeoJson, { pane: "rios", interactive: false, ...estilo })
    : L.geoJSON(latlngsOGeoJson, { pane: "rios", interactive: false, style: estilo });
  return capa.addTo(group);
}

// Un río vigilado (o los del país) que falla no deja el mapa sin estaciones (MapView reintenta
// solo si falla todo).
const opcional = (p, que = "ríos vigilados") =>
  p.catch((e) => {
    console.error(`capa rio: ${que}`, e);
    return null;
  });

// "Hay un aviso hidrológico rojo de SENAMHI para este río (N.º 12, vigente hasta el 3 de octubre, 4:00 p. m.)."
// Si el aviso no dice si es crecida o descenso (lib/zonaRio.js estadoCauce: indeterminado), se dice.
const NO_INDICA = "no indica si es crecida o descenso";
// `sinAna`: el río no tiene estación de medición, así que no hay medición de ANA que contraste
function notaAviso(h, color, indeterminado = false, { sinAna = false } = {}) {
  const cuando = h.fin ? `, vigente hasta el ${diaHora(h.fin)}` : "";
  return (
    `Hay un aviso hidrológico ${color} de SENAMHI para este río (N.º ${h.numero}${cuando})` +
    (indeterminado ? `; el aviso ${NO_INDICA}.` : ".") +
    (sinAna ? "" : " Tenlo en cuenta aunque la última medición de ANA diga otra cosa: el aviso puede llegar antes que la lectura nueva.")
  );
}

// "San Regis": la estación de ANA a la que se refiere el aviso (si se llama igual) o, si no, el
// nombre que trae el título del aviso; null si el título no la nombra.
const MINUSCULAS = new Set(["de", "del", "la", "las", "el", "los", "y"]);
function estacionDelAviso(aviso, lecturas = []) {
  const c = lecturas.find((x) => avisoEsDeEstacion(aviso, x.estacion));
  if (c) return c.estacion;
  const de = estacionDeAviso(aviso);
  return de
    ? de.split(" ").map((w, i) => (i && MINUSCULAS.has(w) ? w : w.charAt(0).toUpperCase() + w.slice(1))).join(" ")
    : null;
}

// Con la lectura de ANA vieja (lib/zonaRio.js estadoZona): «ANA no tiene una medición reciente de la
// estación de este río: la última es del …» (mención sin_ana; en un corte largo de ANA, «Estación Mashcón
// (ANA): sin datos desde el 18 dic 18:00.») para el trazo en gris, y «Su última
// medición de ANA (18 dic 10:00) marcaba 150 m³/s; su nivel de alerta es …» (la señal de ANA) para el
// que conserva el color de alerta o de emergencia: el «Lleva …» de textoRio la diría de ahora.
const mencionSinAna = (zona) => zona?.menciones?.find((m) => m.clave === "sin_ana")?.texto ?? null;
// la mención ya nombra la estación (corte largo): el popup no la repite con el estado de su lectura vieja
const sinAnaDeEstacion = (zona) => Boolean(zona?.menciones?.find((m) => m.clave === "sin_ana")?.deEstacion);
const senalAnaVieja = (zona) => zona?.senales?.find((x) => x.clave === "ana" && x.vieja)?.texto ?? null;

// filas del popup: niveles de alerta y de emergencia de ANA y la medición con su hora
function filasAna(c, t) {
  const umbral = (etiqueta, v) => [
    `${t.bajo ? `${etiqueta} por nivel bajo` : etiqueta}`,
    v != null ? `${num(v)} ${c.unidad}` : null,
  ];
  return [umbral("Nivel de alerta", t.ua), umbral("Nivel de emergencia", t.ue), ["Medido", lecturaRio(c)]];
}

// Popup de una estación. `vig` (la de un río vigilado, o la de un río del país con aviso
// hidrológico más alto que su lectura): {rio, estado, cauce} para titularlo con el nombre del río
// y, si hay aviso hidrológico, decirlo primero. Con `vig` la medición va etiquetada como lo que es
// ("Estación Mashcón (ANA): río tranquilo") y, si la cuenca tiene señales, la línea "Cuenca: ..."
// debajo de la medición con su enlace. `vieja` (el popup del trazo del Mashcón, con la lectura de más de
// VENTANA_CON_DATO_H horas): si el trazo va en gris, primero que ANA no tiene una medición reciente (con
// su fecha) y la última medición debajo; si conserva el color, la medición dicha en pasado.
function popupEstacion(c, t, { nota, vig, vieja = false } = {}) {
  const aviso = vig?.cauce.porAviso ? vig.estado.avisoHidro : null;
  const gris = vieja && !aviso && estadoTrazo(vig?.cauce, true) === "sd";
  const sinAna = gris ? mencionSinAna(vig?.estado) : null;
  const pasada = vieja && !aviso && !gris ? senalAnaVieja(vig?.estado) : null;
  const cuenca = vig ? notaCuenca(vig.estado) : null;
  const enlaceAviso = aviso && enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : null;
  const enlaceCuenca = cuenca?.url ? { href: cuenca.url, texto: ENLACE_LLUVIA } : null;
  return (
    popupHtml({
      title: vig ? vig.rio.nombre : t.titulo,
      meta: [
        aviso ? `Aviso hidrológico ${vig.cauce.color} (SENAMHI${vig.cauce.indeterminado ? `; ${NO_INDICA}` : ""})` : vig ? null : t.etiqueta,
        // en gris y en un corte largo la estación ya va en el resumen, sin datos desde su última lectura (no con
        // el estado de esa lectura)
        vig && !(sinAna && sinAnaDeEstacion(vig.estado)) ? etiquetaEstacion(c, t) : null,
        c.departamento,
      ],
      resumen: aviso ? notaAviso(aviso, vig.cauce.color, vig.cauce.indeterminado) : sinAna ?? pasada ?? t.frase,
      filas: filasAna(c, t),
      nota: [aviso || sinAna ? `Última medición de ANA${deTelefonos(c) ? ` (${DESDE_TELEFONOS})` : ""}: ${t.frase}` : null, cuenca?.texto, t.accion, nota],
      enlace: enlaceAviso ?? enlaceCuenca,
    }) +
    (enlaceAviso && enlaceCuenca ? enlaceLluvia(cuenca) : "") +
    enlaceHistorico(c)
  );
}

// Halo, cauce, afluentes, nombre sobre la línea y faja marginal de un río vigilado.
// vig: {rio, estado (estadoZona), cauce (estadoCauce)}; c: su fila de ANA (o null).
function dibujarRio(group, map, vig, c, fajas) {
  const { rio: r, cauce } = vig;
  const t = c ? textoRio(c) : null;
  const vieja = Boolean(vig.estado.vieja);
  const estado = estadoTrazo(cauce, vieja);
  const color = CAUCE_HEX[estado] ?? CAUCE_HEX.sd;
  if (r.afluentes) {
    // opacos: sobre el tinte de un aviso, con transparencia se veían grises como los del mapa base
    L.geoJSON(r.afluentes, {
      pane: "rios",
      interactive: false,
      style: { className: "rio-afluente", color: AGUA_HEX.afluente, weight: 1.5, opacity: 1 },
    }).addTo(group);
  }
  if (r.cauce) {
    // la luz del nivel de la zona va debajo del halo blanco: el halo sigue separando el río del fondo
    luzDe(group, r.cauce, vig.estado);
    L.geoJSON(r.cauce, { pane: "rios", interactive: false, style: { className: "rio-halo", ...HALO } }).addTo(group);
  }
  // la faja va encima del halo (casi toda cae dentro de su ancho) y debajo del cauce
  for (const z of fajas) {
    const rd = /RD [^)]+/.exec(z.fuente)?.[0];
    L.geoJSON(z.geojson, {
      pane: "rioFaja",
      style: { className: "rio-faja", color: AGUA_HEX.tinta, weight: 1, opacity: 0.9, dashArray: "4 3" },
    })
      .bindTooltip(escapeHtml(`Límite de la faja marginal (ANA${rd ? `, ${rd}` : ""})`), { sticky: true, className: "tip" })
      .bindPopup(
        popupHtml({
          title: `Faja marginal del ${minuscula(r.nombre)}`,
          meta: ["ANA", fechaCorta(z.fecha_fuente)],
          resumen: z.texto,
          nota: z.atribucion,
          enlace: { href: z.fuente_url, texto: "Ver el servicio de ANA" },
        })
      )
      .addTo(group);
  }
  if (!r.cauce) return;
  // .sin-dato: el trazo va en gris (sin lectura, vieja o sin nivel de alerta publicado)
  const clase = `rio-cauce${estado === "sd" ? " sin-dato" : ""}`;
  L.geoJSON(r.cauce, { pane: "rioCauce", style: { className: clase, color, weight: ANCHO_CAUCE, opacity: 1 } })
    .bindTooltip(escapeHtml(tooltipRio(r.nombre, c, t, cauce, null, notaCuenca(vig.estado), vieja)), { sticky: true, className: "tip" })
    .bindPopup(
      c
        ? popupEstacion(c, t, { nota: NOTA_CAUCE, vig, vieja })
        : popupHtml({
            title: r.nombre,
            meta: [r.departamento],
            // la mención sin_ana de estadoZona: en un corte largo de ANA, "Estación Mashcón (ANA): sin medición reciente."
            resumen: mencionSinAna(vig.estado) ?? "ANA no tiene una medición reciente de la estación de este río.",
            nota: NOTA_CAUCE,
          })
    )
    .addTo(group);
  if (r.guia_rotulo?.type === "LineString") {
    const guia = r.guia_rotulo.coordinates.map(([lon, lat]) => [lat, lon]);
    rotuloLinea(map, guia, r.nombre, { pane: "rioCauce", evitar: c?.lat != null ? [[c.lat, c.lon]] : [] }).addTo(group);
  }
}

// «Río Huallaga · tranquilo (938,54 m³/s, ANA)» / «... · aviso hidrológico naranja de SENAMHI (ANA,
// ayer 18:00: tranquilo, 938,54 m³/s)» / «... · sin medición». Un aviso que no dice si es crecida o
// descenso lo dice («...; no indica si es crecida o descenso»). Con señales en la cuenca (notaCuenca)
// se suma «· aviso naranja de SENAMHI por lluvias sobre su cuenca, el caudal puede subir». Con la
// lectura vieja y el trazo en gris (`vieja`, map/luzRio.js estadoTrazo): «... · sin medición reciente
// de ANA (la última, 18 dic 10:00: tranquilo, 0,13 m³/s)»; vieja en alerta o emergencia (conserva el
// color): «... · en alerta (150 m³/s, ANA, 18 dic 10:00)». La lectura que mandaron teléfonos con la app
// SIFEC lo dice: «... · tranquilo (938,54 m³/s, ANA, desde teléfonos con la app SIFEC)».
function tooltipRio(nombre, c, t, cauce, estacionAviso = null, cuenca = null, vieja = false) {
  const rot = c ? textoRotulo(c, t) : null;
  const cuando = cuandoLectura(c) ?? "";
  const fuente = fuenteLectura(c);
  const ana = !c || c.valor == null ? null : `${fuente}${cuando ? `, ${cuando}` : ""}: ${rot.estado.toLowerCase()}, ${rot.valor}`;
  const mas = cuenca ? ` · ${cuenca.corto}` : "";
  if (cauce.porAviso)
    return `${nombre} · aviso hidrológico ${cauce.color} de SENAMHI${estacionAviso ? ` en la estación ${estacionAviso}` : ""}${ana ? ` (${ana})` : ""}${cauce.indeterminado ? `; ${NO_INDICA}` : ""}${mas}`;
  if (!c || c.valor == null) return `${nombre} · sin medición${mas}`;
  if (vieja && estadoTrazo(cauce, true) === "sd")
    return `${nombre} · sin medición reciente de ANA (la última${cuando ? `, ${cuando}` : ""}${deTelefonos(c) ? `, ${DESDE_TELEFONOS}` : ""}: ${rot.estado.toLowerCase()}, ${rot.valor})${mas}`;
  return `${nombre} · ${rot.estado.toLowerCase()} (${rot.valor}, ${fuente}${vieja && cuando ? `, ${cuando}` : ""})${mas}`;
}

// ---------------------------------------------------------------------------
// Ríos del país con trazo de ANA (lib/cauces.js)
// ---------------------------------------------------------------------------

// Popup del trazo de un río del país: estado en palabras, la lectura y los niveles de ANA de la
// estación que manda, de dónde sale el trazo y que no hay mapa de zonas. Con la lectura vieja: si el
// trazo va en gris, primero que ANA no tiene una medición reciente (con la fecha de la última); si
// conserva el color de alerta o de emergencia, la medición dicha en pasado.
function popupCauce(rio, est) {
  const { fila, lecturas } = rio;
  const { cauce, zona } = est;
  const aviso = cauce.porAviso ? zona.avisoHidro : null;
  const vieja = !aviso && Boolean(zona.vieja);
  const gris = vieja && estadoTrazo(cauce, true) === "sd";
  const sinAna = gris ? mencionSinAna(zona) : null;
  const pasada = vieja && !gris ? senalAnaVieja(zona) : null;
  // con aviso, la estación que manda es la del aviso (si ANA la tiene); si no, la peor de ANA
  const deAviso = aviso ? lecturas.find((x) => avisoEsDeEstacion(aviso, x.estacion)) ?? null : null;
  const c = deAviso ?? est.peor;
  const t = deAviso ? textoRio(deAviso) : est.t;
  const estacionAviso = aviso ? estacionDelAviso(aviso, lecturas) : null;
  const sinAviso = aviso ? lecturas.filter((x) => x !== deAviso).map((x) => x.estacion) : [];
  const otras = aviso
    ? [
        `El aviso de SENAMHI es para la estación ${estacionAviso ?? "que nombra el aviso"}${deAviso?.departamento ? ` (${deAviso.departamento})` : ""}` +
          (sinAviso.length
            ? `; ${sinAviso.length === 1 ? "la otra estación de ANA en este río" : "las otras estaciones de ANA en este río"} (${lista(sinAviso, 4)}) no ${sinAviso.length === 1 ? "tiene" : "tienen"} aviso y ${sinAviso.length === 1 ? "se muestra" : "se muestran"} con su propia medición.`
            : "."),
        "SIFEC resalta todo el trazo del río con el color del aviso; el aviso de SENAMHI no dice qué tramo abarca.",
      ]
    : lecturas.length > 1
      ? `Este río tiene ${lecturas.length} estaciones de ANA (${lista(lecturas.map((x) => x.estacion), 4)}); el trazo toma el estado de la peor.`
      : null;
  // sin lectura de ANA: si el trazo tiene estaciones, que no tienen una medición reciente (no "sin
  // estación"); lib/cauces.js textosSinLectura
  const sinLectura = c ? null : textosSinLectura(fila, { porAviso: Boolean(aviso) });
  const trazo =
    `SIFEC resalta el cauce con el trazo de ${fila.fuente} (${licenciaCorta(fila.licencia)}); ` +
    (c ? `el nivel es de la estación ${c.estacion} de ANA.` : sinLectura.trazo);
  // hoy rio_cauce_senal no trae avisos de lluvia ni lluvia medida (estadoRio los deja vacíos): la
  // línea "Cuenca: ..." saldrá sola cuando los traiga
  const cuenca = notaCuenca(zona);
  const enlaceAviso = aviso && enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : null;
  const enlaceCuenca = cuenca?.url ? { href: cuenca.url, texto: ENLACE_LLUVIA } : null;
  return (
    popupHtml({
      title: fila.nombre,
      meta: [
        aviso ? `Aviso hidrológico ${cauce.color} (SENAMHI${estacionAviso ? `, estación ${estacionAviso}` : ""}${cauce.indeterminado ? `; ${NO_INDICA}` : ""})` : null,
        sinAna && sinAnaDeEstacion(zona) ? null : c ? etiquetaEstacion(c, t) : sinLectura.meta,
        fila.departamento,
      ],
      // sin ninguna lectura de ANA, no "aunque la última medición de ANA diga otra cosa"
      resumen: aviso ? notaAviso(aviso, cauce.color, cauce.indeterminado, { sinAna: !c }) : sinAna ?? pasada ?? t?.frase,
      filas: c ? filasAna(c, t) : [],
      nota: [
        (aviso || sinAna) && t ? `Última medición de ANA en ${c.estacion}: ${t.frase}` : null,
        cuenca?.texto,
        t?.accion,
        ...[otras].flat(),
        trazo,
        // fila.nota (avisos de la carga: "estación X a 614 m del trazo") es para quien carga, no
        // para el popup
        SIN_ZONAS,
      ],
      enlace: enlaceAviso ?? enlaceCuenca ?? { href: fila.fuente_url, texto: "Ver el servicio de ANA (GeoSNIRH)" },
    }) +
    (enlaceAviso && enlaceCuenca ? enlaceLluvia(cuenca) : "") +
    (c ? enlaceHistorico(c) : "")
  );
}

// Popup del trazo de un río sin estación de medición (lib/hidroSenamhi.js fichaSinEstacion); si igual
// rige un aviso hidrológico para el río, primero el aviso, con su enlace.
function popupSinEstacion(rio, est) {
  const base = fichaSinEstacion(rio.fila);
  const aviso = est.cauce.porAviso ? est.zona.avisoHidro : null;
  if (!aviso) return popupHtml(base);
  const { cauce } = est;
  return popupHtml({
    ...base,
    meta: [`Aviso hidrológico ${cauce.color} (SENAMHI${cauce.indeterminado ? `; ${NO_INDICA}` : ""})`, ...base.meta],
    resumen: notaAviso(aviso, cauce.color, cauce.indeterminado, { sinAna: true }),
    nota: [base.resumen, ...base.nota],
    enlace: enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : base.enlace,
  });
}

// Luz (si rige un aviso hidrológico para el río), halo y cauce en gris punteado de un río sin estación
// de medición (`sinEstacion`, en dibujarNacionales): la línea nunca toma el color de un nivel; un aviso
// lo dicen la luz de su zona, el tooltip y el popup.
function dibujarSinEstacion(group, rio, est, ll) {
  const clase = `rio-nac sin-estacion${esFuerte(est) ? " fuerte" : ""}`;
  const aviso = est.cauce.porAviso ? est.cauce : null;
  const luz = aviso ? luzDe(group, ll, est.zona, clase) : null;
  const halo = L.polyline(ll, { pane: "rios", interactive: false, className: `rio-halo ${clase}`, ...HALO }).addTo(group);
  const tip = `${tooltipSinEstacion(rio.fila)}${aviso ? ` · aviso hidrológico ${aviso.color} de SENAMHI${aviso.indeterminado ? `; ${NO_INDICA}` : ""}` : ""}`;
  const linea = L.polyline(ll, {
    pane: "rioCauce", className: `rio-cauce ${clase}`, color: CAUCE_HEX.sd, weight: ANCHO_CAUCE, opacity: 1, dashArray: PUNTEADO_SIN_ESTACION,
  })
    .bindTooltip(escapeHtml(tip), { sticky: true, className: "tip" })
    .bindPopup(() => popupSinEstacion(rio, est))
    .addTo(group);
  return { luz, halo, linea };
}

// Popup del trazo de un río sin estación de ANA medido por SENAMHI y sin aviso hidrológico: la lectura de
// su estación de la red hidrométrica (lib/hidroSenamhi.js fichaHidroSenamhi, con la hora de abrirlo), por
// qué el trazo va en gris, de dónde sale el trazo y que no hay mapa de zonas.
function popupSoloSenamhi(rio, h) {
  const { fila } = rio;
  const ficha = h ? fichaHidroSenamhi(h, Date.now()) : null;
  // sin nombre, fichaHidroSenamhi ya la titula «Estación 203501»
  const estacion = ficha ? `${/^estaci[oó]n\b/i.test(ficha.title) ? "" : "Estación "}${ficha.title} (SENAMHI)` : null;
  return popupHtml({
    title: fila.nombre,
    meta: ["Sin estación de ANA", estacion, fila.departamento],
    resumen: ficha ? ficha.resumen : "SIFEC no tiene una lectura reciente de la estación de SENAMHI de este río.",
    filas: ficha?.filas ?? [],
    nota: [
      "ANA no tiene una estación de caudal en este río; la lectura es de la red hidrométrica de SENAMHI. El trazo va en gris: " +
        "SIFEC solo lo pinta del color de un nivel con una medición de ANA o con un aviso hidrológico de SENAMHI.",
      ...(ficha?.nota ?? []),
      `SIFEC resalta el cauce con el trazo de ${fila.fuente} (${licenciaCorta(fila.licencia)}).`,
      SIN_ZONAS,
    ],
    enlace: ficha?.enlace ?? { href: fila.fuente_url, texto: "Ver el servicio de ANA (GeoSNIRH)" },
  });
}

// Halo y cauce en gris (línea continua: sí tiene estación) de un río medido solo por SENAMHI, sin aviso
// hidrológico (`soloSenamhi`, en dibujarNacionales). `h`: la fila de hidro_senamhi_actual de su estación
// (o null si la red no la trae).
function dibujarSoloSenamhi(group, rio, ll, h) {
  const clase = "rio-nac sin-dato solo-senamhi";
  const halo = L.polyline(ll, { pane: "rios", interactive: false, className: `rio-halo ${clase}`, ...HALO }).addTo(group);
  const linea = L.polyline(ll, { pane: "rioCauce", className: `rio-cauce ${clase}`, color: CAUCE_HEX.sd, weight: ANCHO_CAUCE, opacity: 1 })
    .bindTooltip(escapeHtml(tooltipSoloSenamhi(rio.fila, h, Date.now())), { sticky: true, className: "tip" })
    .bindPopup(() => popupSoloSenamhi(rio, h))
    .addTo(group);
  return { luz: null, halo, linea };
}

// Trazo sin estación de ANA en el catálogo y con estación de SENAMHI (Chilete, Ocoña, Pampas...).
const soloDeSenamhi = (fila) => !(fila?.estaciones ?? []).length && (fila?.estaciones_senamhi ?? []).length > 0;

// «3 ríos sin estación de ANA van en gris, con lo que mide su estación de SENAMHI (Chilete, Ocoña y San
// Juan).»; "" si no hay.
function notaSoloSenamhi(nombres = []) {
  const n = nombres.length;
  if (!n) return "";
  return `${n} ${n === 1 ? "río sin estación de ANA va" : "ríos sin estación de ANA van"} en gris, con lo que mide su estación de SENAMHI (${lista(nombres, 3)}).`;
}

// La lectura de SENAMHI de cada trazo sin lectura de ANA que tiene estación de SENAMHI (map/luzRio.js
// estacionSenamhiDelTrazo), por rio_ana. Solo esas filas, no las ~140 de la red (la huella de MapView es
// el JSON de los datos), y con `fresca`: cuando una lectura pasa las 3 horas cambia la huella y el trazo
// se vuelve a dibujar con el nombre sin la cifra.
function lecturasSenamhi(filas, caudales, hidro) {
  const out = {};
  if (!filas?.length || !hidro?.length) return out;
  const ahora = Date.now();
  for (const f of filas) {
    if (!soloDeSenamhi(f) || lecturasDelCauce(f, caudales).length) continue;
    const h = estacionSenamhiDelTrazo(f, hidro, GEOMETRIAS.get(f.rio_ana)?.caja ?? null);
    if (h) out[f.rio_ana] = { ...h, fresca: estadoHidroSenamhi(h, ahora).fresca };
  }
  return out;
}

// Luz (si la zona tiene señales), halo y cauce de cada río del país (con el trazo de ~50 m; el fino
// lo pone seguirVista). Los de `sinEstacion` (rio_ana sin estación de medición) van en gris punteado;
// los de `soloSenamhi` (medidos solo por SENAMHI, sin aviso), en gris con la lectura de `senamhi[rio_ana]`.
//   -> Map rio_ana -> { rio, est, luz, halo, linea, detalle, sinEstacion?, soloSenamhi?, nombre?, evitar? }
//      (`nombre`: el texto sobre la línea si no es el nombre del río; `evitar`: dónde no escribirlo)
function dibujarNacionales(group, nacionales, estados, { sinEstacion = new Set(), soloSenamhi = new Set(), senamhi = {} } = {}) {
  const trazos = new Map();
  const ahora = Date.now();
  for (const rio of nacionales) {
    const id = rio.fila.rio_ana;
    const g = GEOMETRIAS.get(id);
    const est = estados.get(id);
    if (!g?.lejos.length || !est) continue;
    const ll = aLatLngs(g.lejos);
    if (sinEstacion.has(id)) {
      trazos.set(id, { rio, est, ...dibujarSinEstacion(group, rio, est, ll), detalle: "lejos", sinEstacion: true });
      continue;
    }
    if (soloSenamhi.has(id)) {
      const h = senamhi[id] ?? null;
      trazos.set(id, {
        rio, est, ...dibujarSoloSenamhi(group, rio, ll, h), detalle: "lejos", soloSenamhi: true,
        nombre: rotuloSoloSenamhi(rio.fila, h, ahora),
        evitar: h?.lat != null && h?.lon != null ? [[Number(h.lat), Number(h.lon)]] : [],
      });
      continue;
    }
    const fuerte = esFuerte(est);
    const clase = `rio-nac${fuerte ? " fuerte" : ""}`;
    const vieja = Boolean(est.zona.vieja);
    const estado = estadoTrazo(est.cauce, vieja);
    const luz = luzDe(group, ll, est.zona, clase);
    const halo = L.polyline(ll, { pane: "rios", interactive: false, className: `rio-halo ${clase}`, ...HALO }).addTo(group);
    const linea = L.polyline(ll, {
      pane: "rioCauce", className: `rio-cauce ${clase}${estado === "sd" ? " sin-dato" : ""}`, color: CAUCE_HEX[estado] ?? CAUCE_HEX.sd,
      weight: ANCHO_CAUCE, opacity: 1,
    })
      .bindTooltip(
        escapeHtml(
          tooltipRio(
            rio.fila.nombre, est.peor, est.t, est.cauce, est.cauce.porAviso ? estacionDelAviso(est.zona.avisoHidro, rio.lecturas) : null,
            notaCuenca(est.zona), vieja
          )
        ),
        { sticky: true, className: "tip" }
      )
      .bindPopup(() => popupCauce(rio, est)) // se arma recién al abrirlo
      .addTo(group);
    trazos.set(id, { rio, est, luz, halo, linea, detalle: "lejos" });
  }
  return trazos;
}

// Sigue la vista mientras la capa esté encendida: desde zoom 13 pide el trazo fino de los ríos a
// la vista (y lo quita al alejarse); desde zoom 10 escribe el nombre de hasta 8 ríos a la vista.
// Es un L.layerGroup vacío dentro de `group`: al quitarlo (se apaga la capa o se vuelve a dibujar)
// suelta el evento y borra los nombres.
function seguirVista(group, map, trazos, estados) {
  const nacionales = [...trazos.values()].map((t) => t.rio);
  const rotulos = new Map(); // rio_ana -> { tramo, capa, zoom }
  let espera = 0;
  let vivo = false;

  const cajaVista = () => {
    const b = map.getBounds();
    return [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()];
  };
  // La guía del nombre: el tramo simplificado a GUIA_PX píxeles con el zoom de ahora (Douglas-Peucker
  // de Leaflet, en píxeles). Con el trazo de ~50 m tal cual, los meandros reales del río giran más
  // de lo que rotuloLinea admite en cada 16 px y no quedaba lugar para ninguna letra; el Mashcón usa
  // para esto su guia_rotulo (~120 m, unos 6 px en zoom 13). Se rehace al cambiar el zoom.
  const guiaDe = (latlngs) =>
    L.LineUtil.simplify(latlngs.map((ll) => map.latLngToLayerPoint(ll)), GUIA_PX).map((p) => {
      const ll = map.layerPointToLatLng(p);
      return [ll.lat, ll.lng]; // rotuloLinea espera pares [lat, lon]
    });

  const aplicarDetalle = (t, detalle) => {
    const g = GEOMETRIAS.get(t.rio.fila.rio_ana);
    const partes = detalle === "cauce" ? g?.cauce : g?.lejos;
    if (!partes || t.detalle === detalle) return;
    const ll = aLatLngs(partes);
    t.luz?.setLatLngs(ll);
    t.halo.setLatLngs(ll);
    t.linea.setLatLngs(ll);
    t.detalle = detalle;
  };

  const pedirDetalle = (t) => {
    if (t.pidiendo) return;
    t.pidiendo = true;
    getCauceRio(t.rio.fila.rio_ana)
      .then((cauce) => {
        guardarDetalle(t.rio.fila.rio_ana, cauce);
        if (vivo) pedir(); // ya está: la próxima revisión lo aplica si sigue a la vista
      })
      .catch((e) => console.error("capa rio: trazo fino", e))
      .finally(() => {
        t.pidiendo = false;
      });
  };

  const revisar = () => {
    if (!vivo) return;
    const zoom = map.getZoom();
    const caja = cajaVista();
    const visibles = new Set(enVista(nacionales, caja));
    // detalle del trazo: fino solo a la vista y de cerca
    const detalle = detallePorZoom(zoom);
    for (const t of trazos.values()) {
      const quiere = detalle === "cauce" && visibles.has(t.rio) ? "cauce" : "lejos";
      if (quiere === "cauce" && !GEOMETRIAS.get(t.rio.fila.rio_ana)?.cauce) pedirDetalle(t);
      else aplicarDetalle(t, quiere);
    }
    // nombres sobre la línea
    const elegidos = zoom >= ROTULOS_DESDE ? elegirRotulados([...visibles], caja, estados) : [];
    const quedan = new Set();
    const margen = cajaConMargen(caja, 0.3);
    for (const { rio, tramo } of elegidos) {
      const id = rio.fila.rio_ana;
      quedan.add(id);
      const previo = rotulos.get(id);
      if (previo && previo.zoom === zoom && tramoCubre(previo.tramo, tramo)) continue; // sigue cubriendo lo visible
      if (previo) group.removeLayer(previo.capa);
      const g = GEOMETRIAS.get(id);
      const t = trazos.get(id);
      const ext = extenderTramo(g.lejos, tramo, margen);
      const capa = rotuloLinea(map, guiaDe(latLngsTramo(g.lejos, ext)), t?.nombre || rio.fila.nombre, {
        pane: "rioCauce",
        repetir: 1,
        clase: "rio-nombre nac",
        evitar: [...rio.lecturas.filter((c) => c.lat != null && c.lon != null).map((c) => [c.lat, c.lon]), ...(t?.evitar ?? [])],
      }).addTo(group);
      rotulos.set(id, { tramo: ext, capa, zoom });
    }
    for (const [id, r] of rotulos) {
      if (quedan.has(id)) continue;
      group.removeLayer(r.capa); // del grupo, no solo del mapa: si no, volvería al encender la capa
      rotulos.delete(id);
    }
  };

  const pedir = () => {
    clearTimeout(espera);
    espera = setTimeout(revisar, ESPERA_VISTA_MS);
  };
  const gancho = L.layerGroup();
  gancho.on("add", () => {
    vivo = true;
    map.on("moveend", pedir);
    revisar();
  });
  gancho.on("remove", () => {
    vivo = false;
    map.off("moveend", pedir);
    clearTimeout(espera);
    for (const r of rotulos.values()) r.capa.remove(); // el grupo ya se está vaciando o quitando
    rotulos.clear();
  });
  gancho.addTo(group);
}

export default {
  id: "rio",
  grupo: "Ríos y estaciones",
  label: "Ríos",
  Icon: Waves,
  defaultVisible: true,
  refreshMs: 10 * 60_000, // la ingesta es horaria
  legend: [
    { forma: "rio", color: RIO_HEX.normal, label: "Tranquilo" },
    { forma: "rio", color: RIO_HEX.atento, label: "Cerca del nivel de alerta (criterio SIFEC)" },
    // en alerta o emergencia por crecida, el disco va lleno (estilos/mapa.css .mk-rio.fuerte)
    { forma: "rio", lleno: true, color: RIO_HEX.alerta, label: "Pasó el nivel de alerta: disco lleno y el nombre en una placa naranja" },
    { forma: "rio", lleno: true, color: RIO_HEX.emergencia, label: "Pasó el nivel de emergencia: disco lleno y el nombre en una placa roja" },
    { forma: "rio", color: RIO_HEX.alerta, label: "Aro naranja o rojo con el disco blanco: río muy bajo por la temporada seca" },
    { forma: "rio", color: RIO_HEX.sd, label: "Sin nivel de alerta publicado" },
    {
      forma: "linea",
      color: CAUCE_HEX.normal,
      label:
        "Río resaltado con su trazo, una línea fina: azul si está tranquilo; si no, el color de su estación (la peor, si tiene varias) o del aviso hidrológico de SENAMHI. El Mashcón tiene además mapa de zonas",
    },
    { forma: "linea", color: CAUCE_HEX.alerta, label: "Naranja o rojo: el río pasó su nivel de alerta o de emergencia (ANA), o hay aviso hidrológico de SENAMHI" },
    {
      forma: "aura", // components/LayersPanel.jsx: la luz debajo de la línea, ancha y tenue
      color: ZONA_HEX.atentos,
      label:
        "Halo amarillo: aviso de lluvia o lluvia medida sobre su cuenca (o el río cerca de su nivel de alerta), el río puede subir; el cauce sigue con el color de lo que mide ANA. Naranja o rojo: alerta o emergencia. El halo late mientras haya un aviso vigente",
    },
    {
      forma: "linea",
      color: CAUCE_HEX.sd,
      label: `Gris: sin una medición de ANA de las últimas ${VENTANA_CON_DATO_H} horas (salvo que fuera de alerta o de emergencia), sin nivel de alerta publicado, o río medido solo por SENAMHI (su lectura va en el nombre y en el popup)`,
    },
    {
      forma: "linea",
      color: CAUCE_HEX.sd,
      punteado: true,
      label: "Gris punteado: río sin estación de medición (ni de ANA ni de SENAMHI); SIFEC no puede decir cómo está",
    },
    {
      forma: "linea",
      color: AGUA_HEX.afluente,
      label: "Azul claro y fino: con el mapa en vista país (zoom 6 o menos), los ríos que no están en alerta ni emergencia; los grises siguen en gris",
    },
    { forma: "linea", color: AGUA_HEX.tinta, punteado: true, label: "Límite de la faja marginal aprobada por ANA (desde zoom 14)" },
  ],
  fuente:
    "Ríos: niveles de ANA. Trazo de los ríos del país: ANA - GeoSNIRH (red hidrográfica R.J. 056-2018-ANA o Carta Nacional del IGN). " +
    "Trazo del Mashcón: © colaboradores de OpenStreetMap (ODbL). Faja marginal: ANA - DSNIRH. Lectura de los ríos " +
    "sin estación de ANA: SENAMHI, red hidrométrica.",
  load: () =>
    Promise.all([
      getCaudales(),
      opcional(getRiosVigilados()),
      opcional(getZonasRio()),
      opcional(getSenalesRio()),
      opcional(getCaucesRios(), "ríos del país"),
      opcional(getSenalesCauces(), "avisos de los ríos del país"),
      // la red hidrométrica de SENAMHI, para los ríos sin estación de ANA (caché de 5 min compartida con
      // la capa de sus estaciones)
      opcional(getHidroSenamhiActual(), "red hidrométrica de SENAMHI"),
      // latido del worker: si no se pudieron leer los avisos hidrológicos o ANA no respondió, la nota
      // lo dice (textos cortos: la huella de MapView solo cambia si cambia lo que dicen)
      getLatido().catch(() => null),
    ]).then(async ([caudales, rios, zonas, senales, cauces, senalesCauces, hidro, latido]) => {
      // las geometrías quedan en lib/cauces.js GEOMETRIAS; null = la vista aún no existe
      const filas = cauces ? aligerar(cauces) : null;
      // de cuándo es lo último de ANA: sin lecturas en caudal_actual (solo trae ayer y hoy), la última del
      // historial, la fecha del país de usePanorama ("Los caudales de ANA no llegan a SIFEC desde el 19 dic.");
      // y la última de cada río vigilado sin fila (la del medidor de la tarjeta), que su popup dice en un
      // corte largo de ANA. Las dos solo se piden si faltan lecturas, y a la vez
      const [anaUltima, ultimasSinHoy] = await Promise.all([
        anaUltimaCapa(caudales, getUltimaLecturaCaudal),
        ultimasSinFila(rios, caudales, ultimaLecturaCaudal),
      ]);
      // cuándo llegó lo último de ANA (ts_captura): la hora del relevo de ANA detenido, como titular.py ana_desde
      const anaCaptura = capturaMasNueva(caudales);
      const corteLargo = corteLargoCapa(latido, { anaUltima, anaCaptura });
      return {
        caudales,
        rios: rios ?? [],
        fajas: zonas?.filter((z) => z.tipo === "faja") ?? [],
        senales: senales ?? [],
        cauces: filas,
        senalesCauces: senalesCauces ?? [],
        senamhi: lecturasSenamhi(filas, caudales, hidro),
        fallas: fallasCapa(latido, "rio", { anaUltima, anaCaptura }),
        corteLargo,
        ultimas: corteLargo ? ultimasSinHoy : {},
      };
    }),
  render(
    group,
    { caudales, rios, fajas, senales = [], cauces = null, senalesCauces = [], senamhi = {}, fallas = [], corteLargo = false, ultimas = {} },
    { map, acomodo }
  ) {
    // simulación (solo en desarrollo, ?simular=...): la fila de ANA de un río vigilado cambia
    const reemplazo = new Map();
    const vigilados = new Map(); // fila de ANA -> {rio, estado, cauce}
    let simulada = false;
    for (const r of rios) {
      const c0 = caudalDelRio(r, caudales);
      const sim = conSimulacion({ rio: r, caudal: c0, senal: senales.find((s) => s.rio === r.id) ?? null });
      simulada ||= sim.activa;
      if (sim.activa && c0) reemplazo.set(c0, sim.caudal);
      const c = c0 ? reemplazo.get(c0) ?? c0 : null;
      const estado = estadoZona({ caudal: c, senal: sim.senal, corteLargo, estacion: r.estacion_ana, ultima: ultimas[r.id] ?? null });
      const vig = { rio: r, estado, cauce: estadoCauce(c ? textoRio(c) : null, estado.avisoHidro) };
      if (c0) vigilados.set(c0, vig);
      dibujarRio(group, map, vig, c, fajas.filter((z) => z.rio === r.id));
    }

    // ríos del país con trazo (sin el Mashcón); uno sin ninguna estación de medición, en gris punteado;
    // uno medido solo por SENAMHI, en gris con su lectura (con aviso hidrológico, del color del aviso)
    const { rios: emparejados, sinTrazo } = emparejarCauces(cauces ?? [], caudales, rios);
    const estados = new Map(); // rio_ana -> estadoRio
    const nacionales = [];
    const sinEstacion = new Set(); // rio_ana de los trazos sin estación de medición
    const soloSenamhi = new Set(); // rio_ana de los trazos sin estación de ANA, con estación de SENAMHI
    // fila de ANA -> {rio, estado, cauce}: la estación a la que se refiere el aviso hidrológico de
    // su río (solo esa: las demás estaciones del río no lo heredan)
    const conAviso = new Map();
    for (const rio0 of emparejados) {
      const id = rio0.fila.rio_ana;
      // simulación de un río del país (solo desarrollo, ?simular=rio:<rio_ana>:alerta|emergencia)
      const sim = simularCauce({ rioAna: id, lecturas: rio0.lecturas, avisos_hidro: avisosDe(senalesCauces, id) });
      simulada ||= sim.activa;
      const rio = sim.activa ? { ...rio0, lecturas: sim.lecturas } : rio0;
      const est = estadoRio({ lecturas: sim.lecturas, avisos_hidro: sim.avisos_hidro, corteLargo });
      const sinLectura = !rio.lecturas.length;
      // sin lectura de ANA: sin ninguna estación, en gris punteado (con aviso o sin él); medido solo por
      // SENAMHI (ninguna estación de ANA) y sin aviso, en gris con su lectura; con estación de ANA sin
      // lectura y sin aviso, no se resalta
      if (sinLectura && sinEstacionDeMedicion(rio.fila)) sinEstacion.add(id);
      else if (sinLectura && !est.zona.avisoHidro && soloDeSenamhi(rio.fila)) soloSenamhi.add(id);
      else if (sinLectura && !est.zona.avisoHidro) continue;
      estados.set(id, est);
      nacionales.push(rio);
      if (est.cauce.porAviso)
        for (const c of rio.lecturas)
          if (avisoEsDeEstacion(est.zona.avisoHidro, c.estacion))
            conAviso.set(c, { rio: { nombre: rio.fila.nombre }, estado: est.zona, cauce: est.cauce });
      if (sim.activa) rio0.lecturas.forEach((c0, i) => sim.lecturas[i] !== c0 && reemplazo.set(c0, sim.lecturas[i]));
    }
    const trazos = dibujarNacionales(group, nacionales, estados, { sinEstacion, soloSenamhi, senamhi });
    if (trazos.size) seguirVista(group, map, trazos, estados);

    for (const c0 of caudales) {
      const c = reemplazo.get(c0) ?? c0;
      if (c.lat == null || c.lon == null) continue;
      const t = textoRio(c);
      const vig = vigilados.get(c0) ?? null;
      // el disco de una estación de un río del país con aviso hidrológico más alto que su lectura
      // toma el color del aviso, como el del Mashcón (el cauce ya lo lleva)
      const ref = vig ?? conAviso.get(c0) ?? null;
      const porAviso = Boolean(ref?.cauce.porAviso);
      const estado = porAviso ? ref.cauce.estado : t.estado;
      const fuerte = porAviso
        ? estado === "alerta" || estado === "emergencia"
        : !t.bajo && (t.estado === "alerta" || t.estado === "emergencia");
      const rot0 = textoRotulo(c, t);
      // con aviso hidrológico: «Mashcón · Aviso rojo SENAMHI  ANA: 0.13 m³/s»
      const rot = porAviso
        ? { nombre: rot0.nombre, estado: `${CORTA_AVISO[ref.cauce.color]} SENAMHI`, valor: rot0.valor ? `ANA: ${rot0.valor}` : "" }
        : rot0;
      const corto = `${rot.nombre} · ${rot.estado}`;
      // la señal de la cuenca (notaCuenca) va también en el nombre accesible del disco: quien usa
      // lector de pantalla la oye sin tener que abrir el popup
      const cuenca = ref ? notaCuenca(ref.estado) : null;
      const accesible = `${ref ? ref.rio.nombre : t.titulo}: ${porAviso ? rot.estado : t.etiqueta}${cuenca ? `; ${cuenca.corto}` : ""}`;
      const m = L.marker([c.lat, c.lon], {
        icon: iconoRio({ estado, fuerte, rotulo: rot }),
        keyboard: true,
        zIndexOffset: fuerte ? 950 : 0,
        attribution: ATRIB_ANA, // la atribución del mapa dice "Datos: ... ANA" mientras haya estaciones
      })
        // el HTML del popup se arma recién al abrirlo (130 estaciones: armarlos todos costaba
        // más que dibujar los discos)
        .bindPopup(() => popupEstacion(c, t, { vig: ref }))
        .on("add", (e) => e.target.getElement()?.setAttribute("aria-label", accesible))
        .addTo(group);
      // un río vigilado (tiene mapa de zonas) va antes que una estación cualquiera; con señales en
      // su zona, más aún (siempre debajo de los fuertes, 950)
      const conSenales = vig && vig.estado.nivel !== "sin_senales";
      acomodo?.registrar(m, {
        tipo: "rio",
        fuerte,
        vigilado: Boolean(vig),
        prioridad: fuerte ? 950 : (vig ? 800 : 700) + (estado === "atento" || conSenales ? 50 : 0),
        departamento: c.departamento,
        rotulo: rot.valor ? `${corto} ${rot.valor}` : corto,
        rotuloCorto: corto,
      });
    }
    // el nombre sin «Río» (el de la fila: rio_ana o `rio` pueden venir sin tildes, «Ocona»)
    const sinRio = (f) => (f.nombre ?? f.rio ?? "").replace(/^r[ií]o\s+/i, "");
    const sinEstacionDibujados = [...trazos.values()].filter((t) => t.sinEstacion).map((t) => sinRio(t.rio.fila));
    const soloSenamhiDibujados = [...trazos.values()].filter((t) => t.soloSenamhi).map((t) => sinRio(t.rio.fila));
    const nota =
      cauces == null
        ? "Los trazos de los ríos del país aún no están cargados: se ven solo las estaciones."
        : [
            notaCauces({
              // los sin estación cuentan solo si un aviso hidrológico los resalta (con la luz)
              resaltados:
                trazos.size - [...trazos.values()].filter((t) => t.sinEstacion && !t.est.cauce.porAviso).length - soloSenamhiDibujados.length,
              fuertes: nacionales.filter((r) => esFuerte(estados.get(r.fila.rio_ana))).map((r) => r.fila.nombre),
              sinTrazo,
            }),
            notaSoloSenamhi(soloSenamhiDibujados),
            notaSinEstacion(sinEstacionDibujados),
          ]
            .filter(Boolean)
            .join(" ");
    const conFallas = notaConFallas(nota, fallas);
    return notaCapa(simulada ? `${NOTA_SIMULACION} ${conFallas}` : conFallas, fallas);
  },
};
