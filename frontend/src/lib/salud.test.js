import test from "node:test";
import assert from "node:assert/strict";
import {
  anaAtrasada,
  anaCorteLargo,
  anaDelPais,
  anaEnCorteLargo,
  caudalesNoLlegan,
  capturaMasNueva,
  CADENCIA_MIN,
  FUENTE_COMUNIDAD,
  NOTA_COMUNIDAD,
  RELEVO_VIEJO_H,
  SIN_TELEFONOS,
  VENTANA_CON_DATO_H,
  VENTANA_MEDIDOS_H,
  coberturaRios,
  corteLargoZona,
  deNivelBajo,
  edadHoras,
  estadoLector,
  fallasDeSalud,
  faltanTelefonos,
  frescura,
  hoyVacio,
  lecturaMasNueva,
  lectorAnaConocido,
  lectorFalla,
  lectorSinAna,
  lectorSinConfirmar,
  momentoLectura,
  notaCaudalesComunidad,
  relevoAlDia,
  relevoComunidad,
  relevoDetenido,
  saludDeLatidos,
  textoCorteLargo,
  textoFalla,
  textoUmbrales,
  tsRelevo,
  ultimaLecturaPais,
  umbralesPorRevisar,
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

test("saludDeLatidos: fallando_desde por parte (objeto o lista) da el más viejo, como la app", () => {
  const latido = (fallando_desde) => [{ servicio: "avisos", ts: hace(5), resumen: { fallas: ["tabla"], fallando_desde } }];
  const porParte = { tabla: "2026-12-18T13:00:00Z", lluvia24h: "2026-12-17T20:19:00Z", otra: null };
  assert.equal(saludDeLatidos(latido(porParte), AHORA).avisos.desde, "2026-12-17T20:19:00Z");
  assert.equal(saludDeLatidos(latido(["2026-12-18T13:00:00Z", "2026-12-18T02:00:00Z"]), AHORA).avisos.desde, "2026-12-18T02:00:00Z");
  // lo que no es una fecha no se dice ("desde el NaN")
  assert.equal(saludDeLatidos(latido({ tabla: "ayer" }), AHORA).avisos.desde, null);
  assert.equal(saludDeLatidos(latido({}), AHORA).avisos.desde, null);
  // con el latido viejo y sin fallando_desde, la hora de su última vuelta
  const viejo = saludDeLatidos([{ servicio: "avisos", ts: hace(200), resumen: { fallas: [], fallando_desde: {} } }], AHORA);
  assert.equal(viejo.avisos.desde, hace(200));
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
  // sin las tablas (migración pendiente) tampoco se leyó nada (backend/ingesta/titular.py)
  const migracion = saludDeLatidos(
    ["avisos", "rios", "hidrometria"].map((servicio) => ({ servicio, ts: hace(5), resumen: { fallas: ["migracion"] } })),
    AHORA
  );
  assert.equal(lectorFalla(migracion, "avisos"), true);
  assert.equal(lectorFalla(migracion, "rios"), true);
  assert.equal(lectorFalla(migracion, "hidrometria"), true);
  // la red hidrométrica sin la lista de estaciones sí falla; sin los valores de la hora, no (los niveles valen)
  const hidro = (fallas) => saludDeLatidos([{ servicio: "hidrometria", ts: hace(5), resumen: { fallas } }], AHORA);
  assert.equal(lectorFalla(hidro(["estaciones"]), "hidrometria"), true);
  assert.equal(lectorFalla(hidro(["reporte", "nivel"]), "hidrometria"), false);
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

// caudal_actual de esa noche, recortado: Cajamarca mide cada hora, Moquegua una vez al día (06:00) y
// Loreto tiene una estación sin dato y otra de nivel bajo (Enapu: emergencia 105 bajo alerta 106)
const ENAPU = { estacion: "Enapu", rio: "Amazonas", departamento: "Loreto", fecha: HOY, hora: "06:00", valor: 108.2, umbral_alerta: 106, umbral_emergencia: 105 };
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
  assert.equal(lecturaMasNueva(CAUDALES), "2026-12-19T00:30:00.000Z"); // sin conUmbral, también la estación sin umbral
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "Cajamarca", conUmbral: true }), "2026-12-19T00:00:00.000Z");
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "MOQUEGUA" }), "2026-12-18T11:00:00.000Z"); // compara sin tildes ni mayúsculas
  assert.equal(lecturaMasNueva(CAUDALES, { depto: "Loreto" }), null); // sin valor no es lectura
  assert.equal(lecturaMasNueva([]), null);
  assert.equal(edadHoras("2026-12-18T11:00:00.000Z", AHORA), 13.9);
  assert.equal(edadHoras(null, AHORA), null);
  assert.deepEqual(frescura(null, AHORA), { ultima: null, edadH: null });
  assert.deepEqual(frescura("2026-12-19T00:00:00.000Z", AHORA), { ultima: "2026-12-19T00:00:00.000Z", edadH: 0.9 });
});

test("coberturaRios: conocidos, medidos (3 h) y con dato (30 h; 3 h con ANA atrasada)", () => {
  assert.equal(VENTANA_CON_DATO_H, 30); // la del backend (titular.py DIARIA_H)
  assert.equal(VENTANA_MEDIDOS_H, 3); // la del titular con ANA caída (titular.py FRESCO_H)
  assert.deepEqual(coberturaRios(CAUDALES, "Cajamarca", { ahora: AHORA }), {
    conocidos: 2,
    medidos: 2,
    conDato: 2,
    bajas: 0,
    ultima: "2026-12-19T00:00:00.000Z",
    bajasConocidas: 0,
    ultimaBajas: null,
  });
  // Moquegua mide a las 06:00: a las 19:55 nada es de las últimas 3 h, pero el semáforo sí tiene el
  // dato de hoy; el de ayer a las 06:00 (38 h) ya no cuenta: esa estación no midió hoy
  const moq = coberturaRios(CAUDALES, "Moquegua", { ahora: AHORA });
  assert.deepEqual(moq, { conocidos: 2, medidos: 0, conDato: 1, bajas: 0, ultima: "2026-12-18T11:00:00.000Z", bajasConocidas: 0, ultimaBajas: null });
  // con ANA atrasada la ventana baja a 3 h: sin dato
  assert.equal(coberturaRios(CAUDALES, "Moquegua", { ahora: AHORA, atrasada: true }).conDato, 0);
  // una lectura de las 15:55 (4 h): con dato, pero no medida; con ANA atrasada (con la ventana de 6 h sí contaba), sin dato
  const de4h = [{ estacion: "Mashcón", rio: "Mashcón", departamento: "Cajamarca", fecha: HOY, hora: "15:55", valor: 0.13, umbral_alerta: 14 }];
  assert.deepEqual(coberturaRios(de4h, "Cajamarca", { ahora: AHORA }), { conocidos: 1, medidos: 0, conDato: 1, bajas: 0, ultima: "2026-12-18T20:55:00.000Z", bajasConocidas: 0, ultimaBajas: null });
  assert.equal(coberturaRios(de4h, "Cajamarca", { ahora: AHORA, atrasada: true }).conDato, 0);
  // la lectura de hoy a las 06:00 sigue valiendo mañana después de las 06:00, mientras llega la de
  // mañana (30 h: hasta las 12:00), ya no a las 12:01
  const manana = (hhmm) => Date.parse(`2026-12-19T${hhmm}:00-05:00`);
  assert.equal(coberturaRios(CAUDALES, "Moquegua", { ahora: manana("06:01") }).conDato, 1);
  assert.equal(coberturaRios(CAUDALES, "Moquegua", { ahora: manana("11:59") }).conDato, 1);
  assert.equal(coberturaRios(CAUDALES, "Moquegua", { ahora: manana("12:01") }).conDato, 0);
  // una estación con umbral pero sin valor se conoce, pero no tiene dato
  assert.deepEqual(coberturaRios(CAUDALES, "Loreto", { ahora: AHORA }), { conocidos: 1, medidos: 0, conDato: 0, bajas: 0, ultima: null, bajasConocidas: 0, ultimaBajas: null });
  assert.deepEqual(coberturaRios([], "Cajamarca", { ahora: AHORA }), { conocidos: 0, medidos: 0, conDato: 0, bajas: 0, ultima: null, bajasConocidas: 0, ultimaBajas: null });
  assert.equal(coberturaRios(CAUDALES, null, { ahora: AHORA }).conocidos, 0);
});

