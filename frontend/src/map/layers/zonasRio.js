import L from "leaflet";
import { ShieldAlert } from "lucide-react";
import {
  getCaucesRios, getCaucesZonas, getCaudales, getFranjaRio, getIncidentesRio, getLatido, getRiosVigilados, getSenalesCauces, getSenalesRio,
  getUltimaLecturaCaudal, getZonasRio,
} from "@/lib/queries";
import { ultimaLecturaCaudal } from "@/lib/consultasRio";
import { DESDE_TELEFONOS, FRASES_RIO_PAIS, deTelefonos, fuenteLectura, textoRio } from "@/lib/lenguaje";
import { caudalDelRio, estadoZona, notaZonas, tituloZona, ultimasSinFila } from "@/lib/zonaRio";
import {
  GEOMETRIAS, SENAMHI_CERCA_KM, ZONAS_DESDE, aLatLngs, aligerar, avisosDe, azulPorSenamhi, cajaConMargen, cajasSeCruzan, emparejarCauces, enVista, esFuerte,
  estadoRio, licenciaCorta, lineaSenamhiAzul, lineasGris, notaAuras, notaZonasPais, partesZona, riosParaZonas, tonoZona, zonaEnVista,
  zonasDeCauce,
} from "@/lib/cauces";
import { estacionesDelRio, getHidroSenamhiActual } from "@/lib/hidroSenamhi";
import { senamhiDeZona } from "@/lib/zonaAhora";
import { claveDepto, clavesDeptos } from "@/lib/departamento";
import { NOTA_SIMULACION, conSimulacion, simularCauce } from "@/lib/simulacion";
import { cifra } from "@/lib/formato";
import { areaKm2, haversineKm } from "@/lib/geo";
import { NIVEL_HEX, ZONA_HEX, ZONA_OSCURO } from "../palette";
import { enlaceSeguro, escapeHtml, popupHtml } from "../markers";
import { iconoLugar } from "../marcadores";
import { opcionesPopup, popupZonaRio } from "../popups";
import { rotuloLinea } from "../rotuloLinea";
import { VENTANA_CON_DATO_H, VENTANA_MEDIDOS_H, anaAtrasada, capturaMasNueva } from "@/lib/salud";
import { estacionesSenamhiDelTrazo } from "../luzRio";
import { anaUltimaCapa, corteLargoCapa, fallasCapa, notaCapa, notaZonasConFallas } from "../saludCapas";

// Zonas que un río vigilado podría afectar si se desborda (primero el Mashcón; vista rio_zona_mapa):
//   - con línea punteada: estimación de SIFEC con el relieve (terreno bajo junto al río; Copernicus);
//   - con línea continua: el mapa de inundaciones del estudio INDECI-PNUD 2005, pasado a coordenadas.
// Ninguna es un mapa oficial vigente: marcan dónde mirar, no hasta dónde llegará el agua. Se pintan
// del nivel de la zona (lib/zonaRio.js: ANA, avisos hidrológicos y de lluvia de SENAMHI, lluvia
// medida en la cuenca), que siempre es el de hoy (no sigue el selector de día). Sin señales, de azul
// (sigue siendo una zona que podría inundarse), pero solo si una medición de ANA que vale dice que el
// río está tranquilo (de las últimas 30 h, o de 3 h con ANA atrasada: la ventana de la tarjeta y del titular)
// o, sin ella, la hidrometría de SENAMHI del río en nivel normal sin ninguna estación de su departamento en
// amarillo o más (la regla de la calma de la tarjeta y del titular: lib/zonaAhora.js senamhiDeZona; en los ríos
// del país, con las estaciones a 40 km o menos de cada pedazo de la zona, lib/cauces.js SENAMHI_CERCA_KM); si no
// (sin medición, vieja, sin nivel de alerta, o SENAMHI marcando) y sin aviso hidrológico, de gris: no se sabe
// cómo está el río y el azul se leería "hoy sin señales de crecida" (lib/cauces.js tonoZona; el popup dice
// por qué va en gris, motivoGris, o que el azul es de SENAMHI). Relleno suave del color y línea de 1 px en su tono
// oscuro (map/palette.js ZONA_HEX y ZONA_OSCURO; el tono oscuro la separa del tinte de un aviso del
// mismo color, que desde zoom 13 queda en 5 a 7 %).
// Desde zoom 13 se ven los polígonos (con el aura suave debajo en zoom 13, donde aún miden pocos
// píxeles) y desde zoom 14 el rótulo «zona que podría inundarse» junto al río; con el mapa más
// alejado, si hay señales, un "aura" del color del nivel a lo largo del río (estilos/mapa.css:
// [data-zoom-banda]). Con aviso hidrológico, o el río en alerta o emergencia, se marcan los centros
// poblados que SENAMHI nombra en sus avisos del río.
// Si SIFEC no pudo leer alguna fuente de esas señales (avisos hidrológicos o de lluvia de SENAMHI,
// ANA; latido del worker, map/saludCapas.js), la nota no dice "ningún río tiene señales": dice que
// no todo se pudo revisar y qué falló.
//
// Ríos del país con trazo de ANA (vista rio_cauce_mapa, lib/cauces.js; el Mashcón no se repite):
//   - zonas estimadas (vista rio_cauce_zona_mapa, la genera el cargador de relieve: bajo_2m y bajo_3m),
//     con los mismos estilos y tonos que las del Mashcón por el estado del río (lib/cauces.js estadoRio
//     y tonoZona: ámbar atentos, naranja alerta, rojo emergencia, azul medido sin señales y gris sin
//     medición ni aviso). Se piden para TODOS los ríos con trazo cuya caja toca la vista, con o sin
//     lectura de ANA: el río sin estación de medición (Chonta, Ichu, Huatanay, Moche, Reque) y el que
//     tiene estación sin dato reciente (un corte de ANA) también muestran sus zonas, en gris. Desde
//     zoom 12 (ZONAS_DESDE; nunca el país entero) y se ven desde zoom 13 (ZONAS_SE_VEN_DESDE) como las
//     del Mashcón. Si la vista aún no existe o el río no tiene zonas, no se dibuja nada y no falla. La
//     nota de la capa dice qué zonas se ven en la vista de ahora (lib/cauces.js notaZonasPais). Las de los
//     ríos que quedan lejos (su trazo fuera de la vista ampliada 3 veces, o con el mapa en zoom 11 o menos)
//     se quitan del mapa: si se vuelve, salen de la caché de lib/queries.js.
//   - la franja de atención (rio_cauce_mapa.franja: banda de 60, 120 o 250 m a cada lado del trazo
//     según el largo del río, o más si el río tiene un ancho mínimo cargado, rio_cauce.ancho_min_m:
//     lib/cauces.js anchoFranja) SOLO cuando el río está en alerta o emergencia: contorno punteado de
//     1 px y relleno muy suave del color del nivel, desde zoom 13 (antes mide 1-6 px; con el mapa
//     alejado queda el aura de siempre a lo largo del cauce). Es referencial: marca el entorno inmediato
//     del río a vigilar, NO es un mapa de inundación ni dice hasta dónde llegaría el agua.
//   - solo una estación SIN trazo que crece hasta su alerta o emergencia (dato ANA) sigue con el
//     círculo de 2,5 km alrededor. Un río muy bajo (vaciante) no enciende nada. Los centros poblados
//     que SENAMHI nombra solo se conocen para el Mashcón (rio_vigilado.lugares_aviso).
const RADIO_M = 2500;
// gris de las muestras de la leyenda que solo dicen la forma (--muted-foreground en hex): van sin relleno,
// solo el borde, para no confundirse con el gris de "no sabemos si el río está crecido"
const GRIS_MUESTRA = "#6B6B6B";
const SIN_RELLENO = "transparent";
const ACENTO = { atentos: 2, alerta: 3, emergencia: 4 };
const ESPERA_VISTA_MS = 150; // tras moveend, antes de pedir las zonas de los ríos a la vista
const MARGEN_VISTA = 0.2; // 20 % alrededor de la vista: un arrastre corto no vuelve a pedir
// las zonas de un río cuyo trazo queda fuera de la vista ampliada 3 veces (100 % a cada lado) se quitan del
// mapa; con el mapa en zoom 11 o menos (SOLTAR_TODO_BAJO_ZOOM, uno menos que ZONAS_DESDE), todas: Leaflet
// vuelve a proyectar cada polígono en cada zoom aunque el CSS lo esconda, y recorrer ciudades juntaba
// decenas de miles de vértices
const MARGEN_SOLTAR = 1;
const SOLTAR_TODO_BAJO_ZOOM = ZONAS_DESDE - 1;
const minuscula = (t) => t.charAt(0).toLowerCase() + t.slice(1);
const num = (v) => cifra(v, 1); // coma decimal, como en toda la web (lib/formato.js)

