import test from "node:test";
import assert from "node:assert/strict";
import {
  GEOMETRIAS, aLatLngs, aligerar, avisosDe, cajaConMargen, cajaDeLineas, cajasSeCruzan, detallePorZoom, elegirRotulados, emparejarCauces,
  enVista, esFuerte, estadoRio, guardarDetalle, latLngsTramo, lecturasDelCauce, licenciaCorta, lista, notaAuras, notaCauces, peorLectura, textosSinLectura, tramoCubre, tramoVisible,
} from "./cauces.js";

test("textosSinLectura: un río con estación de ANA pero sin lectura no dice 'Sin estación de ANA'", () => {
  // 22-12-2026: caudal_actual vacía (ANA cortada) y el Chunchuca dibujado por el aviso 1949
  const chunchuca = { rio_ana: "chunchuca", nombre: "Río Huayllabamba", estaciones: ["Cacao"] };
  assert.deepEqual(textosSinLectura(chunchuca, { porAviso: true }), {
    meta: "Sin medición reciente de ANA (estación Cacao)",
    trazo: "su estación de ANA (Cacao) no tiene una medición reciente: el color es el del aviso hidrológico de SENAMHI.",
  });
  const ucayali = { estaciones: ["Requena", "Pucallpa", "Requena"] };
  assert.deepEqual(textosSinLectura(ucayali, { porAviso: true }), {
    meta: "Sin medición reciente de ANA (estaciones Requena y Pucallpa)",
    trazo: "sus estaciones de ANA (Requena y Pucallpa) no tienen una medición reciente: el color es el del aviso hidrológico de SENAMHI.",
  });
  // sin aviso que lo pinte, no se habla del color del aviso
  assert.equal(textosSinLectura(chunchuca).trazo, "su estación de ANA (Cacao) no tiene una medición reciente.");
  // solo con la lista vacía (o sin fila) se dice que ANA no tiene estación
  for (const fila of [{ estaciones: [] }, { estaciones: null }, null]) {
    assert.deepEqual(textosSinLectura(fila, { porAviso: true }), {
      meta: "Sin estación de ANA",
      trazo: "ANA no tiene una estación de caudal en este río: el color es el del aviso hidrológico de SENAMHI.",
    });
  }
});

