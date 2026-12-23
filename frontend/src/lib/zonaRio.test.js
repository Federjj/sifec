import test from "node:test";
import assert from "node:assert/strict";
import {
  agruparIncidentes, anioCorto, avisoEsDeEstacion, caudalDelRio, diaHora, distanciaAZona, estacionDeAviso, estacionDeAvisoTexto, estadoCauce, estadoZona, fraseCorta, metrosEntre, notaCuenca,
  notaZonas, pasoAntes, simular,
} from "./zonaRio.js";
import { etiquetaEstacion, minusculaInicial, nombreRioAna, textoRio } from "./lenguaje.js";
import { ENLACES_SENAMHI } from "../map/enlacesSenamhi.js";

const RIO = { id: "mashcon", nombre: "Río Mashcón", estacion_ana: "Mashcón", rio_ana: "Mashcon" };
// datos reales del 2026-10-02/03 (caudal_actual, aviso_vigente id 296, lluvia_senamhi_actual)
const CAUDAL = { estacion: "Mashcón", rio: "Mashcon", valor: 0.13, unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, tendencia: "Descendente" };
const AVISO_NARANJA_HOY = { id: 296, tipo: "lluvia24h", nivel: 3, titulo: "AVISO DE CORTO PLAZO ANTE LLUVIAS INTENSAS", inicio: "2026-10-02T18:00:00+00:00", fin: "2026-10-03T18:00:00+00:00", en_curso: true, url: null };
const AVISO_AMARILLO_HOY = { ...AVISO_NARANJA_HOY, id: 295, nivel: 2 };
const AVISO_NARANJA_MANANA = { ...AVISO_NARANJA_HOY, id: 277, tipo: "meteorologico", inicio: "2026-10-04T05:00:00+00:00", fin: "2026-10-05T04:59:59+00:00", en_curso: false };
const GORE_SECO = { clave: "RIO GRANDE GORE@-7.09094,-78.52073", nombre: "RIO GRANDE GORE", pp_1h: 0, umbral_1h: 5, pp_6h: 0, umbral_6h: 15 };
const AHORA = new Date("2026-10-03T06:00:00Z");
const senal = (x = {}) => ({ avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro: [], ...x });

test("aviso hidrológico: el último conocido con SENAMHI caído se menciona; uno sin nivel no sube la zona", () => {
  const rojo = { ca: 1, numero: 1169, nivel: 4, sentido: "crecida", fin: "2026-10-03T21:00:00Z", url: "https://www.senamhi.gob.pe/x", visto_en: "2026-10-03T01:00:00Z" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo] }), ahora: AHORA });
  assert.equal(e.nivel, "emergencia");
  assert.deepEqual(e.menciones.map((m) => m.clave), ["hidro_viejo"]);
  const fresco = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [{ ...rojo, visto_en: "2026-10-03T05:30:00Z" }] }), ahora: AHORA });
  assert.equal(fresco.menciones.length, 0);
  const sin = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [{ ...rojo, nivel: null }] }), ahora: AHORA });
  assert.equal(sin.nivel, "sin_senales");
  assert.deepEqual(sin.menciones.map((m) => m.clave), ["hidro_sin_nivel"]);
});

test("caudalDelRio empareja estación y río sin tildes", () => {
  assert.equal(caudalDelRio(RIO, [{ estacion: "Otra", rio: "Mashcon" }, CAUDAL]), CAUDAL);
  assert.equal(caudalDelRio(RIO, [{ estacion: "Mashcón", rio: "Chonta" }]), null);
});

test("hoy (caso real): río tranquilo + aviso naranja de lluvia sobre la cuenca = atentos", () => {
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY, AVISO_AMARILLO_HOY], lluvia_cuenca: [GORE_SECO] }), ahora: AHORA });
  assert.equal(e.nivel, "atentos");
  assert.deepEqual(e.senales.map((s) => s.clave), ["aviso_lluvia"]);
  assert.match(e.senales[0].titulo, /Aviso naranja de SENAMHI por lluvias sobre la cuenca/);
  assert.equal(e.menciones.length, 0); // el amarillo no se menciona si ya hay uno naranja
  assert.equal(e.senales[0].url, ENLACES_SENAMHI.aviso24h);
  assert.match(e.senales[0].texto, /^Vigente hasta el 3 oct( 2026)? 13:00\.$/); // reloj de 24 h, un solo punto al final
  // el aviso es un pronóstico: no se dice que llueve fuerte
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: tranquilo, pero hay aviso de SENAMHI por lluvia fuerte sobre su cuenca.");
});

test("notaCuenca: la línea 'Cuenca: ...' bajo la medición, con el aviso de hoy, el de mañana y el enlace", () => {
  // el caso real del titular: río tranquilo (ANA) y aviso naranja por lluvias sobre la cuenca
  const rojoManana = { ...AVISO_NARANJA_MANANA, nivel: 4 };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY, rojoManana] }), ahora: AHORA });
  const n = notaCuenca(e, AHORA);
  assert.match(n.texto, /^Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy \(hasta el 3 oct( 2026)? 13:00\); el caudal puede subir\. Desde mañana, aviso rojo\.$/);
  assert.equal(n.texto, `Cuenca: ${n.cuerpo}`);
  assert.equal(n.corto, "aviso naranja de SENAMHI por lluvias sobre su cuenca, el caudal puede subir");
  assert.equal(n.url, ENLACES_SENAMHI.aviso24h);
  assert.equal(n.sube, true);
  // mañana sigue el mismo color: no se anuncia como un cambio
  const sigue = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY, AVISO_NARANJA_MANANA] }), ahora: AHORA }), AHORA);
  assert.match(sigue.texto, /puede subir\. Mañana sigue con aviso naranja\.$/);
  // el río ya pasó su nivel de alerta: "seguir subiendo"; una estación de nivel habla de "el nivel"
  const ya = notaCuenca(estadoZona({ caudal: { ...CAUDAL, valor: 15.4 }, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY] }), ahora: AHORA }), AHORA);
  assert.match(ya.texto, /; el caudal puede seguir subiendo\.$/);
  const metros = notaCuenca(estadoZona({ caudal: { ...CAUDAL, unidad: "m", valor: 1.2, umbral_alerta: 3, umbral_emergencia: 4 }, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY] }), ahora: AHORA }), AHORA);
  assert.match(metros.texto, /; el nivel puede subir\.$/);
  // sin medición de ANA: "el río"
  assert.match(notaCuenca(estadoZona({ senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY] }), ahora: AHORA }), AHORA).texto, /; el río puede subir\.$/);
});