test("coberturaRios: una estación de nivel bajo (Enapu) no es cobertura de crecida", () => {
  assert.equal(deNivelBajo(ENAPU), true);
  assert.equal(deNivelBajo(CAUDALES[0]), false); // sin nivel de emergencia
  assert.equal(deNivelBajo({ umbral_alerta: 10, umbral_emergencia: 12 }), false);
  assert.equal(deNivelBajo({ umbral_alerta: "106", umbral_emergencia: "105" }), true);
  // medida hace 14 h: no se conoce ni cuenta como dato; queda en `bajas` (la zona solo tiene nivel bajo)
  const loreto = coberturaRios([...CAUDALES, ENAPU], "Loreto", { ahora: AHORA });
  assert.deepEqual(loreto, { conocidos: 1, medidos: 0, conDato: 0, bajas: 1, ultima: null, bajasConocidas: 1, ultimaBajas: "2026-12-18T11:00:00.000Z" });
  // con ANA atrasada (3 h) ya no midió en la ventana, pero se conoce: ANA no envía, no es una zona sin ríos
  assert.deepEqual(coberturaRios([ENAPU], "Loreto", { ahora: AHORA, atrasada: true }), {
    conocidos: 0,
    medidos: 0,
    conDato: 0,
    bajas: 0,
    ultima: null,
    bajasConocidas: 1,
    ultimaBajas: "2026-12-18T11:00:00.000Z",
  });
  // con una de crecida medida, cuenta solo esa
  const tamshiyacu = { ...ENAPU, estacion: "Tamshiyacu", umbral_alerta: 114, umbral_emergencia: 116, hora: "18:00" };
  assert.deepEqual(coberturaRios([ENAPU, tamshiyacu], "Loreto", { ahora: AHORA }), {
    conocidos: 1,
    medidos: 1,
    conDato: 1,
    bajas: 1,
    ultima: "2026-12-18T23:00:00.000Z",
    bajasConocidas: 1,
    ultimaBajas: "2026-12-18T11:00:00.000Z",
  });
});

test("anaAtrasada: la falla de ANA se cree solo si no hay datos más nuevos (gana el dato)", () => {
  const conFalla = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["ana:2026-12-17", "ana:2026-12-18"] } }], AHORA);
  assert.equal(anaAtrasada(conFalla, hace(60), AHORA), false); // otro worker trajo datos hace 1 h
  assert.equal(anaAtrasada(conFalla, hace(240), AHORA), true);
  assert.equal(anaAtrasada(conFalla, null, AHORA), true); // ni una lectura (apagón de 2 semanas)
  // basta una falla de cualquier día (no solo la de hoy: pasada la medianoche la de ayer cuenta)
  const ayer = saludDeLatidos([{ servicio: "ingesta", ts: hace(5), resumen: { fallas: ["ana:2026-12-17"] } }], AHORA);
  assert.equal(anaAtrasada(ayer, hace(300), AHORA), true);
  // sin fallas, pero sin nada nuevo de ANA en más de 3 h: atrasada, como titular.py ana_caida (de quién es la
  // falla lo dice fallasDeSalud)
  assert.equal(anaAtrasada(saludDeLatidos(LATIDOS, AHORA), hace(300), AHORA), true);
  assert.equal(anaAtrasada(saludDeLatidos(LATIDOS, AHORA), hace(170), AHORA), false);
  // el worker caído también deja de traer datos
  const caido = saludDeLatidos([{ servicio: "ingesta", ts: hace(300), resumen: { fallas: [] } }], AHORA);
  assert.equal(anaAtrasada(caido, hace(300), AHORA), true);
  // sin latido decide igual la hora (titular.py ana_caida no mira el latido): antes, sin el de la ingesta ni
  // el del relevo, una lectura de hace 5 h seguía valiendo 30 h y daba la calma
  assert.equal(anaAtrasada({}, null, AHORA), true);
  assert.equal(anaAtrasada({}, hace(300), AHORA), true);
  assert.equal(anaAtrasada({}, hace(60), AHORA), false);
  assert.equal(anaAtrasada(saludDeLatidos(LATIDOS.filter((l) => l.servicio !== "ingesta"), AHORA), hace(300), AHORA), true);
});

