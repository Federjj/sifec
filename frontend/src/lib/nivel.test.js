import test from "node:test";
import assert from "node:assert/strict";
import {
  COBERTURA_ENTERA,
  ICONO,
  NIVEL,
  agruparAvisos,
  claveDepto,
  colorHidro,
  describir,
  etiqueta,
  etiquetaAviso,
  frasesEstado,
  llegaEntero,
  mismoDepto,
  nivelDeAlertas,
  nivelEfectivo,
  previsionDe,
  rioDeHidro,
} from "./nivel.js";
import { haversineKm } from "./geo.js";

// filas de alerta_actual como las de Loreto el 19-10-2026: cinco ríos muy bajos (vaciante) que
// ANA publica con nivel 'alerta' y un aviso amarillo de SENAMHI
const BAJO = (referencia) => ({ tipo: "nivel_bajo", referencia, zona: "Loreto", nivel: "alerta", detalle: "Río bajo (vaciante): nivel 117 m.s.n.m, subiendo" });
const BAJOS = ["San Regis (Marañón)", "Lagunas (Huallaga)", "Santa María de Nanay (Nanay)", "TAMSHIYACU (Amazonas)", "Bellavista (Napo)"].map(BAJO);
const AMARILLO = { tipo: "aviso", referencia: "SENAMHI lluvia 24h", zona: "Loreto", nivel: "aviso", detalle: "Lluvia moderada" };
const COBERTURA = { rios: 5, lluvia: 2, lluviaFuera: 10, lluviaRevisada: true };

test("un río muy bajo (vaciante) vale como máximo 'aviso' en el semáforo", () => {
  assert.equal(nivelDeAlertas(BAJOS), "aviso");
  assert.equal(nivelDeAlertas([...BAJOS, AMARILLO]), "aviso");
  assert.equal(nivelDeAlertas([{ tipo: "nivel_bajo", nivel: "emergencia" }]), "aviso");
  // una crecida de verdad sí sube
  assert.equal(nivelDeAlertas([...BAJOS, { tipo: "caudal", nivel: "alerta" }]), "alerta");
  assert.equal(nivelDeAlertas([{ tipo: "aviso", nivel: "emergencia" }]), "emergencia");
  // la lluvia medida sigue siendo 'aviso'
  assert.equal(nivelDeAlertas([{ tipo: "lluvia", nivel: "alerta" }]), "aviso");
});

test("rótulo: 'Ríos muy bajos' cuando el nivel sale solo de la vaciante", () => {
  assert.equal(etiqueta("aviso", BAJOS), "Ríos muy bajos");
  assert.equal(etiqueta("aviso", [BAJOS[0]]), "Río muy bajo");
  assert.equal(etiqueta("aviso", [...BAJOS, AMARILLO]), "Aviso");
  assert.equal(etiqueta("aviso", [AMARILLO]), "Aviso amarillo");
  assert.equal(etiqueta("aviso", [{ tipo: "lluvia", nivel: "aviso" }]), "Atentos a la lluvia");
});

test("frasesEstado: departamento con solo ríos muy bajos -> 'aviso', nunca alerta ni emergencia", () => {
  const p = frasesEstado(BAJOS, "Loreto", COBERTURA);
  assert.equal(p.nivelLocal, "aviso");
  assert.equal(p.nivelOficialAqui, "aviso");
  assert.equal(p.etiquetaLocal, "Ríos muy bajos");
  assert.equal(p.bajosAqui, 5);
  assert.deepEqual(p.riosAqui, []);
  assert.equal(p.local, "En Loreto: 5 ríos muy bajos según ANA.");
  // con el aviso amarillo además: sigue en 'aviso' y los ríos por tipo salen aparte
  const q = frasesEstado([...BAJOS, AMARILLO], "Loreto", COBERTURA);
  assert.equal(q.nivelLocal, "aviso");
  assert.equal(q.avisosAqui.length, 1);
  assert.equal(q.bajosAqui, 5);
  // un río que pasó su nivel (tipo caudal) sí va en riosAqui y sube el semáforo
  const r = frasesEstado([...BAJOS, { tipo: "caudal", referencia: "Nauta (Marañón)", zona: "Loreto", nivel: "alerta", detalle: "x" }], "Loreto", COBERTURA);
  assert.equal(r.nivelLocal, "alerta");
  assert.equal(r.riosAqui.length, 1);
  assert.deepEqual(
    (({ nivel, nivelEfectivo, parcial, detalle, referencia }) => ({ nivel, nivelEfectivo, parcial, detalle, referencia }))(r.riosAqui[0]),
    { nivel: "alerta", nivelEfectivo: "alerta", parcial: false, detalle: "x", referencia: "Nauta (Marañón)" }
  );
  // sin datos: las listas existen vacías
  assert.deepEqual(frasesEstado(null, "Loreto").riosAqui, []);
  assert.equal(frasesEstado(null, "Loreto").bajosAqui, 0);
});

// --- Lo que no se midió no es calma (hallazgo del apagón de ANA del 2 al 17 de diciembre) ---

const HOY = "2026-12-18";
const AHORA = Date.parse("2026-12-18T19:55:00-05:00");
const OPC = { hoy: HOY, ahora: AHORA };
const LLUVIA_OK = { lluvia: 26, lluviaFuera: 300, lluviaRevisada: true };

test("ANA sin lecturas: con ríos conocidos y lluvia evaluable la zona queda 'Sin datos', nunca verde", () => {
  // caudal_actual vacío (ANA no respondió en dos semanas); lectura_caudal guarda la del 1 dic 20:21
  const p = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, rios: 0, riosConocidos: 1, riosConDato: 0, anaUltima: "2026-12-02T01:21:00.000Z", anaAtrasada: true }, false, OPC);
  assert.equal(p.nivelLocal, "sin_dato");
  assert.equal(p.nivelOficialAqui, "sin_dato");
  assert.equal(p.motivoSinDato, "rios_sin_medicion");
  assert.equal(p.anaDesde, "2026-12-02T01:21:00.000Z");
  assert.equal(
    p.local,
    "En Cajamarca: no llegan mediciones de ANA de sus ríos desde el 1 dic. Ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI."
  );
  assert.ok(!p.local.includes("No hay ríos con nivel de alerta"), "los ríos existen: lo que falta es la lectura");
  // y en el resto del país no se afirma que no haya alertas de ríos
  assert.equal(p.pais, "En el resto del país: no hay avisos de SENAMHI, y ninguna estación de lluvia pasa la referencia de SENAMHI. No llegan mediciones recientes de ANA.");
  // sin la fecha de la última lectura
  const q = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, riosConocidos: 3, riosConDato: 0 }, false, OPC);
  assert.equal(q.nivelLocal, "sin_dato");
  assert.ok(q.local.startsWith("En Cajamarca: no llegan mediciones recientes de ANA de sus ríos."));
  // con un aviso en la zona, el nivel sale del aviso y la falta de ríos se dice igual
  const aviso = { tipo: "aviso", referencia: "SENAMHI aviso 500", zona: "Cajamarca", nivel: "aviso", detalle: "x" };
  const r = frasesEstado([aviso], "Cajamarca", { ...LLUVIA_OK, riosConocidos: 3, riosConDato: 0, anaUltima: "2026-12-18T11:00:00.000Z", anaAtrasada: true }, false, OPC);
  assert.equal(r.nivelLocal, "aviso");
  assert.equal(r.motivoSinDato, null);
  assert.ok(r.local.endsWith("Además, no llegan mediciones de ANA de sus ríos desde las 06:00."));
  // con ANA al día en el resto del país y la zona sin datos desde el 1 dic (más de 30 h), es el corte largo de
  // la zona sola: la frase no lo repite (lo dicen la tarjeta y la página Alertas, con esa fecha)
  const s = frasesEstado([aviso], "Cajamarca", { ...LLUVIA_OK, riosConocidos: 3, riosConDato: 0, anaUltima: "2026-12-02T01:21:00.000Z" }, false, OPC);
  assert.equal(s.nivelLocal, "aviso");
  assert.equal(s.anaLargaZona, true);
  assert.doesNotMatch(s.local, /Además|ANA/);
});