test("notaCuenca: lluvia medida (sin enlace), solo amarillo o solo mañana (no dicen que sube); nada o solo aviso hidrológico = null", () => {
  const gore = { ...GORE_SECO, pp_1h: 7.2, pp_6h: 7.2 };
  const l = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ lluvia_cuenca: [gore] }), ahora: AHORA }), AHORA);
  assert.equal(l.texto, "Cuenca: la estación RIO GRANDE GORE midió más lluvia que su referencia de SENAMHI; el caudal puede subir.");
  assert.equal(l.corto, "llovió fuerte en su cuenca, el caudal puede subir");
  assert.equal(l.url, null);
  // aviso de hoy y lluvia medida a la vez, en una sola oración
  const dos = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY], lluvia_cuenca: [gore, { ...gore, clave: "otra", nombre: "OTRA" }] }), ahora: AHORA }), AHORA);
  assert.match(dos.texto, /vigente hoy \(hasta el [^)]+\) y 2 estaciones de la cuenca midieron más lluvia que su referencia de SENAMHI; el caudal puede subir\.$/);
  assert.equal(dos.corto, "aviso naranja de SENAMHI por lluvias sobre su cuenca y lluvia fuerte medida en su cuenca, el caudal puede subir");
  // amarillo de hoy: se dice, sin "puede subir" y con el enlace oficial
  const am = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_AMARILLO_HOY] }), ahora: AHORA }), AHORA);
  assert.equal(am.texto, "Cuenca: aviso amarillo de SENAMHI por lluvias vigente hoy.");
  assert.equal(am.sube, false);
  assert.equal(am.url, ENLACES_SENAMHI.aviso24h);
  // solo el de mañana
  const man = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_MANANA] }), ahora: AHORA }), AHORA);
  assert.equal(man.texto, "Cuenca: desde mañana, aviso naranja.");
  assert.equal(man.corto, "aviso naranja de SENAMHI por lluvias sobre su cuenca desde mañana");
  assert.equal(man.url, ENLACES_SENAMHI.avisos);
  // uno que empieza en dos días: la fecha
  const dosDias = notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [{ ...AVISO_NARANJA_MANANA, inicio: "2026-10-05T05:00:00+00:00", fin: "2026-10-06T04:59:59+00:00" }] }), ahora: AHORA }), AHORA);
  assert.equal(dosDias.texto, "Cuenca: desde el 5 oct, aviso naranja.");
  // nada en la cuenca, o solo el aviso hidrológico (que ya titula el popup): null
  assert.equal(notaCuenca(estadoZona({ caudal: CAUDAL, ahora: AHORA }), AHORA), null);
  const h = { ca: 1, numero: 1700, sentido: "crecida", nivel: 3, fin: "2026-10-03T21:00:00Z", url: "https://www.senamhi.gob.pe/?p=x" };
  assert.equal(notaCuenca(estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [h] }), ahora: AHORA }), AHORA), null);
  assert.equal(notaCuenca(null), null);
});

test("etiquetaEstacion: la medición dice de qué estación es y qué mide, sin confundirse con la cuenca", () => {
  assert.equal(etiquetaEstacion(CAUDAL), "Estación Mashcón (ANA): río tranquilo");
  assert.equal(etiquetaEstacion({ ...CAUDAL, valor: 11.5 }), "Estación Mashcón (ANA): río cerca de su nivel de alerta");
  assert.equal(etiquetaEstacion({ ...CAUDAL, valor: 15.4 }), "Estación Mashcón (ANA): río en alerta");
  assert.equal(etiquetaEstacion({ ...CAUDAL, valor: 19 }), "Estación Mashcón (ANA): río en emergencia");
  assert.equal(etiquetaEstacion({ ...CAUDAL, valor: 1, umbral_alerta: 3, umbral_emergencia: 2 }), "Estación Mashcón (ANA): río muy bajo");
  assert.equal(etiquetaEstacion({ ...CAUDAL, valor: null }), "Estación Mashcón (ANA): sin medición reciente");
  assert.equal(etiquetaEstacion({ ...CAUDAL, umbral_alerta: null }), "Estación Mashcón (ANA): sin nivel de alerta publicado");
  assert.equal(etiquetaEstacion({ estacion: "Puno", rio: "Titicaca", valor: 3810.2, unidad: "m s. n. m.", umbral_alerta: 3811 }), "Estación Puno (ANA): lago tranquilo");
  assert.equal(minusculaInicial("Tranquilo. Lleva 0,13 m³/s."), "tranquilo. Lleva 0,13 m³/s.");
  assert.equal(minusculaInicial("ANA no publica un nivel de alerta."), "ANA no publica un nivel de alerta.");
});

test("solo aviso amarillo de lluvia o aviso naranja de mañana: no sube, se menciona", () => {
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_AMARILLO_HOY, AVISO_NARANJA_MANANA] }), ahora: AHORA });
  assert.equal(e.nivel, "sin_senales");
  assert.deepEqual(e.menciones.map((m) => m.clave).sort(), ["aviso_amarillo", "aviso_manana"]);
  assert.equal(notaZonas([{ rio: RIO, estado: e }]), "Ningún río vigilado tiene señales ahora. Toca una zona para ver qué pasó antes.");
});

