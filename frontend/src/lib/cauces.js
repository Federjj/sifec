// Ríos del país con trazo (vista rio_cauce_mapa; backend/mapas/cargar_cauces.py desde ANA - GeoSNIRH:
// red hidrográfica R.J. 056-2018-ANA o Carta Nacional del IGN). Qué estaciones de caudal_actual
// corresponden a cada trazo, de qué color va (la peor de sus estaciones de ANA o, si es más alto, el
// aviso hidrológico de SENAMHI: la misma regla del Mashcón), qué detalle del trazo se pide según el
// zoom, cuáles caen en la vista y en qué tramo cabe el nombre. Módulo puro (sin React ni Leaflet):
// lo prueba node --test (cauces.test.js). El Mashcón no entra: rio_vigilado manda (layers/rios.js lo
// dibuja desde rio_vigilado_mapa con su mapa de zonas); un río sin trazo tampoco se inventa.
import { textoRio } from "./lenguaje.js";
import { caudalDelRio, claveNombre, claveRio, estadoCauce, estadoZona } from "./zonaRio.js";
import { cajaDeAnillo, dentroDeAnillo, metrosALineas } from "./geo.js";
import { VENTANA_CON_DATO_H, textoCorteLargo } from "./salud.js";
import { fechaPeru } from "./tiempo.js";

// sin tildes, mayúsculas ni puntuación ("Bigote." = "Bigote"): lib/zonaRio.js claveNombre
const sinTildes = claveNombre;
const ORDEN_CAUCE = ["sd", "normal", "atento", "alerta", "emergencia"];

// Desde qué zoom se pide el trazo fino (~6 m) de los ríos a la vista (antes alcanza el de ~50 m:
// en zoom 12 el error es de ~1 px), desde cuál se escriben los nombres y cuántos a la vez.
export const DETALLE_DESDE = 13;
export const ROTULOS_DESDE = 10;
export const MAX_ROTULOS = 8;
export const detallePorZoom = (zoom) => (zoom >= DETALLE_DESDE ? "cauce" : "lejos");

// Las geometrías no viajan con los datos de la capa: MapView saca una huella JSON de ellos para no
// redibujar lo mismo en cada refresco, y los 750 KB de trazos la pasarían de largo (se redibujaría
// todo cada 10 min). Quedan aquí por río y aligerar() las separa de las filas.
//   rio_ana -> { lejos: coordenadas MultiLineString (~50 m), cauce: las finas (~6 m) o null, caja }
export const GEOMETRIAS = new Map();

// Caja [oeste, sur, este, norte] de las coordenadas de una MultiLineString (o LineString).
export function cajaDeLineas(coords) {
  let o = Infinity, s = Infinity, e = -Infinity, n = -Infinity;
  for (const parte of partesDe(coords)) {
    for (const [x, y] of parte) {
      if (x < o) o = x;
      if (x > e) e = x;
      if (y < s) s = y;
      if (y > n) n = y;
    }
  }
  return o === Infinity ? null : [o, s, e, n];
}

// Coordenadas de un GeoJSON de línea como lista de partes [[[lon, lat], ...], ...].
export function partesDe(geo) {
  const g = geo?.type === "Feature" ? geo.geometry : geo;
  if (Array.isArray(g)) return typeof g[0]?.[0] === "number" ? [g] : g;
  if (g?.type === "LineString") return [g.coordinates];
  if (g?.type === "MultiLineString") return g.coordinates;
  return [];
}

// Separa el trazo de cada fila (queda en GEOMETRIAS) y devuelve las filas sin él.
export function aligerar(filas = []) {
  return filas.map(({ cauce_lejos, cauce, ...f }) => {
    const lejos = partesDe(cauce_lejos);
    const previa = GEOMETRIAS.get(f.rio_ana);
    GEOMETRIAS.set(f.rio_ana, { lejos, cauce: cauce ? partesDe(cauce) : previa?.cauce ?? null, caja: cajaDeLineas(lejos) });
    return f;
  });
}

export function guardarDetalle(rioAna, cauce) {
  const g = GEOMETRIAS.get(rioAna);
  if (g && cauce) g.cauce = partesDe(cauce);
}

