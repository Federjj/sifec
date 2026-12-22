import test from "node:test";
import assert from "node:assert/strict";
import {
  CLAVE_HIDRO_SENAMHI, ENLACE_MONITOREO_SENAMHI, FRESCO_SENAMHI_H, FUENTE_RED_HIDRO, NIVELES_SENAMHI, SEMAFORO_SENAMHI, TENDENCIA_SENAMHI,
  NO_TIENE_ESTACION, estacionesDelRio, estadoHidroSenamhi, etiquetaHidroSenamhi, fichaHidroSenamhi, fichaSinEstacion, nombreEstacionSenamhi,
  notaHidroSenamhi, notaSinEstacion, sinEstacionDeMedicion, tooltipSinEstacion,
} from "./hidroSenamhi.js";
import { claveRio } from "./zonaRio.js";
import { NIVEL_HEX } from "../map/palette.js";

// filas reales de hidro_senamhi_actual (19-12-2026), recortadas
const PUERTO_INCA = {
  codigo: "231101", estacion: "PUERTO INCA", rio: "Pachitea", cuenca: null, departamento: "Huánuco", lat: -9.384, lon: -74.968,
  fecha_hora: "2026-12-18T15:00:00+00:00", valor: 4221.1148, unidad: "m3/s", umbral_rojo: 5109, tendencia: "estable", anomalia_pct: 47.9359,
  nivel_alerta: "amarillo", variable: "BOTH",
};
const REQUENA = {
  codigo: "250101", estacion: "REQUENA", rio: "Ucayali", departamento: "Loreto", lat: -5.041, lon: -73.84, fecha_hora: "2026-12-18T11:00:00+00:00",
  valor: 128.412, unidad: "m.s.n.m", umbral_rojo: 129.22, tendencia: "ligero_ascenso", anomalia_pct: null, nivel_alerta: "amarillo", variable: "LEVEL",
};
const CONTAMANA = { codigo: "251102", estacion: "CONTAMANA", rio: "Ucayali", lat: -7.3522, lon: -75.0008, fecha_hora: "2026-12-18T11:00:00+00:00", valor: 130.908, unidad: "m.s.n.m", nivel_alerta: "normal" };
const PUCALLPA = { codigo: "240504", estacion: "LPO PUCALLPA", rio: "Ucayali", lat: -8.38214, lon: -74.52567, fecha_hora: "2026-12-18T12:00:00+00:00", valor: null, unidad: null, nivel_alerta: "normal" };
const NANAY = {
  codigo: "240001", estacion: "SANTA MARÍA DE NANAY", rio: "Nanay", departamento: null, lat: -3.8891, lon: -73.6961, fecha_hora: "2026-12-18T11:00:00+00:00",
  valor: null, unidad: null, umbral_rojo: null, tendencia: null, anomalia_pct: null, nivel_alerta: "normal", variable: "LEVEL",
};
const CHOSICA = { codigo: "47278214", estacion: "CHOSICA", rio: "Rímac", lat: -11.92983, lon: -76.68973, fecha_hora: "2026-12-19T04:00:00+00:00", valor: 25.816, unidad: "m3/s", nivel_alerta: "normal" };
const SAN_MATEO = { codigo: "212605", estacion: "SAN MATEO", rio: "Rímac", lat: -11.7601, lon: -76.3011, fecha_hora: "2026-12-19T04:00:00+00:00", valor: 10.1759, unidad: "m3/s", nivel_alerta: "normal" };
const HUACHIPA = { codigo: "212607", estacion: "PUENTE HUACHIPA", rio: "Rímac", lat: -12.01283, lon: -76.89542, fecha_hora: "2026-12-19T04:00:00+00:00", valor: null, nivel_alerta: "normal" };
const BIAVO = { codigo: "221804", estacion: "BIAVO", rio: "Biavo", lat: -7.2549, lon: -76.4777, fecha_hora: "2026-12-18T15:00:00+00:00", valor: null, nivel_alerta: "normal" };

const hora = (iso, h) => new Date(Date.parse(iso) + h * 3_600_000);