// La señal que manda en un río del país y qué hacer: para el aura, la franja y las zonas.
function senalYAccion(est) {
  const { cauce, zona, t } = est;
  const aviso = cauce.porAviso ? zona.avisoHidro : null;
  const principal = zona.senales[0];
  const accion =
    zona.nivel === "emergencia"
      ? "Aléjate de la orilla, no cruces el río y sigue las indicaciones de Defensa Civil."
      : zona.nivel === "alerta"
        ? "Aléjate de la orilla y no cruces el río."
        : null;
  return { aviso, principal, accion, t };
}

// Popup del aura de un río del país: la señal que manda (ANA o el aviso de SENAMHI) y qué es el aura. La
// lectura que mandaron teléfonos con la app SIFEC lo dice ("En alerta (ANA, desde teléfonos con la app SIFEC)").
function popupAura(rio, est) {
  const { fila } = rio;
  const { cauce, peor } = est;
  const { aviso, principal, accion, t } = senalYAccion(est);
  return popupHtml({
    title: fila.nombre,
    meta: [aviso ? `Aviso hidrológico ${cauce.color} (SENAMHI)` : `${t?.etiqueta ?? "Sin estación de ANA"} (${fuenteLectura(peor)})`, peor ? `Estación ${peor.estacion}` : null, fila.departamento],
    resumen: principal ? `${principal.titulo}. ${principal.texto}` : null,
    nota: [
      aviso && t ? `Última medición de ANA${deTelefonos(peor) ? ` (${DESDE_TELEFONOS})` : ""}: ${t.frase}` : null,
      accion,
      "El aura marca el cauce que hay que vigilar, no hasta dónde llegaría el agua. Al acercarte (zoom 13) se ve la franja de atención junto al río y, si SIFEC las estimó con el relieve, las zonas que podría afectar.",
      `Trazo del río: ${fila.fuente}.`,
    ],
    enlace: aviso && enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : null,
  });
}

// Popup de la franja de atención de un río del país (solo en alerta o emergencia). Su ancho (ancho_m de
// rio_cauce_mapa) sale del largo del río o de un ancho mínimo cargado para él (lib/cauces.js anchoFranja):
// "según el tamaño del río" vale para los dos.
function popupFranja(rio, est, anchoM) {
  const { fila } = rio;
  const { cauce, peor } = est;
  const { aviso, principal, accion, t } = senalYAccion(est);
  return popupHtml({
    title: `Franja de atención · ${minuscula(fila.nombre)}`,
    meta: [aviso ? `Aviso hidrológico ${cauce.color} (SENAMHI)` : `${t?.etiqueta ?? "Sin estación de ANA"} (${fuenteLectura(peor)})`, peor ? `Estación ${peor.estacion}` : null, fila.departamento],
    resumen: principal ? `${principal.titulo}. ${principal.texto}` : null,
    nota: [
      accion,
      `${FRASES_RIO_PAIS.franjaPopup}${anchoM != null ? ` Aquí mide ${anchoM} m a cada lado del trazo (según el tamaño del río).` : ""}`,
      `Trazo del río: ${fila.fuente} (${licenciaCorta(fila.licencia)}).`,
      "Ante una emergencia sigue las indicaciones de Defensa Civil (INDECI).",
    ],
    enlace: aviso && enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : null,
  });
}