// Filas de caudal_actual de un trazo: mismo río (rio_cauce.rio es caudal_actual.rio, comparado sin
// tildes, mayúsculas ni puntuación y con los alias de claveRio) y la estación en su lista o, si no
// está en ella, a JUNTO_TRAZO_M o menos del trazo: la lista se armó el 14-10 y las estaciones que ANA
// sumó después quedaban sueltas (Puente Ñacara, a 75 m del Piura, es la que avisa antes a la ciudad
// en un FEN; Chulucanas veía Puente Sánchez Cerro a 52 km). Un trazo sin lista de estaciones (bigote
// y biabo hasta que el cargador las vuelva a emparejar: ANA escribe "Bigote." y "Biavo") toma las
// estaciones de su mismo río que caen en su caja, con ~5 km de margen.
const MARGEN_CAJA_GRADOS = 0.05;
export const JUNTO_TRAZO_M = 1000;
const MARGEN_JUNTO_GRADOS = 0.01; // ~1,1 km: la caja descarta rápido antes de medir al trazo
const enCaja = (c, [o, s, e, n], m) => c.lat != null && c.lon != null && c.lon >= o - m && c.lon <= e + m && c.lat >= s - m && c.lat <= n + m;
export function lecturasDelCauce(fila, caudales = []) {
  const rio = claveRio(fila.rio);
  const estaciones = (fila.estaciones ?? []).map(sinTildes);
  const geo = GEOMETRIAS.get(fila.rio_ana);
  const caja = geo?.caja ?? cajaDeLineas(fila.cauce_lejos);
  const delRio = caudales.filter((c) => claveRio(c.rio) === rio);
  if (!estaciones.length) return caja ? delRio.filter((c) => enCaja(c, caja, MARGEN_CAJA_GRADOS)) : [];
  const lineas = geo?.lejos?.length ? geo.lejos : partesDe(fila.cauce_lejos);
  const junto = (c) => Boolean(caja) && enCaja(c, caja, MARGEN_JUNTO_GRADOS) && (metrosALineas(c.lat, c.lon, lineas) ?? Infinity) <= JUNTO_TRAZO_M;
  return delRio.filter((c) => estaciones.includes(sinTildes(c.estacion)) || junto(c));
}

// Empareja los trazos con las estaciones de ANA. Se saltan los trazos marcados `vigilado` y los que
// tengan una estación de un río vigilado (el Mashcón se dibuja desde rio_vigilado_mapa).
//   -> { rios: [{ fila, lecturas }], conTrazo: Set<caudal>, sinTrazo: [caudal] (con punto, sin
//        trazo ni río vigilado) }
export function emparejarCauces(cauces = [], caudales = [], vigilados = []) {
  const conTrazo = new Set();
  const rios = [];
  for (const fila of cauces) {
    if (fila.vigilado) continue;
    const lecturas = lecturasDelCauce(fila, caudales);
    if (lecturas.some((c) => vigilados.some((v) => caudalDelRio(v, [c])))) continue;
    for (const c of lecturas) conTrazo.add(c);
    rios.push({ fila, lecturas });
  }
  const sinTrazo = caudales.filter(
    (c) => c.lat != null && c.lon != null && !conTrazo.has(c) && !vigilados.some((v) => caudalDelRio(v, [c]))
  );
  return { rios, conTrazo, sinTrazo };
}

// La estación que manda en un río con varias (el Huallaga tiene 8): la de peor estado de crecida
// (un umbral de nivel bajo cuenta como normal: estadoCauce); en empate, la primera.
export function peorLectura(lecturas = []) {
  let peor = null;
  let orden = -1;
  for (const c of lecturas) {
    const i = ORDEN_CAUCE.indexOf(estadoCauce(textoRio(c)).estado);
    if (i > orden) {
      peor = c;
      orden = i;
    }
  }
  return peor;
}

// Estado de un río con trazo: `zona` es estadoZona (ANA de la peor estación + aviso hidrológico
// vigente de SENAMHI: nivel sin_senales|atentos|alerta|emergencia y las señales en palabras) y
// `cauce` es estadoCauce (color del trazo: normal|atento|alerta|emergencia|sd y si manda el aviso).
// `corteLargo`: un corte largo de ANA, para el texto de la estación sin datos (lib/zonaRio.js estadoZona).
// `ventanaH`: cuántas horas vale una lectura de ANA para la zona (lib/salud.js VENTANA_CON_DATO_H; con ANA
// atrasada, VENTANA_MEDIDOS_H, como la tarjeta y el titular: una lectura de 10 h no dice que hoy está tranquilo).
export function estadoRio({ lecturas = [], avisos_hidro = [], ahora = new Date(), corteLargo = false, ventanaH = VENTANA_CON_DATO_H } = {}) {
  const peor = peorLectura(lecturas);
  const zona = estadoZona({ caudal: peor, senal: { avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro }, ahora, corteLargo, ventanaH });
  const t = peor ? textoRio(peor) : null;
  return { peor, t, zona, cauce: estadoCauce(t, zona.avisoHidro) };
}

// en alerta o emergencia de crecida (el trazo lleva aura y se ve de color aun con el mapa alejado)
export const esFuerte = (estado) => estado.cauce.estado === "alerta" || estado.cauce.estado === "emergencia";

export const cajasSeCruzan = (a, b) => Boolean(a && b) && a[0] <= b[2] && a[2] >= b[0] && a[1] <= b[3] && a[3] >= b[1];

// Ríos cuya caja toca la vista `caja` [oeste, sur, este, norte].
export function enVista(rios, caja) {
  return rios.filter((r) => cajasSeCruzan(GEOMETRIAS.get(r.fila.rio_ana)?.caja, caja));
}

// Caja con un margen proporcional a cada lado (0.3 = 30 % del ancho y del alto).
export function cajaConMargen([o, s, e, n], k) {
  const dx = (e - o) * k;
  const dy = (n - s) * k;
  return [o - dx, s - dy, e + dx, n + dy];
}

const dentro = ([x, y], [o, s, e, n]) => x >= o && x <= e && y >= s && y <= n;
// largo aproximado en km de un tramo de una parte (plano local; alcanza para comparar tramos)
function kmDe(parte, i0, i1) {
  let km = 0;
  for (let i = i0; i < i1; i++) {
    const [x1, y1] = parte[i];
    const [x2, y2] = parte[i + 1];
    km += Math.hypot((x2 - x1) * 111.32 * Math.cos((y1 * Math.PI) / 180), (y2 - y1) * 110.57);
  }
  return km;
}