test("las constantes del contrato", () => {
  assert.equal(FRESCO_SENAMHI_H, 3);
  assert.deepEqual(NIVELES_SENAMHI, ["normal", "amarillo", "naranja", "rojo"]);
  assert.deepEqual(SEMAFORO_SENAMHI, { normal: "normal", amarillo: "aviso", naranja: "alerta", rojo: "emergencia" });
  assert.equal(TENDENCIA_SENAMHI.ligero_ascenso, "subiendo un poco");
  assert.equal(CLAVE_HIDRO_SENAMHI, "hidro_senamhi");
  assert.equal(FUENTE_RED_HIDRO, "SENAMHI, red hidrométrica");
  assert.equal(ENLACE_MONITOREO_SENAMHI, "https://observatorio.senamhi.gob.pe/investigadores/agua/monitoreo-hidrologico");
});

test("estadoHidroSenamhi: fresca hasta 3 h, con el color del nivel; después gris", () => {
  const fresca = estadoHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 2));
  assert.equal(fresca.fresca, true);
  assert.equal(fresca.edadH, 2);
  assert.equal(fresca.nivel, "amarillo");
  assert.equal(fresca.nivelSemaforo, "aviso");
  assert.equal(fresca.color, NIVEL_HEX.aviso);
  assert.equal(fresca.texto, "SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea");

  // justo en el borde sigue fresca (titular.py: >= ahora - 3 h)
  assert.equal(estadoHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 3)).fresca, true);

  // vieja: gris, pero el nivel de SENAMHI (y su color de semáforo) siguen ahí para quien quiera decirlo con su hora
  const vieja = estadoHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 3.5));
  assert.equal(vieja.fresca, false);
  assert.equal(vieja.color, NIVEL_HEX.sin_dato);
  assert.equal(vieja.nivelSemaforo, "aviso");
  assert.equal(vieja.edadH, 3.5);

  // acepta Date, milisegundos e ISO
  const ms = Date.parse(PUERTO_INCA.fecha_hora) + 3_600_000;
  assert.equal(estadoHidroSenamhi(PUERTO_INCA, ms).edadH, 1);
  assert.equal(estadoHidroSenamhi(PUERTO_INCA, new Date(ms).toISOString()).edadH, 1);
});

test("estadoHidroSenamhi: cada nivel con su color y su texto literal", () => {
  const ahora = hora(CHOSICA.fecha_hora, 1);
  const rojo = estadoHidroSenamhi({ ...CHOSICA, nivel_alerta: "rojo" }, ahora);
  assert.equal(rojo.nivelSemaforo, "emergencia");
  assert.equal(rojo.color, NIVEL_HEX.emergencia);
  assert.equal(rojo.texto, "SENAMHI marca en rojo su estación Chosica, del río Rímac");
  const naranja = estadoHidroSenamhi({ ...CHOSICA, nivel_alerta: "Naranja " }, ahora);
  assert.equal(naranja.nivelSemaforo, "alerta");
  assert.equal(naranja.color, NIVEL_HEX.alerta);
  const normal = estadoHidroSenamhi(CHOSICA, ahora);
  assert.equal(normal.nivelSemaforo, "normal");
  assert.equal(normal.color, NIVEL_HEX.normal);
  assert.equal(normal.texto, "nivel normal");
  // las palabras menores van en minúscula (como titular.py _nombre_propio)
  assert.equal(
    estadoHidroSenamhi({ ...NANAY, nivel_alerta: "rojo", fecha_hora: CHOSICA.fecha_hora }, ahora).texto,
    "SENAMHI marca en rojo su estación Santa María de Nanay, del río Nanay"
  );
  // sin río no inventa uno
  assert.equal(estadoHidroSenamhi({ ...CHOSICA, rio: null, nivel_alerta: "rojo" }, ahora).texto, "SENAMHI marca en rojo su estación Chosica");
});

test("estadoHidroSenamhi: sin nivel o sin fecha no inventa nada", () => {
  const ahora = hora(CHOSICA.fecha_hora, 1);
  const raro = estadoHidroSenamhi({ ...CHOSICA, nivel_alerta: "morado" }, ahora);
  assert.equal(raro.nivel, null);
  assert.equal(raro.nivelSemaforo, null);
  assert.equal(raro.color, NIVEL_HEX.sin_dato);
  assert.equal(raro.fresca, true);
  assert.equal(raro.texto, "sin nivel de alerta");
  const sinFecha = estadoHidroSenamhi({ ...PUERTO_INCA, fecha_hora: null }, ahora);
  assert.equal(sinFecha.edadH, null);
  assert.equal(sinFecha.fresca, false);
  assert.equal(sinFecha.color, NIVEL_HEX.sin_dato);
  // una hora futura cuenta como fresca (edad 0), como en titular.py
  const futura = estadoHidroSenamhi(CHOSICA, hora(CHOSICA.fecha_hora, -1));
  assert.equal(futura.edadH, 0);
  assert.equal(futura.fresca, true);
  assert.equal(estadoHidroSenamhi(null, ahora).color, NIVEL_HEX.sin_dato);
});