test("notaZonas: con más de un río con señales dice cuántos más, con el plural bien escrito", () => {
  const rojo = { ca: 1, numero: 1700, sentido: "crecida", nivel: 4, valor: 30.17, unidad: "m3/s", fin: "2026-10-03T21:00:00Z", url: "https://www.senamhi.gob.pe/?p=x" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo] }), ahora: AHORA });
  const otro = (id) => ({ rio: { ...RIO, id, nombre: `Río ${id}` }, estado: e });
  assert.equal(notaZonas([{ rio: RIO, estado: e }, otro("A")]), "Río Mashcón: aviso hidrológico rojo de SENAMHI. Y 1 río más con señales.");
  assert.equal(notaZonas([{ rio: RIO, estado: e }, otro("A"), otro("B")]), "Río Mashcón: aviso hidrológico rojo de SENAMHI. Y 2 ríos más con señales.");
});

test("lluvia medida sobre la referencia en la cuenca = atentos (no es aviso oficial)", () => {
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ lluvia_cuenca: [{ ...GORE_SECO, pp_1h: 7.2, pp_6h: 7.2 }] }), ahora: AHORA });
  assert.equal(e.nivel, "atentos");
  assert.match(e.senales[0].texto, /RIO GRANDE GORE: 7,2 mm en la última hora \(referencia de SENAMHI: 5 mm\)|RIO GRANDE GORE: 7.2 mm/);
  assert.match(e.senales[0].texto, /No es un aviso oficial/);
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: tranquilo, pero llovió fuerte en su cuenca.");
});

test("ANA: 80 % del caudal de alerta = atentos; 14 = alerta; 18 = emergencia (la lluvia no sube más)", () => {
  const conLluvia = senal({ avisos_lluvia: [AVISO_NARANJA_HOY] });
  assert.equal(estadoZona({ caudal: { ...CAUDAL, valor: 11.5 }, senal: conLluvia, ahora: AHORA }).nivel, "atentos");
  const a = estadoZona({ caudal: { ...CAUDAL, valor: 15.4 }, senal: conLluvia, ahora: AHORA });
  assert.equal(a.nivel, "alerta");
  assert.equal(a.senales[0].clave, "ana");
  assert.equal(fraseCorta(RIO, a).texto, "Río Mashcón: pasó su nivel de alerta (ANA).");
  const e = estadoZona({ caudal: { ...CAUDAL, valor: 19 }, ahora: AHORA });
  assert.equal(e.nivel, "emergencia");
  assert.match(fraseCorta(RIO, e).accion, /Defensa Civil/);
});

test("umbrales de vaciante (río muy bajo) no encienden la zona", () => {
  const bajo = { ...CAUDAL, valor: 1, umbral_alerta: 3, umbral_emergencia: 2 };
  assert.equal(estadoZona({ caudal: bajo, ahora: AHORA }).nivel, "sin_senales");
});

test("aviso hidrológico de SENAMHI: amarillo atentos, naranja alerta, rojo emergencia; descenso y vencido no cuentan", () => {
  const h = { ca: 1, numero: 1700, sentido: "crecida", nivel: 4, valor: 30.17, unidad: "m3/s", fin: "2026-10-03T21:00:00Z", url: "https://www.senamhi.gob.pe/?p=x" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [h] }), ahora: AHORA });
  assert.equal(e.nivel, "emergencia");
  assert.match(e.senales[0].texto, /30,17 m³\/s|30.17 m³\/s/);
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: aviso hidrológico rojo de SENAMHI.");
  assert.equal(estadoZona({ senal: senal({ avisos_hidro: [{ ...h, nivel: 2 }] }), ahora: AHORA }).nivel, "atentos");
  assert.equal(estadoZona({ senal: senal({ avisos_hidro: [{ ...h, sentido: "descenso" }] }), ahora: AHORA }).nivel, "sin_senales");
  assert.equal(estadoZona({ senal: senal({ avisos_hidro: [{ ...h, fin: "2026-10-03T01:00:00Z" }] }), ahora: AHORA }).nivel, "sin_senales");
  // una cota llega como "m.s.n.m" y se escribe "m s. n. m.": sin un segundo punto al final; sin unidad no dice "null"
  const cota = estadoZona({ senal: senal({ avisos_hidro: [{ ...h, valor: 3812.456, unidad: "m.s.n.m" }] }), ahora: AHORA });
  assert.match(cota.senales[0].texto, /La estación registró 3812,46 m s\. n\. m\.$/);
  const sinUnidad = estadoZona({ senal: senal({ avisos_hidro: [{ ...h, unidad: null }] }), ahora: AHORA });
  assert.match(sinUnidad.senales[0].texto, /La estación registró 30,17\.$/);
});

test("sin caudal ni señales: sin_senales y se dice que ANA no tiene medición", () => {
  const e = estadoZona({ ahora: AHORA });
  assert.equal(e.nivel, "sin_senales");
  assert.equal(e.menciones[0].clave, "sin_ana");
});

test("incidentes: año corto, agrupados por punto y del más nuevo al más viejo", () => {
  assert.equal(anioCorto({ fecha: "2014-03-26" }), "’14");
  assert.equal(anioCorto({ fecha: null, fecha_texto: "2012–2013" }), "’12");
  const g = agruparIncidentes([
    { id: "a", fecha: "2025-03-16", lat: -7.18001, lon: -78.47235 },
    { id: "b", fecha: "2025-03-20", lat: -7.18001, lon: -78.47235 },
    { id: "c", fecha: "1974-02-22", lat: null, lon: null },
    { id: "d", fecha: null, fecha_texto: "2012–2013", lat: -7.11526, lon: -78.52733 },
  ]);
  assert.equal(g.length, 2);
  assert.deepEqual(g[0].incidentes.map((i) => i.id), ["b", "a"]);
  const p = pasoAntes([{ id: "x", tipo: "desborde", fecha: "2016-03-20" }, { id: "y", tipo: "crecida", fecha: "2021-12-06" }, { id: "z", tipo: "puente", fecha: "2025-03-20" }], 1);
  assert.deepEqual(p.danos.map((i) => i.id), ["z"]);
  assert.equal(p.mas, 1);
  assert.deepEqual(p.crecidas.map((i) => i.id), ["y"]);
});

const RIO_SIM = { ...RIO, lugares_aviso: [{ nombre: "Bambamarca Chico" }, { nombre: "Tartar Grande" }] };