test("anaAtrasada sin latido (no llegó, su consulta falló o todavía carga): decide la hora y nadie carga con la culpa", () => {
  // usePanorama: saludDeLatidos(latido ?? []) con la consulta fallida (null) o cargando (undefined); o filas sin
  // la ingesta ni el relevo (solo las tareas de SENAMHI)
  const sinLatido = {
    ausente: saludDeLatidos([], AHORA),
    soloSenamhi: saludDeLatidos(LATIDOS.filter((l) => l.servicio !== "ingesta"), AHORA),
    conError: saludDeLatidos(null ?? [], AHORA),
    cargando: saludDeLatidos(undefined ?? [], AHORA),
  };
  // una estación de Cajamarca con nivel de alerta medida hace `h` horas: la lectura más nueva del país
  const caj = (h) => {
    const iso = new Date(AHORA - h * 3_600_000).toISOString();
    const [fecha, hora] = new Date(Date.parse(iso) - 5 * 3_600_000).toISOString().slice(0, 16).split("T");
    return { estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", fecha, hora, valor: 2.1, umbral_alerta: 30 };
  };
  const esperado = {
    2: { atrasada: false, conDato: 1, larga: false },
    7: { atrasada: true, conDato: 0, larga: false }, // antes: al día (30 h) y la calma
    40: { atrasada: true, conDato: 0, larga: true }, // antes: al día y la calma; ahora, el corte largo
  };
  for (const [nombre, salud] of Object.entries(sinLatido)) {
    // los textos de la web lo dicen sin culpar a nadie (lib/zonaAhora.js "no llegan datos nuevos de ANA")
    assert.equal(lectorAnaConocido(salud), false, nombre);
    for (const [h, e] of Object.entries(esperado)) {
      const c = caj(Number(h));
      const ultimaPais = ultimaLecturaPais([c]);
      assert.equal(ultimaPais, momentoLectura(c));
      const atrasada = anaAtrasada(salud, ultimaPais, AHORA);
      assert.equal(atrasada, e.atrasada, `${nombre} ${h} h`);
      assert.equal(coberturaRios([c], "Cajamarca", { ahora: AHORA, atrasada }).conDato, e.conDato, `${nombre} ${h} h`);
      assert.equal(anaEnCorteLargo(salud, { ultimaPais, atrasada, ahora: AHORA }), e.larga, `${nombre} ${h} h`);
      // sin latido no se sabe de quién es la falla: ni "ANA no respondió" ni "SIFEC no actualiza los ríos"
      const fallas = fallasDeSalud(salud, { anaUltima: ultimaPais, atrasada, hoy: HOY, conDia: true, ahora: AHORA });
      assert.ok(!fallas.some((f) => ["ana", "relevo", "viejo", "sifec"].includes(f.codigo)), `${nombre} ${h} h`);
    }
  }
  // con el latido de la ingesta o del relevo, sí se sabe quién lee ANA (y el texto lo dice fallasDeSalud)
  assert.equal(lectorAnaConocido(saludDeLatidos(LATIDOS, AHORA)), true);
  assert.equal(lectorAnaConocido(saludDeLatidos([{ servicio: "ana", ts: hace(30), resumen: { fallas: [] } }], AHORA)), true);
});

test("anaAtrasada: con el relevo de ANA al día y sin fallas, ANA sin nada nuevo en 3 h igual está atrasada", () => {
  // la ingesta de Railway no consulta ANA ni anota su falla mientras el relevo esté al día (relevo_ana.py)
  const alDia = saludDeLatidos([{ servicio: "ana", ts: hace(30), resumen: { fallas: [], caudal: 120 } }], AHORA);
  assert.equal(anaAtrasada(alDia, hace(240), AHORA), true);
  assert.equal(anaAtrasada(alDia, hace(60), AHORA), false);
  const conIngesta = saludDeLatidos(
    [
      { servicio: "ingesta", ts: hace(18), resumen: { fallas: [], caudal: null, ana: { relevo: "pc" } } },
      { servicio: "ana", ts: hace(30), resumen: { fallas: [], caudal: 120 } },
    ],
    AHORA
  );
  assert.equal(anaAtrasada(conIngesta, hace(7 * 60), AHORA), true);
  // y la ventana del semáforo pasa a 3 h: una lectura de hace 4 h ya no cubre el río
  const caj = { estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", fecha: "2026-12-18", hora: "15:55", valor: 2.1, umbral_alerta: 30 };
  assert.equal(coberturaRios([caj], "Cajamarca", { ahora: AHORA, atrasada: anaAtrasada(conIngesta, momentoLectura(caj), AHORA) }).conDato, 0);
});

test("anaAtrasada: con la edad exacta, como titular.py ana_caida (la redondeada daba 3,0 a las 3 h 2 min)", () => {
  const alDia = saludDeLatidos([{ servicio: "ana", ts: hace(30), resumen: { fallas: [], caudal: 120 } }], AHORA);
  const ingestaOk = saludDeLatidos([{ servicio: "ingesta", ts: hace(10), resumen: { fallas: [] } }], AHORA);
  for (const s of [alDia, ingestaOk]) {
    assert.equal(edadHoras(hace(182), AHORA), 3); // lo que se muestra sigue redondeado
    assert.equal(anaAtrasada(s, hace(182), AHORA), true); // 3 h 2 min: el servidor ya da sin_dato
    assert.equal(anaAtrasada(s, hace(180.5), AHORA), true);
    assert.equal(anaAtrasada(s, hace(180), AHORA), false); // 3 h justas: ana_caida pide más de 3 h
    assert.equal(anaAtrasada(s, hace(177), AHORA), false);
  }
});

test("ultimaLecturaPais: solo estaciones con nivel de alerta (titular.py SQL_ANA); el respaldo, si es anterior a caudal_actual", () => {
  const caj = { estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", fecha: HOY, hora: "12:55", valor: 2.1, umbral_alerta: 30 };
  const limaSinUmbral = { estacion: "Puente Huachipa", rio: "Rímac", departamento: "Lima", fecha: HOY, hora: "18:55", valor: 20, umbral_alerta: null };
  // Cajamarca medida hace 7 h y una estación sin nivel de alerta hace 1 h: la del país es la de hace 7 h
  assert.equal(ultimaLecturaPais([caj, limaSinUmbral]), momentoLectura(caj));
  const alDia = saludDeLatidos([{ servicio: "ana", ts: hace(30), resumen: { fallas: [], caudal: 120 } }], AHORA);
  assert.equal(anaAtrasada(alDia, ultimaLecturaPais([caj, limaSinUmbral]), AHORA), true); // antes: false (calma falsa)
  assert.equal(anaAtrasada(alDia, lecturaMasNueva([caj, limaSinUmbral]), AHORA), false);
  // sin ninguna con nivel de alerta en caudal_actual: el respaldo del historial, si es anterior a todo lo de caudal_actual
  assert.equal(ultimaLecturaPais([limaSinUmbral], "2026-12-16T15:00:00.000Z"), "2026-12-16T15:00:00.000Z");
  assert.equal(ultimaLecturaPais([], "2026-12-16T15:00:00.000Z"), "2026-12-16T15:00:00.000Z");
  // un respaldo igual o más nuevo que una lectura de caudal_actual es de una estación sin nivel de alerta: no dice nada
  assert.equal(ultimaLecturaPais([limaSinUmbral], momentoLectura(limaSinUmbral)), null);
  assert.equal(anaAtrasada(alDia, ultimaLecturaPais([limaSinUmbral], momentoLectura(limaSinUmbral)), AHORA), true);
  // con lecturas con nivel de alerta el respaldo no se usa; sin nada, null
  assert.equal(ultimaLecturaPais([caj], "2026-12-18T19:00:00.000Z"), momentoLectura(caj));
  assert.equal(ultimaLecturaPais([]), null);
  assert.equal(ultimaLecturaPais(null, null), null);
});

test("anaDelPais: con caudal_actual vacío, mientras llega la fecha del historial no se decide (antes, un instante con los textos de un corte corto)", () => {
  // producción el 22 dic: caudal_actual sin lecturas, la última del historial del 16 y la ingesta anotó que ANA no responde
  const salud = saludDeLatidos([{ servicio: "ingesta", ts: hace(20), resumen: { fallas: ["ana:2026-12-18"] } }], AHORA);
  const historial = "2026-12-16T15:00:00.000Z";
  const fallasAna = (r) => fallasDeSalud(salud, { anaUltima: r.ultima, atrasada: r.atrasada, hoy: HOY, ahora: AHORA }).filter((f) => f.codigo === "ana");
  // llegaron los caudales (vacíos) y la fecha del historial todavía no: se espera, como sin los caudales
  const esperando = anaDelPais([], { respaldo: undefined, ahora: AHORA });
  assert.deepEqual(esperando, { ultima: null, atrasada: false, esperando: true, error: false });
  assert.deepEqual(fallasAna(esperando), []); // antes: "ANA no respondió en la última actualización: los ríos pueden estar atrasados."
  // llegó: el corte largo, con su fecha
  const leida = anaDelPais([], { respaldo: historial, ahora: AHORA });
  assert.deepEqual(leida, { ultima: historial, atrasada: true, esperando: false, error: false });
  assert.equal(anaEnCorteLargo(salud, { ultimaPais: leida.ultima, atrasada: leida.atrasada, ahora: AHORA }), true);
  assert.deepEqual(fallasAna(leida).map((f) => f.texto), [textoCorteLargo(historial, HOY)]);
  // su consulta falló y no había una fecha de antes: no se sabe desde cuándo (un error de la consulta, no un corte corto)
  const fallida = anaDelPais([], { respaldo: undefined, errorRespaldo: true, ahora: AHORA });
  assert.deepEqual(fallida, { ultima: null, atrasada: false, esperando: false, error: true });
  assert.deepEqual(fallasAna(fallida), []);
  // con una fecha de antes, una consulta que falla después no la borra
  assert.deepEqual(anaDelPais([], { respaldo: historial, errorRespaldo: true, ahora: AHORA }), leida);
  // el historial sin ninguna lectura (null): ANA atrasada, sin fecha (como antes)
  assert.deepEqual(anaDelPais([], { respaldo: null, ahora: AHORA }), { ultima: null, atrasada: true, esperando: false, error: false });
  // sin los caudales no se decide nada (cargan o fallaron: usePanorama lo dice con riosCargando o errorRios)
  assert.deepEqual(anaDelPais(null, { ahora: AHORA }), { ultima: null, atrasada: false, esperando: false, error: false });
  // con una lectura con nivel de alerta en caudal_actual el historial no hace falta
  const caj = { estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", fecha: HOY, hora: "18:55", valor: 2.1, umbral_alerta: 30 };
  assert.deepEqual(anaDelPais([caj], { respaldo: undefined, ahora: AHORA }), { ultima: momentoLectura(caj), atrasada: false, esperando: false, error: false });
});

test("capturaMasNueva: cuándo llegó lo último de ANA, de las estaciones con nivel de alerta (titular.py ana_desde)", () => {
  const fila = (ts_captura, extra = {}) => ({ estacion: "X", valor: 1, umbral_alerta: 10, ts_captura, ...extra });
  assert.equal(capturaMasNueva([fila("2026-12-18T10:40:00Z"), fila("2026-12-18T11:40:00Z"), fila("2026-12-18T09:00:00Z")]), "2026-12-18T11:40:00Z");
  // sin valor o sin nivel de alerta no cuentan (como SQL_ANA)
  assert.equal(capturaMasNueva([fila("2026-12-18T10:40:00Z"), fila("2026-12-18T12:00:00Z", { valor: null }), fila("2026-12-18T12:30:00Z", { umbral_alerta: null })]), "2026-12-18T10:40:00Z");
  // filas sin la columna (la consulta de antes): no se sabe
  assert.equal(capturaMasNueva([{ estacion: "X", valor: 1, umbral_alerta: 10 }]), null);
  assert.equal(capturaMasNueva(null), null);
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
  // sin las tablas: lo mismo que sin la tabla de SENAMHI
  const migracion = saludDeLatidos(["avisos", "rios"].map((servicio) => ({ servicio, ts: hace(7), resumen: { fallas: ["migracion"] } })), AHORA);
  assert.deepEqual(fallasDeSalud(migracion, { hoy: HOY }).map((x) => x.codigo), ["avisos", "rios"]);
});

test("textoFalla: lo que dice la app (Salud.textoFalla) cuando un lector falla; nada si anda o no se sabe", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  const hhmm = new Date(AHORA - 7 * 60_000).toLocaleTimeString("es-PE", { timeZone: "America/Lima", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  assert.equal(textoFalla(s, "pronostico", { hoy: HOY }), `SIFEC no pudo leer el pronóstico de SENAMHI en su última revisión (${hhmm}).`);
  // los avisos dicen lo mismo que fallasDeSalud (la tarjeta de tu zona los junta sin repetir)
  assert.equal(textoFalla(s, "avisos", { hoy: HOY }), fallasDeSalud(s, { hoy: HOY })[0].texto);
  assert.equal(textoFalla(s, "lluvia_nacional", { hoy: HOY }), null);
  assert.equal(textoFalla(s, "nowcast", { hoy: HOY }), null); // sin latido no se afirma
  assert.equal(textoFalla(null, "avisos", { hoy: HOY }), null);
  const desde = saludDeLatidos([{ servicio: "pronostico", ts: hace(5), resumen: { fallas: ["pagina"], fallando_desde: "2026-12-18T13:00:00Z" } }], AHORA);
  assert.equal(textoFalla(desde, "pronostico", { hoy: HOY }), "SIFEC no pudo leer el pronóstico de SENAMHI desde las 08:00.");
  // la tarea detenida: "no revisa", desde su última vuelta
  const parada = saludDeLatidos([{ servicio: "pronostico", ts: hace(200), resumen: { fallas: [] } }], AHORA);
  assert.equal(textoFalla(parada, "pronostico", { hoy: HOY }), "SIFEC no revisa el pronóstico de SENAMHI desde las 16:35.");
  const hidro = saludDeLatidos([{ servicio: "hidrometria", ts: hace(5), resumen: { fallas: ["estaciones"], fallando_desde: "2026-12-18T23:00:00Z" } }], AHORA);
  assert.equal(textoFalla(hidro, "hidrometria", { hoy: HOY }), "SIFEC no pudo leer la red hidrométrica de SENAMHI desde las 18:00: las lecturas pueden estar atrasadas.");
});

test("conDia: la hora de la última revisión con el día, como la app (Tiempo.diaHora): (hoy 19:48)", () => {
  const s = saludDeLatidos(LATIDOS, AHORA);
  const hhmm = new Date(AHORA - 7 * 60_000).toLocaleTimeString("es-PE", { timeZone: "America/Lima", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  assert.equal(textoFalla(s, "pronostico", { hoy: HOY, conDia: true }), `SIFEC no pudo leer el pronóstico de SENAMHI en su última revisión (hoy ${hhmm}).`);
  const f = fallasDeSalud(s, { hoy: HOY, conDia: true });
  assert.equal(f[0].texto, `SIFEC no pudo leer los avisos de SENAMHI en su última revisión (hoy ${hhmm}): puede haber avisos nuevos que no se muestran.`);
  assert.equal(f[1].texto, `SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión (hoy ${hhmm}): puede haber avisos de crecida que no se muestran.`);
  assert.equal(f[2].texto, `SIFEC no pudo leer el pronóstico nuevo de SENAMHI en su última revisión (hoy ${hhmm}).`);
  // los avisos siguen diciendo lo mismo que textoFalla
  assert.equal(textoFalla(s, "avisos", { hoy: HOY, conDia: true }), f[0].texto);
  // pasada la medianoche, "ayer"
  const ayer = { avisos: { ts: "2026-12-18T04:50:00Z", ok: false, fallas: ["tabla"], desde: null, viejo: false } };
  assert.match(textoFalla(ayer, "avisos", { hoy: HOY, conDia: true }), /^SIFEC no pudo leer los avisos de SENAMHI en su última revisión \(ayer 23:50\):/);
  // con fallando_desde no cambia: "desde las 08:00"
  const desde = saludDeLatidos([{ servicio: "pronostico", ts: hace(5), resumen: { fallas: ["pagina"], fallando_desde: "2026-12-18T13:00:00Z" } }], AHORA);
  assert.equal(textoFalla(desde, "pronostico", { hoy: HOY, conDia: true }), "SIFEC no pudo leer el pronóstico de SENAMHI desde las 08:00.");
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

// El relevo de ANA (latido 'ana', backend/ingesta/relevo_ana.py): una PC en el Perú lee ANA cada hora porque
// el worker de Railway no llega a ANA. Mientras está al día, la ingesta no la consulta.
const relevo = (min, fallas = []) => ({ servicio: "ana", ts: hace(min), resumen: { fallas, caudal: fallas.length ? null : 120 } });
const ingesta = (min, fallas = []) => ({ servicio: "ingesta", ts: hace(min), resumen: { fallas } });

test("relevo de ANA: viejo a las 2 h, como el titular; detenido solo si todavía era el que leía ANA", () => {
  assert.equal(RELEVO_VIEJO_H, 2); // titular.py LATIDO_VIEJO_H
  assert.equal(saludDeLatidos([relevo(119)], AHORA).ana.viejo, false);
  assert.equal(saludDeLatidos([relevo(121)], AHORA).ana.viejo, true);
  assert.equal(saludDeLatidos([ingesta(121)], AHORA).ingesta.viejo, false); // la ingesta sigue con sus 3 vueltas
  assert.equal(relevoAlDia(saludDeLatidos([relevo(30)], AHORA)), true);
  assert.equal(relevoAlDia(saludDeLatidos([relevo(150)], AHORA)), false);
  assert.equal(relevoAlDia(saludDeLatidos(LATIDOS, AHORA)), false); // sin relevo
  const parado = saludDeLatidos([relevo(7 * 60)], AHORA);
  // lo último que llegó de ANA es de cuando corrió (o no llegó nada): lo leía él
  assert.equal(relevoDetenido(parado, hace(7 * 60)), true);
  assert.equal(relevoDetenido(parado, hace(8 * 60)), true);
  assert.equal(relevoDetenido(parado, null), true);
  // alguien trajo datos más de 2 h después de su última vuelta: ya no era el que leía
  assert.equal(relevoDetenido(parado, hace(60)), false);
  // al día, o sin relevo, no está detenido
  assert.equal(relevoDetenido(saludDeLatidos([relevo(30)], AHORA), null), false);
  assert.equal(relevoDetenido(saludDeLatidos(LATIDOS, AHORA), null), false);
});

test("fallasDeSalud: el relevo de ANA detenido es una falla de SIFEC, no de ANA", () => {
  // P1: la PC del Perú no escribe desde las 12:55 y la ingesta de Railway, que vuelve a consultar a ANA, no llega
  const s = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), relevo(7 * 60)], AHORA);
  const anaUltima = hace(7 * 60);
  const atrasada = anaAtrasada(s, anaUltima, AHORA);
  assert.equal(atrasada, true);
  const f = fallasDeSalud(s, { anaUltima, atrasada, hoy: HOY });
  assert.deepEqual(
    f.map(({ servicio, codigo, fuente, texto }) => ({ servicio, codigo, fuente, texto })),
    [{ servicio: "ingesta", codigo: "relevo", fuente: "SIFEC", texto: "SIFEC no actualiza los ríos de ANA desde las 12:55." }]
  );
  // sin la falla de ANA: no "ANA no respondió" (así lo decía antes)
  assert.ok(!f.some((x) => x.texto.startsWith("ANA no respondió")));
  // con datos de hace 1 h (otro los trajo), nada
  assert.deepEqual(fallasDeSalud(s, { anaUltima: hace(60), atrasada: anaAtrasada(s, hace(60), AHORA), hoy: HOY }), []);
});

test("fallasDeSalud: el relevo detenido dice desde cuándo llegó lo último de ANA (ts_captura, titular.py ana_desde)", () => {
  // ANA publicó la lectura de las 12:55 y el relevo la trajo a las 13:35, en su última vuelta
  const s = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), relevo(7 * 60 - 40)], AHORA);
  const f = fallasDeSalud(s, { anaUltima: hace(7 * 60), anaCaptura: hace(7 * 60 - 40), atrasada: true, hoy: HOY });
  assert.deepEqual(f.map((x) => [x.codigo, x.texto, x.desde]), [["relevo", "SIFEC no actualiza los ríos de ANA desde las 13:35.", hace(7 * 60 - 40)]]);
  // sin la captura (la consulta de antes), la hora de la lectura
  assert.equal(fallasDeSalud(s, { anaUltima: hace(7 * 60), atrasada: true, hoy: HOY })[0].texto, "SIFEC no actualiza los ríos de ANA desde las 12:55.");
  // la lectura de las 12:55 la trajo la ingesta a las 15:30, más de 2 h después de la última vuelta del relevo:
  // el relevo ya no era el que leía; la ingesta, que la lee ahora, dice que ANA no respondió
  const otro = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), relevo(7 * 60)], AHORA);
  const g = fallasDeSalud(otro, { anaUltima: hace(7 * 60), anaCaptura: hace(4 * 60 + 25), atrasada: true, hoy: HOY });
  assert.deepEqual(g.map((x) => x.codigo), ["ana"]);
});