test("corte largo de la zona sola (ANA llega al resto del país): p.local no lo repite; el nivel no cambia", () => {
  // Cajamarca sin datos desde el 17 dic 09:00 (34 h 55 min); el país al día (titular.py _falta_larga, con la fecha de Cajamarca)
  const zona = { ...LLUVIA_OK, rios: 0, riosConocidos: 3, riosConDato: 0, anaUltima: "2026-12-17T14:00:00.000Z", anaAtrasada: false };
  const p = frasesEstado([], "Cajamarca", zona, false, OPC);
  assert.equal(p.nivelLocal, "sin_dato");
  assert.equal(p.motivoSinDato, "rios_sin_medicion");
  assert.equal(p.anaDesde, "2026-12-17T14:00:00.000Z");
  assert.equal(p.anaLargaZona, true);
  // la zona: solo su lluvia (antes: "En Cajamarca: no llegan mediciones de ANA de sus ríos desde el 17 dic. ...")
  assert.equal(p.local, "En Cajamarca: ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.");
  // el resto del país no cambia: ANA llega
  assert.match(p.pais, /no hay avisos de SENAMHI ni alertas de ríos/);
  // hasta 30 h, la frase de siempre
  const corto = frasesEstado([], "Cajamarca", { ...zona, anaUltima: "2026-12-17T19:55:00.000Z" }, false, OPC);
  assert.equal(corto.anaLargaZona, false);
  assert.equal(corto.nivelLocal, p.nivelLocal);
  assert.match(corto.local, /^En Cajamarca: no llegan mediciones de ANA de sus ríos desde ayer a las 14:55\. /);
  // con ANA atrasada en todo el país no es el de la zona: manda el del país (anaLarga)
  assert.equal(frasesEstado([], "Cajamarca", { ...zona, anaAtrasada: true }, false, OPC).anaLargaZona, false);
  // la consulta fallida se dice igual
  assert.match(frasesEstado([], "Cajamarca", { ...zona, errorRios: true }, false, OPC).local, /no se pudo consultar los ríos de ANA/);
});

test("corte largo de ANA: p.local y p.pais no lo repiten (lo dice una vez la tarjeta o la nota), sin cambiar el nivel", () => {
  const larga = { ...LLUVIA_OK, rios: 0, riosConocidos: 3, riosConDato: 0, anaUltima: "2026-12-19T05:00:00.000Z", anaAtrasada: true, anaLarga: true };
  const p = frasesEstado([], "Cajamarca", larga, false, OPC);
  // el nivel y el motivo, los mismos que en un corte corto
  const corto = frasesEstado([], "Cajamarca", { ...larga, anaLarga: false }, false, OPC);
  assert.deepEqual([p.nivelLocal, p.nivelSinAvisos, p.motivoSinDato, p.anaDesde], [corto.nivelLocal, corto.nivelSinAvisos, corto.motivoSinDato, corto.anaDesde]);
  assert.equal(p.nivelLocal, "sin_dato");
  assert.equal(p.motivoSinDato, "rios_sin_medicion");
  // la zona: solo su lluvia
  assert.equal(p.local, "En Cajamarca: ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.");
  assert.equal(corto.local, "En Cajamarca: no llegan mediciones de ANA de sus ríos desde el 19 dic. Ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.");
  // el resto del país: sin "no llegan mediciones recientes de ANA" (y sin afirmar que no haya alertas de ríos)
  assert.equal(p.pais, "En el resto del país: no hay avisos de SENAMHI, y ninguna estación de lluvia pasa la referencia de SENAMHI.");
  assert.match(corto.pais, /No llegan mediciones recientes de ANA\.$/);
  assert.doesNotMatch(`${p.local} ${p.pais}`, /ANA/);
  // con avisos en la zona: sin "Además, no llegan mediciones de ANA..."
  const aviso = { tipo: "aviso", referencia: "SENAMHI aviso 500", zona: "Cajamarca", nivel: "aviso", detalle: "x" };
  const conAviso = frasesEstado([aviso], "Cajamarca", larga, false, OPC);
  assert.equal(conAviso.nivelLocal, "aviso");
  assert.doesNotMatch(conAviso.local, /Además|ANA/);
  assert.match(frasesEstado([aviso], "Cajamarca", { ...larga, anaLarga: false }, false, OPC).local, /Además, no llegan mediciones de ANA de sus ríos desde el 19 dic\.$/);
  // la lluvia de la zona en sus otros estados
  const lluvia = (x) => frasesEstado([], "Cajamarca", { ...larga, ...x }, false, OPC).local;
  assert.equal(lluvia({ lluvia: 1 }), "En Cajamarca: su estación de lluvia con dato reciente no pasa la referencia de SENAMHI.");
  assert.equal(lluvia({ lluvia: 0, lluviaCargando: true }), "En Cajamarca: consultando la lluvia de las estaciones de SENAMHI…");
  assert.equal(lluvia({ lluvia: 0 }), "En Cajamarca: no hay estaciones de SENAMHI con lluvia de las últimas 3 horas que SIFEC pueda revisar.");
  assert.equal(lluvia({ lluvia: 0, lluviaRevisada: false }), "En Cajamarca: no se pudo revisar la lluvia de las estaciones de SENAMHI.");
  // los ríos que no se pudieron consultar sí se dicen
  assert.match(frasesEstado([], "Cajamarca", { ...larga, errorRios: true }, false, OPC).local, /no se pudo consultar los ríos de ANA/);
  // sin nada más que decir del resto del país, nada (antes: "En el resto del país: .")
  assert.equal(frasesEstado([], "Cajamarca", { ...larga, lluviaFuera: 0, avisosSinConfirmar: true }, false, OPC).pais, "");
});