// filas reales de rio_cauce_mapa y caudal_actual (14-10-2026), recortadas
const HUALLAGA = {
  rio_ana: "huallaga", rio: "Huallaga", nombre: "Río Huallaga", departamento: "Huánuco, Loreto, San Martín",
  estaciones: ["Lagunas", "Picota", "Puente Pérez", "Tingo María"], estaciones_senamhi: ["230603"], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-76.2, -9.9], [-76.0, -9.5], [-75.8, -9.0]], [[-75.5, -6.0], [-75.3, -5.5]]] },
};
const JEQUETEPEQUE = {
  rio_ana: "jequetepeque", rio: "Jequetepeque", nombre: "Río Jequetepeque", departamento: "Cajamarca, La Libertad",
  estaciones: ["Yonán"], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-79.2, -7.3], [-79.0, -7.25], [-78.8, -7.2]]] },
};
const MASHCON_CAUCE = { rio_ana: "mashcon", rio: "Mashcon", nombre: "Río Mashcón", estaciones: ["Mashcón"], vigilado: true, cauce_lejos: { type: "MultiLineString", coordinates: [[[-78.5, -7.1], [-78.51, -7.15]]] } };
const LAGUNAS = { estacion: "Lagunas", rio: "Huallaga", valor: 111.84, unidad: "m.s.n.m", umbral_alerta: 111.95, umbral_emergencia: 111.21, tendencia: "Ascendente", lat: -5.23, lon: -75.67 };
const PICOTA = { estacion: "Picota", rio: "Huallaga", valor: 938.54, unidad: "m³/s", umbral_alerta: 8130.38, umbral_emergencia: 9883.48, tendencia: "Ascendente", lat: -6.92, lon: -76.33 };
const TINGO = { estacion: "Tingo Maria", rio: "Huallaga", valor: 159.9, unidad: "m³/s", umbral_alerta: 1010, umbral_emergencia: 1178, lat: -9.3, lon: -76.0 };
const YONAN = { estacion: "Yonán", rio: "Jequetepeque", valor: 12, unidad: "m³/s", umbral_alerta: 400, umbral_emergencia: 600, lat: -7.25, lon: -79.0 };
const MASHCON = { estacion: "Mashcón", rio: "Mashcon", valor: 0.13, unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, lat: -7.1, lon: -78.5 };
const SUMBAY = { estacion: "Sumbay", rio: "Sumbay", valor: 3, unidad: "m³/s", umbral_alerta: 40, umbral_emergencia: 60, lat: -16.0, lon: -71.4 };
const VIGILADO = { id: "mashcon", nombre: "Río Mashcón", estacion_ana: "Mashcón", rio_ana: "Mashcon" };
const AHORA = new Date("2026-10-14T12:00:00Z");
const AVISO_NARANJA = { ca: 70609, ce: "230603", numero: 1645, titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO HUALLAGA - ESTACIÓN LAGUNAS", nivel: 3, sentido: "crecida", inicio: "2026-10-12T05:00:00+00:00", fin: null, fin_dia: "2026-10-15", url: "https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=70609&ce=230603", visto_en: "2026-10-14T10:58:09+00:00" };

test("lecturasDelCauce: mismo río y estación de la lista, sin tildes; otra estación del mismo río lejos del trazo no entra", () => {
  assert.deepEqual(lecturasDelCauce(HUALLAGA, [LAGUNAS, PICOTA, TINGO, YONAN]), [LAGUNAS, PICOTA, TINGO]);
  // "Otra" a ~40 km del trazo del Jequetepeque
  assert.deepEqual(lecturasDelCauce(JEQUETEPEQUE, [{ ...YONAN, estacion: "Otra", lat: -7.6, lon: -78.8 }, YONAN]), [YONAN]);
});

test("lecturasDelCauce: una estación del mismo río a 1 km o menos del trazo entra aunque no esté en la lista (Puente Ñacara)", () => {
  // rio_cauce piura (14-10) solo lista Puente Sanchez Cerro; ANA sumó después Puente Ñacara, a ~75 m
  const piura = {
    rio_ana: "piura_t", rio: "Piura", nombre: "Río Piura", estaciones: ["Puente Sanchez Cerro"],
    cauce_lejos: { type: "MultiLineString", coordinates: [[[-80.63, -5.19], [-80.35, -5.15], [-80.1, -5.12]]] },
  };
  const sanchez = { estacion: "Puente Sanchez Cerro", rio: "Piura", valor: 60, unidad: "m³/s", umbral_alerta: 1600, lat: -5.19, lon: -80.63 };
  const nacara = { estacion: "Puente Ñacara", rio: "Piura", valor: 40, unidad: "m³/s", umbral_alerta: 830, lat: -5.1207, lon: -80.1 };
  const lejos = { ...nacara, estacion: "Otra del Piura", lat: -5.3, lon: -80.1 }; // ~20 km al sur del trazo
  const otroRio = { ...nacara, estacion: "Ñacara del Chira", rio: "Chira" };
  assert.deepEqual(lecturasDelCauce(piura, [sanchez, nacara, lejos, otroRio]).map((c) => c.estacion), ["Puente Sanchez Cerro", "Puente Ñacara"]);
  // sin punto no se puede medir: solo por la lista
  assert.deepEqual(lecturasDelCauce(piura, [{ ...nacara, lat: null, lon: null }]), []);
});

test("lecturasDelCauce: la puntuación y el espacio duro no separan nombres; Biavo (ANA) es el Biabo del trazo", () => {
  // caudal_actual 18-12-2026: "Bigote." con punto y el río "Biavo" de la estación Biavo
  const bigote = { rio_ana: "bigote_t", rio: "Bigote", nombre: "Río Bigote", estaciones: ["Bigote"] };
  assert.equal(lecturasDelCauce(bigote, [{ estacion: "Bigote.", rio: "Bigote", valor: 3 }]).length, 1);
  const biabo = { rio_ana: "biabo_t", rio: "Biabo", nombre: "Río Biabo", estaciones: ["Biavo"] };
  assert.equal(lecturasDelCauce(biabo, [{ estacion: "Biavo", rio: "Biavo", valor: 40 }]).length, 1);
  // trazo sin lista de estaciones (rio_cauce_mapa de hoy): las de su río que caen en su caja
  const HACIENDA = { estacion: "Hacienda Barrios", rio: "Bigote.", valor: 7.18, umbral_alerta: 300, lat: -5.2899, lon: -79.6992 };
  const OTRA = { ...HACIENDA, estacion: "Lejos", lat: -9.5, lon: -76.0 };
  const sinLista = { rio_ana: "bigote_x", rio: "Bigote", estaciones: [], cauce_lejos: { type: "MultiLineString", coordinates: [[[-79.858, -5.327], [-79.561, -5.112]]] } };
  assert.deepEqual(lecturasDelCauce(sinLista, [HACIENDA, OTRA, YONAN]).map((c) => c.estacion), ["Hacienda Barrios"]);
  const madre = { rio_ana: "madre de dios", rio: "Madre De Dios", nombre: "Río Madre de Dios", estaciones: ["Amaru Mayu"] };
  assert.equal(lecturasDelCauce(madre, [{ estacion: "Amaru Mayu", rio: "Madre\u00A0De\u00A0Dios", valor: 7 }]).length, 1);
  const coata = { rio_ana: "coata", rio: "Coata", nombre: "Río Coata", estaciones: ["Pte. Coata-Unocolla"] };
  assert.equal(lecturasDelCauce(coata, [{ estacion: "Pte Coata Unocolla", rio: "Coata", valor: 1 }]).length, 1);
});

test("emparejarCauces: salta el río vigilado (Mashcón) y deja aparte las estaciones sin trazo", () => {
  const { rios, conTrazo, sinTrazo } = emparejarCauces([HUALLAGA, JEQUETEPEQUE, MASHCON_CAUCE], [LAGUNAS, PICOTA, YONAN, MASHCON, SUMBAY], [VIGILADO]);
  assert.deepEqual(rios.map((r) => r.fila.rio_ana), ["huallaga", "jequetepeque"]);
  assert.equal(conTrazo.size, 3);
  assert.deepEqual(sinTrazo, [SUMBAY]); // el Mashcón es vigilado: ni "sin trazo" ni trazo nacional
  // un trazo no marcado vigilado pero con la estación de un río vigilado tampoco se dibuja dos veces
  const otra = emparejarCauces([{ ...MASHCON_CAUCE, vigilado: false }], [MASHCON], [VIGILADO]);
  assert.equal(otra.rios.length, 0);
});

test("peorLectura: manda la peor estación de crecida; un umbral de nivel bajo cuenta como normal", () => {
  // Lagunas está en "alerta" por nivel bajo (vaciante): no es crecida, no manda sobre Picota (normal)
  assert.equal(peorLectura([LAGUNAS, PICOTA]), LAGUNAS); // empate normal/normal: la primera
  const crecida = { ...PICOTA, valor: 8500 };
  assert.equal(peorLectura([LAGUNAS, crecida, TINGO]), crecida);
  assert.equal(peorLectura([]), null);
});

test("estadoRio: ANA manda si no hay aviso; el aviso naranja de SENAMHI manda si es más alto; uno vencido no", () => {
  const tranquilo = estadoRio({ lecturas: [PICOTA, TINGO], ahora: AHORA });
  assert.equal(tranquilo.cauce.estado, "normal");
  assert.equal(tranquilo.zona.nivel, "sin_senales");
  assert.equal(esFuerte(tranquilo), false);
  const aviso = estadoRio({ lecturas: [LAGUNAS, PICOTA, TINGO], avisos_hidro: [AVISO_NARANJA], ahora: AHORA });
  assert.equal(aviso.cauce.estado, "alerta");
  assert.equal(aviso.cauce.porAviso, true);
  assert.equal(aviso.cauce.color, "naranja");
  assert.equal(aviso.zona.nivel, "alerta");
  assert.equal(aviso.zona.avisoHidro.numero, 1645);
  assert.equal(esFuerte(aviso), true);
  const vencido = estadoRio({ lecturas: [PICOTA], avisos_hidro: [{ ...AVISO_NARANJA, fin: "2026-10-13T00:00:00Z" }], ahora: AHORA });
  assert.equal(vencido.cauce.estado, "normal");
  // ANA en emergencia por encima de un aviso naranja: manda ANA
  const peorAna = estadoRio({ lecturas: [{ ...PICOTA, valor: 9900 }], avisos_hidro: [AVISO_NARANJA], ahora: AHORA });
  assert.equal(peorAna.cauce.estado, "emergencia");
  assert.equal(peorAna.cauce.porAviso, false);
  // sin estación (río solo con aviso SENAMHI, p. ej. Biabo): sd sin aviso, el aviso si lo hay
  assert.equal(estadoRio({ lecturas: [], ahora: AHORA }).cauce.estado, "sd");
  assert.equal(estadoRio({ lecturas: [], avisos_hidro: [AVISO_NARANJA], ahora: AHORA }).cauce.estado, "alerta");
});

test("estadoRio con corteLargo: solo cambia el texto de la estación sin datos (lib/zonaRio.js estadoZona)", () => {
  // AHORA es el 14 oct 07:00 de Lima; la lectura de Picota es del 12 oct 18:00 (más de 30 h)
  const vieja = { ...PICOTA, fecha: "2026-10-12", hora: "18:00" };
  const largo = estadoRio({ lecturas: [vieja], ahora: AHORA, corteLargo: true });
  const corto = estadoRio({ lecturas: [vieja], ahora: AHORA });
  assert.equal(largo.zona.menciones[0].texto, "Estación Picota (ANA): sin datos desde el 12 oct 18:00.");
  assert.match(corto.zona.menciones[0].texto, /^ANA no tiene una medición reciente de la estación de este río: la última es del 12 oct( 2026)?\.$/);
  assert.deepEqual(largo.cauce, corto.cauce);
  assert.equal(largo.zona.nivel, corto.zona.nivel);
});

test("estadoRio con ventanaH: con ANA atrasada (3 h) una lectura normal de 10 h ya no pinta la zona de azul", () => {
  // AHORA es el 14 oct 07:00 de Lima: la lectura de Yonán es del 13 oct 21:00 (10 h)
  const de10h = { ...YONAN, fecha: "2026-10-13", hora: "21:00" };
  const normal = estadoRio({ lecturas: [de10h], ahora: AHORA });
  assert.equal(tonoZona(normal.zona), "sin_senales"); // ANA al día: vale 30 h
  const atrasada = estadoRio({ lecturas: [de10h], ahora: AHORA, ventanaH: VENTANA_MEDIDOS_H });
  assert.equal(atrasada.zona.sinMedicion, true);
  assert.equal(tonoZona(atrasada.zona), "sin_dato");
  // el trazo, el aura y la franja no cambian (siguen la lectura tal cual)
  assert.deepEqual(atrasada.cauce, normal.cauce);
  // una lectura de 2 h sí vale con ANA atrasada
  assert.equal(tonoZona(estadoRio({ lecturas: [{ ...YONAN, fecha: "2026-10-14", hora: "05:00" }], ahora: AHORA, ventanaH: 3 }).zona), "sin_senales");
});

test("detallePorZoom: el trazo de ~50 m hasta el zoom 12 y el fino desde el 13", () => {
  assert.equal(detallePorZoom(6), "lejos");
  assert.equal(detallePorZoom(12), "lejos");
  assert.equal(detallePorZoom(13), "cauce");
  assert.equal(detallePorZoom(16), "cauce");
});

test("aligerar separa la geometría (caja incluida) y guardarDetalle la completa", () => {
  const filas = aligerar([HUALLAGA, JEQUETEPEQUE]);
  assert.equal("cauce_lejos" in filas[0], false);
  assert.equal(filas[0].nombre, "Río Huallaga");
  const g = GEOMETRIAS.get("huallaga");
  assert.equal(g.lejos.length, 2);
  assert.deepEqual(g.caja, [-76.2, -9.9, -75.3, -5.5]);
  assert.equal(g.cauce, null);
  guardarDetalle("huallaga", { type: "MultiLineString", coordinates: [[[-76.2, -9.9], [-76.1, -9.7], [-76.0, -9.5]]] });
  assert.equal(GEOMETRIAS.get("huallaga").cauce[0].length, 3);
  // una recarga de las filas no pierde el detalle ya pedido
  aligerar([HUALLAGA]);
  assert.equal(GEOMETRIAS.get("huallaga").cauce[0].length, 3);
  assert.deepEqual(cajaDeLineas({ type: "LineString", coordinates: [[1, 2], [3, 0]] }), [1, 0, 3, 2]);
  assert.equal(cajaDeLineas([]), null);
});

test("enVista filtra por la caja del río; cajasSeCruzan y cajaConMargen", () => {
  aligerar([HUALLAGA, JEQUETEPEQUE]);
  const rios = [{ fila: HUALLAGA }, { fila: JEQUETEPEQUE }];
  // vista sobre Cajamarca: solo el Jequetepeque
  assert.deepEqual(enVista(rios, [-79.5, -7.6, -78.4, -6.9]).map((r) => r.fila.rio_ana), ["jequetepeque"]);
  // el país entero: los dos
  assert.equal(enVista(rios, [-82, -19, -68, 0]).length, 2);
  assert.equal(cajasSeCruzan([0, 0, 1, 1], [1, 1, 2, 2]), true); // se tocan en la esquina
  assert.equal(cajasSeCruzan([0, 0, 1, 1], [1.1, 0, 2, 1]), false);
  assert.equal(cajasSeCruzan(null, [0, 0, 1, 1]), false);
  assert.deepEqual(cajaConMargen([0, 0, 10, 20], 0.1), [-1, -2, 11, 22]);
});

test("tramoVisible: el tramo más largo con vértices seguidos dentro de la caja; tramoCubre con margen", () => {
  const partes = [
    [[-76.2, -9.9], [-76.0, -9.5], [-75.8, -9.0], [-75.6, -8.0], [-75.5, -7.0]],
    [[-75.5, -6.0], [-75.3, -5.5]],
  ];
  // la caja toma los 3 últimos vértices de la parte 0 y toda la parte 1 (más corta)
  const t = tramoVisible(partes, [-76, -9.2, -75, -5]);
  assert.equal(t.parte, 0);
  assert.equal(t.i0, 2);
  assert.equal(t.i1, 4);
  assert.ok(t.km > 200);
  // un solo vértice dentro no es tramo
  assert.equal(tramoVisible(partes, [-76.3, -10, -76.1, -9.8]), null);
  // caja vacía
  assert.equal(tramoVisible(partes, [0, 0, 1, 1]), null);
  assert.equal(tramoCubre({ parte: 0, i0: 1, i1: 4 }, { parte: 0, i0: 2, i1: 3 }), true);
  assert.equal(tramoCubre({ parte: 0, i0: 1, i1: 4 }, { parte: 0, i0: 0, i1: 3 }), false);
  assert.equal(tramoCubre({ parte: 0, i0: 1, i1: 4 }, { parte: 1, i0: 1, i1: 2 }), false);
  assert.equal(tramoCubre(null, { parte: 0, i0: 1, i1: 2 }), false);
});

test("elegirRotulados: primero los ríos en alerta o emergencia, después el tramo visible más largo, con tope", () => {
  aligerar([HUALLAGA, JEQUETEPEQUE]);
  const rios = [{ fila: JEQUETEPEQUE }, { fila: HUALLAGA }];
  const estados = new Map([
    ["huallaga", estadoRio({ lecturas: [PICOTA], ahora: AHORA })],
    ["jequetepeque", estadoRio({ lecturas: [{ ...YONAN, valor: 450 }], ahora: AHORA })],
  ]);
  const pais = [-82, -19, -68, 0];
  const r = elegirRotulados(rios, pais, estados);
  assert.deepEqual(r.map((x) => x.rio.fila.rio_ana), ["jequetepeque", "huallaga"]); // el Jequetepeque en alerta va primero
  assert.equal(r[1].tramo.parte, 0); // el tramo largo del Huallaga, no la parte corta
  // sin alerta, gana el más largo a la vista; el tope recorta
  estados.set("jequetepeque", estadoRio({ lecturas: [YONAN], ahora: AHORA }));
  assert.deepEqual(elegirRotulados(rios, pais, estados, 1).map((x) => x.rio.fila.rio_ana), ["huallaga"]);
  // fuera de la vista no se rotula
  assert.equal(elegirRotulados(rios, [0, 0, 1, 1], estados).length, 0);
});

test("notaCauces dice cuántos ríos, cuáles están fuertes y cuántas estaciones quedan sin trazo", () => {
  const sinTrazo = [{ rio: "Titicaca", estacion: "Muelle Enafer" }, SUMBAY, { estacion: "Túnel Kovire", rio: "Canopampa" }];
  assert.equal(
    notaCauces({ resaltados: 100, fuertes: ["Río Huallaga"], sinTrazo }),
    "100 ríos del país resaltados con el trazo de ANA; en alerta o emergencia: Río Huallaga; 3 estaciones sin trazo del río (Titicaca, Sumbay y Canopampa)."
  );
  // varias estaciones de un mismo río cuentan una vez en los ejemplos; pasadas 3, "y N más"
  const mantaro = ["Puente Stuart", "La Mejorada", "Pongor"].map((estacion) => ({ rio: "Mantaro", estacion }));
  assert.equal(
    notaCauces({ resaltados: 2, sinTrazo: [...mantaro, ...sinTrazo, { rio: "Yauca", estacion: "Yauca" }] }),
    "2 ríos del país resaltados con el trazo de ANA; 7 estaciones sin trazo del río (Mantaro, Titicaca, Sumbay y 2 más)."
  );
  assert.equal(notaCauces({ resaltados: 1 }), "1 río del país resaltado con el trazo de ANA.");
});

test("notaAuras, lista y licenciaCorta", () => {
  assert.equal(notaAuras([]), "");
  assert.equal(notaAuras(["Río Nanay"]), "Aura en el cauce de 1 río del país en alerta o emergencia: Río Nanay.");
  assert.equal(
    notaAuras(["Río Nanay", "Río Huallaga", "Río Marañón", "Río Amazonas", "Río Napo"]),
    "Aura en el cauce de 5 ríos del país en alerta o emergencia: Río Nanay, Río Huallaga, Río Marañón y 2 más."
  );
  // con la franja (llega aparte): una sola oración, en mayúscula, con la lista una vez y en el orden de los ríos
  assert.equal(
    notaAuras(["Río Tumbes", "Río Piura"], ["Río Piura", "Río Tumbes"]),
    "Aura y franja de atención referencial en 2 ríos del país en alerta o emergencia: Río Tumbes y Río Piura."
  );
  assert.equal(
    notaAuras(["Río Tumbes", "Río Piura"], ["Río Piura"]),
    "Aura en el cauce de 2 ríos del país en alerta o emergencia: Río Tumbes y Río Piura (franja de atención referencial en Río Piura)."
  );
  assert.equal(notaAuras([], ["Río Piura"]), "");
  assert.equal(lista(["a", "a", "b"]), "a y b");
  assert.equal(lista([]), "");
  assert.equal(
    licenciaCorta("Información pública del Estado peruano publicada por la ANA (GeoSNIRH) sin texto de licencia; se cita la fuente"),
    "Información pública del Estado peruano publicada por la ANA (GeoSNIRH) sin texto de licencia"
  );
});

test("aLatLngs, latLngsTramo y avisosDe", () => {
  const partes = [[[-76.2, -9.9], [-76.0, -9.5], [-75.8, -9.0]], [[-75.5, -6.0], [-75.3, -5.5]]];
  assert.deepEqual(aLatLngs(partes)[1], [[-6.0, -75.5], [-5.5, -75.3]]);
  assert.deepEqual(latLngsTramo(partes, { parte: 0, i0: 1, i1: 2 }), [[-9.5, -76.0], [-9.0, -75.8]]);
  const senales = [{ rio_ana: "huallaga", avisos_hidro: [AVISO_NARANJA] }, { rio_ana: "mayo", avisos_hidro: [] }];
  assert.deepEqual(avisosDe(senales, "huallaga"), [AVISO_NARANJA]);
  assert.deepEqual(avisosDe(senales, "mayo"), []);
  assert.deepEqual(avisosDe(senales, "napo"), []);
  assert.deepEqual(avisosDe(null, "napo"), []);
});

// --- rios-frontend-zonas: zonas estimadas y franja de los ríos del país ---
import {
  SENAMHI_CERCA_KM, TEXTOS_GRIS, ZONAS_DESDE, ZONAS_SE_VEN_DESDE, anchoFranja, azulPorSenamhi, conFranja, lineaSenamhiAzul, lineaSenamhiGris, lineasGris,
  motivoGris, notaZonasPais, partesZona, riosParaZonas, tonoZona, zonaEnVista, zonasDeCauce,
} from "./cauces.js";
import { estadoZona } from "./zonaRio.js";
import { VENTANA_MEDIDOS_H } from "./salud.js";
import { RADIO_LOCAL_KM, senamhiDeZona } from "./zonaAhora.js";

test("zonasDeCauce: filas de rio_cauce_zona_mapa con la forma de las del Mashcón, bajo_3m primero", () => {
  const z = zonasDeCauce([
    { clave: "piura:relieve:1", rio_ana: "piura", subtipo: "bajo_2m", geojson: { type: "Polygon", coordinates: [] } },
    { clave: "piura:relieve:2", rio_ana: "piura", subtipo: "bajo_3m", geojson: { type: "Polygon", coordinates: [] } },
    { clave: "piura:relieve:3", rio_ana: "piura", subtipo: "otro", geojson: { type: "Polygon", coordinates: [] } },
    { clave: "piura:relieve:4", rio_ana: "piura", subtipo: "bajo_2m", geojson: null },
  ]);
  assert.deepEqual(z.map((x) => x.clave), ["piura:relieve:2", "piura:relieve:1"]);
  assert.equal(z[0].rio, "piura");
  assert.equal(z[0].tipo, "estimada");
  assert.deepEqual(zonasDeCauce(null), []);
});

test("riosParaZonas: solo los ríos cuya caja toca la vista y solo desde zoom 12 (nunca el país entero)", () => {
  aligerar([HUALLAGA, JEQUETEPEQUE]);
  const rios = [{ fila: HUALLAGA, lecturas: [] }, { fila: JEQUETEPEQUE, lecturas: [] }];
  assert.equal(ZONAS_DESDE, 12);
  assert.deepEqual(riosParaZonas(rios, [-79.1, -7.3, -78.9, -7.2], 12), ["jequetepeque"]);
  assert.deepEqual(riosParaZonas(rios, [-79.1, -7.3, -78.9, -7.2], 11), []);
  assert.deepEqual(riosParaZonas(rios, [-76.1, -9.6, -75.9, -9.4], 14), ["huallaga"]);
  assert.deepEqual(riosParaZonas(rios, [-70, -15, -69, -14], 14), []);
  assert.deepEqual(riosParaZonas(rios, null, 14), []);
});

test("franja: ancho por largo del río y solo en alerta o emergencia", () => {
  assert.equal(anchoFranja(30), 60);
  assert.equal(anchoFranja(135.27), 120);
  assert.equal(anchoFranja(333), 250);
  assert.equal(anchoFranja(50), 120);
  assert.equal(anchoFranja(200), 250);
  // sin largo, como el `else` del case de la vista
  assert.equal(anchoFranja(null), 250);
  const tranquilo = estadoRio({ lecturas: [PICOTA], avisos_hidro: [], ahora: AHORA });
  assert.equal(conFranja(tranquilo), false);
  const alerta = estadoRio({ lecturas: [PICOTA], avisos_hidro: [AVISO_NARANJA], ahora: AHORA });
  assert.equal(conFranja(alerta), true);
  assert.equal(conFranja(estadoRio({ lecturas: [{ ...PICOTA, valor: 9900 }], ahora: AHORA })), true);
  assert.equal(conFranja(null), false);
});

test("anchoFranja con el ancho mínimo del río (rio_cauce.ancho_min_m): el mayor de los dos, como greatest() de la vista", () => {
  assert.equal(anchoFranja(30, 150), 150); // un río corto pero ancho: manda el mínimo
  assert.equal(anchoFranja(135.27, 100), 120); // un mínimo menor que su clase no la achica
  assert.equal(anchoFranja(333, 400), 400);
  assert.equal(anchoFranja(333, 250), 250);
  assert.equal(anchoFranja(30, "90"), 90); // numeric de PostgREST
  // sin mínimo (nulo, como greatest() de SQL), por el largo
  for (const sinMinimo of [null, undefined, NaN, "x"]) assert.equal(anchoFranja(30, sinMinimo), 60);
  assert.equal(anchoFranja(null, 300), 300);
});

// ---------- tono de las zonas: gris si no se sabe cómo está el río ----------

// ríos del país con zonas: sin estación (como Ichu y Chonta) y solo con estación de SENAMHI
const ICHU = { rio_ana: "ichu", nombre: "Río Ichu", departamento: "Huancavelica", estaciones: [], estaciones_senamhi: [] };
const SOLO_SENAMHI = { rio_ana: "x", nombre: "Río X", estaciones: [], estaciones_senamhi: ["230601"] };
// lectura de hace más de 30 h (la ventana de una lectura de ANA)
const YONAN_VIEJA = { ...YONAN, fecha: "2026-10-12", hora: "08:00" };
const YONAN_SIN_UMBRAL = { ...YONAN, umbral_alerta: null, umbral_emergencia: null };
const zonaDe = (lecturas, avisos_hidro = []) => estadoRio({ lecturas, avisos_hidro, ahora: AHORA }).zona;

test("tonoZona: sin lectura ni aviso, gris (sin_dato); nunca el azul de 'sin señales'", () => {
  assert.equal(tonoZona(zonaDe([])), "sin_dato"); // río sin estación, o con estación sin lectura (el corte de ANA)
  assert.equal(tonoZona(zonaDe([YONAN_VIEJA])), "sin_dato"); // lectura vieja: no dice cómo está hoy
  assert.equal(tonoZona(zonaDe([YONAN_SIN_UMBRAL])), "sin_dato"); // ANA midió, pero sin nivel de alerta
  assert.equal(tonoZona(null), "sin_dato");
  assert.equal(tonoZona({ nivel: "sin_senales" }), "sin_dato"); // sin decir si hubo medición: no se afirma calma
});

test("tonoZona: con medición de ANA que vale y tranquilo, azul; con señales, el color de su nivel (no cambia)", () => {
  assert.equal(tonoZona(zonaDe([YONAN])), "sin_senales");
  assert.equal(tonoZona(zonaDe([LAGUNAS])), "sin_senales"); // muy bajo (vaciante): medido y sin crecida
  assert.equal(tonoZona(zonaDe([], [AVISO_NARANJA])), "alerta"); // aviso hidrológico sin lectura: su color
  assert.equal(tonoZona(zonaDe([YONAN_VIEJA], [AVISO_NARANJA])), "alerta");
  assert.equal(tonoZona(zonaDe([{ ...PICOTA, valor: 9900 }])), "emergencia");
  assert.equal(tonoZona(zonaDe([{ ...PICOTA, valor: 8000 }])), "atentos");
  // una lectura vieja que avisaba se sigue diciendo (lib/zonaRio.js estadoZona): no pasa a gris
  assert.equal(tonoZona(zonaDe([{ ...YONAN_VIEJA, valor: 450 }])), "alerta");
});

test("tonoZona en el Mashcón: sin medición de ANA y sin aviso hidrológico, gris aunque haya aviso amarillo de lluvia", () => {
  const amarillo = { id: 1, tipo: "meteorologico", nivel: 2, inicio: "2026-10-14T05:00:00Z", fin: "2026-10-15T05:00:00Z", en_curso: true, url: null };
  const senal = { avisos_lluvia: [amarillo], lluvia_cuenca: [], avisos_hidro: [] };
  const sinAna = estadoZona({ caudal: null, senal, ahora: AHORA, corteLargo: true, estacion: "Mashcón", ultima: "2026-10-12T23:00:00Z" });
  assert.equal(sinAna.nivel, "sin_senales");
  assert.equal(tonoZona(sinAna), "sin_dato");
  assert.equal(tonoZona(estadoZona({ caudal: MASHCON, senal, ahora: AHORA })), "sin_senales");
  // con un aviso hidrológico vigente, su color, como hoy
  const hidro = { ...AVISO_NARANJA, ce: "x" };
  assert.equal(tonoZona(estadoZona({ caudal: null, senal: { ...senal, avisos_hidro: [hidro] }, ahora: AHORA })), "alerta");
});

// la red hidrométrica de SENAMHI (filas de hidro_senamhi_actual) el 14 oct a las 06:00 de Lima (1 h antes de AHORA)
const hidro = (codigo, estacion, rio, departamento, nivel_alerta, fecha_hora = "2026-10-14T11:00:00Z") => ({
  codigo, estacion, rio, departamento, nivel_alerta, fecha_hora, lat: null, lon: null, valor: 1, unidad: "m",
});
const CHARCANI = hidro("SEN-1", "CHARCANI", "Chili", "Arequipa", "normal");
const DIABLO = hidro("SEN-2", "PUENTE DEL DIABLO", "Chili", "Arequipa", "normal", "2026-10-14T10:00:00Z");
const HUALLAPE = hidro("SEN-3", "HUALLAPE", "Chinchipe", "Cajamarca", "amarillo");

test("tonoZona con la hidrometría de SENAMHI: sin medición de ANA, sus estaciones en normal pintan de azul (la calma de la tarjeta)", () => {
  const sinAna = zonaDe([]);
  const normal = senamhiDeZona([CHARCANI, DIABLO], [CHARCANI, DIABLO], AHORA);
  assert.deepEqual(normal, { normal: { estacion: "Charcani", hora: "06:00", estaciones: 2 }, enNormal: null, marca: null });
  assert.equal(tonoZona(sinAna), "sin_dato");
  assert.equal(tonoZona(sinAna, normal), "sin_senales");
  assert.equal(azulPorSenamhi(sinAna, normal), true);
  // con una medición de ANA que vale, el azul es de ANA
  assert.equal(azulPorSenamhi(zonaDe([YONAN]), normal), false);
  assert.equal(tonoZona(zonaDe([YONAN]), normal), "sin_senales");
  // ANA sin nivel de alerta: SENAMHI en normal sostiene el azul
  assert.equal(tonoZona(zonaDe([YONAN_SIN_UMBRAL]), normal), "sin_senales");
  // nunca baja un nivel: con aviso hidrológico, su color
  assert.equal(tonoZona(zonaDe([], [AVISO_NARANJA]), normal), "alerta");
  // una estación de su departamento en amarillo: gris (titular.py senamhi_sin_marca), como la tarjeta
  const conMarca = senamhiDeZona([CHARCANI], [CHARCANI, hidro("SEN-4", "CHIVAY", "Colca", "Arequipa", "amarillo")], AHORA);
  assert.equal(conMarca.normal, null);
  assert.equal(conMarca.marca.delRio, false);
  assert.equal(tonoZona(sinAna, conMarca), "sin_dato");
  // la del río en amarillo: gris
  const propia = senamhiDeZona([CHARCANI, hidro("SEN-5", "TINGO", "Chili", "Arequipa", "naranja")], [], AHORA);
  assert.equal(propia.marca.delRio, true);
  assert.equal(tonoZona(sinAna, propia), "sin_dato");
  // lecturas de más de 3 h (FRESCO_SENAMHI_H) o sin nivel: no dicen nada
  assert.equal(senamhiDeZona([{ ...CHARCANI, fecha_hora: "2026-10-14T07:00:00Z" }], [], AHORA), null);
  assert.equal(senamhiDeZona([{ ...CHARCANI, nivel_alerta: null }], [], AHORA), null);
  assert.equal(senamhiDeZona([], [CHARCANI], AHORA), null);
});

test("lineaSenamhiAzul y lineaSenamhiGris: lo que dice el popup de la zona con la hidrometría de SENAMHI", () => {
  const normal = senamhiDeZona([CHARCANI], [CHARCANI], AHORA);
  assert.deepEqual(lineaSenamhiAzul({ fila: HUALLAGA, zona: zonaDe([]), senamhi: normal }), {
    etiqueta: "Nivel normal (SENAMHI, Charcani)",
    texto:
      "Hoy ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación Charcani, 06:00). " +
      "La zona sigue siendo una zona que podría inundarse.",
  });
  assert.match(lineaSenamhiAzul({ fila: SOLO_SENAMHI, zona: zonaDe([]), senamhi: normal }).texto, /^Este río no tiene estación de medición de ANA; según/);
  const sinUmbral = estadoRio({ lecturas: [YONAN_SIN_UMBRAL], ahora: AHORA });
  assert.match(
    lineaSenamhiAzul({ fila: JEQUETEPEQUE, zona: sinUmbral.zona, caudal: sinUmbral.peor, senamhi: normal }).texto,
    /^ANA no publica un nivel de alerta para la estación de este río; según/
  );
  const dos = senamhiDeZona([CHARCANI, DIABLO], [], AHORA);
  assert.match(lineaSenamhiAzul({ senamhi: dos }).texto, /\(estación Charcani, 06:00, y 1 estación más del río\)/);
  assert.equal(lineaSenamhiAzul({ senamhi: null }), null);
  // en gris: lo que marca, literal
  const propia = senamhiDeZona([hidro("SEN-6", "PUERTO INCA", "Pachitea", "Huánuco", "amarillo")], [], AHORA);
  assert.equal(
    lineaSenamhiGris(propia),
    "SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea. Lo que marca la hidrometría de SENAMHI no es una alerta: no cambia el color de la zona."
  );
  const delDepto = senamhiDeZona([CHARCANI], [CHARCANI, HUALLAPE], AHORA);
  assert.equal(
    lineaSenamhiGris(delDepto),
    "Su estación Charcani de SENAMHI marca nivel normal (06:00), pero SENAMHI marca en amarillo su estación Huallape, del río Chinchipe: " +
      "sin una medición de ANA, SIFEC no da por tranquilos los ríos de Cajamarca."
  );
  assert.equal(lineaSenamhiGris(normal), null);
  assert.equal(lineaSenamhiGris(null), null);
  // las estaciones del río en normal quedan lejos de este pedazo de la zona (map/layers/zonasRio.js senamhiCerca)
  assert.equal(
    lineaSenamhiGris({ normal: null, enNormal: null, marca: null, lejos: normal.normal }),
    "Su estación Charcani de SENAMHI marca nivel normal (06:00), pero queda a más de 40 km de esta parte de la zona: no dice cómo está el río aquí."
  );
  assert.equal(
    lineaSenamhiGris({ normal: null, enNormal: null, marca: null, lejos: dos.normal }),
    "Sus 2 estaciones de SENAMHI marcan nivel normal (la más reciente, Charcani, 06:00), pero quedan a más de 40 km de esta parte de la zona: " +
      "no dicen cómo está el río aquí."
  );
  // nunca en azul: no hay `normal`
  assert.equal(tonoZona(zonaDe([]), { normal: null, enNormal: null, marca: null, lejos: normal.normal }), "sin_dato");
  // los 50 km de la tarjeta desde ti (lib/zonaAhora.js senamhiDelRio) menos los 10 km a que queda la zona junto a
  // una ciudad: lo que pinta de azul un pedazo junto a la ciudad también lo cuenta su tarjeta
  assert.equal(SENAMHI_CERCA_KM, RADIO_LOCAL_KM - 10);
  // va en el popup después del motivo, en lugar de "Lo que mide su estación de SENAMHI está en la capa..."
  const l = lineasGris({ fila: SOLO_SENAMHI, zona: zonaDe([]), senamhi: propia });
  assert.equal(l.lineas[1], lineaSenamhiGris(propia));
  assert.ok(!l.lineas.includes(TEXTOS_GRIS.verSenamhi));
});

test("motivoGris: por qué la zona va en gris, con los textos del popup", () => {
  assert.deepEqual(motivoGris({ fila: ICHU, zona: zonaDe([]), caudal: null }), {
    motivo: "sin_estacion",
    etiqueta: "Sin estación de medición",
    texto: "Este río no tiene estación de medición de ANA ni de SENAMHI. Por eso la zona va en gris: no sabemos si está crecido.",
  });
  assert.deepEqual(motivoGris({ fila: HUALLAGA, zona: zonaDe([]), caudal: null }), {
    motivo: "sin_medicion",
    etiqueta: "Sin medición reciente de ANA",
    texto: "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris.",
  });
  assert.equal(motivoGris({ fila: SOLO_SENAMHI, zona: zonaDe([]), caudal: null }).texto,
    "Este río no tiene estación de medición de ANA: SIFEC no puede decir si está crecido. Por eso la zona va en gris.");
  const vieja = estadoRio({ lecturas: [YONAN_VIEJA], ahora: AHORA });
  assert.equal(motivoGris({ fila: JEQUETEPEQUE, zona: vieja.zona, caudal: vieja.peor }).motivo, "sin_medicion");
  const sinUmbral = estadoRio({ lecturas: [YONAN_SIN_UMBRAL], ahora: AHORA });
  assert.deepEqual(motivoGris({ fila: JEQUETEPEQUE, zona: sinUmbral.zona, caudal: sinUmbral.peor }), {
    motivo: "sin_umbral",
    etiqueta: "Sin nivel de alerta de ANA",
    texto: "ANA no publica un nivel de alerta para la estación de este río: no sabemos si está crecido. Por eso la zona va en gris.",
  });
  // el Mashcón (sin fila de rio_cauce_mapa): sin medición
  assert.equal(motivoGris({ zona: estadoZona({ caudal: null, ahora: AHORA }), caudal: null }).motivo, "sin_medicion");
  // ningún texto de una zona en gris dice "sin señales" ni "normal"
  for (const t of Object.values(TEXTOS_GRIS)) assert.doesNotMatch(t, /sin señales|normal/i);
});

test("lineasGris: en el corte largo de ANA, la fecha del país; los avisos que vienen y adónde mirar", () => {
  const ULTIMA = "2026-12-19T05:00:00.000Z";
  const HOY = "2026-12-22";
  const enCorte = estadoRio({ lecturas: [], ahora: new Date("2026-12-22T15:00:00Z"), corteLargo: true });
  assert.deepEqual(lineasGris({ fila: HUALLAGA, zona: enCorte.zona, caudal: null, corteLargo: true, anaUltima: ULTIMA, hoy: HOY }).lineas, [
    "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris.",
    "Los caudales de ANA no llegan a SIFEC desde el 19 dic.",
    TEXTOS_GRIS.verAvisos,
  ]);
  // un río sin estación no depende de ANA: sin la frase del corte
  assert.deepEqual(lineasGris({ fila: ICHU, zona: enCorte.zona, caudal: null, corteLargo: true, anaUltima: ULTIMA, hoy: HOY }).lineas, [
    "Este río no tiene estación de medición de ANA ni de SENAMHI. Por eso la zona va en gris: no sabemos si está crecido.",
    "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona (capa «Avisos de lluvia de SENAMHI») y lo que digan las autoridades del lugar.",
  ]);
  // fuera del corte, sin esa frase; con una lectura vieja, de cuándo es
  const vieja = estadoRio({ lecturas: [YONAN_VIEJA], ahora: AHORA });
  const l = lineasGris({ fila: JEQUETEPEQUE, zona: vieja.zona, caudal: vieja.peor, hoy: "2026-10-14" });
  assert.equal(l.lineas.length, 3);
  assert.match(l.lineas[1], /^ANA no tiene una medición reciente de la estación de este río: la última es /);
  assert.equal(l.url, null);
  // solo SENAMHI: dónde ver lo que mide su estación
  assert.equal(lineasGris({ fila: SOLO_SENAMHI, zona: zonaDe([]) }).lineas[1], TEXTOS_GRIS.verSenamhi);
  // un aviso hidrológico que todavía no rige no pinta la zona, pero se dice, con su enlace
  const proximo = { ...AVISO_NARANJA, inicio: "2026-10-15T05:00:00+00:00", fin: null, fin_dia: "2026-10-16" };
  const conProximo = lineasGris({ fila: HUALLAGA, zona: zonaDe([], [proximo]) });
  assert.equal(tonoZona(zonaDe([], [proximo])), "sin_dato");
  assert.ok(conProximo.lineas.some((x) => x.startsWith("SENAMHI emitió un aviso hidrológico naranja para el río que rige")));
  assert.equal(conProximo.url, AVISO_NARANJA.url);
});

test("partesZona y zonaEnVista: se mira cada parte de la zona, no la caja de toda la zona", () => {
  const cuadro = (o, s, e, n) => [[o, s], [e, s], [e, n], [o, n], [o, s]];
  // dos tramos lejanos, como el Mantaro en Huancayo y en La Oroya; el primero con un hueco
  const zona = {
    type: "MultiPolygon",
    coordinates: [
      [cuadro(-75.3, -12.2, -75.1, -12.0), cuadro(-75.25, -12.15, -75.15, -12.05)],
      [cuadro(-75.95, -11.55, -75.85, -11.45)],
    ],
  };
  const partes = partesZona(zona);
  assert.equal(partes.length, 2);
  assert.deepEqual(partes[1].caja, [-75.95, -11.55, -75.85, -11.45]);
  assert.equal(zonaEnVista(partes, [-75.32, -12.03, -75.28, -11.98]), true); // un vértice a la vista
  assert.equal(zonaEnVista(partes, [-75.29, -12.19, -75.26, -12.16]), true); // la vista dentro de la zona
  assert.equal(zonaEnVista(partes, [-75.21, -12.11, -75.19, -12.09]), false); // dentro del hueco
  assert.equal(zonaEnVista(partes, [-75.6, -11.8, -75.5, -11.7]), false); // entre los dos tramos (dentro de la caja de todo)
  assert.equal(zonaEnVista(partes, [-75.9, -11.5, -75.88, -11.48]), true);
  assert.equal(zonaEnVista(partes, null), false);
  assert.deepEqual(partesZona({ type: "Feature", geometry: { type: "Polygon", coordinates: [cuadro(0, 0, 1, 1)] } }).length, 1);
  assert.deepEqual(partesZona(null), []);
});

test("notaZonasPais dice lo que hay en la vista: cuántas zonas y de qué ríos, si se ven al acercar y cuáles van en gris", () => {
  assert.equal(ZONAS_SE_VEN_DESDE, 13);
  const ichu = { nombre: "Río Ichu", tono: "sin_dato" };
  assert.equal(notaZonasPais({ zoom: 9 }), "Las zonas estimadas de los ríos se ven al acercar el mapa.");
  assert.equal(notaZonasPais({ zoom: 11, aLaVista: [ichu] }), "Las zonas estimadas de los ríos se ven al acercar el mapa.");
  // en zoom 12 ya están dibujadas, pero no se ven
  assert.equal(
    notaZonasPais({ zoom: 12, aLaVista: [ichu] }),
    "En esta parte del mapa hay zonas estimadas con el relieve de 1 río (Río Ichu): se ven al acercar el mapa."
  );
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [ichu] }),
    "Zonas estimadas con el relieve de 1 río a la vista (Río Ichu), en gris: no sabemos si está crecido."
  );
  assert.equal(
    notaZonasPais({ zoom: 14, aLaVista: [{ nombre: "Río Chonta", tono: "sin_dato" }, { nombre: "Río Cajamarca", tono: "sin_dato" }] }),
    "Zonas estimadas con el relieve de 2 ríos a la vista (Río Chonta y Río Cajamarca), en gris: no sabemos si están crecidos."
  );
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [{ nombre: "Río Mantaro", tono: "sin_senales" }, { nombre: "Río Yauli", tono: "sin_dato" }] }),
    "Zonas estimadas con el relieve de 2 ríos a la vista (Río Mantaro y Río Yauli); en gris las de Río Yauli: no sabemos si está crecido."
  );
  // la franja ya no va aquí (la dice notaAuras): ni repetida ni empezando en minúscula
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [{ nombre: "Río Piura", tono: "alerta" }], franjas: ["Río Tumbes", "Río Piura"] }),
    "Zonas estimadas con el relieve de 1 río a la vista: Río Piura."
  );
});

