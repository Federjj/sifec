import test from "node:test";
import assert from "node:assert/strict";
import {
  anaAtrasada,
  coberturaRios,
  edadHoras,
  estadoLector,
  fallasDeSalud,
  frescura,
  lecturaMasNueva,
  lectorFalla,
  lectorSinConfirmar,
  momentoLectura,
  saludDeLatidos,
} from "./salud.js";

// 18-12-2026 a las 19:55 de Lima (00:55 del 19 en UTC), como en el latido real de esa noche
const HOY = "2026-12-18";
const AHORA = Date.parse("2026-12-18T19:55:00-05:00");
const hace = (min) => new Date(AHORA - min * 60_000).toISOString();

const LATIDOS = [
  { servicio: "avisos", ts: hace(7), resumen: { fallas: ["tabla"] } },
  { servicio: "ingesta", ts: hace(7), resumen: { fallas: [] } },
  { servicio: "lluvia_nacional", ts: hace(2), resumen: { fallas: [] } },
  { servicio: "rios", ts: hace(7), resumen: { fallas: ["lista_rara"] } },
  { servicio: "pronostico", ts: hace(7), resumen: { fallas: ["pagina"] } },
  { servicio: "enfen", ts: hace(67), resumen: { fallas: [] } },
  { servicio: "push", ts: hace(1), resumen: {} },
];

test("saludDeLatidos: ok solo sin fallas y con el latido al día; desde si se sabe", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  assert.deepEqual(Object.keys(s).sort(), ["avisos", "enfen", "ingesta", "lluvia_nacional", "pronostico", "push", "rios"]);
  assert.equal(s.ingesta.ok, true);
  assert.equal(s.ingesta.desde, null);
  assert.equal(s.avisos.ok, false);
  assert.deepEqual(s.avisos.fallas, ["tabla"]);
  assert.equal(s.avisos.desde, null); // el worker todavía no escribe fallando_desde
  assert.equal(s.push.ok, true); // sin lista de fallas = sin fallas
  assert.equal(s.enfen.ok, true); // corre cada 6 h: 67 min no es viejo
  // la ingesta corre cada hora: 3 vueltas sin latido = vieja, y desde = su última vuelta
  const viejo = saludDeLatidos([{ servicio: "ingesta", ts: hace(200), resumen: { fallas: [] } }], AHORA).ingesta;
  assert.equal(viejo.viejo, true);
  assert.equal(viejo.ok, false);
  assert.equal(viejo.desde, hace(200));
  // lluvia_nacional corre cada 30 min: 100 min ya es viejo
  assert.equal(saludDeLatidos([{ servicio: "lluvia_nacional", ts: hace(100), resumen: {} }], AHORA).lluvia_nacional.viejo, true);
  // si el worker escribe fallando_desde, se usa
  const conDesde = saludDeLatidos([{ servicio: "avisos", ts: hace(5), resumen: { fallas: ["tabla"], fallando_desde: "2026-12-17T20:19:00Z" } }], AHORA);
  assert.equal(conDesde.avisos.desde, "2026-12-17T20:19:00Z");
  assert.deepEqual(saludDeLatidos(null, AHORA), {});
});

test("lectorFalla: solo las fallas de lo principal, o el latido viejo", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  assert.equal(lectorFalla(s, "avisos"), true);
  assert.equal(lectorFalla(s, "pronostico"), true);
  assert.equal(lectorFalla(s, "rios"), true);
  assert.equal(lectorFalla(s, "lluvia_nacional"), false);
  assert.equal(lectorFalla(s, "nowcast"), false); // sin latido no se afirma
  const parcial = saludDeLatidos([{ servicio: "rios", ts: hace(5), resumen: { fallas: ["detalle:123"] } }], AHORA);
  assert.equal(lectorFalla(parcial, "rios"), false);
});

test("estadoLector y lectorSinConfirmar: sin latido no se afirma ni la falla ni que se leyó bien", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  assert.equal(estadoLector(s, "avisos"), "falla");
  assert.equal(estadoLector(s, "lluvia_nacional"), "ok");
  assert.equal(estadoLector(s, "nowcast"), "desconocido");
  assert.equal(estadoLector(null, "avisos"), "desconocido"); // el latido aún no llegó o no se pudo consultar
  assert.equal(estadoLector({}, "avisos"), "desconocido");
  assert.equal(lectorSinConfirmar(s, "avisos"), true);
  assert.equal(lectorSinConfirmar(s, "lluvia_nacional"), false);
  assert.equal(lectorSinConfirmar(undefined, "avisos"), true);
  // lectorFalla sigue sin afirmar la falla cuando no se sabe
  assert.equal(lectorFalla(undefined, "avisos"), false);
});