test("solo estaciones de nivel bajo (vaciante) medidas: no hay 'normal' (la tarjeta y la app: SOLO_BAJAS)", () => {
  // "con ellas": la hidrometría de SENAMHI toda en normal sí puede decir que están normales (frasesEstado no la ve)
  const texto = (h) =>
    `En Loreto, las estaciones de ANA medidas en las últimas ${h} horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales.`;
  // Loreto con solo Enapu medida (usePanorama: riosBajas de lib/salud.js coberturaRios)
  const p = frasesEstado([], "Loreto", { riosConocidos: 0, riosConDato: 0, riosBajas: 1, ...LLUVIA_OK }, false, OPC);
  assert.equal(p.nivelLocal, "sin_dato");
  assert.equal(p.nivelSinAvisos, "sin_dato");
  // su propio motivo, no "sin_cobertura": la zona sí tiene lluvia que revisar (lib/vacioAlertas.js)
  assert.equal(p.motivoSinDato, "solo_bajas");
  assert.equal(p.local, texto(30));
  assert.equal(p.anaDesde, null);
  // con ANA sin enviar datos, la ventana es de 3 h (titular.py FRESCO_H)
  assert.equal(frasesEstado([], "Loreto", { riosConocidos: 0, riosConDato: 0, riosBajas: 1, anaAtrasada: true, ...LLUVIA_OK }, false, OPC).local, texto(3));
  // Tamshiyacu (de crecida) sin valor y Enapu medida: lo mismo, no "no llegan mediciones de ANA"
  const q = frasesEstado([], "Loreto", { riosConocidos: 1, riosConDato: 0, riosBajas: 1, ...LLUVIA_OK }, false, OPC);
  assert.equal(q.nivelLocal, "sin_dato");
  assert.equal(q.motivoSinDato, "solo_bajas");
  assert.equal(q.local, texto(30));
  assert.equal(q.anaDesde, null);
  // con una de crecida medida, la de siempre
  const r = frasesEstado([], "Loreto", { riosConocidos: 1, riosConDato: 1, riosBajas: 1, ...LLUVIA_OK }, false, OPC);
  assert.equal(r.nivelLocal, "normal");
  assert.equal(r.motivoSinDato, null);
  // sin medir ninguna (ni la de vaciante): ANA no envía, como antes
  assert.equal(frasesEstado([], "Loreto", { riosConocidos: 1, riosConDato: 0, riosBajas: 0, ...LLUVIA_OK }, false, OPC).motivoSinDato, "rios_sin_medicion");
  // solo Enapu, medida hace 14 h, con ANA atrasada (ventana de 3 h): ANA no envía, no es una zona sin ríos de
  // ANA en calma por la lluvia (lib/zonaAhora.js riosZona "ana_sin_datos"; titular.py ana_deptos)
  const enapu = { riosConocidos: 0, riosConDato: 0, riosBajas: 0, riosBajasConocidas: 1, riosBajasUltima: "2026-12-18T11:00:00.000Z", anaAtrasada: true, ...LLUVIA_OK };
  const s = frasesEstado([], "Loreto", enapu, false, OPC);
  assert.equal(s.nivelLocal, "sin_dato");
  assert.equal(s.motivoSinDato, "rios_sin_medicion");
  assert.equal(s.local, "En Loreto: no llegan mediciones de ANA de sus ríos desde las 06:00. Ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.");
  assert.equal(s.anaDesde, "2026-12-18T11:00:00.000Z");
  assert.doesNotMatch(s.local, /No hay ríos con nivel de alerta/);
  // con una de crecida sin medir más vieja, el "desde" es la más nueva de la zona
  assert.equal(frasesEstado([], "Loreto", { ...enapu, riosConocidos: 1, anaUltima: "2026-12-17T11:00:00.000Z" }, false, OPC).anaDesde, "2026-12-18T11:00:00.000Z");
  assert.equal(frasesEstado([], "Loreto", { ...enapu, riosConocidos: 1, anaUltima: "2026-12-18T20:00:00.000Z" }, false, OPC).anaDesde, "2026-12-18T20:00:00.000Z");
  // los ríos muy bajos en alerta_actual siguen mandando
  assert.equal(frasesEstado(BAJOS, "Loreto", { riosConocidos: 0, riosConDato: 0, riosBajas: 1, ...LLUVIA_OK }, false, OPC).nivelLocal, "aviso");
});

test("ríos que ANA mide una vez al día: verdes con la hora del dato", () => {
  // Moquegua el 18-12 a las 19:55: sus dos estaciones midieron a las 06:00 (13,9 h)
  const p = frasesEstado([], "Moquegua", { rios: 2, riosConocidos: 2, riosConDato: 2, anaUltima: "2026-12-18T11:00:00.000Z", lluvia: 0, lluviaFuera: 300, lluviaRevisada: true }, false, OPC);
  assert.equal(p.nivelLocal, "normal");
  assert.equal(p.motivoSinDato, null);
  assert.equal(p.anaDesde, null);
  assert.equal(
    p.local,
    "En Moquegua: ninguno de sus 2 ríos vigilados pasa su nivel de alerta (medición de ANA de las 06:00). Aquí no hay estaciones de SENAMHI con lluvia de las últimas 3 horas que SIFEC pueda revisar."
  );
  // con dato reciente no se agrega la hora
  const q = frasesEstado([], "Cajamarca", { rios: 5, riosConocidos: 5, riosConDato: 5, anaUltima: "2026-12-19T00:00:00.000Z", ...LLUVIA_OK }, false, OPC);
  assert.equal(q.local, "En Cajamarca: ninguno de sus 5 ríos vigilados pasa su nivel de alerta, y ninguna de sus 26 estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.");
  // Loreto: 12 conocidas y 2 con dato
  const r = frasesEstado([], "Loreto", { riosConocidos: 12, riosConDato: 2, anaUltima: "2026-12-19T00:00:00.000Z", ...LLUVIA_OK }, false, OPC);
  assert.equal(r.nivelLocal, "normal");
  assert.ok(r.local.startsWith("En Loreto: ninguno de sus 2 ríos con medición reciente pasa su nivel de alerta"));
});

test("cargando y errores: nunca 'no hay ríos' ni verde mientras no se sabe", () => {
  const cargando = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, riosCargando: true }, false, OPC);
  assert.equal(cargando.nivelLocal, "sin_dato");
  assert.equal(cargando.motivoSinDato, "rios_cargando");
  assert.equal(cargando.local, "En Cajamarca: consultando los ríos de ANA…");
  // mientras llegan los caudales no hay corte de la zona que decir (ni atraso: usePanorama da anaAtrasada false)
  const cargandoViejo = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, riosCargando: true, riosConocidos: 3, anaUltima: "2026-12-02T01:21:00.000Z" }, false, OPC);
  assert.equal(cargandoViejo.motivoSinDato, "rios_cargando");
  assert.equal(cargandoViejo.anaLargaZona, false);
  const error = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, errorRios: true }, false, OPC);
  assert.equal(error.nivelLocal, "sin_dato");
  assert.equal(error.motivoSinDato, "rios_error");
  assert.equal(error.anaDesde, null);
  assert.ok(error.local.startsWith("En Cajamarca: no se pudo consultar los ríos de ANA. Revisa tu conexión."));
  // la lluvia aún sin llegar: no se dice "no se pudo revisar"
  const lluvia = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 5, lluviaCargando: true }, false, OPC);
  assert.equal(lluvia.nivelLocal, "normal");
  assert.equal(lluvia.local, "En Cajamarca: ninguno de sus 5 ríos vigilados pasa su nivel de alerta.");
  const nada = frasesEstado([], "Callao", { lluviaCargando: true }, false, OPC);
  assert.equal(nada.motivoSinDato, "cargando");
  assert.equal(nada.local, "En Callao: consultando la lluvia de las estaciones de SENAMHI…");
  // sin ríos de ANA ni lluvia que revisar: sin cobertura (eso sí es cierto)
  const sin = frasesEstado([], "Callao", { lluvia: 0, lluviaRevisada: true }, false, OPC);
  assert.equal(sin.nivelLocal, "sin_dato");
  assert.equal(sin.motivoSinDato, "sin_cobertura");
  assert.equal(frasesEstado(null, "Lima").motivoSinDato, "cargando");
  assert.equal(frasesEstado(null, "Lima", undefined, true).motivoSinDato, "error");
  assert.equal(frasesEstado([], null, { lluvia: 0, lluviaRevisada: true }).motivoSinDato, "sin_zona");
});