test("notaZonasPais: las zonas en azul por la hidrometría de SENAMHI lo dicen", () => {
  const chili = { nombre: "Río Chili", tono: "sin_senales", senamhi: true };
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [chili] }),
    "Zonas estimadas con el relieve de 1 río a la vista (Río Chili), en azul por la hidrometría de SENAMHI (nivel normal)."
  );
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [chili, { nombre: "Río Yauli", tono: "sin_dato" }, { nombre: "Río Piura", tono: "alerta" }] }),
    "Zonas estimadas con el relieve de 3 ríos a la vista (Río Chili, Río Yauli y Río Piura); en gris las de Río Yauli: no sabemos si está crecido; " +
      "en azul por la hidrometría de SENAMHI (nivel normal), las de Río Chili."
  );
  // azul por ANA: como siempre
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [{ nombre: "Río Mantaro", tono: "sin_senales", senamhi: false }] }),
    "Zonas estimadas con el relieve de 1 río a la vista: Río Mantaro."
  );
  // un río con pedazos en azul (cerca de su estación de SENAMHI) y en gris (lejos): una sola vez, sin decir que va en gris
  const vilcanota = [
    { nombre: "Río Vilcanota", tono: "sin_senales", senamhi: true },
    { nombre: "Río Vilcanota", tono: "sin_dato", senamhi: false },
  ];
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: vilcanota }),
    "Zonas estimadas con el relieve de 1 río a la vista (Río Vilcanota), en azul cerca de una estación de SENAMHI en nivel normal y en gris " +
      "más lejos de ella: no sabemos si está crecido."
  );
  assert.equal(
    notaZonasPais({ zoom: 13, aLaVista: [...vilcanota, { nombre: "Río Huatanay", tono: "sin_dato" }, chili] }),
    "Zonas estimadas con el relieve de 3 ríos a la vista (Río Vilcanota, Río Huatanay y Río Chili); en gris las de Río Huatanay: no sabemos si está crecido; " +
      "en azul por la hidrometría de SENAMHI (nivel normal), las de Río Chili; las de Río Vilcanota, en azul cerca de una estación de SENAMHI en nivel " +
      "normal y en gris más lejos de ella: no sabemos si está crecido."
  );
});