test("fallasDeSalud: con el relevo al día, la ingesta detenida no deja los ríos de ANA sin actualizar", () => {
  // R1: el worker de Railway sin la ingesta desde las 11:55; los ríos los trajo el relevo hace 1 h
  const s = saludDeLatidos([...LATIDOS.filter((l) => l.servicio !== "ingesta"), ingesta(8 * 60), relevo(30)], AHORA);
  const r1 = fallasDeSalud(s, { anaUltima: hace(60), atrasada: anaAtrasada(s, hace(60), AHORA), hoy: HOY });
  const lluvia = r1.find((x) => x.servicio === "ingesta");
  assert.deepEqual([lluvia.codigo, lluvia.fuente, lluvia.texto], ["lluvia24h", "SIFEC", "SIFEC no actualiza la lluvia de las últimas 24 h desde las 11:55."]);
  assert.ok(!r1.some((x) => /ríos de ANA/.test(x.texto)));
  // el relevo al día sin fallas leyó ANA: la falla de la ingesta de Railway (que la consulta igual) no es de ANA
  const leyo = saludDeLatidos([ingesta(5, ["ana:2026-12-18"]), relevo(30)], AHORA);
  assert.deepEqual(fallasDeSalud(leyo, { anaUltima: hace(300), atrasada: true, hoy: HOY }), []);
  // el relevo al día no pudo leer ANA y la ingesta está detenida: ANA no respondió (al relevo)
  const sinAna = saludDeLatidos([ingesta(5 * 60), relevo(30, ["ana:2026-12-18"])], AHORA);
  const g = fallasDeSalud(sinAna, { anaUltima: hace(300), atrasada: anaAtrasada(sinAna, hace(300), AHORA), hoy: HOY });
  assert.deepEqual(g.map((x) => x.codigo), ["lluvia24h", "ana"]);
  assert.equal(g[1].texto, "ANA no respondió en la última actualización: la medición más nueva de sus ríos es de las 14:55.");
  assert.equal(g[1].ts, hace(30)); // la del relevo, que fue el que consultó
  // un relevo que se dejó de usar hace días no cuenta: la ingesta detenida sí deja los ríos sin actualizar
  const viejo = saludDeLatidos([ingesta(5 * 60), relevo(3 * 24 * 60)], AHORA);
  const h = fallasDeSalud(viejo, { anaUltima: hace(300), atrasada: true, hoy: HOY });
  assert.deepEqual(h.map((x) => [x.codigo, x.texto]), [["viejo", "SIFEC no actualiza los ríos de ANA desde las 14:55."]]);
});