test("sin la tabla de avisos de SENAMHI no se dice 'no hay avisos'", () => {
  const p = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 5, ...LLUVIA_OK, avisosCaidos: true }, false, OPC);
  assert.equal(p.nivelLocal, "sin_dato"); // sin los avisos no hay calma (la prueba de abajo)
  assert.equal(p.nivelSinAvisos, "normal"); // lo medido sigue valiendo
  assert.ok(!/no hay avisos/.test(p.pais));
  assert.equal(p.pais, "En el resto del país: no hay alertas de ríos, y ninguna estación de lluvia pasa la referencia de SENAMHI. SIFEC no pudo leer los avisos de SENAMHI.");
  const ambos = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 5, lluvia: 2, lluviaRevisada: true, avisosCaidos: true, anaAtrasada: true }, false, OPC);
  assert.equal(ambos.pais, "En el resto del país: SIFEC no pudo leer los avisos de SENAMHI. No llegan mediciones recientes de ANA.");
  const fuera = frasesEstado([{ tipo: "caudal", referencia: "X (Y)", zona: "Piura", nivel: "alerta", detalle: "x" }], "Cajamarca", { riosConDato: 5, ...LLUVIA_OK, avisosCaidos: true }, false, OPC);
  assert.equal(fuera.pais, "En el resto del país: 1 río en alerta según ANA (Piura). Puede haber avisos de SENAMHI que SIFEC no pudo leer.");
  // todo bien: el texto de siempre
  assert.equal(frasesEstado([], "Cajamarca", { riosConDato: 5, ...LLUVIA_OK }, false, OPC).pais, "En el resto del país: no hay avisos de SENAMHI ni alertas de ríos, y ninguna estación de lluvia pasa la referencia de SENAMHI.");
});

test("sin los caudales de ANA (cargando o con la consulta fallida) no se dice 'no hay alertas de ríos' en el resto del país", () => {
  // usePanorama da anaAtrasada false mientras no llegan: antes, "no hay avisos de SENAMHI ni alertas de ríos"
  const sinRios = "En el resto del país: no hay avisos de SENAMHI, y ninguna estación de lluvia pasa la referencia de SENAMHI.";
  for (const cob of [{ riosCargando: true }, { errorRios: true }, { riosCargando: true, errorRios: true }]) {
    const p = frasesEstado([], "Cajamarca", { ...LLUVIA_OK, ...cob }, false, OPC);
    assert.equal(p.pais, sinRios, JSON.stringify(cob));
    assert.doesNotMatch(p.pais, /no llegan mediciones/); // tampoco un atraso que no se sabe
  }
  // sin departamento, lo mismo
  assert.equal(frasesEstado([], null, { ...LLUVIA_OK, riosCargando: true }, false, OPC).pais, "En el país: no hay avisos de SENAMHI, y ninguna estación de lluvia pasa la referencia de SENAMHI.");
  // con los avisos tampoco confirmados, nada que afirmar
  assert.equal(frasesEstado([], "Cajamarca", { ...LLUVIA_OK, lluviaFuera: 0, errorRios: true, avisosSinConfirmar: true }, false, OPC).pais, "");
  // con los caudales leídos y al día, sí
  assert.match(frasesEstado([], "Cajamarca", { ...LLUVIA_OK, riosConocidos: 2, riosConDato: 2 }, false, OPC).pais, /ni alertas de ríos/);
});

test("con el lector de avisos de SENAMHI parado la zona queda sin_dato, como la tarjeta y el titular del servidor", () => {
  const medido = { riosConocidos: 5, riosConDato: 5, ...LLUVIA_OK };
  const bien = frasesEstado([], "Cajamarca", medido, false, OPC);
  assert.equal(bien.nivelLocal, "normal");
  // backend/ingesta/titular.py: los avisos sin leer son una falta que afecta el nivel ("normal" -> "sin_dato")
  const p = frasesEstado([], "Cajamarca", { ...medido, avisosCaidos: true }, false, OPC);
  assert.equal(p.nivelLocal, "sin_dato");
  assert.equal(p.motivoSinDato, "avisos_sin_leer");
  assert.equal(p.nivelOficialAqui, "sin_dato");
  assert.equal(p.etiquetaLocal, "Sin datos");
  assert.equal(p.nivelSinAvisos, "normal"); // lo medido, del que parte la tarjeta (lib/zonaAhora.js nivelLocalDe)
  assert.equal(p.local, bien.local); // lo que se sabe de los ríos y de la lluvia no cambia
  // con solo la lluvia revisada (sin ríos de ANA), lo mismo
  const soloLluvia = frasesEstado([], "Lima", { ...LLUVIA_OK, avisosCaidos: true }, false, OPC);
  assert.equal(soloLluvia.nivelLocal, "sin_dato");
  assert.equal(soloLluvia.motivoSinDato, "avisos_sin_leer");
  // ningún otro nivel cambia: con un aviso vigente sigue en aviso, y sin medición sigue su motivo
  const conAviso = frasesEstado([{ ...AMARILLO, zona: "Cajamarca" }], "Cajamarca", { ...medido, avisosCaidos: true }, false, OPC);
  assert.equal(conAviso.nivelLocal, "aviso");
  assert.equal(conAviso.motivoSinDato, null);
  const sinMedicion = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 0, ...LLUVIA_OK, avisosCaidos: true }, false, OPC);
  assert.equal(sinMedicion.nivelLocal, "sin_dato");
  assert.equal(sinMedicion.motivoSinDato, "rios_sin_medicion");
  // sin saber si se leyeron (sin latido de la tarea) no es una falla: la calma medida sigue
  assert.equal(frasesEstado([], "Cajamarca", { ...medido, avisosSinConfirmar: true }, false, OPC).nivelLocal, "normal");
});

test("sin saber si SIFEC leyó los avisos (sin latido) tampoco se dice 'no hay avisos', ni que fallaron", () => {
  const p = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 5, ...LLUVIA_OK, avisosSinConfirmar: true }, false, OPC);
  assert.equal(p.nivelLocal, "normal");
  assert.equal(p.pais, "En el resto del país: no hay alertas de ríos, y ninguna estación de lluvia pasa la referencia de SENAMHI.");
  assert.ok(!/no pudo leer/.test(p.pais));
  // con ANA atrasada además, solo lo que sí se sabe
  const ambos = frasesEstado([], "Cajamarca", { riosConocidos: 5, riosConDato: 5, lluvia: 0, lluviaRevisada: true, avisosSinConfirmar: true, anaAtrasada: true }, false, OPC);
  assert.equal(ambos.pais, "En el resto del país: no llegan mediciones recientes de ANA.");
});