test("nombreEstacionSenamhi: como se lee", () => {
  assert.equal(nombreEstacionSenamhi("PUERTO INCA"), "Puerto Inca");
  assert.equal(nombreEstacionSenamhi("SANTA MARÍA DE NANAY"), "Santa María de Nanay");
  assert.equal(nombreEstacionSenamhi("PUENTE DEL DIABLO"), "Puente del Diablo");
  assert.equal(nombreEstacionSenamhi("LA ANGOSTURA"), "La Angostura");
  assert.equal(nombreEstacionSenamhi(null), "");
});

test("estacionesDelRio: de la más cercana a la más lejana, con km y tope", () => {
  const filas = [PUERTO_INCA, REQUENA, CONTAMANA, PUCALLPA, CHOSICA, SAN_MATEO, HUACHIPA];
  // desde Lima (Plaza de Armas)
  const lima = [-12.0464, -77.0428];
  const rimac = estacionesDelRio(filas, claveRio("Rímac"), lima);
  assert.deepEqual(rimac.map((f) => f.codigo), ["212607", "47278214", "212605"]);
  assert.ok(rimac[0].km > 15 && rimac[0].km < 20, `Huachipa a ${rimac[0].km} km`);
  assert.ok(rimac.every((f, i) => i === 0 || f.km >= rimac[i - 1].km));
  // la fila original no se toca
  assert.equal("km" in HUACHIPA, false);
  // con tope
  assert.deepEqual(estacionesDelRio(filas, "rimac", lima, 45).map((f) => f.codigo), ["212607", "47278214"]);
  // el nombre del río con o sin tildes, mayúsculas o "Río" delante es el mismo
  assert.equal(estacionesDelRio(filas, "Río Rímac", lima).length, 3);
  assert.equal(estacionesDelRio(filas, "RIMAC", { lat: -12.0464, lon: -77.0428 }).length, 3);
  assert.equal(estacionesDelRio(filas, "rimac", { lat: -12.0464, lng: -77.0428 }).length, 3);
  // desde Pucallpa, la del Ucayali más cercana es la de Pucallpa
  assert.equal(estacionesDelRio(filas, "ucayali", [-8.38, -74.55])[0].codigo, "240504");
});

test("estacionesDelRio: sin punto, todas las del río con km null; sin río o sin coordenadas, nada que inventar", () => {
  const filas = [REQUENA, CONTAMANA, PUCALLPA, { ...CHOSICA, lat: null }];
  const ucayali = estacionesDelRio(filas, "Ucayali");
  assert.deepEqual(ucayali.map((f) => [f.codigo, f.km]), [["250101", null], ["251102", null], ["240504", null]]);
  assert.deepEqual(estacionesDelRio(filas, ""), []);
  assert.deepEqual(estacionesDelRio(filas, "Moche", [-8.1, -79.0]), []);
  assert.deepEqual(estacionesDelRio(null, "Ucayali"), []);
  // una estación sin coordenadas no se mide (ni se cuela a 0 km)
  assert.deepEqual(estacionesDelRio(filas, "Rímac", [-12.0, -77.0]), []);
  assert.equal(estacionesDelRio(filas, "Rímac").length, 1);
  // el alias de zonaRio.js: SENAMHI escribe Biavo y ANA, Biabo
  assert.equal(estacionesDelRio([BIAVO], claveRio("Biabo"), [-7.25, -76.5]).length, 1);
  assert.equal(estacionesDelRio([BIAVO], "Biabo").length, 1);
});

test("sinEstacionDeMedicion: un trazo sin estaciones de ANA ni de SENAMHI", () => {
  assert.equal(sinEstacionDeMedicion({ rio: "Moche", estaciones: [], estaciones_senamhi: [] }), true);
  assert.equal(sinEstacionDeMedicion({ rio: "Moche" }), true);
  assert.equal(sinEstacionDeMedicion({ rio: "Ocoña", estaciones: [], estaciones_senamhi: ["204504"] }), false);
  assert.equal(sinEstacionDeMedicion({ rio: "Jequetepeque", estaciones: ["Yonán"], estaciones_senamhi: [] }), false);
  assert.equal(sinEstacionDeMedicion(null), false);
});