// El tramo más largo del río que cae dentro de `caja` (vértices seguidos de una misma parte):
// sobre él se escribe el nombre (map/rotuloLinea.js) en vez de sobre los 1700 km del Marañón.
//   -> { parte, i0, i1, km } o null si ningún tramo de 2 o más vértices cae en la caja
export function tramoVisible(partes, caja) {
  let mejor = null;
  partes.forEach((parte, p) => {
    let i0 = -1;
    const cerrar = (fin) => {
      if (i0 < 0 || fin - i0 < 1) return;
      const km = kmDe(parte, i0, fin);
      if (!mejor || km > mejor.km) mejor = { parte: p, i0, i1: fin, km };
    };
    for (let i = 0; i < parte.length; i++) {
      if (dentro(parte[i], caja)) {
        if (i0 < 0) i0 = i;
      } else if (i0 >= 0) {
        cerrar(i - 1);
        i0 = -1;
      }
    }
    cerrar(parte.length - 1);
  });
  return mejor;
}

// Alarga un tramo hacia los dos lados mientras los vértices sigan dentro de `caja` (la vista con
// margen): el rótulo se arma sobre el tramo largo y sobrevive a los arrastres cortos.
export function extenderTramo(partes, tramo, caja) {
  const parte = partes[tramo.parte];
  let { i0, i1 } = tramo;
  while (i0 > 0 && dentro(parte[i0 - 1], caja)) i0--;
  while (i1 < parte.length - 1 && dentro(parte[i1 + 1], caja)) i1++;
  return { parte: tramo.parte, i0, i1, km: kmDe(parte, i0, i1) };
}

// Si el tramo que ya tiene rótulo (armado con margen) sigue cubriendo el tramo visible de ahora:
// entonces no se vuelve a armar (el rótulo no parpadea con cada arrastre corto).
export const tramoCubre = (grande, chico) =>
  Boolean(grande && chico) && grande.parte === chico.parte && chico.i0 >= grande.i0 && chico.i1 <= grande.i1;

// Qué ríos a la vista llevan nombre: primero los que están en alerta o emergencia, después los de
// tramo visible más largo; como máximo `maximo`. `estados` da el estado por rio_ana.
//   -> [{ rio, tramo }]
export function elegirRotulados(visibles, caja, estados, maximo = MAX_ROTULOS) {
  const con = [];
  for (const rio of visibles) {
    const g = GEOMETRIAS.get(rio.fila.rio_ana);
    const tramo = g ? tramoVisible(g.lejos, caja) : null;
    if (tramo && tramo.km >= 1) con.push({ rio, tramo, fuerte: esFuerte(estados.get(rio.fila.rio_ana)) });
  }
  con.sort((a, b) => Number(b.fuerte) - Number(a.fuerte) || b.tramo.km - a.tramo.km);
  return con.slice(0, maximo).map(({ rio, tramo }) => ({ rio, tramo }));
}

// Partes [[lon, lat], ...] -> [[lat, lon], ...] por parte (lo que pide L.polyline).
export const aLatLngs = (partes) => partes.map((p) => p.map(([x, y]) => [y, x]));

// Los vértices de un tramo como [lat, lon] (la guía del nombre).
export const latLngsTramo = (partes, { parte, i0, i1 }) => partes[parte].slice(i0, i1 + 1).map(([x, y]) => [y, x]);

// Avisos hidrológicos vigentes de un río (vista rio_cauce_senal) o ninguno.
export const avisosDe = (senales, rioAna) => (senales ?? []).find((s) => s.rio_ana === rioAna)?.avisos_hidro ?? [];

// La licencia de la fila, corta para el popup: hasta el primer punto y coma ("Información pública
// del Estado peruano publicada por la ANA (GeoSNIRH) sin texto de licencia").
export const licenciaCorta = (licencia) => (licencia ?? "").split(";")[0].trim();

// "A, B y C" / "A, B, C y 3 más" (hasta `maximo` nombres, sin repetir)
export function lista(xs, maximo = Infinity) {
  const u = [...new Set(xs.filter(Boolean))];
  const vistos = u.slice(0, maximo);
  const resto = u.length - vistos.length;
  if (resto > 0) return `${vistos.join(", ")} y ${resto} más`;
  return vistos.length > 1 ? `${vistos.slice(0, -1).join(", ")} y ${vistos[vistos.length - 1]}` : vistos[0] ?? "";
}