test("nivelSinAvisos: la base de la zona sin filas de alerta, solo por lo medido (nunca verde sin medir)", () => {
  const RIO_LEJANO = { tipo: "caudal", referencia: "Aguaytía (Aguaytía)", zona: "Loreto", nivel: "alerta", detalle: "Sobre su nivel de alerta" };
  // solo un aviso: sin él queda lo medido (ríos con dato y lluvia revisada -> normal)
  const conAviso = frasesEstado([AMARILLO], "Loreto", COBERTURA);
  assert.equal(conAviso.nivelLocal, "aviso");
  assert.equal(conAviso.nivelSinAvisos, "normal");
  // las filas de ríos no entran: zonaAhora usa la base solo cuando no le queda ninguna fila que
  // cuente, después de quitar los ríos de estaciones lejanas (alertas12: valen a lo más "aviso")
  const conRio = frasesEstado([AMARILLO, RIO_LEJANO], "Loreto", COBERTURA);
  assert.equal(conRio.nivelLocal, "alerta");
  assert.equal(conRio.nivelSinAvisos, "normal");
  // sin nada medido, o con los ríos todavía en camino, sin el aviso no queda verde
  assert.equal(frasesEstado([AMARILLO], "Loreto", { rios: 0, lluvia: 0, lluviaFuera: 0, lluviaRevisada: true }).nivelSinAvisos, "sin_dato");
  assert.equal(frasesEstado([AMARILLO], "Loreto", { ...COBERTURA, riosCargando: true }).nivelSinAvisos, "sin_dato");
  assert.equal(frasesEstado([AMARILLO], "Loreto", { ...COBERTURA, rios: 0, riosConocidos: 3, riosConDato: 0 }).nivelSinAvisos, "sin_dato");
  // sin la tabla de alertas todavía
  assert.equal(frasesEstado(null, "Loreto", COBERTURA).nivelSinAvisos, "sin_dato");
  // sin ninguna fila es el mismo nivel de siempre
  for (const cob of [COBERTURA, { rios: 0, lluvia: 0, lluviaFuera: 0, lluviaRevisada: true }]) {
    const sinFilas = frasesEstado([], "Loreto", cob);
    assert.equal(sinFilas.nivelSinAvisos, sinFilas.nivelLocal);
  }
});

test("departamentos: se comparan sin tildes, mayúsculas ni alias", () => {
  assert.equal(claveDepto("Áncash"), "ancash");
  assert.equal(claveDepto("  SAN  MARTÍN "), "san martin");
  assert.equal(claveDepto("LIMA METROPOLITANA"), "lima");
  assert.equal(claveDepto("Prov. Const. del Callao"), "callao");
  assert.equal(claveDepto(null), "");
  assert.equal(mismoDepto("Junín", "JUNIN"), true);
  assert.equal(mismoDepto("", ""), false);
  const p = frasesEstado([{ tipo: "caudal", referencia: "Huaraz (Santa)", zona: "ANCASH", nivel: "alerta", detalle: "x" }], "Áncash", { riosConDato: 2, ...LLUVIA_OK }, false, OPC);
  assert.equal(p.nivelLocal, "alerta");
  assert.equal(p.cuantasFuera, 0);
});

test("tinta e ícono por nivel: el texto nunca usa el relleno", () => {
  for (const [nivel, c] of Object.entries(NIVEL)) {
    assert.match(c.text, /^text-tinta-/, nivel);
    assert.ok(ICONO[nivel], nivel);
  }
  assert.equal(nivelEfectivo({ tipo: "nivel_bajo", nivel: "emergencia" }), "aviso");
  assert.equal(nivelEfectivo({ tipo: "caudal", nivel: "emergencia" }), "emergencia");
});

// --- Contrato de los niveles por departamento (contrato 5 de backend/ingesta/titular.py) ---
// Los mismos casos de backend/tests/test_titular.py: la web, el titular y el push dicen lo mismo.

// un área de un aviso de SENAMHI por lluvias (una fila por nivel de sus áreas: cobertura acumulada)
const AREA = (nivel, { cobertura = null, en_capital = null, referencia = "SENAMHI aviso 522", zona = "Arequipa" } = {}) => ({
  tipo: "aviso",
  referencia,
  zona,
  nivel,
  detalle: "Lluvias de fuerte intensidad en la sierra sur, del 14 al 15 oct",
  cobertura,
  en_capital,
});
// Atalaya (Ucayali): a unos 275 km de Pucallpa, la ciudad de referencia
const ATALAYA = {
  tipo: "caudal",
  referencia: "Atalaya (Ucayali)",
  zona: "Ucayali",
  nivel: "alerta",
  detalle: "Nivel 8.2 m, subiendo (nivel de alerta de ANA: 8 m)",
  valor: 8.2,
  umbral: 8,
  lat: -10.73,
  lon: -73.755,
  cobertura: null,
  en_capital: false,
};
// aviso hidrológico naranja del río Pachitea (estación Puerto Inca, Huánuco)
const HIDRO = {
  tipo: "aviso_hidro",
  referencia: "SENAMHI hidro N.º 1935",
  zona: "Huánuco",
  nivel: "alerta",
  detalle: "INCREMENTO DEL NIVEL DEL RÍO PACHITEA - ESTACIÓN PUERTO INCA, hasta el 16 oct",
  lat: -9.379,
  lon: -74.967,
  cobertura: null,
  en_capital: true,
};
const COB = { riosConDato: 3, riosConocidos: 3, lluvia: 4, lluviaFuera: 50, lluviaRevisada: true };

test("contrato: llega entero con la ciudad, con un cuarto de las estaciones o sin saber ninguna de las dos", () => {
  assert.equal(COBERTURA_ENTERA, 0.25);
  assert.equal(llegaEntero(AREA("emergencia", { cobertura: 0.1, en_capital: false })), false);
  assert.equal(llegaEntero(AREA("emergencia", { cobertura: 0.25, en_capital: false })), true);
  assert.equal(llegaEntero(AREA("emergencia", { cobertura: 0.05, en_capital: true })), true);
  assert.equal(llegaEntero(AREA("emergencia", { en_capital: true })), true);
  // filas de antes de las columnas (null, o una consulta sin ellas): como antes
  assert.equal(llegaEntero(AREA("emergencia")), true);
  assert.equal(llegaEntero({ tipo: "aviso", nivel: "emergencia" }), true);
  // solo los avisos por lluvias tienen cobertura: un río o un hidrológico lejos no llega entero
  assert.equal(llegaEntero({ ...ATALAYA, cobertura: 0.9 }), false);
  assert.equal(llegaEntero({ ...HIDRO, en_capital: false }), false);
  // una cobertura que no se entiende cuenta como si no viniera
  assert.equal(llegaEntero(AREA("emergencia", { cobertura: "x" })), true);
});

test("contrato: un aviso, un hidrológico o un río que no llega entero cuenta como 'aviso'", () => {
  assert.equal(nivelEfectivo(AREA("emergencia", { cobertura: 0.1, en_capital: false })), "aviso");
  assert.equal(nivelEfectivo(AREA("alerta", { cobertura: 0.1, en_capital: false })), "aviso");
  assert.equal(nivelEfectivo(AREA("aviso", { cobertura: 0.1, en_capital: false })), "aviso");
  assert.equal(nivelEfectivo(AREA("emergencia", { cobertura: 0.3, en_capital: false })), "emergencia");
  assert.equal(nivelEfectivo(ATALAYA), "aviso");
  assert.equal(nivelEfectivo({ ...ATALAYA, en_capital: true }), "alerta");
  assert.equal(nivelEfectivo({ ...HIDRO, en_capital: false }), "aviso");
  assert.equal(nivelEfectivo(HIDRO), "alerta");
  // la vaciante sigue en aviso aunque llegue a la ciudad; la lluvia medida también
  assert.equal(nivelEfectivo({ tipo: "nivel_bajo", nivel: "emergencia", en_capital: true }), "aviso");
  assert.equal(nivelEfectivo({ tipo: "lluvia", nivel: "emergencia", en_capital: true }), "aviso");
  assert.equal(nivelDeAlertas([AREA("emergencia", { cobertura: 0.1, en_capital: false }), ATALAYA]), "aviso");
});