test("anaCorteLargo: más de 30 h sin lecturas de ANA en el país (titular.py ana_larga); sin fecha, no", () => {
  assert.equal(VENTANA_CON_DATO_H, 30);
  assert.equal(anaCorteLargo(hace(29 * 60), AHORA), false);
  assert.equal(anaCorteLargo(hace(30 * 60), AHORA), false); // justo 30 h: todavía corto
  assert.equal(anaCorteLargo(hace(30 * 60 + 1), AHORA), true);
  assert.equal(anaCorteLargo("2026-12-02T01:21:00Z", AHORA), true);
  assert.equal(anaCorteLargo(null, AHORA), false); // sin ninguna lectura no se sabe desde cuándo
});

test("anaEnCorteLargo: solo si ANA está atrasada y la falla no es de SIFEC (relevo o ingesta detenidos)", () => {
  const larga = hace(30 * 60 + 1);
  const ana = saludDeLatidos([ingesta(5, ["ana:2026-12-18"])], AHORA);
  assert.equal(anaEnCorteLargo(ana, { ultimaPais: larga, atrasada: true, ahora: AHORA }), true);
  assert.equal(anaEnCorteLargo(ana, { ultimaPais: hace(30 * 60), atrasada: true, ahora: AHORA }), false);
  assert.equal(anaEnCorteLargo(ana, { ultimaPais: larga, atrasada: false, ahora: AHORA }), false);
  // el relevo al día sin nada nuevo: ANA no publica (no es de SIFEC)
  assert.equal(anaEnCorteLargo(saludDeLatidos([ingesta(5), relevo(30)], AHORA), { ultimaPais: larga, atrasada: true, ahora: AHORA }), true);
  // la ingesta detenida sin relevo al día, o el relevo detenido cuando era el que leía: los textos de SIFEC se quedan
  assert.equal(anaEnCorteLargo(saludDeLatidos([ingesta(5 * 60)], AHORA), { ultimaPais: larga, atrasada: true, ahora: AHORA }), false);
  const parado = saludDeLatidos([ingesta(5, ["ana:2026-12-18"]), relevo(31 * 60)], AHORA);
  assert.equal(anaEnCorteLargo(parado, { ultimaPais: larga, atrasada: true, ahora: AHORA }), false);
  assert.equal(anaEnCorteLargo(null, { ultimaPais: larga, atrasada: true, ahora: AHORA }), true);
});

test("textoCorteLargo: una sola fecha, la del país, sin la hora ni de quién es la falla (titular.py _falta_larga)", () => {
  assert.equal(textoCorteLargo("2026-12-19T05:00:00Z", "2026-12-22"), "Los caudales de ANA no llegan a SIFEC desde el 19 dic.");
  // en hora de Perú: las 23:00 del 18 en Lima son las 04:00 del 19 en UTC
  assert.equal(textoCorteLargo("2026-12-19T04:00:00Z", "2026-12-22"), "Los caudales de ANA no llegan a SIFEC desde el 18 dic.");
  // de otro año, con el año
  assert.equal(textoCorteLargo("2026-12-30T15:00:00Z", "2027-01-02"), "Los caudales de ANA no llegan a SIFEC desde el 30 dic 2026.");
  assert.equal(textoCorteLargo(null, "2026-12-22"), "Los caudales de ANA no llegan a SIFEC.");
  assert.equal(caudalesNoLlegan("2026-12-19T05:00:00Z", "2026-12-22"), "los caudales de ANA no llegan a SIFEC desde el 19 dic");
});