test("notaZonasPais: 'no tienen zonas' solo si es cierto; mientras se buscan o con las del Mashcón a la vista, nada", () => {
  assert.equal(notaZonasPais({ zoom: 13, sinZonas: true }), "Los ríos a la vista no tienen zonas estimadas.");
  // los ríos a la vista tienen zonas en otro tramo
  assert.equal(notaZonasPais({ zoom: 13 }), "En esta parte del mapa no hay zonas estimadas de los ríos.");
  assert.equal(notaZonasPais({ zoom: 13, buscando: true, sinZonas: true }), "");
  assert.equal(notaZonasPais({ zoom: 13, otras: true }), "");
  // las del Mashcón a la vista en zoom 12: dibujadas, pero se ven al acercar
  assert.equal(notaZonasPais({ zoom: 12, otras: true }), "Las zonas estimadas de los ríos se ven al acercar el mapa.");
  assert.equal(
    notaZonasPais({ zoom: 14, fallo: true }),
    "No se pudieron leer las zonas de los ríos de esta parte del mapa: se vuelven a pedir al mover el mapa."
  );
  assert.equal(
    notaZonasPais({ zoom: 14, aLaVista: [{ nombre: "Río Ichu", tono: "sin_dato" }], fallo: true }),
    "Zonas estimadas con el relieve de 1 río a la vista (Río Ichu), en gris: no sabemos si está crecido; no se pudieron leer las zonas de otros ríos de esta parte del mapa: se vuelven a pedir al mover el mapa."
  );
  assert.equal(notaZonasPais({ zoom: 13, buscando: true, franjas: ["Río Tumbes"] }), "");
  assert.equal(notaZonasPais({ zoom: 10, franjas: ["Río Tumbes"] }), "Las zonas estimadas de los ríos se ven al acercar el mapa.");
});