test("rótulo y frase del aviso rojo en parte (como el titular)", () => {
  const p = frasesEstado([AREA("emergencia", { cobertura: 0.1, en_capital: false })], "Arequipa", COB, false, OPC);
  assert.equal(p.nivelLocal, "aviso");
  assert.equal(p.etiquetaLocal, "Aviso rojo en parte");
  assert.equal(p.local, "En Arequipa: aviso rojo de SENAMHI por lluvias en parte de Arequipa.");
  assert.deepEqual(
    p.avisosAqui.map((a) => [a.nivel, a.nivelEfectivo, a.color, a.parcial, a.etiqueta, a.texto]),
    [["emergencia", "aviso", "rojo", true, "Aviso rojo en parte", "aviso rojo de SENAMHI por lluvias en parte de Arequipa"]]
  );
  // un cuarto de las estaciones, la ciudad o sin saberlo: rojo entero
  for (const kw of [{ cobertura: 0.25, en_capital: false }, { cobertura: 0.05, en_capital: true }, { en_capital: true }, {}]) {
    const q = frasesEstado([AREA("emergencia", kw)], "Arequipa", COB, false, OPC);
    assert.equal(q.nivelLocal, "emergencia", JSON.stringify(kw));
    assert.equal(q.etiquetaLocal, "Aviso rojo");
    assert.equal(q.local, "En Arequipa: aviso rojo de SENAMHI por lluvias.");
    assert.equal(q.avisosAqui[0].parcial, false);
  }
});

test("un aviso en varias filas (una por nivel de sus áreas) es un solo aviso", () => {
  // amarillo en todo el departamento, rojo en una provincia lejos de la ciudad
  const a = [AREA("aviso", { cobertura: 0.9, en_capital: true }), AREA("emergencia", { cobertura: 0.08, en_capital: false })];
  const p = frasesEstado(a, "Arequipa", COB, false, OPC);
  assert.equal(p.nivelLocal, "aviso");
  assert.equal(p.cuantasAqui, 1);
  assert.equal(p.avisosAqui.length, 1);
  assert.equal(p.local, "En Arequipa: aviso rojo de SENAMHI por lluvias en parte de Arequipa.");
  // naranja en todo el departamento y rojo solo en una parte: cuenta naranja y se dice el rojo
  const b = [AREA("alerta", { cobertura: 0.6, en_capital: true }), AREA("emergencia", { cobertura: 0.08, en_capital: false })];
  const q = frasesEstado(b, "Arequipa", COB, false, OPC);
  assert.equal(q.nivelLocal, "alerta");
  assert.equal(q.etiquetaLocal, "Aviso naranja");
  assert.equal(q.local, "En Arequipa: aviso naranja de SENAMHI por lluvias (rojo en parte de Arequipa).");
  assert.deepEqual([q.avisosAqui[0].etiqueta, q.avisosAqui[0].cobertura, q.avisosAqui[0].enCapital], ["Aviso naranja", 0.08, false]);
  // dos avisos y el más alto en parte
  const c = [AREA("aviso", { cobertura: 0.9, en_capital: true, referencia: "SENAMHI aviso 527" }), AREA("emergencia", { cobertura: 0.1, en_capital: false })];
  assert.equal(describir(c, "Arequipa"), "2 avisos de SENAMHI por lluvias (el más alto, rojo, en parte de Arequipa)");
  assert.equal(frasesEstado(c, "Arequipa", COB, false, OPC).cuantasAqui, 2);
});

// Cajamarca el 19-12-2026 (alerta_actual): el aviso 522 rojo solo en el 1 % de sus estaciones de lluvia
// (lejos de la ciudad) y naranja en buena parte, el 528 amarillo y el de 24 h amarillo; con las columnas
// del modelo por zona y como están hoy en producción (sin cobertura ni en_capital).
const CAJ = (referencia, nivel, cobertura = null, en_capital = null) => ({
  tipo: "aviso",
  referencia,
  zona: "Cajamarca",
  nivel,
  detalle: "Lluvias de moderada a fuerte intensidad en la sierra norte",
  cobertura,
  en_capital,
});

test("Cajamarca: el rojo del 1 % de sus estaciones no vuelve emergencia todo el departamento", () => {
  const filas = [
    CAJ("SENAMHI aviso 522", "emergencia", 0.01, false),
    CAJ("SENAMHI aviso 522", "alerta", 0.4, false),
    CAJ("SENAMHI aviso 522", "aviso", 1, true),
    CAJ("SENAMHI aviso 528", "aviso", 0.6, true),
    CAJ("SENAMHI lluvia 24h", "aviso", 0.3, true),
  ];
  const p = frasesEstado(filas, "Cajamarca", COB, false, OPC);
  assert.equal(p.nivelLocal, "alerta");
  assert.equal(p.nivelOficialAqui, "alerta");
  assert.equal(p.etiquetaLocal, "Aviso naranja");
  assert.equal(p.cuantasAqui, 3);
  assert.equal(p.local, "En Cajamarca: 3 avisos de SENAMHI por lluvias (el más alto, rojo, en parte de Cajamarca).");
  const a522 = p.avisosAqui.find((a) => a.referencia === "SENAMHI aviso 522");
  assert.deepEqual([a522.nivel, a522.nivelEfectivo, a522.parcial, a522.cobertura, a522.etiqueta], ["emergencia", "alerta", true, 0.01, "Aviso naranja"]);
  // sin el naranja entero: aviso, "Aviso rojo en parte"
  const sinNaranja = filas.filter((f) => f.nivel !== "alerta");
  const q = frasesEstado(sinNaranja, "Cajamarca", COB, false, OPC);
  assert.equal(q.nivelLocal, "aviso");
  assert.equal(q.etiquetaLocal, "Aviso rojo en parte");
  // las filas de hoy en producción (sin las columnas): todo cuenta entero, como el titular de hoy
  const viejas = [CAJ("SENAMHI aviso 522", "emergencia"), CAJ("SENAMHI aviso 528", "aviso"), CAJ("SENAMHI lluvia 24h", "aviso")];
  const v = frasesEstado(viejas, "Cajamarca", COB, false, OPC);
  assert.equal(v.nivelLocal, "emergencia");
  assert.equal(v.etiquetaLocal, "Aviso rojo");
  assert.equal(v.local, "En Cajamarca: 3 avisos de SENAMHI por lluvias (el más alto, rojo).");
  // una respuesta sin esas columnas (la consulta de antes): lo mismo
  const sinColumnas = viejas.map(({ cobertura, en_capital, ...f }) => f);
  assert.equal(frasesEstado(sinColumnas, "Cajamarca", COB, false, OPC).nivelLocal, "emergencia");
  assert.equal(etiqueta("emergencia", sinColumnas), "Aviso rojo");
});