test("fallasDeSalud con `ahora`: el corte largo de ANA sin 'ANA no respondió'; hasta 30 h, el texto de siempre", () => {
  const s = saludDeLatidos([ingesta(5, ["ana:2026-12-18"])], AHORA);
  const con = (anaUltima) => fallasDeSalud(s, { anaUltima, atrasada: true, hoy: HOY, ahora: AHORA })[0];
  // 30 h justas: corto
  const corto = con(hace(30 * 60));
  assert.equal(corto.texto, "ANA no respondió en la última actualización: la medición más nueva de sus ríos es de ayer a las 13:55.");
  assert.equal(corto.larga, undefined);
  // 30 h y 1 min: largo, con la fecha del país
  const largo = con(hace(30 * 60 + 1));
  assert.deepEqual([largo.codigo, largo.fuente, largo.larga, largo.texto], ["ana", "ANA", true, "Los caudales de ANA no llegan a SIFEC desde el 17 dic."]);
  // sin `ahora`, como antes
  assert.equal(
    fallasDeSalud(s, { anaUltima: hace(31 * 60), atrasada: true, hoy: HOY })[0].texto,
    "ANA no respondió en la última actualización: la medición más nueva de sus ríos es de ayer a las 12:55."
  );
  // el relevo detenido sigue culpando a SIFEC aunque el corte sea largo
  const parado = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), relevo(31 * 60)], AHORA);
  const f = fallasDeSalud(parado, { anaUltima: hace(31 * 60), atrasada: true, hoy: HOY, ahora: AHORA });
  assert.deepEqual(f.map((x) => [x.codigo, x.texto]), [["relevo", "SIFEC no actualiza los ríos de ANA desde ayer a las 12:55."]]);
});

test("corteLargoZona: ANA llega al resto del país y la zona no publica hace más de 30 h (titular.py _falta_larga)", () => {
  // Cajamarca sin datos desde el 17 dic a las 09:00 (34 h 55 min antes de AHORA)
  const desde = "2026-12-17T14:00:00.000Z";
  assert.equal(corteLargoZona(desde, { ahora: AHORA }), true);
  assert.equal(corteLargoZona(hace(30 * 60), { ahora: AHORA }), false); // 30 h justas: corto
  assert.equal(corteLargoZona(hace(30 * 60 + 1), { ahora: AHORA }), true);
  // con ANA atrasada en todo el país manda el corte del país (anaEnCorteLargo); sin fecha no se sabe desde cuándo
  assert.equal(corteLargoZona(desde, { atrasada: true, ahora: AHORA }), false);
  assert.equal(corteLargoZona(null, { ahora: AHORA }), false);
  // su nota: con el departamento (ANA sí llega al resto del país) y la fecha de la zona
  assert.equal(textoCorteLargo(desde, HOY, "Cajamarca"), "En Cajamarca, los caudales de ANA no llegan a SIFEC desde el 17 dic.");
  assert.equal(textoCorteLargo(desde, HOY), "Los caudales de ANA no llegan a SIFEC desde el 17 dic.");
});

test("CADENCIA_MIN: el nowcast corre cada 5 min (backend/tareas.py): su latido está viejo pasados 15 min", () => {
  const nowcast = (min) => saludDeLatidos([{ servicio: "nowcast", ts: hace(min), resumen: { fallas: [] } }], AHORA).nowcast;
  assert.equal(CADENCIA_MIN.nowcast, 5);
  assert.equal(nowcast(14).viejo, false);
  assert.equal(nowcast(16).viejo, true); // antes (cada 10 min) recién a los 30
  assert.equal(nowcast(16).desde, hace(16));
});

test("lectorSinAna: solo quien anotó que ANA no respondió (titular.py _motivo_ana 'ANA no responde')", () => {
  const l = (extra = {}) => ({ ts: "2026-12-22T15:00:00Z", ok: true, fallas: [], desde: null, viejo: false, ...extra });
  const falla = l({ ok: false, fallas: ["ana:timeout"] });
  // sin latido, o con lectores que leyeron sin fallas de ANA: nadie la culpa
  assert.equal(lectorSinAna(null), null);
  assert.equal(lectorSinAna({}), null);
  assert.equal(lectorSinAna({ ingesta: l() }), null);
  assert.equal(lectorSinAna({ ingesta: l({ ok: false, fallas: ["senamhi:series:3/40"] }) }), null);
  assert.equal(lectorSinAna({ ana: l() }), null);
  // la ingesta al día lo anotó
  assert.equal(lectorSinAna({ ingesta: falla }), falla);
  // la ingesta detenida no cuenta (su anotación es de antes)
  assert.equal(lectorSinAna({ ingesta: { ...falla, viejo: true } }), null);
  // el relevo al día la leyó sin fallas: la ingesta de Railway que no llega a ANA no cuenta
  assert.equal(lectorSinAna({ ingesta: falla, ana: l() }), null);
  // el relevo al día lo anotó
  const relevo = l({ ok: false, fallas: ["ana:http 503"] });
  assert.equal(lectorSinAna({ ana: relevo }), relevo);
  // el relevo detenido no cuenta; la ingesta al día, sí
  assert.equal(lectorSinAna({ ana: { ...relevo, viejo: true } }), null);
  assert.equal(lectorSinAna({ ana: l({ viejo: true }), ingesta: falla }), falla);
  // como fallasDeSalud: la falla 'ana' sale con ANA atrasada y ese lector
  assert.deepEqual(fallasDeSalud({ ingesta: falla, ana: l() }, { anaUltima: "2026-12-22T09:00:00Z", atrasada: true, hoy: "2026-12-22" }), []);
  assert.deepEqual(fallasDeSalud({ ingesta: falla }, { anaUltima: "2026-12-22T09:00:00Z", atrasada: true, hoy: "2026-12-22" }).map((f) => f.codigo), ["ana"]);
});

// El relevo comunitario de ANA (backend/ingesta/relevo_comunidad.py): escribe el mismo latido 'ana', con
// resumen.fuente "comunidad", solo cuando pasó a la base los caudales de ANA que confirmaron los teléfonos con la
// app SIFEC en el Perú. Las reglas del latido son las del relevo (al día, detenido); cambian las palabras.
const comunidad = (min, fallas = []) => ({ servicio: "ana", ts: hace(min), resumen: { fallas, caudal: 120, fuente: "comunidad" } });
// el latido 'ana' del relevo comunitario con al_dia_en: lo último que mandaron dos redes distintas
const comunidadAlDia = (min, alDiaMin, fallas = []) => ({ ...comunidad(min, fallas), resumen: { ...comunidad(min, fallas).resumen, al_dia_en: hace(alDiaMin) } });
// el latido de la tarea del relevo comunitario ('ana_comunidad', cada 10 min): si hoy faltan teléfonos
const telefonos = (min = 5, sin = true) => ({ servicio: "ana_comunidad", ts: hace(min), resumen: { fallas: [], sin_telefonos: sin } });

test("saludDeLatidos: el latido 'ana' del relevo comunitario lleva su fuente; sin ella, como siempre", () => {
  assert.equal(FUENTE_COMUNIDAD, "comunidad"); // relevo_comunidad.py FUENTE
  const s = saludDeLatidos([comunidad(30), ingesta(5)], AHORA);
  assert.equal(s.ana.fuente, "comunidad");
  assert.equal(relevoComunidad(s), true);
  assert.equal(relevoAlDia(s), true);
  // viejo a las 2 h, como el del relevo (titular.py LATIDO_VIEJO_H)
  assert.equal(saludDeLatidos([comunidad(119)], AHORA).ana.viejo, false);
  assert.equal(saludDeLatidos([comunidad(121)], AHORA).ana.viejo, true);
  // la PC del Perú (sin fuente): la misma forma de siempre, y no es el relevo comunitario
  const pc = saludDeLatidos([relevo(30)], AHORA);
  assert.deepEqual(Object.keys(pc.ana).sort(), ["desde", "fallas", "ok", "ts", "viejo"]);
  assert.equal(relevoComunidad(pc), false);
  assert.equal(relevoComunidad(saludDeLatidos(LATIDOS, AHORA)), false);
  assert.equal(relevoComunidad(null), false);
  // una fuente que no es un texto no cuenta
  for (const fuente of [1, "", null, { nombre: "comunidad" }]) {
    assert.equal(saludDeLatidos([{ servicio: "ana", ts: hace(30), resumen: { fallas: [], fuente } }], AHORA).ana.fuente, undefined);
  }
});