test("simular: el caudal de ANA cambia solo para ese río; sin parámetro no se activa", () => {
  const datos = { rio: RIO_SIM, caudal: CAUDAL, senal: senal() };
  const a = simular(datos, "mashcon:15.4", AHORA);
  assert.equal(a.activa, true);
  assert.equal(a.caudal.valor, 15.4);
  assert.equal(CAUDAL.valor, 0.13); // no toca la fila original
  assert.equal(estadoZona({ caudal: a.caudal, senal: a.senal, ahora: AHORA }).nivel, "alerta");
  assert.equal(simular(datos, "chonta:19", AHORA).activa, false);
  assert.equal(simular(datos, null, AHORA).activa, false);
  assert.equal(simular(datos, "mashcon:nada", AHORA).activa, false);
  // sin fila de ANA no hay umbrales: no se inventa
  assert.equal(simular({ ...datos, caudal: null }, "mashcon:19", AHORA).activa, false);
});

test("simular: aviso hidrológico vigente falso (valor 15, url #) y lluvia fuerte en RIO GRANDE GORE", () => {
  const h = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: null }, "mashcon:hidro3", AHORA);
  const e = estadoZona({ caudal: h.caudal, senal: h.senal, ahora: AHORA });
  assert.equal(e.nivel, "alerta");
  assert.equal(e.avisoHidro.valor, 15);
  assert.equal(e.avisoHidro.url, "#");
  assert.match(e.avisoHidro.areas, /^Las potenciales áreas de afectación serían los centros poblados de BAMBAMARCA CHICO y TARTAR GRANDE/);
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: aviso hidrológico naranja de SENAMHI.");
  const l = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: senal({ lluvia_cuenca: [GORE_SECO] }) }, "mashcon:lluvia", AHORA);
  assert.equal(l.senal.lluvia_cuenca.length, 1); // reemplaza la lectura real de la estación
  const el = estadoZona({ caudal: l.caudal, senal: l.senal, ahora: AHORA });
  assert.equal(el.nivel, "atentos");
  assert.match(el.senales[0].texto, /RIO GRANDE GORE: 7.2 mm en la última hora/);
  // calma: sin señales en la cuenca (con el río tranquilo, la zona queda sin señales)
  const c = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: senal({ avisos_lluvia: [AVISO_NARANJA_HOY] }) }, "mashcon:calma", AHORA);
  assert.equal(c.activa, true);
  assert.equal(estadoZona({ caudal: c.caudal, senal: c.senal, ahora: AHORA }).nivel, "sin_senales");
  // varias a la vez
  const dos = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: null }, "mashcon:19,mashcon:hidro2", AHORA);
  assert.equal(estadoZona({ caudal: dos.caudal, senal: dos.senal, ahora: AHORA }).nivel, "emergencia");
});

test("simular: aviso de lluvia falso en curso (aviso3) y desde mañana (manana4): la zona queda en atentos y la cuenca lo dice", () => {
  const a = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: null }, "mashcon:aviso3,mashcon:manana4", AHORA);
  assert.equal(a.activa, true);
  assert.equal(a.senal.avisos_lluvia.length, 2);
  const e = estadoZona({ caudal: a.caudal, senal: a.senal, ahora: AHORA });
  assert.equal(e.nivel, "atentos");
  assert.deepEqual(e.senales.map((s) => s.clave), ["aviso_lluvia"]);
  assert.deepEqual(e.menciones.map((m) => m.clave), ["aviso_manana"]);
  const n = notaCuenca(e, AHORA);
  assert.match(n.texto, /^Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy \(hasta el 4 oct( 2026)? 01:00\); el caudal puede subir\. Desde mañana, aviso rojo\.$/);
  assert.equal(n.url, ENLACES_SENAMHI.avisos);
  // el aviso amarillo falso no sube la zona, solo se menciona
  const am = simular({ rio: RIO_SIM, caudal: CAUDAL, senal: null }, "mashcon:aviso2", AHORA);
  const ea = estadoZona({ caudal: am.caudal, senal: am.senal, ahora: AHORA });
  assert.equal(ea.nivel, "sin_senales");
  assert.equal(notaCuenca(ea, AHORA).texto, "Cuenca: aviso amarillo de SENAMHI por lluvias vigente hoy.");
});

test("incidentes cercanos: con un radio en metros se juntan en el punto del más nuevo", () => {
  // Huacariz (2 de 2025) y la bocatoma de ANA (2022) a ~63 m; El Molino y el muro de 2022 a ~51 m
  const inc = [
    { id: "huac1", fecha: "2025-03-16", lat: -7.18001, lon: -78.47235 },
    { id: "huac2", fecha: "2025-03-20", lat: -7.18001, lon: -78.47235 },
    { id: "8759", fecha: "2022-03-08", lat: -7.17961, lon: -78.47275 },
    { id: "muro", fecha: "2022-03-07", lat: -7.11483, lon: -78.5275 },
    { id: "molino", fecha: null, fecha_texto: "2012–2013", lat: -7.11526, lon: -78.52733 },
  ];
  assert.ok(Math.abs(metrosEntre(-7.18001, -78.47235, -7.17961, -78.47275) - 63) < 3);
  assert.equal(agruparIncidentes(inc).length, 4); // por defecto (~10 m) solo el mismo punto
  const g = agruparIncidentes(inc, 150);
  assert.equal(g.length, 2);
  assert.deepEqual(g[0].incidentes.map((i) => i.id), ["huac2", "huac1", "8759"]);
  assert.deepEqual([g[0].lat, g[0].lon], [-7.18001, -78.47235]);
  assert.deepEqual(g[1].incidentes.map((i) => i.id), ["muro", "molino"]);
});