// Popup de una zona estimada de un río del país: qué es, el estado de hoy, método, fuente y licencia. En
// gris (sin medición de ANA que valga, sin la hidrometría de SENAMHI en normal y sin aviso hidrológico:
// lib/cauces.js tonoZona), por qué no tiene color (lib/cauces.js lineasGris), nunca "sin señales" ni
// "normal". En azul por la hidrometría de SENAMHI, eso, con su estación y su hora (lineaSenamhiAzul), como la
// calma de la tarjeta. `ctx`: { corteLargo, anaUltima } de la capa, para la frase del corte largo de ANA con la
// fecha del país.
const QUE_ES = {
  bajo_2m: "Terreno que queda menos de 2 m por encima del río: si el río se desborda, es lo primero que podría inundarse.",
  bajo_3m: "Terreno entre 2 y 3 m por encima del río: podría inundarse con una crecida mayor; es la franja más incierta.",
};
function popupZonaPais(rio, est, z, { corteLargo = false, anaUltima = null } = {}) {
  const { fila } = rio;
  const { cauce, zona, peor, senamhi = null } = est;
  const title = `${z.subtipo === "bajo_2m" ? "Zona baja junto al río" : "Zona algo más alta"} · ${minuscula(fila.nombre)}`;
  // un pedazo chico de una zona partida por tono (partirPorSenamhi) no dice "0 km²"
  const area = z.area_km2 == null ? null : z.area_km2 < 0.1 ? "menos de 0,1 km²" : `${num(z.area_km2)} km²`;
  // qué es la zona y de dónde sale (igual con o sin color)
  const estimacion = [
    `${FRASES_RIO_PAIS.metodo}${z.metodo ? ` Método: ${z.metodo}.` : ""}`,
    z.fuente ? `Relieve: ${z.fuente}${z.licencia ? ` (${z.licencia})` : ""}.` : null,
    z.nota,
    z.atribucion,
    "Ante una emergencia sigue las indicaciones de Defensa Civil (INDECI).",
  ];
  if (tonoZona(zona, senamhi) === "sin_dato") {
    const gris = lineasGris({ fila, zona, caudal: peor, corteLargo, anaUltima, senamhi });
    return popupHtml({
      title,
      meta: [gris.etiqueta, area, fila.departamento],
      resumen: QUE_ES[z.subtipo] ?? null,
      nota: [...gris.lineas, ...estimacion],
      enlace: enlaceSeguro(gris.url) ? { href: gris.url, texto: "Ver el aviso de SENAMHI" } : null,
    });
  }
  if (azulPorSenamhi(zona, senamhi)) {
    const azul = lineaSenamhiAzul({ fila, zona, caudal: peor, senamhi });
    return popupHtml({
      title,
      meta: ["Sin señales ahora", azul.etiqueta, area, fila.departamento],
      resumen: QUE_ES[z.subtipo] ?? null,
      nota: [azul.texto, ...estimacion],
    });
  }
  const { aviso, principal, accion, t } = senalYAccion(est);
  return popupHtml({
    title,
    meta: [
      tituloZona(zona),
      aviso ? `aviso hidrológico ${cauce.color} (SENAMHI)` : t ? `${t.etiqueta} (ANA${peor ? `, ${peor.estacion}` : ""})` : null,
      area,
      fila.departamento,
    ],
    resumen: QUE_ES[z.subtipo] ?? null,
    nota: [
      principal ? `${principal.titulo}. ${principal.texto}` : "Hoy el río no tiene señales de crecida: la zona sigue siendo una zona que podría inundarse.",
      accion,
      ...estimacion,
    ],
    enlace: aviso && enlaceSeguro(aviso.url) ? { href: aviso.url, texto: "Ver el aviso de SENAMHI" } : null,
  });
}

// Estilo de cada zona por su tipo y subtipo (null: no se dibuja; bajo_1m queda dentro de bajo_2m) y el tono
// de su río (lib/cauces.js tonoZona). Relleno suave del color y línea de 1 px en su tono oscuro: punteada en
// la estimación de SIFEC con el relieve, continua en el estudio INDECI-PNUD 2005. Dentro de cada tipo, la
// zona más baja (bajo_2m) o la de mayor inundación (mayor) lleva el relleno más fuerte; como cae dentro de
// la otra, los dos rellenos se suman y se lee aún más intensa (sin rayado).
const RELLENO = { estimada: { bajo_2m: 0.18, bajo_3m: 0.14 }, estudio: { mayor: 0.18, menor: 0.14 } };
const PUNTEADO_ZONA = "4 3";
function estilo(z, tono) {
  const relleno = RELLENO[z.tipo]?.[z.subtipo];
  if (relleno == null) return null;
  return {
    color: ZONA_OSCURO[tono],
    weight: 1,
    opacity: 1,
    ...(z.tipo === "estimada" ? { dashArray: PUNTEADO_ZONA } : {}),
    fillColor: ZONA_HEX[tono],
    fillOpacity: relleno,
  };
}

// Dibuja un polígono de zona en `group` (la clase .sin-dato marca las grises). Devuelve la capa o null.
function dibujarZona(group, map, z, tono, popup, clase = "") {
  const s = estilo(z, tono);
  if (!s) return null;
  return L.geoJSON(z.geojson, { pane: "zonaRio", style: { className: `zona-pol${clase}${tono === "sin_dato" ? " sin-dato" : ""}`, ...s } })
    .bindPopup(popup, opcionesPopup(map, { acento: ACENTO[tono] }))
    .addTo(group);
}