test("saludDeLatidos: el relevo comunitario se mide desde su al_dia_en; la tarea dice si faltan teléfonos", () => {
  // escribió hace 10 min, pero lo último que mandaron dos redes es de hace 2 h y 1 min: viejo (antes, 2 h más)
  const s = saludDeLatidos([comunidadAlDia(10, 121)], AHORA);
  assert.equal(s.ana.viejo, true);
  assert.equal(s.ana.alDia, hace(121));
  assert.equal(s.ana.desde, hace(121));
  assert.equal(tsRelevo(s), hace(121));
  assert.equal(relevoAlDia(s), false);
  assert.equal(saludDeLatidos([comunidadAlDia(10, 119)], AHORA).ana.viejo, false);
  // sin zona horaria no se sabe a qué hora es: desde su corrida, como un latido de antes
  const sinZona = saludDeLatidos([{ ...comunidad(10), resumen: { ...comunidad(10).resumen, al_dia_en: "2026-12-18T10:00:00" } }], AHORA);
  assert.equal(sinZona.ana.alDia, undefined);
  assert.equal(sinZona.ana.viejo, false);
  assert.equal(tsRelevo(sinZona), hace(10));
  // el de la PC del Perú no la usa
  const pc = saludDeLatidos([{ ...relevo(10), resumen: { ...relevo(10).resumen, al_dia_en: hace(300) } }], AHORA);
  assert.equal(pc.ana.alDia, undefined);
  assert.equal(pc.ana.viejo, false);
  assert.equal(tsRelevo(null), null);
  // la tarea corre cada 10 min: vieja pasados 30, como su LATIDO_VIVO_MIN (relevo_comunidad.py)
  assert.equal(CADENCIA_MIN.ana_comunidad, 10);
  assert.equal(saludDeLatidos([telefonos(30)], AHORA).ana_comunidad.viejo, false);
  assert.equal(saludDeLatidos([telefonos(31)], AHORA).ana_comunidad.viejo, true);
  assert.equal(saludDeLatidos([telefonos()], AHORA).ana_comunidad.sinTelefonos, true);
  for (const sin of [false, "sí", 1, null]) {
    assert.equal(saludDeLatidos([telefonos(5, sin)], AHORA).ana_comunidad.sinTelefonos, false);
  }
});

test("faltanTelefonos: solo con el relevo comunitario y su tarea al día diciendo que faltan", () => {
  assert.equal(faltanTelefonos(saludDeLatidos([comunidad(7 * 60), telefonos()], AHORA)), true);
  for (const filas of [
    [comunidad(7 * 60)], // sin el latido de la tarea
    [comunidad(7 * 60), telefonos(31)], // la tarea no corre
    [comunidad(7 * 60), telefonos(5, false)], // el buzón se llenó o los teléfonos no coinciden
    [relevo(7 * 60), telefonos()], // la PC del Perú
    [telefonos()],
  ]) {
    assert.equal(faltanTelefonos(saludDeLatidos(filas, AHORA)), false);
  }
  assert.equal(faltanTelefonos(null), false);
});

// la tarea del relevo comunitario con más cosas en su resumen: el reporte de hoy más reciente vino vacío
// (hoy_vacio) o las estaciones a las que les llegan otros niveles de alerta (umbrales)
const telefonosCon = (min, resumen) => ({ servicio: "ana_comunidad", ts: hace(min), resumen: { fallas: [], sin_telefonos: false, ...resumen } });

test("hoyVacio: con el reporte de hoy vacío, el relevo comunitario que no está al día no culpa a nadie (titular.py _motivo_ana)", () => {
  // de madrugada ANA todavía no trae nada de hoy: la ingesta de Railway no llega a ANA y el relevo no escribe hace 3 h
  const s = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(3 * 60), telefonosCon(5, { hoy_vacio: true })], AHORA);
  assert.equal(s.ana_comunidad.hoyVacio, true);
  assert.equal(hoyVacio(s), true);
  assert.equal(relevoDetenido(s, hace(3 * 60)), false);
  assert.equal(lectorSinAna(s), null);
  // ni "SIFEC no actualiza...", ni "Ningún teléfono...", ni "ANA no respondió..." (antes, pasadas 2 h, SIFEC detenido)
  assert.deepEqual(fallasDeSalud(s, { anaUltima: hace(5 * 60), atrasada: true, hoy: HOY }), []);
  // con la tarea vieja, sin decirlo así o con la PC del Perú: como siempre
  for (const filas of [
    [comunidad(3 * 60), telefonosCon(31, { hoy_vacio: true })],
    [comunidad(3 * 60), telefonosCon(5, { hoy_vacio: "sí" })],
    [comunidad(3 * 60), telefonosCon(5, {})],
    [relevo(3 * 60), telefonosCon(5, { hoy_vacio: true })],
  ]) {
    const t = saludDeLatidos(filas, AHORA);
    assert.equal(hoyVacio(t), false);
    assert.equal(relevoDetenido(t, hace(3 * 60)), true);
  }
  assert.equal(hoyVacio(null), false);
});

test("fallasDeSalud: las estaciones a las que les llegan otros niveles de alerta se nombran (titular.py _falta_umbrales)", () => {
  // la tarea del relevo comunitario las deja sin dato hasta revisarlas: las mismas palabras del titular
  const s = saludDeLatidos([comunidad(20), telefonosCon(5, { fallas: ["umbrales"], umbrales: ["Biavo (Biavo)", 3, "Pucallpa (Ucayali)"] })], AHORA);
  assert.deepEqual(s.ana_comunidad.umbrales, ["Biavo (Biavo)", "Pucallpa (Ucayali)"]);
  assert.deepEqual(umbralesPorRevisar(s), ["Biavo (Biavo)", "Pucallpa (Ucayali)"]);
  assert.deepEqual(
    fallasDeSalud(s, { hoy: HOY }).map((x) => [x.servicio, x.codigo, x.fuente, x.texto]),
    [
      [
        "ana_comunidad",
        "umbrales",
        "SIFEC",
        "No sabemos cómo están las estaciones Biavo (río Biavo) y Pucallpa (río Ucayali): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos.",
      ],
    ]
  );
  assert.equal(
    textoUmbrales(["Biavo (Biavo)"]),
    "No sabemos cómo está la estación Biavo (río Biavo): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos."
  );
  assert.equal(
    textoUmbrales(["A (a)", "B", "C (c)"]),
    "No sabemos cómo están las estaciones A (río a), B y C (río c): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos."
  );
  // sin tecnicismos ni decir que ANA los cambió (SIFEC no lo pudo comprobar)
  assert.doesNotMatch(textoUmbrales(["Biavo (Biavo)"]), /umbral|relevo|\bIP\b|servidor|ANA cambi/i);
  // con la tarea vieja, sin la lista o sin su latido: nada
  for (const filas of [
    [comunidad(20), telefonosCon(31, { umbrales: ["Biavo (Biavo)"] })],
    [comunidad(20), telefonosCon(5, { umbrales: "Biavo (Biavo)" })],
    [comunidad(20), telefonosCon(5, {})],
    [comunidad(20)],
  ]) {
    const t = saludDeLatidos(filas, AHORA);
    assert.deepEqual(umbralesPorRevisar(t), []);
    assert.deepEqual(fallasDeSalud(t, { hoy: HOY }), []);
  }
  assert.deepEqual(umbralesPorRevisar(null), []);
});