test("pasó antes: con la zona tocada, primero los más cercanos y con su distancia", () => {
  // cuadrado de ~1,1 km alrededor de (-7.145, -78.515)
  const zona = { type: "Polygon", coordinates: [[[-78.52, -7.15], [-78.51, -7.15], [-78.51, -7.14], [-78.52, -7.14], [-78.52, -7.15]]] };
  assert.equal(distanciaAZona(-7.145, -78.515, zona), 0);
  assert.ok(Math.abs(distanciaAZona(-7.145, -78.5, zona) - 1105) < 15); // ~1,1 km al este
  assert.equal(distanciaAZona(-7.145, -78.5, null), null);
  const inc = [
    { id: "lejos", tipo: "puente", fecha: "2025-03-20", lat: -7.18001, lon: -78.47235 },
    { id: "dentro", tipo: "erosion", fecha: "2019-03-06", lat: -7.14402, lon: -78.51848 },
    { id: "cerca", tipo: "puente", fecha: "2012-11-28", lat: -7.14216, lon: -78.50904 },
    { id: "distrito", tipo: "desborde", fecha: "1974-02-22", lat: null, lon: null },
    { id: "rojo", tipo: "crecida", fecha: "2021-12-06" },
  ];
  const p = pasoAntes(inc, 3, { type: "MultiPolygon", coordinates: [zona.coordinates] });
  assert.deepEqual(p.danos.map((i) => i.id), ["dentro", "cerca", "lejos"]);
  assert.equal(p.danos[0].distM, 0);
  assert.ok(p.danos[1].distM > 0 && p.danos[1].distM < 1000);
  assert.ok(p.danos[2].distM > 4000);
  assert.equal(p.mas, 1);
  assert.deepEqual(p.crecidas.map((i) => i.id), ["rojo"]);
  // sin zona: del más nuevo al más viejo
  assert.deepEqual(pasoAntes(inc, 3).danos.map((i) => i.id), ["lejos", "dentro", "cerca"]);
});

test("estadoCauce: el aviso hidrológico de SENAMHI pinta el río si es más alto que lo que mide ANA", () => {
  const t = textoRio(CAUDAL); // tranquilo, 0.13 m³/s
  const crecida = (nivel) => ({ nivel, sentido: "crecida" });
  assert.deepEqual(estadoCauce(t, null), { estado: "normal", porAviso: false, color: null });
  assert.deepEqual(estadoCauce(t, crecida(4)), { estado: "emergencia", porAviso: true, color: "rojo" });
  assert.deepEqual(estadoCauce(t, crecida(2)), { estado: "atento", porAviso: true, color: "amarillo" });
  // ANA ya en emergencia: manda ANA
  assert.equal(estadoCauce(textoRio({ ...CAUDAL, valor: 19 }), crecida(3)).porAviso, false);
  // sin medición: el aviso igual se ve
  assert.equal(estadoCauce(null, crecida(3)).estado, "alerta");
  assert.equal(estadoCauce(null, null).estado, "sd");
  // uno que no dice si es crecida o descenso pinta como mucho "atento", con su color real
  assert.deepEqual(estadoCauce(t, { nivel: 4, sentido: "indeterminado" }), { estado: "atento", porAviso: true, color: "rojo", indeterminado: true });
  assert.deepEqual(estadoCauce(t, { nivel: 3 }), { estado: "atento", porAviso: true, color: "naranja", indeterminado: true });
  // uno de descenso (vaciante) no pinta
  assert.equal(estadoCauce(t, { nivel: 4, sentido: "descenso" }).porAviso, false);
});

test("aviso hidrológico indeterminado: queda en atentos y lo dice con su color; uno de descenso no cuenta", () => {
  // Tumbes - El Tigre N.º 1686 (17-11-2026): "SITUACIÓN ACTUAL DEL NIVEL..." sin detalle, rojo
  const rojo = { ca: 1, numero: 1686, nivel: 4, sentido: "indeterminado", fin: "2026-10-03T21:00:00Z", url: "https://www.senamhi.gob.pe/?p=y" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo] }), ahora: AHORA });
  assert.equal(e.nivel, "atentos"); // antes: sin_senales (el aviso rojo desaparecía)
  assert.equal(e.senales[0].clave, "hidro");
  assert.equal(e.senales[0].titulo, "Aviso hidrológico rojo de SENAMHI para el río");
  assert.match(e.senales[0].texto, /^SENAMHI emitió un aviso hidrológico rojo para el río; no indica si es crecida o descenso\. Aviso N\.º 1686/);
  assert.equal(e.senales[0].indeterminado, true);
  assert.equal(e.avisoHidro.numero, 1686);
  assert.equal(fraseCorta({ nombre: "Río Tumbes" }, e).texto, "Río Tumbes: aviso hidrológico rojo de SENAMHI (no indica si es crecida o descenso).");
  // con uno de crecida naranja manda el de crecida; el rojo indeterminado se menciona
  const naranja = { ...rojo, numero: 1690, nivel: 3, sentido: "crecida" };
  const ambos = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo, naranja] }), ahora: AHORA });
  assert.equal(ambos.nivel, "alerta");
  assert.equal(ambos.avisoHidro.numero, 1690);
  assert.ok(ambos.menciones.some((m) => m.clave === "hidro_indeterminado" && /aviso hidrológico rojo para el río \(N\.º 1686\)/.test(m.texto)));
  // sin sentido (fila vieja): igual que indeterminado
  assert.equal(estadoZona({ senal: senal({ avisos_hidro: [{ ...rojo, sentido: null }] }), ahora: AHORA }).nivel, "atentos");
  // de descenso: nada
  assert.equal(estadoZona({ senal: senal({ avisos_hidro: [{ ...rojo, sentido: "descenso" }] }), ahora: AHORA }).nivel, "sin_senales");
});