test("aviso hidrológico: oficial, con su color, su río y la distancia si queda lejos", () => {
  const p = frasesEstado([HIDRO], "Huánuco", COB, false, OPC);
  assert.equal(p.nivelLocal, "alerta");
  assert.equal(p.etiquetaLocal, "Alerta");
  assert.equal(p.cuantasAqui, 1);
  assert.equal(p.local, "En Huánuco: aviso hidrológico naranja de SENAMHI por el río Pachitea.");
  assert.ok(!p.local.includes("ANA"), "no es un caudal de ANA");
  assert.deepEqual(p.hidroAqui.map((h) => [h.rio, h.color, h.parcial, h.etiqueta]), [["Pachitea", "naranja", false, "Aviso hidrológico naranja"]]);
  assert.deepEqual(p.avisosAqui, []);
  // lejos de la ciudad de referencia (Huánuco): cuenta como aviso y se dice a cuántos km
  const km = Math.round(haversineKm(HIDRO.lat, HIDRO.lon, -9.9306, -76.2422));
  const q = frasesEstado([{ ...HIDRO, en_capital: false }], "Huánuco", COB, false, OPC);
  assert.equal(q.nivelLocal, "aviso");
  assert.equal(q.etiquetaLocal, "Aviso");
  assert.equal(q.local, `En Huánuco: aviso hidrológico naranja de SENAMHI por el río Pachitea, a ${km} km de Huánuco.`);
  assert.deepEqual([q.hidroAqui[0].km, q.hidroAqui[0].ciudad, q.hidroAqui[0].etiqueta], [km, "Huánuco", "Aviso hidrológico naranja en parte"]);
  // sin río reconocible
  assert.equal(describir([{ ...HIDRO, detalle: "Aviso hidrológico vigente" }], "Huánuco"), "aviso hidrológico naranja de SENAMHI");
  // el que no dice si el río crece o baja: rios.py lo escribe con nivel aviso; su color es el del detalle
  const indet = {
    ...HIDRO,
    zona: "Loreto",
    nivel: "aviso",
    en_capital: false,
    lat: -5.06,
    lon: -73.85,
    detalle: "SENAMHI emitió un aviso hidrológico rojo para el río UCAYALI (estación Requena); no indica si es crecida o descenso.",
  };
  const r = frasesEstado([indet], "Loreto", COB, false, OPC);
  assert.equal(r.nivelLocal, "aviso");
  assert.equal(r.etiquetaLocal, "Aviso");
  assert.equal(r.local, "En Loreto: aviso hidrológico rojo de SENAMHI por el río Ucayali, que no dice si el río crece o baja.");
  assert.deepEqual([r.hidroAqui[0].color, r.hidroAqui[0].sinSentido, r.hidroAqui[0].parcial], ["rojo", true, false]);
  // dos y el más alto sin sentido conocido
  const otro = {
    ...indet,
    referencia: "SENAMHI hidro N.º 1936",
    en_capital: true,
    detalle: "SENAMHI emitió un aviso hidrológico amarillo por crecida del río UCAYALI (estación Requena).",
  };
  assert.equal(describir([indet, otro], "Loreto"), "2 avisos hidrológicos de SENAMHI (el más alto, rojo, sin decir si el río crece o baja)");
  assert.equal(frasesEstado([indet, otro], "Loreto", COB, false, OPC).cuantasAqui, 2);
  // un aviso en dos departamentos cuenta una vez en el país
  assert.equal(frasesEstado([HIDRO, { ...HIDRO, zona: "Pasco" }], "Lima", COB, false, OPC).cuantasTotal, 1);
});

test("río y color de un aviso hidrológico, de su detalle o su referencia", () => {
  assert.equal(rioDeHidro({ detalle: "SENAMHI emitió un aviso hidrológico rojo por crecida del río PACHITEA (estación Puerto Inca)." }), "Pachitea");
  assert.equal(rioDeHidro({ detalle: "para el río SANTA EULALIA DE LA SIERRA (estación X)" }), "Santa Eulalia de la Sierra");
  assert.equal(rioDeHidro({ detalle: "por crecida de un río (estación Mashcón)." }), null);
  assert.equal(rioDeHidro({ detalle: "sin nombre", referencia: "Aviso del río Mayo" }), "Mayo");
  assert.equal(colorHidro({ nivel: "aviso", detalle: "SENAMHI emitió un aviso hidrológico naranja para el río X" }), "naranja");
  assert.equal(colorHidro({ nivel: "emergencia", detalle: "x" }), "rojo");
});

test("río de ANA en alerta lejos de la ciudad: cuenta como aviso y se dice dónde", () => {
  const km = Math.round(haversineKm(ATALAYA.lat, ATALAYA.lon, -8.3791, -74.5539));
  assert.ok(km > 100);
  const p = frasesEstado([ATALAYA], "Ucayali", COB, false, OPC);
  assert.equal(p.nivelLocal, "aviso");
  assert.equal(p.etiquetaLocal, "Aviso");
  assert.equal(p.cuantasAqui, 1);
  assert.equal(p.local, `En Ucayali: río Ucayali en alerta según ANA en Atalaya, a ${km} km de Pucallpa.`);
  const [r] = p.riosAqui;
  assert.deepEqual([r.nivel, r.nivelEfectivo, r.parcial, r.estacion, r.rio, r.km, r.ciudad], ["alerta", "aviso", true, "Atalaya", "Ucayali", km, "Pucallpa"]);
  // ANA lo publica en emergencia: se dice (es el dato de la fuente), aunque el semáforo diga aviso
  assert.equal(frasesEstado([{ ...ATALAYA, nivel: "emergencia" }], "Ucayali", COB, false, OPC).nivelLocal, "aviso");
  // dos lejos: se cuentan sin nombrarlos
  assert.equal(describir([ATALAYA, { ...ATALAYA, referencia: "Puerto Breu (Yurúa)" }], "Ucayali"), "2 ríos en alerta según ANA en otras partes de Ucayali");
  // el que llega a la ciudad cuenta entero
  const q = frasesEstado([{ ...ATALAYA, en_capital: true }], "Ucayali", COB, false, OPC);
  assert.equal(q.nivelLocal, "alerta");
  assert.equal(q.local, "En Ucayali: 1 río en alerta según ANA.");
});

test("el resto del país: el aviso en parte nombra su departamento sin repetirlo", () => {
  const filas = [AREA("emergencia", { cobertura: 0.1, en_capital: false, zona: "Piura" }), AREA("aviso", { cobertura: 1, en_capital: true, zona: "Piura" })];
  const p = frasesEstado(filas, "Cajamarca", COB, false, OPC);
  assert.equal(p.pais, "En el resto del país: aviso rojo de SENAMHI por lluvias en parte de Piura.");
  assert.equal(p.cuantasFuera, 1);
  assert.equal(p.nivelPais, "aviso");
  // rojo entero en otro departamento: el aviso es rojo sin más
  const q = frasesEstado([...filas, AREA("emergencia", { cobertura: 0.5, en_capital: true, zona: "Tumbes" })], "Cajamarca", COB, false, OPC);
  assert.equal(q.pais, "En el resto del país: aviso rojo de SENAMHI por lluvias (2 departamentos).");
  assert.equal(q.cuantasTotal, 1);
  assert.equal(q.nivelPais, "emergencia");
});