// El popup de un río del país sin una lectura de ANA (un corte de ANA, o un río dibujado solo por su
// aviso hidrológico). Si su trazo tiene estaciones de ANA (rio_cauce_mapa.estaciones), no se dice
// "Sin estación de ANA": se dice que no tienen una medición reciente (el 22-12, con los caudales de
// ANA cortados, el Chunchuca decía "ANA no tiene una estación de caudal en este río" teniendo la
// estación Cacao). "el color es el del aviso" solo si el aviso pinta el trazo (`porAviso`).
// -> { meta, trazo } (trazo sigue a "SIFEC resalta el cauce con el trazo de ...; ")
export function textosSinLectura(fila, { porAviso = false } = {}) {
  const estaciones = [...new Set((fila?.estaciones ?? []).filter(Boolean))];
  const color = porAviso ? ": el color es el del aviso hidrológico de SENAMHI" : "";
  if (!estaciones.length) return { meta: "Sin estación de ANA", trazo: `ANA no tiene una estación de caudal en este río${color}.` };
  const una = estaciones.length === 1;
  return {
    meta: `Sin medición reciente de ANA (${una ? "estación" : "estaciones"} ${lista(estaciones, 3)})`,
    trazo: `${una ? `su estación de ANA (${estaciones[0]}) no tiene` : `sus estaciones de ANA (${lista(estaciones, 4)}) no tienen`} una medición reciente${color}.`,
  };
}

// Nota bajo el switch de la capa `rio`: cuántos ríos se resaltan, cuáles están en alerta o
// emergencia y cuántas estaciones quedan sin trazo (con hasta 3 ríos de ejemplo).
export function notaCauces({ resaltados, fuertes = [], sinTrazo = [] }) {
  const partes = [`${resaltados} ${resaltados === 1 ? "río del país resaltado" : "ríos del país resaltados"} con el trazo de ANA`];
  if (fuertes.length) partes.push(`en alerta o emergencia: ${lista(fuertes, 4)}`);
  if (sinTrazo.length) {
    const n = sinTrazo.length;
    partes.push(`${n} ${n === 1 ? "estación sin trazo del río" : "estaciones sin trazo del río"} (${lista(sinTrazo.map((c) => c.rio ?? c.estacion), 3)})`);
  }
  return `${partes.join("; ")}.`;
}

// Nota de la capa `zona` por los ríos del país con aura (en alerta o emergencia): "" si no hay. `franjas`: los
// que ya tienen su franja de atención dibujada (llega aparte); la misma oración la nombra, con la lista una sola
// vez y en el orden de `fuertes`: "Aura y franja de atención referencial en 2 ríos del país en alerta o
// emergencia: Río Piura y Río Chira." Si solo algunos la tienen, "Aura en el cauce de 2 ríos del país en alerta
// o emergencia: Río Piura y Río Chira (franja de atención referencial en Río Piura)."
export function notaAuras(fuertes = [], franjas = []) {
  if (!fuertes.length) return "";
  const n = fuertes.length;
  const rios = `${n} ${n === 1 ? "río del país" : "ríos del país"} en alerta o emergencia: ${lista(fuertes, 3)}`;
  const conFranja = fuertes.filter((x) => franjas.includes(x));
  if (conFranja.length === n) return `Aura y franja de atención referencial en ${rios}.`;
  return `Aura en el cauce de ${rios}${conFranja.length ? ` (franja de atención referencial en ${lista(conFranja, 3)})` : ""}.`;
}

// ---------------------------------------------------------------------------
// Zonas estimadas (vista rio_cauce_zona_mapa) y franja de atención (rio_cauce_mapa.franja) de los
// ríos del país. Las dibuja layers/zonasRio.js y las lee "Tu zona ahora" (lib/zonaAhora.js). El tono de
// las zonas (tonoZona) y por qué una va en gris (motivoGris) valen también para las del Mashcón
// (map/popups.js popupZonaRio).
// ---------------------------------------------------------------------------

// Desde qué zoom la capa `zona` pide y dibuja las zonas estimadas de los ríos a la vista (antes
// miden pocos píxeles y pedirlas para todo el país no tiene sentido).
export const ZONAS_DESDE = 12;
// Desde qué zoom se ven los polígonos de las zonas: estilos/mapa.css esconde .zona-pol hasta el zoom 12
// (bandas z10 y z12), así que en el 12 ya están pedidas y dibujadas, pero todavía no se ven.
export const ZONAS_SE_VEN_DESDE = 13;

// Ancho (m) de la franja de atención a cada lado del trazo: la misma regla que la vista
// rio_cauce_mapa (migración rio_cauce_mapa_franja): 60 m si el río mide menos de 50 km, 120 m si menos
// de 200 y 250 m si más; con un ancho mínimo cargado para el río (rio_cauce.ancho_min_m), el mayor de los
// dos (greatest() de SQL: un mínimo nulo no cuenta, y un largo nulo cae en 250 como el `else` del case).
// Referencial, no es un mapa de inundación.
export function anchoFranja(km, minimo = null) {
  const clase = km == null || Number.isNaN(Number(km)) ? 250 : km < 50 ? 60 : km < 200 ? 120 : 250;
  const min = minimo == null ? NaN : Number(minimo);
  return Number.isFinite(min) ? Math.max(clase, min) : clase;
}

// La franja se dibuja solo con el río en alerta o emergencia (ANA o aviso hidrológico de SENAMHI).
export const conFranja = (estado) => Boolean(estado) && esFuerte(estado);

// Filas de rio_cauce_zona_mapa con la forma de las zonas del Mashcón (rio_zona_mapa): `rio` es el
// rio_ana, `tipo` siempre "estimada" (bajo_2m con relleno más intenso, bajo_3m más tenue; las dos con
// línea punteada de 1 px), así layers/zonasRio.js y lib/zonaAhora.js distancias() las tratan igual.
export function zonasDeCauce(filas = []) {
  return (filas ?? [])
    .filter((z) => z?.geojson && (z.subtipo === "bajo_2m" || z.subtipo === "bajo_3m"))
    .map((z) => ({ ...z, rio: z.rio_ana, tipo: "estimada", orden: z.subtipo === "bajo_3m" ? 0 : 1 }))
    .sort((a, b) => a.orden - b.orden);
}