// Sigue la vista mientras la capa esté encendida: desde zoom 12 pide (una vez por río, caché de
// lib/queries.js) y dibuja las zonas estimadas de los ríos del país cuya caja toca la vista, con o sin
// lectura de ANA, del tono de su estado (lib/cauces.js tonoZona: gris si no se sabe cómo está el río). Es
// un L.layerGroup vacío dentro de `group`: al quitarlo (se apaga la capa o se vuelve a dibujar) suelta el
// evento. Tras cada movimiento y cada respuesta, `alCambiar(vista)` dice lo que hay en la vista de ahora
// para la nota de la capa (lib/cauces.js notaZonasPais): los ríos con zonas que se ven, si todavía se
// esperan o no se pudieron leer las de algún río a la vista, si los ríos a la vista no tienen zonas y si
// se ven las del Mashcón (`vigiladas`: sus partesZona). `ctx` ({ corteLargo, anaUltima }) va a los popups.
// Al revisar la vista, las zonas de los ríos que quedaron lejos (MARGEN_SOLTAR, SOLTAR_TODO_BAJO_ZOOM) se
// quitan del grupo y se vuelven a pedir (de la caché) si el río vuelve a la vista.
function seguirZonas(group, map, { nacionales, estados, vigiladas = [], ctx = {}, alCambiar }) {
  const pedidos = new Set(); // rio_ana ya pedidos (con o sin zonas)
  const esperando = new Set(); // pedidos sin respuesta todavía
  const fallidos = new Set(); // pedidos que fallaron: se vuelven a pedir al mover el mapa
  const sinZonas = new Set(); // ríos que respondieron sin zonas
  // rio_ana -> { nombre, grupos: [{ tono, senamhi, partes }], capas } de los ríos con zonas dibujadas (capas: sus
  // polígonos; grupos: uno por tono, dos si unos pedazos van en azul por SENAMHI y otros en gris)
  const dibujados = new Map();
  let espera = 0;
  let vivo = false;

  const cajaVista = () => {
    const b = map.getBounds();
    return [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()];
  };

  // lo que hay en la vista de ahora (sin margen), para la nota
  const contar = () => {
    if (!vivo) return;
    const vista = cajaVista();
    const zoom = map.getZoom();
    const ids = zoom >= ZONAS_DESDE ? enVista(nacionales, vista).map((r) => r.fila.rio_ana) : [];
    alCambiar?.({
      zoom,
      aLaVista: [...dibujados.values()].flatMap(({ nombre, grupos }) =>
        grupos.filter((g) => zonaEnVista(g.partes, vista)).map(({ tono, senamhi }) => ({ nombre, tono, senamhi }))
      ),
      buscando: ids.some((id) => esperando.has(id)),
      fallo: ids.some((id) => fallidos.has(id)),
      // "no tienen zonas" solo si ninguno las tiene (ni el Mashcón cerca: sus zonas son de otra vista)
      sinZonas: ids.length > 0 && ids.every((id) => sinZonas.has(id)) && !vigiladas.some((p) => cajasSeCruzan(p.caja, vista)),
      otras: zonaEnVista(vigiladas, vista),
    });
  };

  const pedirZonas = async (ids) => {
    for (const id of ids) {
      pedidos.add(id);
      esperando.add(id);
      fallidos.delete(id);
    }
    let filas;
    try {
      filas = await getCaucesZonas(ids);
    } catch (e) {
      console.error("capa zona: zonas de los ríos del país", e);
      for (const id of ids) {
        pedidos.delete(id); // se vuelve a intentar al mover el mapa
        esperando.delete(id);
        fallidos.add(id);
      }
      contar();
      return;
    }
    for (const id of ids) esperando.delete(id);
    // la capa se apagó o se volvió a dibujar: nada que dibujar en este grupo; si vuelve a encenderse, se
    // piden otra vez (de la caché)
    if (!vivo) {
      for (const id of ids) pedidos.delete(id);
      return;
    }
    const zonas = zonasDeCauce(filas ?? []); // null: la vista aún no existe
    for (const rio of nacionales) {
      const id = rio.fila.rio_ana;
      if (!ids.includes(id)) continue;
      const deRio = zonas.filter((z) => z.rio === id);
      if (!deRio.length) {
        sinZonas.add(id);
        continue;
      }
      const est = estados.get(id);
      // sin una medición de ANA que decida el tono, la hidrometría de SENAMHI pedazo por pedazo (senamhiCerca)
      const piezas = tonoZona(est?.zona) === "sin_dato" && est?.senamhiEn ? partirPorSenamhi(deRio, est.senamhiEn) : deRio.map((z) => ({ z, senamhi: null }));
      const capas = [];
      const grupos = new Map(); // tono y SENAMHI -> { tono, senamhi, partes }
      for (const { z, senamhi } of piezas) {
        const tono = tonoZona(est?.zona, senamhi);
        const estZ = { ...est, senamhi };
        const c = dibujarZona(group, map, z, tono, () => popupZonaPais(rio, estZ, z, ctx), " nac");
        if (c) capas.push(c);
        const azul = azulPorSenamhi(est?.zona, senamhi);
        const clave = `${tono}|${azul}`;
        if (!grupos.has(clave)) grupos.set(clave, { tono, senamhi: azul, partes: [] });
        grupos.get(clave).partes.push(...partesZona(z.geojson));
      }
      dibujados.set(id, { nombre: rio.fila.nombre, grupos: [...grupos.values()], capas });
    }
    contar();
  };

  // quita del grupo las zonas de los ríos que quedaron lejos (y los olvida: si vuelven a la vista, se piden
  // otra vez, de la caché)
  const soltarLejanos = (vista, zoom) => {
    const cerca = zoom <= SOLTAR_TODO_BAJO_ZOOM ? null : cajaConMargen(vista, MARGEN_SOLTAR);
    for (const [id, d] of dibujados) {
      if (cerca && cajasSeCruzan(GEOMETRIAS.get(id)?.caja, cerca)) continue;
      for (const c of d.capas) group.removeLayer(c);
      dibujados.delete(id);
      pedidos.delete(id);
    }
  };

  const revisar = () => {
    if (!vivo) return;
    const vista = cajaVista();
    soltarLejanos(vista, map.getZoom());
    const caja = cajaConMargen(vista, MARGEN_VISTA);
    const ids = riosParaZonas(nacionales, caja, map.getZoom()).filter((id) => !pedidos.has(id));
    if (ids.length) pedirZonas(ids);
    contar();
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
  });
  gancho.addTo(group);
}