test("avisoEsDeEstacion: el aviso hidrológico es de la estación que nombra su título, no de todo el río", () => {
  // aviso real del 19-10-2026 (aviso_hidrologico_vigente): San Regis, en Loreto
  const sanRegis = { ce: "220105", numero: 1647, nivel: 3, sentido: "crecida", titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO MARAÑÓN - ESTACIÓN SAN REGIS" };
  assert.equal(estacionDeAviso(sanRegis), "san regis");
  assert.equal(avisoEsDeEstacion(sanRegis, "San Regis"), true);
  // las otras estaciones de ANA del Marañón (Balsas y Corral Quemado están en Cajamarca) no lo heredan
  for (const e of ["Balsas", "Corral Quemado", "Borja", "Nauta"]) assert.equal(avisoEsDeEstacion(sanRegis, e), false, e);
  // tildes, mayúsculas y espacios de más no cuentan ("Tingo Maria" en ANA, "TINGO MARÍA" en SENAMHI)
  assert.equal(avisoEsDeEstacion({ titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO HUALLAGA - ESTACIÓN TINGO MARÍA " }, "Tingo Maria"), true);
  assert.equal(avisoEsDeEstacion({ titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO NANAY - ESTACIÓN SANTA MARÍA DE NANAY" }, "Santa María de Nanay"), true);
  // nombres distintos en SENAMHI y ANA (Lagarto IRD / Lagarto LRD): no se adivina, es de ninguna
  assert.equal(avisoEsDeEstacion({ titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO UCAYALI - ESTACIÓN LAGARTO IRD" }, "Lagarto LRD"), false);
  // sin estación en el título, de ninguna
  assert.equal(estacionDeAviso({ titulo: "AVISO HIDROLÓGICO" }), null);
  assert.equal(avisoEsDeEstacion({ titulo: "AVISO HIDROLÓGICO" }, "San Regis"), false);
  assert.equal(avisoEsDeEstacion(null, "San Regis"), false);
});

test("notaCuenca con conHidro (medidor de la tarjeta): el aviso hidrológico del río va primero; sin la opción, no (popups)", () => {
  const h = { ca: 1, numero: 1700, sentido: "crecida", nivel: 2, fin: "2026-10-03T21:00:00Z", url: "https://observatorio.senamhi.gob.pe/x" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [h], avisos_lluvia: [AVISO_NARANJA_HOY] }), ahora: AHORA });
  const n = notaCuenca(e, AHORA, { conHidro: true });
  assert.match(n.texto, /^Cuenca: aviso hidrológico amarillo de SENAMHI para el río y aviso naranja de SENAMHI por lluvias vigente hoy \(hasta el [^)]+\); el caudal puede subir\.$/);
  assert.equal(n.url, h.url);
  assert.equal(n.sube, true);
  // uno que no dice si es crecida o descenso: se dice, sin "puede subir"
  const ind = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [{ ...h, sentido: null, nivel: 3 }] }), ahora: AHORA });
  assert.equal(notaCuenca(ind, AHORA, { conHidro: true }).texto, "Cuenca: aviso hidrológico naranja de SENAMHI para el río (no indica si es crecida o descenso).");
  assert.equal(notaCuenca(ind, AHORA), null);
});

test("diaHora: fecha corta y reloj de 24 h en hora de Perú; el año solo si no es el de hoy", () => {
  assert.equal(diaHora("2026-10-03T18:00:00Z", "2026-12-18"), "3 oct 13:00");
  assert.equal(diaHora("2025-12-30T05:30:00Z", "2026-01-02"), "30 dic 2025 00:30");
});

test("textos de ANA sin doble punto con la unidad m s. n. m.; el nombre del río sin el punto final de ANA", () => {
  const cota = { estacion: "Lagunas", rio: "Huallaga", valor: 112.4, unidad: "m.s.n.m", umbral_alerta: 111.95, umbral_emergencia: 113 };
  const t = textoRio(cota);
  assert.match(t.frase, /Lleva 112,4 m s\. n\. m\.( Está|$)/);
  assert.doesNotMatch(t.frase, /\.\./);
  assert.doesNotMatch(textoRio({ ...cota, umbral_alerta: null }).frase, /\.\./);
  const z = estadoZona({ caudal: cota, ahora: AHORA });
  assert.equal(z.senales[0].texto, "Lleva 112,4 m s. n. m.; su nivel de alerta es 111,95 m s. n. m.");
  assert.equal(nombreRioAna("Río Bigote."), "Bigote");
  assert.equal(nombreRioAna("Santiago"), "Santiago");
});

test("estacionDeAviso compara sin tildes; estacionDeAvisoTexto conserva las tildes y la eñe para mostrarla", () => {
  const h = { titulo: "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO PIURA - ESTACIÓN PUENTE ÑACARA" };
  assert.equal(estacionDeAviso(h), "puente nacara");
  assert.equal(estacionDeAvisoTexto(h), "PUENTE ÑACARA");
  assert.equal(estacionDeAvisoTexto({ titulo: "AVISO SIN ESTACION" }), null);
});

// ---------------------------------------------------------------------------
// una lectura vieja de ANA no es "sin señales" y un aviso hidrológico que todavía no
// rige no enciende nada (se dice desde cuándo)
// ---------------------------------------------------------------------------
import { desdeDiaHora, estadoCauce as cauceDe, tituloZona } from "./zonaRio.js";

test("lectura vieja de ANA: nunca 'sin señales'; t en null, se dice de cuándo es la última y lo que avisaba sigue", () => {
  // AHORA es el 3 oct 01:00 de Lima; la lectura es del 1 oct 07:00 (42 h antes: más que la ventana de 30 h)
  const vieja = { ...CAUDAL, fecha: "2026-10-01", hora: "07:00" };
  const e = estadoZona({ caudal: vieja, ahora: AHORA });
  assert.equal(e.nivel, "sin_senales");
  assert.equal(e.t, null);
  assert.equal(e.vieja, true);
  assert.equal(e.sinMedicion, true);
  assert.equal(e.menciones[0].clave, "sin_ana");
  assert.match(e.menciones[0].texto, /^ANA no tiene una medición reciente de la estación de este río: la última es del 1 oct( 2026)?\.$/);
  assert.equal(Date.parse(e.menciones[0].desde), Date.parse("2026-10-01T07:00:00-05:00"));
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: sin medición reciente de ANA.");
  assert.equal(tituloZona(e), "Sin medición reciente de ANA");
  assert.equal(notaZonas([{ rio: RIO, estado: e }]), "Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales. Toca una zona para ver qué pasó antes.");
  // la misma lectura reciente sí es "sin señales"
  const fresca = estadoZona({ caudal: { ...CAUDAL, fecha: "2026-10-02", hora: "22:00" }, ahora: AHORA });
  assert.equal(fresca.sinMedicion, false);
  assert.equal(fresca.t.estado, "normal");
  assert.equal(tituloZona(fresca), "Sin señales ahora");
  // con ANA sin enviar datos la ventana es de 6 h: la de las 18:00 (7 h antes) ya no vale
  const de18 = { ...CAUDAL, fecha: "2026-10-02", hora: "18:00" };
  assert.equal(estadoZona({ caudal: de18, ahora: AHORA }).sinMedicion, false);
  const atrasada = estadoZona({ caudal: de18, ahora: AHORA, ventanaH: 6 });
  assert.equal(atrasada.sinMedicion, true);
  assert.match(atrasada.menciones[0].texto, /la última es de ayer a las 18:00\.$/);
  // una alerta vieja no se esconde: sigue, con la hora de esa medición
  const alerta = estadoZona({ caudal: { ...vieja, valor: 15.4 }, ahora: AHORA });
  assert.equal(alerta.nivel, "alerta");
  assert.equal(alerta.senales[0].vieja, true);
  assert.match(alerta.senales[0].texto, /^Su última medición de ANA \(1 oct( 2026)? 07:00\) marcaba 15,4 m³\/s; su nivel de alerta es 14 m³\/s\.$/);
  assert.match(fraseCorta(RIO, alerta).texto, /^Río Mashcón: pasó su nivel de alerta en su última medición de ANA \(1 oct( 2026)? 07:00\)\.$/);
  // sin caudal también es "sin medición" (no calma)
  assert.equal(estadoZona({ ahora: AHORA }).sinMedicion, true);
});

test("aviso hidrológico que todavía no rige: no enciende la zona ni el río; se dice desde cuándo", () => {
  // empieza el domingo 4 a las 07:00 de Lima; AHORA es el sábado 3 a la 01:00
  const rojo = { ca: 9, numero: 1940, nivel: 4, sentido: "crecida", inicio: "2026-10-04T12:00:00Z", fin: "2026-10-05T12:00:00Z", url: "https://www.senamhi.gob.pe/y" };
  const e = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo] }), ahora: AHORA });
  assert.equal(e.nivel, "sin_senales");
  assert.equal(e.avisoHidro, null);
  assert.equal(e.proximoHidro, rojo);
  assert.equal(cauceDe(e.t, e.avisoHidro).estado, "normal"); // el trazo tampoco se pinta
  const m = e.menciones.find((x) => x.clave === "hidro_proximo");
  assert.equal(m.texto, "SENAMHI emitió un aviso hidrológico rojo para el río que rige desde el dom 4 07:00 (N.º 1940).");
  assert.equal(m.cuando, "desde el dom 4 07:00");
  assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: sin señales de crecida ahora; aviso hidrológico rojo de SENAMHI desde el dom 4 07:00.");
  // la línea de la cuenca (medidor, popups y tooltips) lo dice, sin decir que el río puede subir
  const n = notaCuenca(e, AHORA);
  assert.equal(n.texto, "Cuenca: desde el dom 4 07:00, aviso hidrológico rojo de SENAMHI para el río.");
  assert.equal(n.sube, false);
  assert.equal(n.url, rojo.url);
  // empezado, enciende como siempre
  const ya = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [rojo] }), ahora: new Date("2026-10-04T13:00:00Z") });
  assert.equal(ya.nivel, "emergencia");
  assert.equal(ya.menciones.some((x) => x.clave === "hidro_proximo"), false);
  // con uno naranja vigente, el rojo que viene se menciona; con uno rojo vigente, no se repite
  const naranja = { ...rojo, ca: 8, numero: 1939, nivel: 3, inicio: "2026-10-02T12:00:00Z" };
  const conNaranja = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [naranja, rojo] }), ahora: AHORA });
  assert.equal(conNaranja.nivel, "alerta");
  assert.equal(conNaranja.avisoHidro.numero, 1939);
  assert.equal(conNaranja.proximoHidro.numero, 1940);
  const conRojo = estadoZona({ caudal: CAUDAL, senal: senal({ avisos_hidro: [{ ...naranja, nivel: 4 }, rojo] }), ahora: AHORA });
  assert.equal(conRojo.proximoHidro, null);
  // hoy más tarde: "desde las 07:00"
  assert.equal(desdeDiaHora("2026-10-03T12:00:00Z", AHORA), "desde las 07:00");
  assert.equal(desdeDiaHora("2026-10-03T06:30:00Z", AHORA), "desde la 01:30");
});