// Qué ríos (rio_ana) piden sus zonas con la vista en `caja` y ese `zoom`: los que tocan la vista,
// desde ZONAS_DESDE; con el mapa más lejos, ninguno (nunca el país entero de golpe). Todos los ríos con
// trazo, con o sin lectura de ANA: las zonas de un río sin medición se dibujan en gris (tonoZona).
export function riosParaZonas(rios, caja, zoom) {
  if (zoom < ZONAS_DESDE || !caja) return [];
  return enVista(rios, caja).map((r) => r.fila.rio_ana);
}

// Tono con que se pintan las zonas de un río (las estimadas de los ríos del país y las del Mashcón) según
// su estadoZona (lib/zonaRio.js; en un río del país, estadoRio().zona): con señales, el de su nivel (atentos,
// alerta, emergencia: ANA, aviso hidrológico de SENAMHI o, en el Mashcón, la lluvia de su cuenca); sin
// señales, "sin_senales" (azul) SOLO si algo dice que el río está tranquilo: una medición de ANA que vale (de
// la ventana de la capa y con nivel de alerta) o, sin ella, la hidrometría de SENAMHI en nivel normal en una
// estación del río a SENAMHI_CERCA_KM o menos (`senamhi`: lib/zonaAhora.js senamhiDeZona, la regla de la calma de
// la tarjeta y del titular, titular.py senamhi_sin_marca; en un río del país, pedazo por pedazo de la zona:
// map/layers/zonasRio.js senamhiCerca). Si no (sin estación de medición, sin medición reciente de ANA ni de
// SENAMHI cerca, ANA sin nivel de alerta para la estación o SENAMHI que marca amarillo o más en el
// departamento, y sin aviso hidrológico),
// "sin_dato": gris, no se sabe cómo está el río. El azul diría "hoy sin señales de crecida", y SIFEC no lo
// sabe. Un río muy bajo (vaciante) cuenta como medido y tranquilo.
// -> "emergencia" | "alerta" | "atentos" | "sin_senales" | "sin_dato" (claves de map/palette.js ZONA_HEX)
export function tonoZona(zona, senamhi = null) {
  const nivel = zona?.nivel ?? "sin_senales";
  if (nivel !== "sin_senales") return nivel;
  return anaDiceTranquilo(zona) || senamhi?.normal ? "sin_senales" : "sin_dato";
}

// Hasta dónde vale una estación de SENAMHI para el tono de un pedazo de zona: los 50 km con que la tarjeta mira
// las estaciones de tu río desde ti (lib/zonaAhora.js RADIO_LOCAL_KM, senamhiDelRio) menos los 10 km a que queda,
// a lo más, el pedazo de zona que se ve junto a una ciudad: la estación que pinta de azul un pedazo junto a la
// ciudad también la cuenta la tarjeta de esa ciudad. Con 50 km, la zona del Pachachaca a 7 km de Abancay iba en
// azul por Santa Rosa Chapimarca (a 44 km de ella y a 51 km de Abancay) mientras la tarjeta decía que no
// sabemos cómo está el río. Una estación más lejos mide otro tramo: la de Chilca no pone en azul la zona del
// Vilcanota en Pisac, ni la de Condorcerro la del Santa en Huaraz.
export const SENAMHI_CERCA_KM = 40;

// Una medición de ANA que vale dice que el río está tranquilo (o muy bajo): la zona va en azul por ANA.
function anaDiceTranquilo(zona) {
  const t = zona?.t ?? null;
  return zona?.sinMedicion === false && Boolean(t) && t.estado !== "sd";
}

// Si la zona va en azul por la hidrometría de SENAMHI (sin una medición de ANA que valga): sus textos lo dicen.
export const azulPorSenamhi = (zona, senamhi = null) =>
  (zona?.nivel ?? "sin_senales") === "sin_senales" && !anaDiceTranquilo(zona) && Boolean(senamhi?.normal);

// Textos de una zona en gris (tonoZona "sin_dato"): por qué no tiene color. Los mismos en el popup de las
// zonas de los ríos del país y en el de las del Mashcón (map/popups.js popupZonaRio).
export const TEXTOS_GRIS = {
  sinEstacion: "Este río no tiene estación de medición de ANA ni de SENAMHI.",
  sinEstacionAna: "Este río no tiene estación de medición de ANA: SIFEC no puede decir si está crecido.",
  sinMedicion: "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido.",
  sinUmbral: "ANA no publica un nivel de alerta para la estación de este río: no sabemos si está crecido.",
  porEso: "Por eso la zona va en gris.",
  porEsoNoSabemos: "Por eso la zona va en gris: no sabemos si está crecido.",
  verSenamhi: "Lo que mide su estación de SENAMHI está en la capa «Estaciones de SENAMHI (ríos)».",
  // la misma frase del popup del trazo de un río sin estación (lib/hidroSenamhi.js fichaSinEstacion)
  verAvisos:
    "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona (capa «Avisos de lluvia de SENAMHI») y lo que digan las autoridades del lugar.",
  // SENAMHI marca amarillo o más: no es una alerta de SIFEC (no sube la zona ni le da color)
  noEsAlerta: "Lo que marca la hidrometría de SENAMHI no es una alerta: no cambia el color de la zona.",
};