test("fallasDeSalud: el relevo comunitario detenido por otra causa es una falla nuestra", () => {
  // la tarea no corre, o corre y no dice que falten teléfonos (el buzón se llenó, no coinciden): no se culpa a los teléfonos
  for (const extra of [[], [telefonos(31)], [telefonos(5, false)]]) {
    const s = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(7 * 60), ...extra], AHORA);
    assert.deepEqual(
      fallasDeSalud(s, { anaUltima: hace(7 * 60), atrasada: true, hoy: HOY }).map((x) => [x.codigo, x.texto, x.comunidad]),
      [["relevo", "SIFEC no actualiza los ríos de ANA desde las 12:55.", undefined]]
    );
  }
  // escribió hace 10 min pero lo último de dos redes es de hace 7 h: detenido desde entonces
  const alDia = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidadAlDia(10, 7 * 60), telefonos()], AHORA);
  assert.equal(relevoDetenido(alDia, hace(7 * 60)), true);
  assert.deepEqual(
    fallasDeSalud(alDia, { atrasada: true, hoy: HOY }).map((x) => [x.codigo, x.texto, x.desde]),
    [["relevo", "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 12:55.", hace(7 * 60)]]
  );
});

test("fallasDeSalud: el relevo comunitario detenido dice desde cuándo ningún teléfono confirma los caudales de ANA", () => {
  // los teléfonos confirmaron por última vez a las 12:55 y la ingesta de Railway, que vuelve a consultar a ANA, no
  // llega; la tarea del relevo comunitario dice que hoy faltan teléfonos
  const s = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(7 * 60), telefonos()], AHORA);
  const f = fallasDeSalud(s, { anaUltima: hace(7 * 60), atrasada: true, hoy: HOY });
  assert.deepEqual(
    f.map(({ servicio, codigo, texto, comunidad: c }) => ({ servicio, codigo, texto, comunidad: c })),
    [{ servicio: "ingesta", codigo: "relevo", texto: "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 12:55.", comunidad: true }]
  );
  assert.equal(SIN_TELEFONOS, "ningún teléfono con la app SIFEC confirma los caudales de ANA"); // titular.py SIN_TELEFONOS
  // nunca que la falla es de SIFEC, de una PC o de un relevo detenido, ni que ANA no respondió
  assert.ok(!f.some((x) => /SIFEC no|relevo|\bPC\b|ANA no respondió/.test(x.texto)));
  // la hora es la de lo último que llegó (ts_captura), como con el relevo
  const g = fallasDeSalud(saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(7 * 60 - 40), telefonos()], AHORA), {
    anaUltima: hace(7 * 60),
    anaCaptura: hace(7 * 60 - 40),
    atrasada: true,
    hoy: HOY,
  });
  assert.deepEqual(g.map((x) => [x.codigo, x.texto, x.desde]), [["relevo", "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 13:35.", hace(7 * 60 - 40)]]);
  // alguien trajo datos más de 2 h después (la ingesta lee ANA directo otra vez): ya no era el que los traía
  assert.deepEqual(fallasDeSalud(s, { anaUltima: hace(60), atrasada: anaAtrasada(s, hace(60), AHORA), hoy: HOY }), []);
  // en un corte largo, como el relevo detenido: no se dice como corte largo
  const largo = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(31 * 60), telefonos()], AHORA);
  assert.deepEqual(
    fallasDeSalud(largo, { anaUltima: hace(31 * 60), atrasada: true, hoy: HOY, ahora: AHORA }).map((x) => [x.codigo, x.texto]),
    [["relevo", "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde ayer a las 12:55."]]
  );
  assert.equal(anaEnCorteLargo(largo, { ultimaPais: hace(31 * 60), atrasada: true, ahora: AHORA }), false);
  // con la ingesta detenida también, los ríos son de los teléfonos: lo que deja de llegar es la lluvia de 24 h
  const ambos = saludDeLatidos([...LATIDOS.filter((l) => l.servicio !== "ingesta"), ingesta(8 * 60), comunidad(7 * 60), telefonos()], AHORA);
  assert.deepEqual(
    fallasDeSalud(ambos, { anaUltima: hace(7 * 60), atrasada: true, hoy: HOY }).filter((x) => x.servicio === "ingesta").map((x) => x.codigo),
    ["lluvia24h", "relevo"]
  );
  // la PC del Perú detenida: como hoy
  const pc = fallasDeSalud(saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), relevo(7 * 60)], AHORA), { anaUltima: hace(7 * 60), atrasada: true, hoy: HOY });
  assert.deepEqual(pc.map((x) => [x.codigo, x.texto, x.comunidad]), [["relevo", "SIFEC no actualiza los ríos de ANA desde las 12:55.", undefined]]);
});

test("lectorSinAna: con el relevo comunitario al día no se culpa a ANA (titular.py _motivo_ana)", () => {
  // sus fallas son fechas que no mandaron bastantes teléfonos, no que ANA no respondiera; la ingesta de Railway que
  // la consulta igual no llega a ANA
  const conFalla = saludDeLatidos([comunidad(30, ["ana:2026-12-17"]), ingesta(5, ["ana:2026-12-18"])], AHORA);
  assert.equal(lectorSinAna(conFalla), null);
  assert.deepEqual(fallasDeSalud(conFalla, { anaUltima: hace(300), atrasada: true, hoy: HOY, ahora: AHORA }), []);
  assert.equal(lectorSinAna(saludDeLatidos([comunidad(30), ingesta(5, ["ana:2026-12-18"])], AHORA)), null);
  // detenido no cuenta: la ingesta al día que anotó la falla de ANA, sí
  const viejo = saludDeLatidos([comunidad(3 * 24 * 60), ingesta(5, ["ana:2026-12-18"])], AHORA);
  assert.equal(lectorSinAna(viejo), viejo.ingesta);
  // la PC del Perú al día con la falla de ANA: como hoy
  const pc = saludDeLatidos([relevo(30, ["ana:2026-12-18"])], AHORA);
  assert.equal(lectorSinAna(pc), pc.ana);
});

test("notaCaudalesComunidad (la nota de Fuentes): de dónde llegan los caudales de ANA con el relevo comunitario; sin él, nada", () => {
  assert.equal(
    NOTA_COMUNIDAD,
    "Los caudales de ANA llegan desde teléfonos con la app SIFEC en el Perú: cada lectura se usa solo si llega igual desde al menos dos redes de internet distintas."
  );
  // se cuentan redes, no conexiones (dos teléfonos de la misma red son una), y sin tecnicismos
  assert.doesNotMatch(NOTA_COMUNIDAD, /relevo|\bPC\b|\bIP\b|servidor|conexi/i);
  // al día, con o sin fallas y aunque ANA no publique nada nuevo
  assert.equal(notaCaudalesComunidad(saludDeLatidos([comunidad(30)], AHORA)), NOTA_COMUNIDAD);
  assert.equal(notaCaudalesComunidad(saludDeLatidos([comunidad(30, ["ana:2026-12-17"])], AHORA), { llegoAna: hace(300), atrasada: true }), NOTA_COMUNIDAD);
  // detenido cuando todavía los traía, con ANA atrasada (lo que fallasDeSalud dice con "ningún teléfono..."): la
  // nota dice de qué teléfonos se habla
  const parado = saludDeLatidos([ingesta(18, ["ana:2026-12-18"]), comunidad(7 * 60)], AHORA);
  assert.equal(notaCaudalesComunidad(parado, { llegoAna: hace(7 * 60), atrasada: true }), NOTA_COMUNIDAD);
  // sin el atraso decidido (los caudales cargan) o si otro trajo datos después: nada
  assert.equal(notaCaudalesComunidad(parado, { llegoAna: hace(7 * 60), atrasada: false }), null);
  assert.equal(notaCaudalesComunidad(parado), null);
  assert.equal(notaCaudalesComunidad(parado, { llegoAna: hace(60), atrasada: true }), null);
  // sin latido de la comunidad (la PC del Perú, al día o detenida, solo la ingesta o nada): como hoy
  for (const filas of [[relevo(30)], [relevo(7 * 60)], LATIDOS, []]) {
    assert.equal(notaCaudalesComunidad(saludDeLatidos(filas, AHORA), { llegoAna: hace(7 * 60), atrasada: true }), null);
  }
  assert.equal(notaCaudalesComunidad(null), null);
});