// La hidrometría de SENAMHI de los ríos, con la hora de la carga (`ahora`, ISO):
//   pais       { rio_ana: { delRio, deptos } } los códigos de las estaciones del trazo (map/luzRio.js
//              estacionesSenamhiDelTrazo) y los de las de su departamento (o los de un río que cruza varios):
//              el tono se decide pedazo por pedazo de sus zonas (senamhiCerca), al dibujarlas
//   filas      { codigo: fila de hidro_senamhi_actual } de esos códigos
//   vigilados  { id: lib/zonaAhora.js senamhiDeZona } con las estaciones de su río por nombre (el Mashcón:
//              un río corto, todas cerca de sus zonas)
// Solo los ríos del país con alguna estación de SENAMHI en el trazo. Sin la red (null), {}.
export function senamhiPorRio({ cauces = null, rios = null, hidro = null, ahora = new Date() } = {}) {
  if (!Array.isArray(hidro) || !hidro.length) return {};
  const deDeptos = (texto) => {
    const claves = clavesDeptos(texto);
    return hidro.filter((h) => claves.includes(claveDepto(h?.departamento)));
  };
  const filas = {};
  const guardar = (lista) => lista.map((h) => ((filas[h.codigo] = h), h.codigo));
  const pais = {};
  for (const f of cauces ?? []) {
    const delRio = estacionesSenamhiDelTrazo(f, hidro, GEOMETRIAS.get(f.rio_ana)?.caja ?? null);
    if (delRio.length) pais[f.rio_ana] = { delRio: guardar(delRio), deptos: guardar(deDeptos(f.departamento)) };
  }
  const vigilados = {};
  for (const r of rios ?? []) {
    const s = senamhiDeZona(estacionesDelRio(hidro, r.rio_ana ?? r.nombre ?? ""), deDeptos(r.departamento), ahora);
    if (s) vigilados[r.id] = s;
  }
  return { pais, filas, vigilados, ahora: new Date(ahora).toISOString() };
}

// Lo que dice la hidrometría de SENAMHI de un río del país en el punto [lat, lon] (un pedazo de su zona), con la
// regla de la calma de la tarjeta (lib/zonaAhora.js senamhiDelRio): lib/zonaAhora.js senamhiDeZona con las
// estaciones del trazo a SENAMHI_CERCA_KM o menos del punto (lib/cauces.js) y las de su departamento, que impiden
// la calma estén donde estén. Sin estaciones frescas cerca, pero con las del río en normal más lejos: { normal:
// null, enNormal: null, marca: null, lejos } (el popup lo dice: lib/cauces.js lineaSenamhiGris). null si el río
// no tiene estaciones de SENAMHI o nada fresco que decir. Una vez por río y estaciones cercanas (MEMO_CERCA): el
// Chira tiene unos 500 pedazos de zona y tres estaciones.
const MEMO_CERCA = new WeakMap(); // senamhi -> Map(rio_ana y códigos cercanos -> lo que dice)
export function senamhiCerca(senamhi, rioAna, punto) {
  const r = senamhi?.pais?.[rioAna];
  if (!r || !Array.isArray(punto)) return null;
  const de = (codigos) => codigos.map((c) => senamhi.filas?.[c]).filter(Boolean);
  const delRio = de(r.delRio);
  const cerca = delRio.filter(
    (f) => f.lat != null && f.lon != null && haversineKm(punto[0], punto[1], Number(f.lat), Number(f.lon)) <= SENAMHI_CERCA_KM
  );
  let memo = MEMO_CERCA.get(senamhi);
  if (!memo) MEMO_CERCA.set(senamhi, (memo = new Map()));
  const clave = `${rioAna}|${cerca.map((f) => f.codigo).join(",")}`;
  if (!memo.has(clave)) {
    const ahora = new Date(senamhi.ahora ?? Date.now());
    const deptos = de(r.deptos);
    const aqui = senamhiDeZona(cerca, deptos, ahora);
    const todo = aqui ? null : senamhiDeZona(delRio, deptos, ahora);
    memo.set(clave, aqui ?? (todo?.normal ? { normal: null, enNormal: null, marca: null, lejos: todo.normal } : todo));
  }
  return memo.get(clave);
}

// Las zonas de un río partidas por lo que dice la hidrometría de SENAMHI en cada pedazo (`senamhiEn([lat, lon])`,
// senamhiCerca en el centro de la caja del pedazo): un pedazo cerca de una estación en normal va en azul y uno
// lejos, en gris, aunque sean de la misma zona. -> [{ z (la zona con solo esos pedazos y su área, lib/geo.js
// areaKm2), senamhi }], en el orden de las zonas (bajo_3m primero, como zonasDeCauce)
export function partirPorSenamhi(zonas, senamhiEn) {
  const salida = [];
  for (const z of zonas ?? []) {
    const porClave = new Map(); // JSON de lo que dice SENAMHI -> { senamhi, poligonos }
    for (const { anillos, caja } of partesZona(z.geojson)) {
      const senamhi = senamhiEn([(caja[1] + caja[3]) / 2, (caja[0] + caja[2]) / 2]) ?? null;
      const clave = JSON.stringify(senamhi);
      if (!porClave.has(clave)) porClave.set(clave, { senamhi, poligonos: [] });
      porClave.get(clave).poligonos.push(anillos);
    }
    if (porClave.size <= 1) {
      salida.push({ z, senamhi: porClave.values().next().value?.senamhi ?? null });
      continue;
    }
    for (const { senamhi, poligonos } of porClave.values())
      salida.push({ z: { ...z, area_km2: areaKm2(poligonos), geojson: { type: "MultiPolygon", coordinates: poligonos } }, senamhi });
  }
  return salida;
}