// "su estación Charcani de SENAMHI marca nivel normal (07:00)" / "sus 3 estaciones de SENAMHI marcan nivel
// normal (la más reciente, Puente Huachipa, 07:00)": `normal` de lib/zonaAhora.js senamhiDeZona.
function senamhiEnNormal({ estacion, hora, estaciones = 1 }) {
  return estaciones > 1
    ? `sus ${estaciones} estaciones de SENAMHI marcan nivel normal (la más reciente, ${estacion}, ${hora})`
    : `su estación ${estacion} de SENAMHI marca nivel normal (${hora})`;
}

// Lo que dice de la hidrometría de SENAMHI el popup de una zona en gris (null si no hay nada fresco que decir):
// lo que marca la estación del río (literal, con que no es una alerta) o, con las del río en normal, la del
// departamento que impide dar el río por tranquilo, como la tarjeta y el titular. Con `lejos` (las estaciones
// del río en normal quedan a más de SENAMHI_CERCA_KM de este pedazo de la zona: map/layers/zonasRio.js
// senamhiCerca), eso: "Su estación Chilca de SENAMHI marca nivel normal (08:00), pero queda a más de 40 km de
// esta parte de la zona: no dice cómo está el río aquí."
export function lineaSenamhiGris(senamhi) {
  if (senamhi?.lejos) {
    const varias = (senamhi.lejos.estaciones ?? 1) > 1;
    const enNormal = senamhiEnNormal(senamhi.lejos);
    return `${enNormal[0].toUpperCase()}${enNormal.slice(1)}, pero ${varias ? "quedan" : "queda"} a más de ${SENAMHI_CERCA_KM} km de esta parte de la zona: no ${varias ? "dicen" : "dice"} cómo está el río aquí.`;
  }
  const marca = senamhi?.marca;
  if (!marca?.texto) return null;
  if (marca.delRio) return `${marca.texto}. ${TEXTOS_GRIS.noEsAlerta}`;
  const enNormal = senamhi.enNormal ? senamhiEnNormal(senamhi.enNormal) : null;
  const depto = marca.depto ? ` de ${marca.depto}` : " del departamento";
  return `${enNormal ? `${enNormal[0].toUpperCase()}${enNormal.slice(1)}, pero ` : ""}${marca.texto}: sin una medición de ANA, SIFEC no da por tranquilos los ríos${depto}.`;
}

// La primera nota del popup de una zona en azul por la hidrometría de SENAMHI (azulPorSenamhi), como la calma de
// la tarjeta ("según la hidrometría de SENAMHI (estación Puente Huachipa, 07:00)"): "Hoy ANA no tiene una
// medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación Charcani, 07:00).
// La zona sigue siendo una zona que podría inundarse." `caudal`: la lectura de ANA (con valor y sin nivel de
// alerta se dice eso; `fila`, la de rio_cauce_mapa: sin estación de ANA, eso).
// -> { etiqueta (la línea de arriba, como la de ANA "Normal (ANA, estación)"), texto }
export function lineaSenamhiAzul({ fila = null, zona = null, caudal = null, senamhi = null } = {}) {
  const n = senamhi?.normal;
  if (!n) return null;
  const sinUmbral = caudal?.valor != null && !zona?.vieja && zona?.t?.estado === "sd";
  const sinAna = fila && !(fila.estaciones ?? []).length;
  const ana = sinAna
    ? "Este río no tiene estación de medición de ANA"
    : sinUmbral
      ? "ANA no publica un nivel de alerta para la estación de este río"
      : "Hoy ANA no tiene una medición reciente de este río";
  const otras = n.estaciones - 1;
  const mas = otras > 0 ? `, y ${otras} ${otras === 1 ? "estación" : "estaciones"} más del río` : "";
  return {
    etiqueta: `Nivel normal (SENAMHI, ${n.estacion})`,
    texto: `${ana}; según la hidrometría de SENAMHI está en nivel normal (estación ${n.estacion}, ${n.hora}${mas}). La zona sigue siendo una zona que podría inundarse.`,
  };
}