// caudal_actual de esa noche, recortado: Cajamarca mide cada hora, Moquegua una vez al día (06:00)
const CAUDALES = [
  { estacion: "Mashcón", rio: "Mashcón", departamento: "Cajamarca", fecha: HOY, hora: "18:09", valor: 0.13, umbral_alerta: 14 },
  { estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", fecha: HOY, hora: "19:00", valor: 2.1, umbral_alerta: 30 },
  { estacion: "Sin umbral", rio: "X", departamento: "Cajamarca", fecha: HOY, hora: "19:30", valor: 5, umbral_alerta: null },
  { estacion: "Puente Montalvo", rio: "Moquegua", departamento: "Moquegua", fecha: HOY, hora: "06:00", valor: 0.4, umbral_alerta: 12 },
  { estacion: "Chujulay", rio: "Tambo", departamento: "Moquegua", fecha: "2026-12-17", hora: "06:00", valor: 3, umbral_alerta: 50 },
  { estacion: "Sin dato", rio: "Y", departamento: "Loreto", fecha: HOY, hora: "06:00", valor: null, umbral_alerta: 10 },
];

test("lecturas: fecha y hora de Perú, la más nueva del país o de un departamento", () => {
  assert.equal(momentoLectura(CAUDALES[0]), "2026-12-18T23:09:00.000Z");
  assert.equal(lecturaMasNueva(CAUDALES), "2026-12-19T00:30:00.000Z"); // la estación sin umbral también es un dato de ANA
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "Cajamarca", conUmbral: true }), "2026-12-19T00:00:00.000Z");
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "MOQUEGUA" }), "2026-12-18T11:00:00.000Z"); // compara sin tildes ni mayúsculas
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "Loreto" }), null); // sin valor no es lectura
  assert.equal(lecturaMasNueva([]), null);
  assert.equal(edadHoras("2026-12-18T11:00:00.000Z", AHORA), 13.9);
  assert.equal(edadHoras(null, AHORA), null);
  assert.deepEqual(frescura(null, AHORA), { ultima: null, edadH: null });
  assert.deepEqual(frescura("2026-12-19T00:00:00.000Z", AHORA), { ultima: "2026-12-19T00:00:00.000Z", edadH: 0.9 });
});

test("coberturaRios: conocidos, medidos (6 h) y con dato (30 h; 6 h con ANA atrasada)", () => {
  assert.deepEqual(coberturaRios(CAUDALES, "Cajamarca", { ahora: AHORA }), {
    conocidos: 2,
    medidos: 2,
    conDato: 2,
    ultima: "2026-12-19T00:00:00.000Z",
  });
  // Moquegua mide a las 06:00: a las 19:55 nada es de las últimas 6 h, pero el semáforo sí tiene el
  // dato de hoy; el de ayer a las 06:00 (38 h) ya no cuenta: esa estación no midió hoy
  const moq = coberturaRios(CAUDALES, "Moquegua", { ahora: AHORA });
  assert.deepEqual(moq, { conocidos: 2, medidos: 0, conDato: 1, ultima: "2026-12-18T11:00:00.000Z" });
  // con ANA atrasada la ventana baja a 6 h: sin dato
  assert.equal(coberturaRios(CAUDALES, "Moquegua", { ahora: AHORA, atrasada: true }).conDato, 0);
  // una estación con umbral pero sin valor se conoce, pero no tiene dato
  assert.deepEqual(coberturaRios(CAUDALES, "Loreto", { ahora: AHORA }), { conocidos: 1, medidos: 0, conDato: 0, ultima: null });
  assert.deepEqual(coberturaRios([], "Cajamarca", { ahora: AHORA }), { conocidos: 0, medidos: 0, conDato: 0, ultima: null });
  assert.equal(coberturaRios(CAUDALES, null, { ahora: AHORA }).conocidos, 0);
});

test("anaAtrasada: la falla de ANA se cree solo si no hay datos más nuevos (gana el dato)", () => {
  const conFalla = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["ana:2026-12-17", "ana:2026-12-18"] } }], AHORA);
  assert.equal(anaAtrasada(conFalla, hace(60), AHORA), false); // otro worker trajo datos hace 1 h
  assert.equal(anaAtrasada(conFalla, hace(240), AHORA), true);
  assert.equal(anaAtrasada(conFalla, null, AHORA), true); // ni una lectura (apagón de 2 semanas)
  // basta una falla de cualquier día (no solo la de hoy: pasada la medianoche la de ayer cuenta)
  const ayer = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["ana:2026-12-17"] } }], AHORA);
  assert.equal(anaAtrasada(ayer, hace(300), AHORA), true);
  // sin fallas: los datos viejos no son culpa de ANA
  assert.equal(anaAtrasada(saludDeLatidos(LATIDOS, AHORA), hace(300), AHORA), false);
  // el worker caído también deja de traer datos
  const caido = saludDeLatidos([{ servicio: "ingesta", ts: hace(300), resumen: { fallas: [] } }], AHORA);
  assert.equal(anaAtrasada(caido, hace(300), AHORA), true);
  assert.equal(anaAtrasada({}, null, AHORA), false); // sin latido no se afirma
});