test("un río sin estación de medición se nombra, lo dice y nunca se lee tranquilo", () => {
  const MOCHE = {
    rio_ana: "moche", rio: "Moche", nombre: "Río Moche", departamento: "La Libertad", estaciones: [], estaciones_senamhi: [],
    fuente: "ANA - GeoSNIRH", fuente_url: "https://geosnirh.ana.gob.pe/", licencia: "Información pública del Estado peruano; sin texto de licencia",
  };
  assert.equal(tooltipSinEstacion(MOCHE), "Río Moche · sin estación de medición");
  const f = fichaSinEstacion(MOCHE);
  assert.equal(f.title, "Río Moche");
  assert.deepEqual(f.meta, ["Sin estación de medición", "La Libertad"]);
  assert.ok(f.resumen.includes(NO_TIENE_ESTACION));
  assert.equal(f.resumen, "Río Moche no tiene estación de medición (ni de ANA ni de SENAMHI): SIFEC no puede decir si está tranquilo o crecido.");
  assert.ok(f.nota.includes("SIFEC dibuja el cauce con el trazo de ANA - GeoSNIRH (Información pública del Estado peruano)."));
  assert.equal(f.enlace.href, MOCHE.fuente_url);
  assert.deepEqual(f.filas, []);
  // ninguna palabra de calma
  assert.doesNotMatch(JSON.stringify(f), /normal|sin señales|sin peligro/i);
  // sin nombre ni fuente
  const pelado = fichaSinEstacion({ rio: "Huatanay", estaciones: [] });
  assert.equal(pelado.title, "Río Huatanay");
  assert.equal(pelado.enlace, null);
  assert.equal(pelado.nota.filter(Boolean).length, 1);

  assert.equal(notaSinEstacion([]), "");
  assert.equal(notaSinEstacion(["Moche"]), "1 río sin estación de medición, en gris punteado (Moche): SIFEC no puede decir cómo está.");
  assert.equal(
    notaSinEstacion(["Moche", "Reque", "Huatanay", "Chili"]),
    "4 ríos sin estación de medición, en gris punteado (Moche, Reque, Huatanay y 1 más): SIFEC no puede decir cómo están."
  );
});

test("fichaHidroSenamhi: lectura fresca con valor, tendencia, umbral, anomalía, fuente y enlace", () => {
  const f = fichaHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 1));
  assert.equal(f.title, "Puerto Inca");
  assert.deepEqual(f.meta, ["Estación de SENAMHI", "Río Pachitea", "Huánuco"]);
  assert.equal(f.resumen, "SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea.");
  const filas = Object.fromEntries(f.filas);
  // 15:00 UTC son las 10:00 de Lima
  assert.equal(filas.Lectura, "4221,11 m³/s, hoy 10:00");
  assert.equal(filas.Tendencia, "estable (frente al día anterior)");
  assert.equal(filas["Umbral rojo"], "5109 m³/s");
  assert.equal(filas["Anomalía"], "48 % más que su normal histórica");
  assert.ok(f.nota.some((n) => /no es un aviso hidrológico ni una alerta de SIFEC/.test(n ?? "")));
  assert.ok(f.nota.includes("Fuente: SENAMHI, red hidrométrica."));
  assert.equal(f.enlace.href, ENLACE_MONITOREO_SENAMHI);
});