// Por qué las zonas de un río van en gris (tonoZona "sin_dato"). `fila`: la de rio_cauce_mapa (null en el
// Mashcón); `zona`: su estadoZona; `caudal`: la lectura de ANA que la decidió (estadoRio().peor, o la fila
// del Mashcón), o null.
//   sin_umbral    ANA midió hace poco, pero no publica un nivel de alerta para la estación
//   sin_estacion  el trazo no tiene estación de medición, ni de ANA ni de SENAMHI (Chonta, Ichu, Huatanay...)
//   solo_senamhi  sin estación de ANA, con estación de SENAMHI (su nivel no es una alerta: lib/hidroSenamhi.js)
//   sin_medicion  tiene estación de ANA, pero SIFEC no tiene una medición reciente (sin fila o vieja)
// -> { motivo, etiqueta (para la línea de arriba del popup), texto (la primera nota) }
export function motivoGris({ fila = null, zona = null, caudal = null } = {}) {
  const medida = caudal?.valor != null && !zona?.vieja;
  if (medida && zona?.t?.estado === "sd")
    return { motivo: "sin_umbral", etiqueta: "Sin nivel de alerta de ANA", texto: `${TEXTOS_GRIS.sinUmbral} ${TEXTOS_GRIS.porEso}` };
  if (!caudal && fila) {
    const ana = (fila.estaciones ?? []).length > 0;
    const senamhi = (fila.estaciones_senamhi ?? []).length > 0;
    if (!ana && !senamhi)
      return { motivo: "sin_estacion", etiqueta: "Sin estación de medición", texto: `${TEXTOS_GRIS.sinEstacion} ${TEXTOS_GRIS.porEsoNoSabemos}` };
    if (!ana) return { motivo: "solo_senamhi", etiqueta: "Sin estación de ANA", texto: `${TEXTOS_GRIS.sinEstacionAna} ${TEXTOS_GRIS.porEso}` };
  }
  // la etiqueta, la de lib/zonaRio.js tituloZona para el mismo caso (el popup del Mashcón la usa)
  return { motivo: "sin_medicion", etiqueta: "Sin medición reciente de ANA", texto: `${TEXTOS_GRIS.sinMedicion} ${TEXTOS_GRIS.porEso}` };
}

// Las notas del popup de una zona en gris de un río del país, en orden: por qué va en gris (motivoGris); sin
// medición, la última lectura de su estación si se sabe (la mención sin_ana con fecha de estadoZona: "Estación
// Picota (ANA): sin datos desde el 12 oct 18:00.") y, en un corte largo de ANA, la frase del corte con la fecha
// del país, la misma de toda la web ("Los caudales de ANA no llegan a SIFEC desde el 19 dic.": lib/salud.js
// textoCorteLargo con `anaUltima`); los avisos hidrológicos que todavía no rigen o sin nivel (menciones de
// estadoZona) y adónde mirar mientras tanto. `url`: el enlace del primero de esos avisos, si lo hay. `senamhi`
// (lib/zonaAhora.js senamhiDeZona): si la hidrometría de SENAMHI del río marca algo (o la de su departamento,
// con la del río en normal), se dice literal, después del motivo.
// -> { motivo, etiqueta, texto, lineas, url }
export function lineasGris({ fila = null, zona = null, caudal = null, corteLargo = false, anaUltima = null, senamhi = null, hoy = fechaPeru() } = {}) {
  const m = motivoGris({ fila, zona, caudal });
  const menciones = zona?.menciones ?? [];
  const sinMedicion = m.motivo === "sin_medicion";
  const conFecha = sinMedicion ? menciones.find((x) => x.clave === "sin_ana" && x.desde) : null;
  const avisos = menciones.filter((x) => x.clave !== "sin_ana" && x.texto);
  const deSenamhi = lineaSenamhiGris(senamhi);
  const lineas = [
    m.texto,
    deSenamhi,
    m.motivo === "solo_senamhi" && !deSenamhi ? TEXTOS_GRIS.verSenamhi : null,
    conFecha?.texto ?? null,
    sinMedicion && corteLargo ? textoCorteLargo(anaUltima, hoy) : null,
    ...avisos.map((x) => x.texto),
    TEXTOS_GRIS.verAvisos,
  ].filter(Boolean);
  return { ...m, lineas, url: avisos.find((x) => x.url)?.url ?? null };
}

// Partes de una zona (GeoJSON Polygon o MultiPolygon, o un Feature con uno) con la caja de cada una, para
// saber rápido si se ve en la vista (zonaEnVista). -> [{ anillos, caja }]
export function partesZona(geojson) {
  const g = geojson?.type === "Feature" ? geojson.geometry : geojson;
  const poligonos = g?.type === "MultiPolygon" ? g.coordinates : g?.type === "Polygon" ? [g.coordinates] : [];
  return (poligonos ?? []).filter((p) => p?.[0]?.length).map((anillos) => ({ anillos, caja: cajaDeAnillo(anillos[0]) }));
}

// Si algo de una zona (sus partesZona) se ve en la vista [oeste, sur, este, norte]: un vértice de su borde
// cae en la vista, o la vista entera cae dentro de ella (su centro, dentro del polígono y fuera de sus
// huecos). Que la caja de la zona toque la vista no alcanza: la de los tramos de 60 km del Mantaro (Huancayo
// y La Oroya) cubre pueblos por donde la zona no pasa. Los bordes vienen del relieve de 30 m, con vértices
// cada pocas decenas de metros: un borde no cruza la vista sin dejar alguno adentro.
export function zonaEnVista(partes, vista) {
  if (!vista) return false;
  const [o, s, e, n] = vista;
  const cx = (o + e) / 2;
  const cy = (s + n) / 2;
  for (const { anillos, caja } of partes ?? []) {
    if (!cajasSeCruzan(caja, vista)) continue;
    for (const anillo of anillos) for (const [x, y] of anillo) if (x >= o && x <= e && y >= s && y <= n) return true;
    if (anillos.reduce((d, anillo) => (dentroDeAnillo(cx, cy, anillo) ? !d : d), false)) return true;
  }
  return false;
}