export default {
  id: "zona",
  grupo: "Alertas y avisos",
  label: "Zonas que un río podría afectar",
  Icon: ShieldAlert,
  defaultVisible: true,
  refreshMs: 5 * 60_000, // señales de lluvia y avisos: cada 5 min
  // la línea dice de dónde sale la zona (muestras de solo borde, en gris) y el color, el nivel de hoy
  legend: [
    {
      forma: "rayado", // components/LayersPanel.jsx: relleno suave y borde punteado de 1 px
      color: SIN_RELLENO,
      borde: GRIS_MUESTRA,
      label:
        "Línea punteada: zona que podría inundarse si el río se desborda (estimación SIFEC con el relieve; en el mapa, el relleno más tenue es terreno algo más alto; también en los ríos del país que la tienen, desde zoom 13)",
    },
    {
      zona: true,
      color: SIN_RELLENO,
      borde: GRIS_MUESTRA,
      label: "Línea continua: zona inundable según el estudio INDECI-PNUD 2005 (Mashcón; en el mapa, el relleno más intenso es la de mayor inundación)",
    },
    // la línea, en el tono oscuro de su nivel como en el mapa (estilo())
    { zona: true, color: ZONA_HEX.emergencia, borde: ZONA_OSCURO.emergencia, label: "Rojo: el río pasó su nivel de emergencia (ANA) o hay aviso hidrológico rojo (SENAMHI)" },
    { zona: true, color: ZONA_HEX.alerta, borde: ZONA_OSCURO.alerta, label: "Naranja: pasó su nivel de alerta (ANA) o hay aviso hidrológico naranja" },
    { zona: true, color: ZONA_HEX.atentos, borde: ZONA_OSCURO.atentos, label: "Ámbar, atentos: señales de crecida o de lluvia fuerte en su cuenca" },
    {
      zona: true,
      color: ZONA_HEX.sin_senales,
      borde: ZONA_OSCURO.sin_senales,
      label:
        "Azul: zona que podría inundarse si el río se desborda; hoy sin señales de crecida, según una medición reciente de ANA o, sin ella, la hidrometría de SENAMHI en nivel normal en una estación del río a 40 km o menos",
    },
    // la de los ríos sin medición: no se lee como calma (lib/cauces.js tonoZona)
    {
      zona: true,
      color: ZONA_HEX.sin_dato,
      borde: ZONA_OSCURO.sin_dato,
      label:
        "Gris: no sabemos si el río está crecido (no tiene estación de medición, o no hay una medición reciente de ANA ni una estación de SENAMHI del río a 40 km o menos en nivel normal que diga que está tranquilo, y no hay aviso hidrológico); sigue siendo una zona que podría inundarse",
    },
    { forma: "punto", label: "Lugar que SENAMHI nombra como posible afectado (con aviso del río)" },
    {
      forma: "aura",
      color: ZONA_HEX.alerta,
      label: "Aura a lo largo del cauce (mapa alejado): río del país que pasó su nivel de alerta o de emergencia (ANA) o con aviso hidrológico de SENAMHI; marca el río a vigilar",
    },
    { forma: "franja", color: ZONA_HEX.alerta, borde: ZONA_OSCURO.alerta, label: `${FRASES_RIO_PAIS.franjaLeyenda}; solo con el río en alerta o emergencia, desde zoom 13` },
    { forma: "circulo", color: NIVEL_HEX.alerta, label: "Círculo: zona a vigilar alrededor de una estación en alerta cuyo río no tiene trazo cargado" },
  ],
  fuente:
    "Zona baja: estimación de SIFEC con el relieve (Copernicus GLO-30 © DLR e.V. 2010-2014 y © Airbus Defence and " +
    "Space GmbH 2014-2018, provisto bajo COPERNICUS por la Unión Europea y la ESA); no es un mapa oficial de " +
    "inundación. Zona inundable: INDECI-PNUD (2005), digitalizado por SIFEC. Señales: ANA y SENAMHI. Trazo del " +
    "Mashcón: © colaboradores de OpenStreetMap (ODbL). Trazo y franja de los ríos del país: ANA - GeoSNIRH (la franja " +
    "es una banda de ancho fijo junto al trazo, referencial).",
  load: () =>
    Promise.all([
      getCaudales(),
      getRiosVigilados(),
      getZonasRio(),
      getSenalesRio(),
      getIncidentesRio(),
      // los ríos del país son opcionales: si fallan quedan los círculos de antes
      getCaucesRios().catch((e) => (console.error("capa zona: ríos del país", e), null)),
      getSenalesCauces().catch((e) => (console.error("capa zona: avisos de los ríos del país", e), null)),
      // latido del worker: qué fuentes de las señales no se pudieron leer (textos cortos)
      getLatido().catch(() => null),
      // la hidrometría de SENAMHI: sin medición de ANA, su nivel normal sostiene el azul (senamhiPorRio)
      getHidroSenamhiActual().catch((e) => (console.error("capa zona: hidrometría de SENAMHI", e), null)),
    ]).then(async ([caudales, rios, zonas, senales, incidentes, cauces, senalesCauces, latido, hidro]) => {
      // de cuándo es lo último de ANA y si es un corte largo: como la capa de ríos (map/saludCapas.js)
      const [anaUltima, ultimasSinHoy] = await Promise.all([
        anaUltimaCapa(caudales, getUltimaLecturaCaudal),
        ultimasSinFila(rios, caudales, ultimaLecturaCaudal),
      ]);
      // cuándo llegó lo último de ANA (ts_captura): la hora del relevo de ANA detenido, como titular.py ana_desde
      const anaCaptura = capturaMasNueva(caudales);
      const corteLargo = corteLargoCapa(latido, { anaUltima, anaCaptura });
      const filasCauce = cauces ? aligerar(cauces) : null; // las geometrías quedan en lib/cauces.js GEOMETRIAS
      return {
        caudales, rios, zonas, senales, incidentes,
        cauces: filasCauce,
        senalesCauces: senalesCauces ?? [],
        fallas: fallasCapa(latido, "zona", { anaUltima, anaCaptura }),
        corteLargo,
        // la fecha del país para el popup de una zona en gris en un corte largo ("Los caudales de ANA no
        // llegan a SIFEC desde el 19 dic."); fuera del corte no hace falta (y cambiaría la huella cada hora)
        anaUltima: corteLargo ? anaUltima : null,
        ultimas: corteLargo ? ultimasSinHoy : {},
        // cuántas horas vale una lectura de ANA para el azul: con ANA atrasada solo las de 3 h, como la tarjeta y
        // el titular (lib/zonaAhora.js LECTURA_ATRASADA_H, titular.py FRESCO_H)
        ventanaH: anaAtrasada(null, anaUltima) ? VENTANA_MEDIDOS_H : VENTANA_CON_DATO_H,
        // lo que dice la hidrometría de SENAMHI de cada río (decidido aquí con la hora de la carga: cambia la
        // huella cuando una lectura deja de ser fresca)
        senamhi: senamhiPorRio({ cauces: filasCauce, rios, hidro }),
      };
    }),
  render(
    group,
    {
      caudales, rios, zonas, senales, incidentes, cauces = null, senalesCauces = [], fallas = [], corteLargo = false, anaUltima = null,
      ultimas = {}, ventanaH = VENTANA_CON_DATO_H, senamhi = {},
    },
    { map, avisar }
  ) {
    const vigilados = rios ?? [];
    const estados = [];
    const partesVigiladas = []; // partesZona de las zonas del Mashcón (la nota de los ríos del país las mira)
    let simulada = false;

    for (const r0 of vigilados) {
      const sim = conSimulacion({
        rio: r0,
        caudal: caudalDelRio(r0, caudales),
        senal: senales?.find((s) => s.rio === r0.id) ?? null,
      });
      simulada ||= sim.activa;
      const { rio: r, caudal } = sim;
      const estado = estadoZona({ caudal, senal: sim.senal, corteLargo, estacion: r.estacion_ana, ultima: ultimas[r.id] ?? null, ventanaH });
      const { nivel } = estado;
      // el tono de sus zonas: el del nivel o, sin señales, azul solo con una medición de ANA que vale o la
      // hidrometría de SENAMHI en normal (si no, gris)
      const deSenamhi = sim.activa ? null : senamhi.vigilados?.[r.id] ?? null;
      const tono = tonoZona(estado, deSenamhi);
      estados.push({ rio: r, estado });
      const deRio = (zonas ?? []).filter((z) => z.rio === r.id && z.tipo !== "faja");
      partesVigiladas.push(...deRio.flatMap((z) => partesZona(z.geojson)));
      const inc = (incidentes ?? []).filter((i) => i.rio === r.id);
      const op = opcionesPopup(map, { acento: ACENTO[nivel] });
      const popup = (zona) => () => popupZonaRio({ rio: r, zona, estado, caudal, incidentes: inc, senamhi: deSenamhi });

      // con el mapa alejado la franja mide pocos píxeles: si hay señales, el aura a lo largo del río
      // (antes que los polígonos: en zoom 13 va debajo de ellos)
      if (nivel !== "sin_senales" && r.cauce) {
        const principal = deRio.find((z) => z.subtipo === "bajo_2m") ?? deRio[0] ?? null;
        L.geoJSON(r.cauce, {
          pane: "zonaRio",
          // grosor y opacidad por zoom: estilos/mapa.css .zona-aura (estos valores, solo de respaldo)
          style: { className: "zona-aura", color: ZONA_HEX[nivel], opacity: 0.3, weight: 18 },
        })
          .bindPopup(popup(principal), op)
          .addTo(group);
      }

      for (const z of deRio) dibujarZona(group, map, z, tono, popup(z));

      // «zona que podría inundarse» escrito junto al río, del lado de abajo (el nombre del río va
      // arriba), desde zoom 14: dice qué es la zona sin abrir la leyenda. A 17 px de la línea: con el
      // cauce fino (estilos/mapa.css) queda junto al río, del otro lado que su nombre (rotuloLinea, -7)
      if (deRio.length && r.guia_rotulo?.type === "LineString") {
        const guia = r.guia_rotulo.coordinates.map(([lon, lat]) => [lat, lon]);
        const c = caudal?.lat != null ? [[caudal.lat, caudal.lon]] : [];
        rotuloLinea(map, guia, "zona que podría inundarse", {
          pane: "rioCauce", dy: 17, clase: `zona-nombre n-${tono}`, repetir: 1, evitar: c,
        }).addTo(group);
      }

      // centros poblados que SENAMHI nombra en sus avisos del río (el punto marca el caserío)
      if (estado.avisoHidro || nivel === "alerta" || nivel === "emergencia") {
        for (const l of r.lugares_aviso ?? []) {
          if (!l.mapa || l.lat == null || l.lon == null) continue;
          L.marker([l.lat, l.lon], { icon: iconoLugar(l.nombre), keyboard: true })
            .bindTooltip(escapeHtml(l.nombre), { className: "tip", direction: "top", offset: [0, -6] })
            .bindPopup(
              popupHtml({
                title: l.nombre,
                resumen: `SENAMHI lo nombra entre las «potenciales áreas de afectación» de sus avisos del ${minuscula(r.nombre)}.`,
                nota: "Punto del centro poblado (INEI/IGN/MINEDU): marca el caserío, no la zona afectada.",
              })
            )
            .addTo(group);
        }
      }
    }

    // ríos del país con trazo (sin el Mashcón): estado de hoy (con la simulación de desarrollo,
    // ?simular=rio:<rio_ana>:alerta); todos piden sus zonas, con o sin lectura (seguirZonas); en alerta
    // o emergencia, además, el aura a lo largo del cauce (trazo de ~50 m: el aura es ancha, no hace falta
    // el fino) y la franja de atención, que llega aparte
    const { rios: emparejados, sinTrazo } = emparejarCauces(cauces ?? [], caudales, vigilados);
    const nacionales = [];
    const estadosPais = new Map(); // rio_ana -> estadoRio
    const fuertes = [];
    const franjas = []; // nombres de los ríos con franja dibujada
    // lo que hay a la vista (seguirZonas); hasta su primera revisión, solo el zoom (y, desde ZONAS_DESDE, que
    // las zonas todavía se buscan: no se dice que no hay)
    let vista = { zoom: map.getZoom(), buscando: map.getZoom() >= ZONAS_DESDE };
    let notaBase = "";
    let devuelta = null; // la nota que ya se ve (JSON): la primera la devuelve render(), las que siguen van por avisar()
    const notaPais = () => (nacionales.length ? notaZonasPais(vista) : "");
    const notaFinal = () => notaCapa([notaBase, notaAuras(fuertes, franjas), notaPais()].filter(Boolean).join(" "), fallas);
    // la nota se completa después: la franja y las zonas llegan aparte, y la vista cambia (MapView deja llegar el
    // `avisar` de este dibujo mientras siga a la vista, también tras una recarga con los mismos datos)
    const avisarNota = () => {
      if (devuelta == null) return;
      const nota = notaFinal();
      const clave = JSON.stringify(nota);
      if (clave === devuelta) return;
      if (avisar?.(nota) !== false) devuelta = clave;
    };
    for (const rio0 of emparejados) {
      const id = rio0.fila.rio_ana;
      const sim = simularCauce({ rioAna: id, lecturas: rio0.lecturas, avisos_hidro: avisosDe(senalesCauces, id) });
      simulada ||= sim.activa;
      const rio = sim.activa ? { ...rio0, lecturas: sim.lecturas } : rio0;
      // con la hidrometría de SENAMHI del río pedazo por pedazo de sus zonas (senamhiCerca; sin la simulación de
      // desarrollo, que es de ANA o de un aviso)
      const est = {
        ...estadoRio({ lecturas: sim.lecturas, avisos_hidro: sim.avisos_hidro, corteLargo, ventanaH }),
        senamhiEn: sim.activa || !senamhi.pais?.[id] ? null : (punto) => senamhiCerca(senamhi, id, punto),
      };
      const g = GEOMETRIAS.get(id);
      // sin trazo no hay vista que mirar; sin lectura ni aviso sí se piden sus zonas (en gris: tonoZona),
      // pero el aura y la franja quedan solo para el río en alerta o emergencia
      if (!g?.lejos.length) continue;
      nacionales.push(rio);
      estadosPais.set(id, est);
      if (!esFuerte(est)) continue;
      const nivel = est.cauce.estado; // alerta | emergencia
      fuertes.push(rio.fila.nombre);
      const aura = L.polyline(aLatLngs(g.lejos), { pane: "zonaRio", className: "zona-aura nac", color: ZONA_HEX[nivel], opacity: 0.3, weight: 18 })
        .bindPopup(() => popupAura(rio, est), opcionesPopup(map, { acento: ACENTO[nivel] }))
        .addTo(group);
      // la franja de atención (rio_cauce_mapa.franja) se pide por río solo aquí: si falla o la vista
      // aún no la trae, queda el aura
      getFranjaRio(id)
        .then((f) => {
          if (!f?.franja || !map.hasLayer(group)) return;
          L.geoJSON(f.franja, {
            pane: "zonaRio",
            style: { className: "zona-franja nac", color: ZONA_OSCURO[nivel], weight: 1, opacity: 1, dashArray: PUNTEADO_ZONA, fillColor: ZONA_HEX[nivel], fillOpacity: 0.1 },
          })
            .bindPopup(() => popupFranja(rio, est, f.ancho_m), opcionesPopup(map, { acento: ACENTO[nivel] }))
            .addTo(group);
          aura.getElement()?.classList.add("con-franja"); // en zoom 13 la franja reemplaza al aura
          franjas.push(rio.fila.nombre);
          avisarNota();
        })
        .catch((e) => console.error("capa zona: franja del río", e));
    }

    // zonas estimadas de los ríos del país: por los ríos a la vista, desde zoom 12
    if (nacionales.length)
      seguirZonas(group, map, {
        nacionales,
        estados: estadosPais,
        vigiladas: partesVigiladas,
        ctx: { corteLargo, anaUltima },
        alCambiar: (v) => {
          vista = v;
          avisarNota();
        },
      });

    // estaciones sin trazo del río (ni mapa de zonas): el círculo alrededor de la estación crecida
    // en alerta o emergencia (no se toca: el clic va al disco del río o al aviso de abajo)
    for (const c of sinTrazo) {
      const t = textoRio(c); // se recalcula aquí: no se confía en filas viejas
      if (t.bajo || (t.estado !== "alerta" && t.estado !== "emergencia")) continue;
      const col = NIVEL_HEX[t.estado];
      L.circle([c.lat, c.lon], {
        radius: RADIO_M,
        color: col,
        weight: 1,
        fillColor: col,
        fillOpacity: 0.18,
        interactive: false,
      }).addTo(group);
    }

    // ningún río vigilado con señales y una fuente de las señales sin leer: "sin revisar", no "sin señales"
    const sinSenales = estados.every((e) => e.estado.nivel === "sin_senales");
    // la del aura (y la franja, que llega aparte) y la de las zonas de los ríos del país se suman en notaFinal()
    const nota =
      rios == null || zonas == null
        ? notaZonasConFallas("Las zonas del río Mashcón aún no están cargadas.", { fallas })
        : notaZonasConFallas(notaZonas(estados), { sinSenales, fallas });
    notaBase = simulada ? `${NOTA_SIMULACION} ${nota}` : nota;
    const primera = notaFinal();
    devuelta = JSON.stringify(primera);
    return primera;
  },
};