test("agruparAvisos y etiquetaAviso: uno por referencia, con su color oficial y lo que cuenta", () => {
  const g = agruparAvisos([AREA("aviso", { cobertura: 0.9, en_capital: true }), AREA("emergencia", { cobertura: 0.08, en_capital: false }), HIDRO], "aviso");
  assert.equal(g.length, 1);
  assert.deepEqual([g[0].nivel, g[0].nivelEfectivo, g[0].color, g[0].parcial, g[0].cobertura, g[0].enCapital], ["emergencia", "aviso", "rojo", true, 0.08, false]);
  assert.deepEqual(g[0].zonasPico, ["Arequipa"]);
  assert.equal(etiquetaAviso(g[0]), "Aviso rojo en parte");
  assert.equal(etiquetaAviso({ ...g[0], nivelEfectivo: "alerta" }), "Aviso naranja");
  assert.equal(etiquetaAviso({ ...g[0], parcial: false, nivelEfectivo: "emergencia" }), "Aviso rojo");
  const [h] = agruparAvisos([HIDRO], "aviso_hidro");
  assert.deepEqual([h.tipo, h.color, h.rio, etiquetaAviso(h)], ["aviso_hidro", "naranja", "Pachitea", "Aviso hidrológico naranja"]);
});

// Previsión: lo que viene no cuenta para el nivel de ahora (titular.py _prevision)
const DOMINGO = Date.parse("2026-10-18T05:00:00Z"); // 00:00 del domingo 18 en Lima
const VIERNES = Date.parse("2026-10-16T15:00:00Z");
const PROX = (nivel = "emergencia", { desde = DOMINGO, cobertura = 0.1, en_capital = false, referencia = "SENAMHI aviso 522", zona = "Cajamarca" } = {}) => ({
  tipo: "aviso",
  referencia,
  zona,
  nivel,
  detalle: "Lluvias de fuerte intensidad en la sierra norte, del 16 al 18 oct",
  desde: new Date(desde).toISOString(),
  hasta: new Date(desde + 86_400_000).toISOString(),
  cobertura,
  en_capital,
});

test("previsión: el día que viene de un aviso que sube el nivel, con la frase del titular y del push", () => {
  const p = previsionDe([PROX()], "Cajamarca", "normal", VIERNES);
  assert.deepEqual(
    [p.texto, p.nivel, p.nivelOficial, p.clave, p.diaTexto, p.dia, p.parcial],
    ["SENAMHI prevé lluvias de nivel rojo el domingo 18 en parte de Cajamarca", "aviso", "emergencia", "SENAMHI aviso 522|2026-10-18|aviso", "domingo 18", "2026-10-18", true]
  );
  assert.equal(p.detalle, "Lluvias de fuerte intensidad en la sierra norte, del 16 al 18 oct");
  // que sube a emergencia
  const q = previsionDe([PROX("emergencia", { en_capital: true })], "Cajamarca", "aviso", VIERNES);
  assert.deepEqual([q.nivel, q.color, q.parcial, q.texto], ["emergencia", "rojo", false, "SENAMHI prevé lluvias de nivel rojo el domingo 18"]);
  // naranja entero con rojo en parte
  const r = previsionDe([PROX("alerta", { en_capital: true }), PROX("emergencia")], "Cajamarca", "normal", VIERNES);
  assert.deepEqual([r.nivel, r.texto], ["alerta", "SENAMHI prevé lluvias de nivel naranja el domingo 18 (rojo en parte de Cajamarca)"]);
  // no si no sube el nivel, ni de otro departamento, ni lo que ya empezó
  assert.equal(previsionDe([PROX("alerta", { en_capital: true })], "Cajamarca", "alerta", VIERNES), null);
  assert.equal(previsionDe([PROX()], "Cajamarca", "aviso", VIERNES), null); // rojo en parte = aviso
  assert.equal(previsionDe([PROX("emergencia", { en_capital: true, zona: "Piura" })], "Cajamarca", "normal", VIERNES), null);
  assert.equal(previsionDe([PROX("emergencia", { desde: VIERNES - 3_600_000, en_capital: true })], "Cajamarca", "normal", VIERNES), null);
  assert.equal(previsionDe(null, "Cajamarca", "normal", VIERNES), null);
  // el más alto y, a igual nivel, el más cercano
  const s = previsionDe(
    [
      PROX("alerta", { en_capital: true, referencia: "SENAMHI aviso 530" }),
      PROX("emergencia", { desde: DOMINGO + 86_400_000, en_capital: true }),
      PROX("emergencia", { desde: DOMINGO - 86_400_000, en_capital: true }),
    ],
    "Cajamarca",
    "normal",
    VIERNES
  );
  assert.deepEqual([s.diaTexto, s.nivel, s.clave], ["sábado 17", "emergencia", "SENAMHI aviso 522|2026-10-17|emergencia"]);
});

// ---------------------------------------------------------------------------------------
// Ríos de ANA que mandaron teléfonos con la app SIFEC (alertas del relevo comunitario, con la marca de
// backend/ingesta/guardar.py DETALLE_COMUNIDAD al final del detalle): como titular.py, nunca "según ANA" a secas
// ---------------------------------------------------------------------------------------
import { DETALLE_TELEFONOS, SEGUN_TELEFONOS } from "./lenguaje.js";

test("ríos de ANA que mandaron teléfonos con la app SIFEC: se dice quién leyó la lectura", () => {
  const tel = { ...ATALAYA, detalle: `${ATALAYA.detalle}${DETALLE_TELEFONOS}` };
  const km = Math.round(haversineKm(ATALAYA.lat, ATALAYA.lon, -8.3791, -74.5539));
  const p = frasesEstado([tel], "Ucayali", COB, false, OPC);
  // la fuente va al final: "leyeron de ANA en Atalaya" diría que los teléfonos estaban en Atalaya
  assert.equal(p.local, `En Ucayali: río Ucayali en alerta en Atalaya, a ${km} km de Pucallpa, ${SEGUN_TELEFONOS}.`);
  assert.equal(p.riosAqui[0].telefonos, true);
  const otro = { ...tel, referencia: "Puerto Breu (Yurúa)" };
  assert.equal(describir([tel, otro], "Ucayali"), `2 ríos en alerta en otras partes de Ucayali, ${SEGUN_TELEFONOS}`);
  // uno de los dos llegó desde teléfonos: en la duda, no se dice que SIFEC los leyó de ANA
  assert.equal(describir([ATALAYA, otro], "Ucayali"), `2 ríos en alerta en otras partes de Ucayali, ${SEGUN_TELEFONOS}`);
  const q = frasesEstado([{ ...tel, en_capital: true }], "Ucayali", COB, false, OPC);
  assert.equal(q.local, `En Ucayali: 1 río en alerta ${SEGUN_TELEFONOS}.`);
  // los muy bajos
  const bajos = frasesEstado([{ ...BAJOS[0], detalle: `${BAJOS[0].detalle}${DETALLE_TELEFONOS}` }, BAJOS[1]], "Loreto", COBERTURA);
  assert.equal(bajos.local, `En Loreto: 2 ríos muy bajos ${SEGUN_TELEFONOS}.`);
  assert.equal(bajos.bajosTelefonos, true);
  // ANA directo: como siempre, y sin la marca
  assert.equal("telefonos" in frasesEstado([ATALAYA], "Ucayali", COB, false, OPC).riosAqui[0], false);
  assert.equal(frasesEstado(BAJOS, "Loreto", COBERTURA).bajosTelefonos, false);
  assert.equal(frasesEstado(null, "Loreto").bajosTelefonos, false);
});