// Nota de la capa `zona` por los ríos del país con trazo (sin el Mashcón, que tiene la suya), con lo que hay
// en la vista de ahora (layers/zonasRio.js la vuelve a armar tras cada movimiento y cada respuesta):
//   zoom      el del mapa: antes de ZONAS_DESDE las zonas no se piden; en ZONAS_DESDE ya se piden y se
//             dibujan, pero se ven desde ZONAS_SE_VEN_DESDE
//   aLaVista  [{ nombre, tono, senamhi }] los ríos con zonas dibujadas que se ven en la vista (tono: tonoZona;
//             senamhi: true si van en azul por la hidrometría de SENAMHI, azulPorSenamhi); un río puede venir
//             dos veces, con sus pedazos en azul por SENAMHI y en gris (lejos de la estación)
//   buscando  todavía se esperan las zonas de algún río a la vista: no se dice que no las hay
//   fallo     no se pudieron leer las de algún río a la vista (se vuelven a pedir al mover el mapa)
//   sinZonas  los ríos a la vista (uno o más) no tienen zonas estimadas en ninguna parte
//   otras     a la vista hay zonas del Mashcón (las dice su nota): sin zonas del país no se agrega nada,
//             salvo en ZONAS_DESDE, que se ven al acercar
// "No tienen zonas" se dice solo si es cierto: si los ríos a la vista las tienen en otro tramo, que en esta
// parte del mapa no hay. La franja de atención la nombra la oración del aura (notaAuras). "" si no hay nada
// que decir.
export function notaZonasPais({ zoom = ZONAS_SE_VEN_DESDE, aLaVista = [], buscando = false, fallo = false, sinZonas = false, otras = false } = {}) {
  const partes = [];
  const nombres = [...new Set(aLaVista.map((r) => r.nombre).filter(Boolean))];
  const n = nombres.length;
  const rios = n === 1 ? "1 río" : `${n} ríos`;
  const leerOtras = "no se pudieron leer las zonas de otros ríos de esta parte del mapa: se vuelven a pedir al mover el mapa";
  if (zoom < ZONAS_DESDE) partes.push("Las zonas estimadas de los ríos se ven al acercar el mapa");
  else if (n && zoom < ZONAS_SE_VEN_DESDE) {
    partes.push(`En esta parte del mapa hay zonas estimadas con el relieve de ${rios} (${lista(nombres, 3)}): se ven al acercar el mapa`);
    if (fallo) partes.push(leerOtras);
  } else if (n) {
    const deTono = (f) => [...new Set(aLaVista.filter(f).map((r) => r.nombre).filter(Boolean))];
    // un río puede tener a la vista pedazos en azul por SENAMHI (cerca de una estación en normal) y pedazos en
    // gris (más lejos): esos van aparte (mixtos), una sola vez
    const grises0 = deTono((r) => r.tono === "sin_dato");
    const porSenamhi0 = deTono((r) => r.tono === "sin_senales" && r.senamhi);
    const mixtos = grises0.filter((x) => porSenamhi0.includes(x));
    const grises = grises0.filter((x) => !mixtos.includes(x));
    const porSenamhi = porSenamhi0.filter((x) => !mixtos.includes(x));
    const crecido = (k) => (k === 1 ? "está crecido" : "están crecidos");
    const base = `Zonas estimadas con el relieve de ${rios} a la vista`;
    const senamhiTxt = "en azul por la hidrometría de SENAMHI (nivel normal)";
    const mixtoTxt = (k) =>
      `en azul cerca de una estación de SENAMHI en nivel normal y en gris más lejos de ella: no sabemos si ${crecido(k)}`;
    if (!grises0.length && !porSenamhi0.length) partes.push(`${base}: ${lista(nombres, 3)}`);
    else if (grises.length === n) partes.push(`${base} (${lista(nombres, 3)}), en gris: no sabemos si ${crecido(n)}`);
    else if (porSenamhi.length === n) partes.push(`${base} (${lista(nombres, 3)}), ${senamhiTxt}`);
    else if (mixtos.length === n) partes.push(`${base} (${lista(nombres, 3)}), ${mixtoTxt(n)}`);
    else {
      partes.push(`${base} (${lista(nombres, 3)})`);
      if (grises.length) partes.push(`en gris las de ${lista(grises, 3)}: no sabemos si ${crecido(grises.length)}`);
      if (porSenamhi.length) partes.push(`${senamhiTxt}, las de ${lista(porSenamhi, 3)}`);
      if (mixtos.length) partes.push(`las de ${lista(mixtos, 3)}, ${mixtoTxt(mixtos.length)}`);
    }
    if (fallo) partes.push(leerOtras);
  } else if (fallo) partes.push("No se pudieron leer las zonas de los ríos de esta parte del mapa: se vuelven a pedir al mover el mapa");
  // las del Mashcón a la vista, todavía escondidas por el zoom
  else if (otras && zoom < ZONAS_SE_VEN_DESDE) partes.push("Las zonas estimadas de los ríos se ven al acercar el mapa");
  else if (!buscando && !otras)
    partes.push(sinZonas ? "Los ríos a la vista no tienen zonas estimadas" : "En esta parte del mapa no hay zonas estimadas de los ríos");
  return partes.length ? `${partes.join("; ")}.` : "";
}