test("fallasDeSalud: un mensaje por fuente, sin culpar a SENAMHI de lo que falla en SIFEC", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  const f = fallasDeSalud(s, { hoy: HOY });
  assert.deepEqual(
    f.map((x) => x.codigo),
    ["avisos", "rios", "pronostico"]
  );
  const ts = new Date(AHORA - 7 * 60_000);
  const hhmm = ts.toLocaleTimeString("es-PE", { timeZone: "America/Lima", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  assert.equal(f[0].texto, `SIFEC no pudo leer los avisos de SENAMHI en su última revisión (${hhmm}): puede haber avisos nuevos que no se muestran.`);
  assert.equal(f[0].fuente, "SENAMHI");
  assert.equal(f[1].texto, `SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión (${hhmm}): puede haber avisos de crecida que no se muestran.`);
  assert.equal(f[2].texto, `SIFEC no pudo leer el pronóstico nuevo de SENAMHI en su última revisión (${hhmm}).`);
  // con fallando_desde del worker: "desde"
  const desde = saludDeLatidos([{ servicio: "avisos", ts: hace(5), resumen: { fallas: ["tabla"], fallando_desde: "2026-12-17T23:09:00Z" } }], AHORA);
  assert.equal(fallasDeSalud(desde, { hoy: HOY })[0].texto, "SIFEC no pudo leer los avisos de SENAMHI desde ayer a las 18:09: puede haber avisos nuevos que no se muestran.");
});

test("fallasDeSalud: ANA solo con los datos atrasados, y dice de cuándo es la medición más nueva", () => {
  const s = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["ana:2026-12-17", "ana:2026-12-18", "senamhi:series:40/40"] } }], AHORA);
  const sinAtraso = fallasDeSalud(s, { anaUltima: hace(60), atrasada: false, hoy: HOY });
  assert.deepEqual(sinAtraso.map((x) => x.codigo), ["lluvia24h"]); // gana el dato: no hay aviso de ANA
  const apagon = fallasDeSalud(s, { anaUltima: "2026-12-02T01:21:00Z", atrasada: true, hoy: HOY });
  assert.equal(apagon[0].codigo, "ana");
  assert.equal(apagon[0].fuente, "ANA");
  assert.equal(apagon[0].texto, "ANA no respondió en la última actualización: la medición más nueva de sus ríos es del 1 dic.");
  assert.ok(apagon[0].texto.startsWith("ANA no respondió")); // así lo reconoce lib/zonaAhora.js
  assert.equal(apagon[1].texto, "SENAMHI no respondió en la última actualización: la lluvia de las últimas 24 h puede estar atrasada.");
  assert.equal(fallasDeSalud(s, { anaUltima: null, atrasada: true, hoy: HOY })[0].texto, "ANA no respondió en la última actualización: los ríos pueden estar atrasados.");
  // series parciales (2 de 40) no se avisan
  const parcial = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["senamhi:series:2/40"] } }], AHORA);
  assert.deepEqual(fallasDeSalud(parcial, { hoy: HOY }), []);
  const lluvia = saludDeLatidos([{ servicio: "lluvia_nacional", ts: hace(5), resumen: { fallas: ["umbrales"] } }], AHORA);
  assert.equal(fallasDeSalud(lluvia, { hoy: HOY })[0].codigo, "lluvia_hora");
});

test("fallasDeSalud: el worker caído da un solo mensaje; una sola tarea vieja, el suyo", () => {
  const caido = saludDeLatidos(
    [
      { servicio: "ingesta", ts: hace(300), resumen: { fallas: ["ana:2026-12-18"] } },
      { servicio: "avisos", ts: hace(298), resumen: { fallas: ["tabla"] } },
      { servicio: "lluvia_nacional", ts: hace(296), resumen: { fallas: [] } },
    ],
    AHORA
  );
  const f = fallasDeSalud(caido, { atrasada: true, anaUltima: hace(320), hoy: HOY });
  assert.equal(f.length, 1); // ni ANA ni la tabla de avisos: sus fallas son de hace 5 h
  assert.equal(f[0].codigo, "sifec");
  assert.equal(f[0].texto, "SIFEC no actualiza sus datos desde las 14:59: lo que ves puede estar atrasado.");
  const unaVieja = saludDeLatidos([...LATIDOS.filter((l) => l.servicio !== "avisos"), { servicio: "avisos", ts: hace(200), resumen: { fallas: [] } }], AHORA);
  const g = fallasDeSalud(unaVieja, { hoy: HOY });
  assert.equal(g[0].codigo, "viejo");
  assert.equal(g[0].fuente, "SIFEC");
  assert.equal(g[0].texto, "SIFEC no revisa los avisos de SENAMHI desde las 16:35: puede haber avisos nuevos que no se muestran.");
  assert.deepEqual(fallasDeSalud(null), []);
});