test("fichaHidroSenamhi: solo nivel de alerta, y una lectura vieja dice de cuándo es", () => {
  const ahora = hora(NANAY.fecha_hora, 2);
  const f = fichaHidroSenamhi(NANAY, ahora);
  assert.equal(f.title, "Santa María de Nanay");
  assert.equal(Object.fromEntries(f.filas).Lectura, "solo nivel de alerta, hoy 06:00");
  assert.equal(f.resumen, "Nivel normal según SENAMHI.");
  // sin tendencia, umbral ni anomalía: filas vacías (popupHtml las omite)
  assert.deepEqual(f.filas.filter(([, v]) => v != null).map(([k]) => k), ["Lectura"]);
  assert.equal(f.nota.filter(Boolean).length, 1);

  // Requena, 14 h después: gris, con la hora y lo que SENAMHI marcaba entonces
  const vieja = fichaHidroSenamhi(REQUENA, hora(REQUENA.fecha_hora, 14));
  assert.match(vieja.resumen, /^Sin datos recientes: la última lectura que tiene SIFEC es de las 06:00/);
  assert.match(vieja.resumen, /ya no dice cómo está el río ahora\. Entonces SENAMHI la marcaba en amarillo\.$/);
  const filas = Object.fromEntries(vieja.filas);
  assert.equal(filas.Lectura, "128,41 m s. n. m., hoy 06:00");
  assert.equal(filas.Tendencia, "subiendo un poco (frente al día anterior)");
  assert.equal(filas["Umbral rojo"], "129,22 m s. n. m.");
  assert.equal(filas["Anomalía"], null);
  assert.ok(vieja.nota.includes("Ese nivel de SENAMHI no es un aviso hidrológico ni una alerta de SIFEC."));

  // anomalía negativa
  const seco = fichaHidroSenamhi({ ...PUERTO_INCA, anomalia_pct: -69.2 }, hora(PUERTO_INCA.fecha_hora, 1));
  assert.equal(Object.fromEntries(seco.filas)["Anomalía"], "69 % menos que su normal histórica");
  // sin nombre ni fecha
  const pelada = fichaHidroSenamhi({ codigo: "X1", nivel_alerta: "rojo" }, new Date());
  assert.equal(pelada.title, "Estación X1");
  assert.equal(pelada.resumen, "SIFEC no sabe de cuándo es la última lectura de esta estación.");
  assert.equal(Object.fromEntries(pelada.filas).Lectura, "solo nivel de alerta");
});

test("etiquetaHidroSenamhi: el nombre accesible del marcador", () => {
  assert.equal(etiquetaHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 1)), "Puerto Inca, río Pachitea: SENAMHI la marca en amarillo");
  assert.equal(etiquetaHidroSenamhi(PUERTO_INCA, hora(PUERTO_INCA.fecha_hora, 5)), "Puerto Inca, río Pachitea: sin datos recientes");
  assert.equal(etiquetaHidroSenamhi(CHOSICA, hora(CHOSICA.fecha_hora, 1)), "Chosica, río Rímac: nivel normal según SENAMHI");
});

test("notaHidroSenamhi: cuenta, dice lo que marca SENAMHI y nunca calma sin lecturas frescas", () => {
  // 19-12-2026 00:07 de Lima: las dos amarillas son de hace más de 3 horas
  const ahora = new Date("2026-12-19T05:07:00Z");
  const hoy = [PUERTO_INCA, REQUENA, CONTAMANA, PUCALLPA, CHOSICA, SAN_MATEO, HUACHIPA];
  const nota = notaHidroSenamhi(hoy, ahora);
  assert.match(nota, /^7 estaciones en el mapa; 3 con datos de las últimas 3 horas\./);
  assert.match(nota, /Las que tienen datos recientes están en nivel normal según SENAMHI\./);
  assert.match(nota, /Puerto Inca y Requena estaban en amarillo en su última lectura, de hace más de 3 horas: van en gris\./);
  assert.match(nota, /no son avisos ni alertas\.$/);

  // con una roja y una naranja frescas: la más alta primero, como titular.py
  const enAlerta = [{ ...CHOSICA, nivel_alerta: "naranja" }, { ...SAN_MATEO, nivel_alerta: "rojo" }, HUACHIPA];
  assert.match(
    notaHidroSenamhi(enAlerta, hora(CHOSICA.fecha_hora, 1)),
    /SENAMHI marca en rojo su estación San Mateo, del río Rímac \(y 1 estación más en naranja\)\./
  );

  // ninguna fresca: no dice "normal"
  const viejas = notaHidroSenamhi([CONTAMANA, PUCALLPA], ahora);
  assert.match(viejas, /0 con datos de las últimas 3 horas\. Ninguna tiene datos recientes: van en gris\./);
  assert.doesNotMatch(viejas, /normal según/);

  // frescas sin nivel: no se dicen normales
  const fresco = hora(CHOSICA.fecha_hora, 1);
  assert.match(
    notaHidroSenamhi([CHOSICA, { ...SAN_MATEO, nivel_alerta: null }], fresco),
    /1 de ellas están en nivel normal según SENAMHI; las demás no traen nivel de alerta\./
  );
  assert.match(notaHidroSenamhi([{ ...SAN_MATEO, nivel_alerta: null }], fresco), /Las que tienen datos recientes no traen nivel de alerta\./);

  // vacía
  assert.equal(notaHidroSenamhi([], ahora), "SIFEC no tiene lecturas de la red hidrométrica de SENAMHI de las últimas 48 horas.");
  assert.equal(notaHidroSenamhi(null, ahora), "SIFEC no tiene lecturas de la red hidrométrica de SENAMHI de las últimas 48 horas.");
});