test("corte largo de ANA: la mención sin_ana nombra la estación con la fecha de su propia última lectura", () => {
  // AHORA es el 3 oct 01:00 de Lima; la lectura es del 1 oct 07:00 (42 h antes)
  const vieja = { ...CAUDAL, fecha: "2026-10-01", hora: "07:00" };
  const e = estadoZona({ caudal: vieja, ahora: AHORA, corteLargo: true });
  // sin "hace": la fecha ya lo dice; la del país la dice la nota del corte ("...desde el 19 dic.")
  assert.equal(e.menciones[0].texto, "Estación Mashcón (ANA): sin datos desde el 1 oct 07:00.");
  assert.equal(e.menciones[0].deEstacion, true);
  assert.equal(Date.parse(e.menciones[0].desde), Date.parse("2026-10-01T07:00:00-05:00"));
  assert.doesNotMatch(e.menciones[0].texto, /hace|ANA no respondió/);
  // el texto, nada más: el nivel, la t y lo demás son los de siempre
  const corto = estadoZona({ caudal: vieja, ahora: AHORA });
  assert.deepEqual({ ...e, menciones: [] }, { ...corto, menciones: [] });
  // con ANA atrasada (ventana de 6 h)
  const de18 = { ...CAUDAL, fecha: "2026-10-02", hora: "18:00" };
  assert.equal(
    estadoZona({ caudal: de18, ahora: AHORA, ventanaH: 6, corteLargo: true }).menciones[0].texto,
    "Estación Mashcón (ANA): sin datos desde ayer a las 18:00."
  );
  // sin fila de hoy (caudal_actual vacía): la estación del río y, si se sabe, su última lectura
  const sinFila = estadoZona({ caudal: null, ahora: AHORA, corteLargo: true, estacion: "Mashcón", ultima: "2026-10-01T12:00:00.000Z" });
  assert.equal(sinFila.menciones[0].texto, "Estación Mashcón (ANA): sin datos desde el 1 oct 07:00.");
  assert.equal(sinFila.menciones[0].desde, "2026-10-01T12:00:00.000Z");
  assert.equal(estadoZona({ caudal: null, ahora: AHORA, corteLargo: true, estacion: "Mashcón" }).menciones[0].texto, "Estación Mashcón (ANA): sin medición reciente.");
  assert.deepEqual(
    { ...sinFila, menciones: [] },
    { ...estadoZona({ caudal: null, ahora: AHORA }), menciones: [] }
  );
  // sin estación, o sin corte largo (un corte corto o el relevo detenido), los textos de siempre
  assert.equal(estadoZona({ caudal: null, ahora: AHORA, corteLargo: true }).menciones[0].texto, "ANA no tiene una medición reciente de la estación de este río.");
  assert.equal(
    estadoZona({ caudal: null, ahora: AHORA, estacion: "Mashcón", ultima: "2026-10-01T12:00:00.000Z" }).menciones[0].texto,
    "ANA no tiene una medición reciente de la estación de este río."
  );
  assert.match(
    estadoZona({ caudal: { ...vieja, estacion: null }, ahora: AHORA, corteLargo: true }).menciones[0].texto,
    /^ANA no tiene una medición reciente de la estación de este río: la última es del 1 oct( 2026)?\.$/
  );
  // una lectura al día no tiene mención, con o sin corte
  assert.equal(estadoZona({ caudal: { ...CAUDAL, fecha: "2026-10-02", hora: "22:00" }, ahora: AHORA, corteLargo: true }).menciones.length, 0);
});

import { ultimasSinFila } from "./zonaRio.js";

test("ultimasSinFila: la última lectura de la estación de cada río vigilado sin fila de hoy", async () => {
  const rios = [
    { id: "mashcon", estacion_ana: "Mashcón", rio_ana: "Mashcón" },
    { id: "rimac", estacion_ana: "Puente Ñaña", rio_ana: "Rímac" },
    { id: "sin_estacion", estacion_ana: null, rio_ana: null },
    { id: "falla", estacion_ana: "Otra", rio_ana: "Otro" },
  ];
  const caudales = [{ estacion: "Puente Ñaña", rio: "Rímac", fecha: "2026-12-21", hora: "20:00", valor: 30 }];
  const pedidas = [];
  const pedir = async (estacion, rio) => {
    pedidas.push(`${estacion}|${rio}`);
    if (estacion === "Otra") throw new Error("sin red");
    return { estacion, rio, fecha: "2026-12-18", hora: "18:00", valor: 0.2 };
  };
  assert.deepEqual(await ultimasSinFila(rios, caudales, pedir), { mashcon: "2026-12-18T23:00:00.000Z" });
  // solo las estaciones sin fila, con el río de ANA (la misma clave de caché que el medidor)
  assert.deepEqual(pedidas.sort(), ["Mashcón|Mashcón", "Otra|Otro"]);
  assert.deepEqual(await ultimasSinFila(null, caudales, pedir), {});
  assert.deepEqual(await ultimasSinFila(rios, caudales, async () => null), {});
});

// ---------------------------------------------------------------------------------------
// La lectura del río que mandaron teléfonos con la app SIFEC (caudal_actual.origen 'comunidad')
// ---------------------------------------------------------------------------------------
import { FUENTE_TELEFONOS } from "./lenguaje.js";

test("estadoZona y fraseCorta: la lectura que mandaron teléfonos con la app SIFEC lo dice", () => {
  const tel = { ...CAUDAL, origen: "comunidad" };
  const casos = [
    [19, "emergencia", `El río pasó su nivel de emergencia (${FUENTE_TELEFONOS})`, `Río Mashcón: pasó su nivel de emergencia (${FUENTE_TELEFONOS}).`],
    [15.4, "alerta", `El río pasó su nivel de alerta (${FUENTE_TELEFONOS})`, `Río Mashcón: pasó su nivel de alerta (${FUENTE_TELEFONOS}).`],
    [11.5, "atentos", `El río está cerca de su nivel de alerta (${FUENTE_TELEFONOS})`, `Río Mashcón: cerca de su nivel de alerta (${FUENTE_TELEFONOS}).`],
  ];
  for (const [valor, nivel, titulo, corta] of casos) {
    const e = estadoZona({ caudal: { ...tel, valor }, ahora: AHORA });
    assert.equal(e.nivel, nivel);
    assert.deepEqual([e.senales[0].titulo, e.senales[0].telefonos], [titulo, true]);
    assert.equal(fraseCorta(RIO, e).texto, corta);
  }
  // ANA directo (sin origen o null): como siempre, sin la marca
  for (const c of [CAUDAL, { ...CAUDAL, origen: null }]) {
    const e = estadoZona({ caudal: { ...c, valor: 15.4 }, ahora: AHORA });
    assert.deepEqual([e.senales[0].titulo, "telefonos" in e.senales[0]], ["El río pasó su nivel de alerta (ANA)", false]);
    assert.equal(fraseCorta(RIO, e).texto, "Río Mashcón: pasó su nivel de alerta (ANA).");
    assert.equal(estadoZona({ caudal: { ...c, valor: 11.5 }, ahora: AHORA }).senales[0].titulo, "El río está cerca de su nivel de alerta");
  }
  // una medición vieja de los teléfonos: de cuándo es y de dónde llegó
  const vieja = estadoZona({ caudal: { ...tel, valor: 15.4, fecha: "2026-10-02", hora: "05:00" }, ahora: AHORA, ventanaH: 6 });
  assert.match(vieja.senales[0].texto, /^Su última medición de ANA \(.+, desde teléfonos con la app SIFEC\) marcaba 15,4 m³\/s/);
  assert.match(fraseCorta(RIO, vieja).texto, /^Río Mashcón: pasó su nivel de alerta en su última medición de ANA \(.+\), desde teléfonos con la app SIFEC\.$/);
});
