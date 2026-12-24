import test from "node:test";
import assert from "node:assert/strict";
import { estadoZona } from "./zonaRio.js";
import { fechaPeru, horaPeru } from "./tiempo.js";
import {
  botonPrincipal,
  cajaTuYRio,
  chipsDistancia,
  distancias,
  gpsVisto,
  lineaFuentes,
  marcarGpsVisto,
  metrosAlCauce,
  nivelMaximo,
  origenZona,
  puntoCercanoDelCauce,
  rioPrincipal,
  textoMetros,
  titularCorto,
} from "./zonaAhora.js";

// Cauce de prueba: una línea norte-sur por el meridiano -78.50 entre -7.20 y -7.10 (unos 11 km),
// y una zona de 4 puntos (un cuadrado de ~400 m de lado pegado al río, hacia el este).
const CAUCE = { type: "LineString", coordinates: [[-78.5, -7.2], [-78.5, -7.15], [-78.5, -7.1]] };
const ZONA = {
  rio: "mashcon",
  clave: "z1",
  geojson: { type: "Polygon", coordinates: [[[-78.5, -7.162], [-78.4964, -7.162], [-78.4964, -7.158], [-78.5, -7.158], [-78.5, -7.162]]] },
};
const RIO = { id: "mashcon", nombre: "Río Mashcón", estacion_ana: "Mashcón", rio_ana: "Mashcón", cauce: CAUCE };
const CAUDAL = { estacion: "Mashcón", rio: "Mashcón", valor: 0.13, unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, tendencia: "Estable" };
// Las horas de las pruebas son de HOY en Perú (02:00 y 02:03): horaPeru agrega el día cuando la
// fecha no es de hoy, y con fechas fijas las pruebas pasaban solo el día en que se escribieron.
const HOY = fechaPeru();
const AHORA = new Date(`${HOY}T02:00:00-05:00`);
const HOY_0203 = new Date(`${HOY}T02:03:00-05:00`).toISOString();
const conCaudal = (valor) => ({ rio: RIO, estado: estadoZona({ caudal: { ...CAUDAL, valor }, ahora: AHORA }) });

// panorama mínimo (usePanorama) en calma
// (frescura: la medición más nueva de ANA del país y de la zona, la hora que dicen el titular y las fuentes)
const P_CALMA = {
  alertas: [], nivelLocal: "normal", etiquetaLocal: "Normal", avisosAqui: [], lluviaAqui: [], local: "En Cajamarca: su río vigilado no pasa su nivel de alerta.",
  actualizado: HOY_0203, desactualizado: false, avisos: [], frescura: { ana: { ultima: HOY_0203, edadH: 0 }, anaDepto: { ultima: HOY_0203, edadH: 0 } },
};

test("metros al cauce: a 380 m al este del río, sobre el río, y lejos", () => {
  // 380 m al este de -78.5 a esa latitud son 0.00344 grados
  const m = metrosAlCauce(-7.16, -78.5 + 0.00344, CAUCE);
  assert.ok(Math.abs(m - 380) < 5, `${m}`);
  assert.ok(metrosAlCauce(-7.16, -78.5, CAUCE) < 1);
  // más allá del extremo sur: distancia al vértice, no a la prolongación de la recta
  const sur = metrosAlCauce(-7.21, -78.5, CAUCE);
  assert.ok(sur > 1_050 && sur < 1_150, `${sur}`);
  // a ~100 km sigue dando una distancia razonable (haversine a los vértices)
  const lejos = metrosAlCauce(-7.16, -79.4, CAUCE);
  assert.ok(lejos > 95_000 && lejos < 105_000, `${lejos}`);
  assert.equal(metrosAlCauce(-7.16, -78.5, null), null);
  assert.equal(metrosAlCauce(-7.16, -78.5, { type: "Feature", geometry: CAUCE }) < 1, true);
  assert.deepEqual(puntoCercanoDelCauce(-7.151, -78.49, CAUCE), [-7.15, -78.5]);
});

test("distancias: dentro de la zona, fuera a X m, y sin zonas del río", () => {
  const dentro = distancias([-7.16, -78.498], RIO, [ZONA]);
  assert.equal(dentro.zona.dentro, true);
  assert.equal(dentro.zona.metros, 0);
  assert.ok(dentro.metrosRio > 200 && dentro.metrosRio < 240, `${dentro.metrosRio}`);
  const fuera = distancias([-7.16, -78.494], RIO, [ZONA]);
  assert.equal(fuera.zona.dentro, false);
  assert.ok(fuera.zona.metros > 240 && fuera.zona.metros < 290, `${fuera.zona.metros}`);
  // zonas de otro río no cuentan
  assert.equal(distancias([-7.16, -78.498], RIO, [{ ...ZONA, rio: "otro" }]).zona, null);
  assert.equal(distancias(null, RIO, [ZONA]), null);
});

test("chips: metros al río, dentro de la zona en el color del nivel, a cuánto queda la zona (sin color), y lejos", () => {
  const d = distancias([-7.16, -78.498], RIO, [ZONA]);
  const chips = chipsDistancia(d, RIO, "alerta");
  assert.equal(chips[0].texto, "A 220 m del río Mashcón");
  assert.equal(chips[1].texto, "Dentro de la zona que podría inundarse");
  assert.equal(chips[1].nivel, "alerta");
  assert.equal(chipsDistancia(d, RIO, "atentos")[1].nivel, "aviso");
  // dentro sin señales: sin nivel (TuZona le da un relleno neutro, nunca verde)
  const dentroCalma = chipsDistancia(d, RIO, "sin_senales")[1];
  assert.equal(dentroCalma.texto, "Dentro de la zona que podría inundarse");
  assert.equal(dentroCalma.dentro, true);
  assert.equal(dentroCalma.nivel, undefined);
  // fuera: solo a cuánto queda la zona, sin color. Nunca "Fuera de la zona" (no es una calma: la zona es
  // una estimación y una crecida grande puede pasarla)
  const f = chipsDistancia(distancias([-7.16, -78.494], RIO, [ZONA]), RIO, "sin_senales");
  assert.match(f[1].texto, /^A 2\d0 m de la zona que podría inundarse$/);
  assert.equal(f[1].nivel, undefined);
  assert.equal(f[1].dentro, undefined);
  assert.equal(f[1].antes, "A "); // la tarjeta cuenta el número como el de la distancia al río
  assert.equal(f[1].despues, " de la zona que podría inundarse");
  assert.ok(f[1].metros > 240 && f[1].metros < 290, `${f[1].metros}`);
  // a más de 1 km de la zona también dice a cuánto (antes: "Fuera de la zona que podría inundarse")
  const masDe1km = chipsDistancia(distancias([-7.16, -78.485], RIO, [ZONA]), RIO, "sin_senales");
  assert.match(masDe1km[1].texto, /^A 1[,.]3 km de la zona que podría inundarse$/);
  assert.equal(masDe1km[1].nivel, undefined);
  // ni con el río en alerta el chip de fuera se pinta: el nivel lo dice la tarjeta
  assert.equal(chipsDistancia(distancias([-7.16, -78.494], RIO, [ZONA]), RIO, "alerta")[1].nivel, undefined);
  const lejos = chipsDistancia({ metrosRio: 42_000, zona: { dentro: false, metros: 41_000 } }, RIO, "sin_senales");
  assert.equal(lejos.length, 1);
  assert.equal(lejos[0].texto, "El río vigilado más cercano está a 42 km (Mashcón)");
  assert.equal(chipsDistancia(null, RIO).length, 0);
  assert.match(textoMetros(1234), /^1[,.]2 km$/); // la coma depende del ICU de Node
  assert.equal(textoMetros(15_600), "16 km");
  assert.equal(textoMetros(null), null);
});

test("nivel máximo: el río vigilado sube el semáforo aunque alerta_actual diga aviso", () => {
  assert.equal(nivelMaximo("aviso", [conCaudal(19)]), "emergencia");
  assert.equal(nivelMaximo("aviso", [conCaudal(15.4)]), "alerta");
  assert.equal(nivelMaximo("normal", [conCaudal(11.5)]), "aviso"); // atentos (80 %)
  assert.equal(nivelMaximo("normal", [conCaudal(0.13)]), "normal");
  assert.equal(nivelMaximo("sin_dato", []), "sin_dato");
  assert.equal(nivelMaximo("emergencia", [conCaudal(0.13)]), "emergencia");
});

test("río principal: el de nivel más alto; a igual nivel, el más cercano", () => {
  const lejano = { ...RIO, id: "otro", nombre: "Río Otro", cauce: { type: "LineString", coordinates: [[-78.9, -7.2], [-78.9, -7.1]] } };
  const rios = [conCaudal(0.13), { rio: lejano, estado: estadoZona({ caudal: { ...CAUDAL, valor: 15 }, ahora: AHORA }) }];
  assert.equal(rioPrincipal(rios, [-7.16, -78.5]).rio.id, "otro");
  const iguales = [{ rio: lejano, estado: estadoZona({ ahora: AHORA }) }, conCaudal(0.13)];
  assert.equal(rioPrincipal(iguales, [-7.16, -78.5]).rio.id, "mashcon");
  assert.equal(rioPrincipal(iguales, null).rio.id, "otro"); // sin origen, el primero
  assert.equal(rioPrincipal([], null), null);
});

test("titular: calma, aviso amarillo, lluvia medida, río en alerta y en emergencia", () => {
  const calma = titularCorto(P_CALMA, [conCaudal(0.13)], "Cajamarca");
  assert.equal(calma.nivel, "normal");
  assert.equal(calma.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo y no hay avisos de SENAMHI.");
  assert.equal(calma.instruccion, null);

  const aviso = titularCorto({ ...P_CALMA, nivelLocal: "aviso", avisosAqui: [{ nivel: "aviso", detalle: "x", referencia: "r" }] }, [conCaudal(0.13)], "Cajamarca");
  assert.equal(aviso.nivel, "aviso");
  assert.equal(aviso.texto, "Hoy en Cajamarca: aviso amarillo de SENAMHI por lluvias.");

  const lluvia = titularCorto({ ...P_CALMA, nivelLocal: "aviso", lluviaAqui: [{ referencia: "a" }, { referencia: "b" }] }, [], "Cajamarca");
  assert.equal(lluvia.etiqueta, "Atentos"); // tipo oración, sin mayúsculas sostenidas
  assert.equal(lluvia.texto, "Hoy en Cajamarca: llovió más que la referencia de SENAMHI en 2 estaciones.");

  const atentos = titularCorto(P_CALMA, [conCaudal(11.5)], "Cajamarca");
  assert.equal(atentos.nivel, "aviso");
  assert.equal(atentos.texto, "Atentos en Cajamarca: hay señales en la cuenca del río Mashcón.");

  const alerta = titularCorto({ ...P_CALMA, nivelLocal: "aviso" }, [conCaudal(15.4)], "Cajamarca");
  assert.equal(alerta.nivel, "alerta");
  assert.equal(alerta.texto, "Alerta: el río Mashcón pasó su nivel de alerta (ANA, 02:03)."); // tipo oración
  assert.equal(alerta.instruccion, "Aléjate de la orilla y no cruces el río.");

  const emergencia = titularCorto({ ...P_CALMA, nivelLocal: "aviso" }, [conCaudal(19)], "Cajamarca");
  assert.equal(emergencia.nivel, "emergencia");
  assert.equal(emergencia.etiqueta, "Emergencia");
  assert.equal(emergencia.texto, "Emergencia: el río Mashcón pasó su nivel de emergencia (ANA, 02:03).");
  assert.match(emergencia.instruccion, /Defensa Civil/);

  // aviso hidrológico rojo de SENAMHI
  const h = { numero: 1, sentido: "crecida", nivel: 4, fin: new Date(AHORA.getTime() + 21 * 3_600_000).toISOString() };
  const hidro = titularCorto(P_CALMA, [{ rio: RIO, estado: estadoZona({ caudal: CAUDAL, senal: { avisos_hidro: [h] }, ahora: AHORA }) }], "Cajamarca");
  assert.equal(hidro.nivel, "emergencia");
  assert.equal(hidro.texto, "Emergencia: aviso hidrológico rojo de SENAMHI para el río Mashcón.");
});

test("titular: aviso naranja de SENAMHI y río de ANA sin mapa de zonas", () => {
  const naranja = titularCorto({ ...P_CALMA, nivelLocal: "alerta", avisosAqui: [{ nivel: "alerta", detalle: "x", referencia: "r" }] }, [], "Piura");
  assert.equal(naranja.texto, "Alerta en Piura: aviso naranja de SENAMHI por lluvias.");
  assert.match(naranja.instruccion, /quebradas/);
  // el aviso que explica el nivel no es el primero de la lista (Piura: amarillo 421 y naranja 426)
  const amarilloPrimero = titularCorto(
    { ...P_CALMA, nivelLocal: "alerta", riosAqui: [], avisosAqui: [{ nivel: "aviso", detalle: "a", referencia: "SENAMHI aviso 421" }, { nivel: "alerta", detalle: "n", referencia: "SENAMHI aviso 426" }] },
    [],
    "Piura"
  );
  assert.equal(amarilloPrimero.texto, "Alerta en Piura: aviso naranja de SENAMHI por lluvias.");
  assert.equal(amarilloPrimero.origen, "aviso");
  assert.match(amarilloPrimero.instruccion, /quebradas/);
  assert.doesNotMatch(amarilloPrimero.texto, /río/);
  // un río de ANA (fila tipo caudal) que pasó su nivel: ahí sí "un río pasó su nivel"
  const rioAna = titularCorto({ ...P_CALMA, nivelLocal: "emergencia", etiquetaLocal: "Emergencia", riosAqui: [{ nivel: "emergencia", referencia: "Nauta (Marañón)" }] }, [], "Loreto");
  assert.equal(rioAna.texto, "Emergencia en Loreto: un río pasó su nivel de emergencia (ANA).");
  assert.match(rioAna.instruccion, /Defensa Civil/);
  const dosRios = titularCorto({ ...P_CALMA, nivelLocal: "alerta", riosAqui: [{ nivel: "alerta", referencia: "a" }, { nivel: "alerta", referencia: "b" }] }, [], "Tumbes");
  assert.equal(dosRios.texto, "Alerta en Tumbes: 2 ríos pasaron su nivel de alerta (ANA).");
  // el río pesa más que el aviso del mismo nivel
  const ambos = titularCorto({ ...P_CALMA, nivelLocal: "alerta", riosAqui: [{ nivel: "alerta", referencia: "a" }], avisosAqui: [{ nivel: "alerta", referencia: "r" }] }, [], "Tumbes");
  assert.equal(ambos.origen, "rio");
  // sin filas por tipo (panorama viejo) se mantiene la lectura de antes
  assert.equal(titularCorto({ ...P_CALMA, nivelLocal: "emergencia" }, [], "Loreto").origen, "rio");
  // con filas por tipo pero sin río ni aviso que lo explique no se inventa un río
  const otra = titularCorto({ ...P_CALMA, nivelLocal: "alerta", riosAqui: [], avisosAqui: [{ nivel: "aviso", referencia: "r" }] }, [], "Piura");
  assert.doesNotMatch(otra.texto, /río pasó/);
  assert.equal(otra.nivel, "alerta");
});

test("titular: ríos muy bajos (vaciante) nunca son una crecida", () => {
  // Loreto hoy: 5 filas nivel_bajo (lib/nivel.js las deja en "aviso") y sin aviso de SENAMHI
  const bajos = titularCorto({ ...P_CALMA, nivelLocal: "aviso", etiquetaLocal: "Ríos muy bajos", bajosAqui: 5, riosAqui: [] }, [], "Loreto");
  assert.equal(bajos.nivel, "aviso");
  assert.equal(bajos.etiqueta, "Ríos muy bajos");
  assert.equal(bajos.texto, "En Loreto: 5 ríos están muy bajos según ANA (vaciante).");
  assert.equal(bajos.origen, "bajo");
  assert.equal(bajos.instruccion, null);
  assert.doesNotMatch(bajos.texto, /pasó su nivel|orilla/);
  assert.deepEqual(botonPrincipal(bajos.nivel, { hayRios: false }), { texto: "Ver avisos del mapa", accion: "avisos" });
  const uno = titularCorto({ ...P_CALMA, nivelLocal: "aviso", bajosAqui: 1, riosAqui: [] }, [], "Ucayali");
  assert.equal(uno.etiqueta, "Río muy bajo");
  assert.equal(uno.texto, "En Ucayali: un río está muy bajo según ANA (vaciante).");
  // con un aviso amarillo además, manda el aviso
  const conAviso = titularCorto({ ...P_CALMA, nivelLocal: "aviso", bajosAqui: 5, avisosAqui: [{ nivel: "aviso", referencia: "SENAMHI lluvia 24h" }] }, [], "Loreto");
  assert.equal(conAviso.texto, "Hoy en Loreto: aviso amarillo de SENAMHI por lluvias.");
});

test("titular: degradaciones (sin datos, error, fuente caída, sin cobertura)", () => {
  // mientras carga no se afirma "sin datos": "Consultando", en tono neutro
  const sin = titularCorto({ alertas: null, nivelLocal: "sin_dato", local: "Consultando las alertas…" }, [], "Cajamarca");
  assert.equal(sin.nivel, "sin_dato");
  assert.equal(sin.etiqueta, "Consultando");
  assert.equal(sin.texto, "Consultando las alertas…");
  assert.equal(sin.origen, "cargando");
  const error = titularCorto({ alertas: null, nivelLocal: "sin_dato", local: "No se pudo consultar las alertas. Revisa tu conexión." }, [], "Cajamarca");
  assert.equal(error.origen, "error");
  // una consulta que falló no es "sin datos": "No se pudo" (sin red, "Sin conexión")
  assert.equal(error.etiqueta, "No se pudo");
  assert.equal(titularCorto({ alertas: null, nivelLocal: "sin_dato", errores: { alertas: true } }, [], "Cajamarca", { enLinea: false }).etiqueta, "Sin conexión");
  // la emergencia del río se dispara aunque alerta_actual no haya cargado
  const soloRio = titularCorto({ alertas: null, nivelLocal: "sin_dato" }, [conCaudal(19)], "Cajamarca");
  assert.equal(soloRio.nivel, "emergencia");
  // fuente caída: lo dice y mantiene el nivel
  const fallaAna = { servicio: "ingesta", codigo: "ana", texto: "ANA no respondió en la última actualización: los ríos pueden estar atrasados." };
  const caida = titularCorto({ ...P_CALMA, desactualizado: true, fallasFuentes: [fallaAna] }, [conCaudal(19)], "Cajamarca");
  assert.match(caida.texto, /Último dato de ANA de las 02:03; puede haber cambiado\.$/);
  const viejo = titularCorto({ ...P_CALMA, desactualizado: true }, [conCaudal(0.13)], "Cajamarca");
  assert.match(viejo.texto, /Puede haber cambiado\.$/);
  // sin cobertura: nunca verde
  const nada = titularCorto({ ...P_CALMA, nivelLocal: "sin_dato" }, [], "Madre de Dios");
  assert.equal(nada.nivel, "sin_dato");
  assert.equal(nada.texto, "En Madre de Dios, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar.");
  // calma sin río vigilado
  assert.equal(titularCorto(P_CALMA, [], "Lima").texto, "Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI.");
});

test("botón por nivel y línea de fuentes", () => {
  assert.deepEqual(botonPrincipal("normal"), { texto: "Ver mi zona en el mapa", accion: "zona" });
  assert.deepEqual(botonPrincipal("aviso"), { texto: "Ver qué puede pasar", accion: "pasar" });
  assert.deepEqual(botonPrincipal("emergencia"), { texto: "A dónde acudir", accion: "acudir" });
  assert.deepEqual(botonPrincipal("alerta", { hayAcudir: false }), { texto: "Ver la zona en el mapa", accion: "pasar" });
  assert.deepEqual(botonPrincipal("aviso", { hayRios: false }), { texto: "Ver avisos del mapa", accion: "avisos" });
  const l = lineaFuentes({ porGps: true, anaUltima: HOY_0203, desactualizado: true, lluviaActualizada: AHORA.toISOString(), ahora: AHORA });
  assert.equal(l[0].texto, "Tu ubicación (GPS)");
  assert.equal(l[1].texto, "ríos ANA sin actualizar desde 02:03");
  assert.equal(l[1].mal, true);
  assert.equal(l[2].texto, "lluvia SENAMHI 02:00");
  assert.equal(lineaFuentes({ porGps: false, ciudad: "Cajamarca" })[0].texto, "Desde el centro de Cajamarca");
  // sin la hora de la medición de ANA no se pone la del latido del worker (corre aunque ANA no responda)
  const sinAna = lineaFuentes({ porGps: true, actualizado: HOY_0203, desactualizado: true, ahora: AHORA });
  assert.deepEqual(sinAna.map((x) => x.texto), ["Tu ubicación (GPS)"]);
  // de otro día, la hora lleva el día ("14 oct 2025 02:03": de otro año, con el año), en la línea de
  // fuentes y en el titular; la fecha fija es de 2025 para que la prueba no cambie con el año
  const otroDia = "2025-10-14T07:03:00Z";
  assert.equal(horaPeru(otroDia, "2026-12-18"), "14 oct 2025 02:03");
  assert.equal(horaPeru("2026-10-14T07:03:00Z", "2026-12-18"), "14 oct 02:03");
  assert.equal(lineaFuentes({ porGps: true, anaUltima: otroDia, desactualizado: true })[1].texto, "ríos ANA sin actualizar desde 14 oct 2025 02:03");
  const viejo = titularCorto({ ...P_CALMA, frescura: { anaDepto: { ultima: otroDia } } }, [conCaudal(15.4)], "Cajamarca");
  assert.equal(viejo.texto, "Alerta: el río Mashcón pasó su nivel de alerta (ANA, 14 oct 2025 02:03).");
});

test("la pantalla del GPS se recuerda y nunca rompe sin almacenamiento", () => {
  const memoria = new Map();
  const almacen = { getItem: (k) => memoria.get(k) ?? null, setItem: (k, v) => memoria.set(k, v) };
  assert.equal(gpsVisto(almacen), false);
  marcarGpsVisto(almacen);
  assert.equal(gpsVisto(almacen), true);
  const roto = { getItem: () => { throw new Error("bloqueado"); }, setItem: () => { throw new Error("bloqueado"); } };
  assert.equal(gpsVisto(roto), false);
  assert.doesNotThrow(() => marcarGpsVisto(roto));
  assert.equal(gpsVisto(null), false);
});

test("caja para encuadrar a la persona y el tramo más cercano del río", () => {
  // 380 m al este del cauce: la caja cubre a los dos con margen y no es más chica que ~600 m
  const caja = cajaTuYRio([-7.16, -78.5 + 0.00344], CAUCE);
  assert.ok(caja[0][1] < -78.5 && caja[1][1] > -78.5 + 0.00344, JSON.stringify(caja));
  assert.ok(caja[1][0] - caja[0][0] >= 0.0027 - 1e-9);
  assert.ok(caja[1][1] - caja[0][1] >= 0.0027 - 1e-9);
  // sobre el río: igual hay caja mínima
  const sobre = cajaTuYRio([-7.15, -78.5], CAUCE);
  assert.ok(sobre[1][0] - sobre[0][0] >= 0.0027 - 1e-9);
  assert.equal(cajaTuYRio(null, CAUCE), null);
  assert.equal(cajaTuYRio([-7.15, -78.5], null), null);
  // el chip del río trae los metros aparte para contar el número
  const chips = chipsDistancia(distancias([-7.16, -78.498], RIO, [ZONA]), RIO, "sin_senales");
  assert.ok(chips[0].metros > 200 && chips[0].metros < 240);
  assert.equal(chips[0].antes, "A ");
  assert.equal(chips[0].despues, " del río Mashcón");
});

// ---------------------------------------------------------------------------
// Ríos del país con trazo de ANA (rios-frontend-zonas): el río más cercano entre vigilados y
// trazados, los chips por caso y "ver el río en el mapa"
// ---------------------------------------------------------------------------
import { chipSinZonas, rioCercano, rioEnDepto, rioParaVer, riosTrazados } from "./zonaAhora.js";
import { GEOMETRIAS, aligerar, zonasDeCauce } from "./cauces.js";
import { simularCauce } from "./simulacion.js";

// el Rímac (trazo de ~50 m recortado): una línea este-oeste por la latitud -12.04 entre -77.10 y -76.90
const RIMAC = {
  rio_ana: "rimac", rio: "Rimac", nombre: "Río Rímac", departamento: "Lima", km: 135.27, fuente: "ANA - GeoSNIRH",
  estaciones: ["Chosica"], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-77.1, -12.04], [-77.0, -12.04], [-76.9, -12.04]]] },
};
const CHILLON = { ...RIMAC, rio_ana: "chillon", rio: "Chillon", nombre: "Río Chillón", estaciones: ["Obrajillo"], cauce_lejos: { type: "MultiLineString", coordinates: [[[-77.1, -11.9], [-76.9, -11.9]]] } };
const SIN_ESTACION = { ...RIMAC, rio_ana: "biabo", rio: "Biabo", nombre: "Río Biabo", departamento: "San Martín", estaciones: [], estaciones_senamhi: ["221"], cauce_lejos: { type: "MultiLineString", coordinates: [[[-76.4, -7.2], [-76.3, -7.1]]] } };
const CHOSICA = { estacion: "Chosica", rio: "Rimac", valor: 20, unidad: "m³/s", umbral_alerta: 100, umbral_emergencia: 150, tendencia: "Estable", lat: -11.93, lon: -76.69 };
const OBRAJILLO = { estacion: "Obrajillo", rio: "Chillon", valor: 5, unidad: "m³/s", umbral_alerta: 40, umbral_emergencia: 60, lat: -11.45, lon: -76.62 };
// zona estimada del Rímac: un cuadrado de ~400 m pegado al río por el sur, a la altura de -77.04
const ZONA_RIMAC = {
  clave: "rimac:relieve:1", rio_ana: "rimac", subtipo: "bajo_2m", area_km2: 0.2, metodo: "relieve", fuente: "Copernicus GLO-30", licencia: "libre",
  geojson: { type: "Polygon", coordinates: [[[-77.045, -12.04], [-77.041, -12.04], [-77.041, -12.044], [-77.045, -12.044], [-77.045, -12.04]]] },
};
const LIMA = [-12.0464, -77.0428]; // el centro de Lima: ~700 m al sur del río de prueba
const MASHCON_V = conCaudal(0.13); // el vigilado de Cajamarca (RIO, a 8 grados de Lima)

test("riosTrazados: un candidato por río dibujado, con estación que manda, cauce y departamento", () => {
  const cauces = aligerar([RIMAC, CHILLON, SIN_ESTACION]); // las geometrías quedan en GEOMETRIAS
  assert.ok(GEOMETRIAS.get("rimac").lejos.length);
  const t = riosTrazados(cauces, [CHOSICA, OBRAJILLO], [], [RIO]);
  assert.deepEqual(t.map((x) => x.rio.id), ["rimac", "chillon"]); // el Biabo sin estación ni aviso no entra
  assert.equal(t[0].rio.estacion_ana, "Chosica");
  assert.equal(t[0].rio.rio_ana, "Rimac");
  assert.equal(t[0].rio.trazado, true);
  assert.equal(t[0].estado.nivel, "sin_senales");
  assert.equal(t[0].rio.cauce.type, "MultiLineString");
  assert.equal(riosTrazados(null, [CHOSICA]).length, 0);
  // con aviso hidrológico vigente el río sin estación sí entra (riosTrazados mira la vigencia con el
  // reloj de verdad: con "AHORA + 21 h" la prueba fallaba si corría entre las 23:00 y las 24:00)
  const h = { numero: 1, sentido: "crecida", nivel: 3, fin: new Date(Math.max(AHORA.getTime(), Date.now()) + 21 * 3_600_000).toISOString() };
  const conAviso = riosTrazados(cauces, [], [{ rio_ana: "biabo", avisos_hidro: [h] }], []);
  assert.deepEqual(conAviso.map((x) => x.rio.id), ["biabo"]);
  assert.equal(conAviso[0].estado.nivel, "alerta");
  assert.equal(rioEnDepto({ departamento: "Huánuco, Loreto, San Martín" }, "Loreto"), true);
  assert.equal(rioEnDepto({ departamento: "Lima" }, "Callao"), false);
});

test("río más cercano: entre vigilados y trazados, el de menos metros; sin origen, el vigilado principal", () => {
  const cauces = aligerar([RIMAC, CHILLON]);
  const trazados = riosTrazados(cauces, [CHOSICA, OBRAJILLO], [], [RIO]);
  const cercano = rioCercano([MASHCON_V], trazados, LIMA);
  assert.equal(cercano.rio.id, "rimac");
  assert.ok(cercano.metros > 600 && cercano.metros < 800, `${cercano.metros}`);
  // desde Cajamarca manda el Mashcón (vigilado, a ~220 m) aunque haya trazados
  assert.equal(rioCercano([MASHCON_V], trazados, [-7.16, -78.498]).rio.id, "mashcon");
  assert.equal(rioCercano([MASHCON_V], trazados, null).rio.id, "mashcon");
  assert.equal(rioCercano([], [], LIMA), null);
  // un departamento sin vigilados: el trazado más cercano, aunque esté lejos (el chip lo dice)
  const lejos = rioCercano([], trazados, [-8.1091, -79.0215]); // Trujillo
  assert.equal(lejos.rio.id, "chillon");
  assert.ok(lejos.metros > 30_000);
});

test("chips por caso: trazo de ANA, dentro/fuera de la zona estimada, sin zonas, y lejos", () => {
  const cauces = aligerar([RIMAC]);
  const [rimac] = riosTrazados(cauces, [CHOSICA], [], []);
  const zonas = zonasDeCauce([ZONA_RIMAC]);
  assert.equal(zonas[0].rio, "rimac");
  assert.equal(zonas[0].tipo, "estimada");
  // a 700 m del río, fuera de la zona (a ~250 m de ella)
  const d = distancias(LIMA, rimac.rio, zonas);
  const chips = chipsDistancia(d, rimac.rio, rimac.estado.nivel);
  assert.match(chips[0].texto, /^A \d+ m del río Rímac \(trazo de ANA\)$/);
  assert.equal(chips[0].despues, " del río Rímac (trazo de ANA)");
  assert.match(chips[1].texto, /^A \d+ m de la zona que podría inundarse \(estimación SIFEC con el relieve\)$/);
  assert.equal(chips[1].nivel, undefined); // sin color: no afirma calma
  assert.equal(chips[1].despues, " de la zona que podría inundarse (estimación SIFEC con el relieve)");
  assert.equal(chipSinZonas(d, rimac.rio, true), null); // ya hay chip de zona
  // dentro de la zona, en el color del nivel del río
  const dentro = chipsDistancia(distancias([-12.042, -77.043], rimac.rio, zonas), rimac.rio, "alerta");
  assert.equal(dentro[1].texto, "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)");
  assert.equal(dentro[1].nivel, "alerta");
  assert.equal(dentro[1].dentro, true);
  // dentro sin señales: el mismo texto, sin nivel (no va en verde)
  const dentroCalma = chipsDistancia(distancias([-12.042, -77.043], rimac.rio, zonas), rimac.rio, "sin_senales")[1];
  assert.equal(dentroCalma.texto, "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)");
  assert.equal(dentroCalma.nivel, undefined);
  // lejos de la zona (más de 1 km) pero en su tramo: también a cuánto queda
  const lejosZona = chipsDistancia(distancias([-12.0465, -77.03], rimac.rio, zonas), rimac.rio, "sin_senales");
  assert.match(lejosZona[1].texto, /^A 1[,.]2 km de la zona que podría inundarse \(estimación SIFEC con el relieve\)$/);
  assert.equal(lejosZona[1].nivel, undefined);
  // zonas de otro tramo: a 2,2 km del río y a ~10 km de su zona. No se afirma "fuera de la zona"
  // (Huánuco: a 0,6 km del Huallaga y a 56 km de su zona, que es la de Tingo María)
  const otroTramo = distancias([-12.06, -76.95], rimac.rio, zonas);
  assert.equal(chipsDistancia(otroTramo, rimac.rio, "sin_senales").length, 1);
  const punteado = chipSinZonas(otroTramo, rimac.rio, true);
  assert.equal(punteado.texto, "El mapa de zonas de este río es de otro tramo; aquí la franja junto al cauce es solo referencial");
  assert.equal(punteado.otroTramo, true);
  // sin zonas cargadas para el río: el chip punteado, solo cuando ya se consultaron
  const sinZonas = distancias(LIMA, rimac.rio, []);
  assert.equal(chipsDistancia(sinZonas, rimac.rio).length, 1);
  assert.equal(chipSinZonas(sinZonas, rimac.rio, false), null);
  assert.equal(chipSinZonas(sinZonas, rimac.rio, true).texto, "Este río no tiene mapa de zonas; la franja junto al cauce es solo referencial");
  assert.equal(chipSinZonas(sinZonas, rimac.rio, true).punteado, true);
  // el Mashcón sin zonas conserva su texto
  assert.equal(chipSinZonas(distancias([-7.16, -78.498], RIO, []), RIO, true).texto, "Este río aún no tiene mapa de la zona que podría inundarse");
  // más de 30 km: "el río con trazo más cercano"
  const lejos = chipsDistancia({ metrosRio: 34_000, zona: null }, rimac.rio);
  assert.equal(lejos.length, 1);
  assert.equal(lejos[0].texto, "El río con trazo más cercano está a 34 km (Rímac)");
  assert.equal(chipSinZonas({ metrosRio: 34_000, zona: null }, rimac.rio, true), null);
  // el Mashcón no cambia
  assert.equal(chipsDistancia(distancias([-7.16, -78.498], RIO, [ZONA]), RIO, "alerta")[0].texto, "A 220 m del río Mashcón");
});

test("ver el río en el mapa: para un trazado, la caja de tú y el cauce; el vigilado va tal cual", () => {
  const cauces = aligerar([RIMAC]);
  const [rimac] = riosTrazados(cauces, [CHOSICA], [], []);
  const v = rioParaVer(rimac.rio, LIMA);
  assert.equal(v.nombre, "Río Rímac");
  assert.equal(v.zoom, 16);
  assert.equal(v.cauce.type, "LineString");
  const caja = cajaTuYRio(LIMA, rimac.rio.cauce);
  assert.deepEqual(v.cauce.coordinates, [[caja[0][1], caja[0][0]], [caja[1][1], caja[1][0]]]);
  assert.ok(Math.abs(v.centro_lat - -12.04) < 1e-9 && Math.abs(v.centro_lon - -77.0428) < 0.05); // el vértice más cercano del trazo
  assert.equal(rioParaVer(RIO, LIMA), RIO);
  assert.equal(rioParaVer(null, LIMA), null);
});

test("simulación de un río del país (solo desarrollo): cambia las entradas, no el resultado", () => {
  const cauces = aligerar([RIMAC, SIN_ESTACION]);
  const sim = (e) => simularCauce(e, "rio:rimac:alerta,rio:biabo:emergencia");
  const t = riosTrazados(cauces, [CHOSICA], [], [], { simular: sim });
  const rimac = t.find((x) => x.rio.id === "rimac");
  assert.equal(rimac.estado.nivel, "alerta");
  assert.equal(rimac.simulado, true);
  assert.equal(rimac.est.peor.valor, 105); // 5 % sobre el nivel de alerta de Chosica
  const biabo = t.find((x) => x.rio.id === "biabo"); // sin estación: aviso hidrológico rojo falso
  assert.equal(biabo.estado.nivel, "emergencia");
  assert.equal(biabo.est.zona.avisoHidro.titulo, "SIMULACIÓN");
  // sin parámetro, o de otro río, nada cambia
  assert.equal(simularCauce({ rioAna: "rimac", lecturas: [CHOSICA] }, null).activa, false);
  assert.equal(simularCauce({ rioAna: "rimac", lecturas: [CHOSICA] }, "rio:chillon:alerta").activa, false);
  assert.equal(simularCauce({ rioAna: "rimac", lecturas: [CHOSICA] }, "mashcon:15").activa, false);
});

test("origenZona: el GPS solo con porGps; tras elegir ciudad a mano, el centro de la ciudad", () => {
  const cajamarca = { name: "Cajamarca", lat: -7.1617, lon: -78.5128 };
  const piura = { name: "Piura", lat: -5.1945, lon: -80.6328 };
  const gps = [-7.15, -78.5];
  assert.deepEqual(origenZona({ porGps: true, userPos: gps, ciudad: cajamarca }), gps);
  // la lectura del GPS sigue en userPos, pero la persona eligió Piura: se mide desde Piura
  assert.deepEqual(origenZona({ porGps: false, userPos: gps, ciudad: piura }), [piura.lat, piura.lon]);
  // varias ciudades seguidas: cada una manda
  for (const c of [piura, cajamarca, piura]) assert.deepEqual(origenZona({ porGps: false, userPos: gps, ciudad: c }), [c.lat, c.lon]);
  assert.deepEqual(origenZona({ porGps: false, userPos: null, ciudad: piura }), [piura.lat, piura.lon]);
  // porGps sin lectura (no debería pasar): la ciudad
  assert.deepEqual(origenZona({ porGps: true, userPos: null, ciudad: piura }), [piura.lat, piura.lon]);
  assert.equal(origenZona({ porGps: false, userPos: null, ciudad: null }), null);
});

// ---------------------------------------------------------------------------
// Auditoría de ríos y zona (rios1, rios2, rios3, rios7, rios12, rios16, alertas1-3, web_estados1,
// web_estados10, unslop1): la estación de tu tramo, el río que manda, el aviso en el punto y "no
// sabemos" cuando falta la medición
// ---------------------------------------------------------------------------
import {
  ETIQUETA_NIVEL,
  TONOS,
  acotarLejana,
  avisosHidroCerca,
  avisosQueCuentan,
  calcularZona,
  delRio,
  elRio,
  estadoLectura,
  lecturaParaOrigen,
  medidorSuelto,
  nivelAvisoPunto,
  nivelSinAvisos,
  nombreRio,
  notasZona,
  textoUltimaLectura,
  ubicarAvisoHidro,
  zonaCubre,
} from "./zonaAhora.js";

const HUALLAGA_EST = [
  { estacion: "Lagunas", rio: "Huallaga", lat: -5.2171, lon: -75.6679, valor: 115.59, unidad: "m.s.n.m", umbral_alerta: 111.95, umbral_emergencia: 111.21 },
  { estacion: "Taruca", rio: "Huallaga", lat: -9.85056, lon: -76.1519, valor: 27.42, unidad: "m³/s", umbral_alerta: 270, umbral_emergencia: 305 },
  { estacion: "Tingo María", rio: "Huallaga", lat: -9.29601, lon: -76.00207, valor: 459.33, unidad: "m³/s", umbral_alerta: 1010, umbral_emergencia: 1178 },
];
const HUANUCO = [-9.9306, -76.2422];
const HUALLAGA = {
  rio_ana: "huallaga", rio: "Huallaga", nombre: "Río Huallaga", departamento: "Huánuco, Loreto, San Martín", km: 1138, fuente: "ANA - GeoSNIRH",
  estaciones: ["Lagunas", "Taruca", "Tingo María"], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-76.26, -10.05], [-76.243, -9.925], [-76.0, -9.3], [-75.67, -5.22]]] },
};
const P_LIMA = { ...P_CALMA, local: "En Lima: ninguno de sus ríos vigilados pasa su nivel de alerta." };
const EN = (h) => new Date(AHORA.getTime() + h * 3_600_000).toISOString();

test("rios1: el medidor usa la estación más cercana con nivel de alerta, no la primera del río", () => {
  const l = lecturaParaOrigen(HUALLAGA_EST, HUANUCO);
  assert.equal(l.estacion, "Taruca"); // antes: Lagunas, en Loreto, a 528 km
  assert.ok(l.km > 12 && l.km < 15, `${l.km}`);
  assert.equal(lecturaParaOrigen(HUALLAGA_EST, [-9.2953, -75.9978]).estacion, "Tingo María");
  // sin nivel de alerta en ninguna: la más cercana; con nivel de alerta manda sobre una más cercana sin él
  const sinNivel = HUALLAGA_EST.map(({ umbral_alerta, umbral_emergencia, ...c }) => c);
  assert.equal(lecturaParaOrigen(sinNivel, HUANUCO).estacion, "Taruca");
  assert.equal(lecturaParaOrigen([sinNivel[1], HUALLAGA_EST[2]], HUANUCO).estacion, "Tingo María");
  assert.equal(lecturaParaOrigen(HUALLAGA_EST, null), null);
  assert.equal(lecturaParaOrigen([], HUANUCO), null);

  // la tarjeta: el Huallaga con Taruca (a 13 km: sin nombrar la estación), tranquilo
  const trazados = riosTrazados(aligerar([HUALLAGA]), HUALLAGA_EST, [], []);
  const z = calcularZona({ p: P_CALMA, trazados, origen: HUANUCO, depto: "Huánuco", ahora: AHORA });
  assert.equal(z.principal.rio.id, "huallaga");
  assert.equal(z.principal.rio.estacion_ana, "Taruca");
  assert.equal(z.medidor.c.estacion, "Taruca");
  assert.ok(z.medidor.km > 12 && z.medidor.km < 15);
  assert.equal(z.caudal.estacion, "Taruca"); // la forma de antes, para PanelZona
  assert.equal(z.nivel, "normal");
  assert.equal(z.titular.texto, "Tranquilo en Huánuco: el río Huallaga está tranquilo y no hay avisos de SENAMHI.");
  // a ~33 km de Tingo María, sobre el río: la estación más cercana se nombra con su distancia
  const aguasAbajo = calcularZona({ p: P_CALMA, trazados, origen: [-9.0, -75.976], depto: "Huánuco", ahora: AHORA });
  assert.equal(aguasAbajo.medidor.c.estacion, "Tingo María");
  assert.match(aguasAbajo.titular.texto, /^Tranquilo en Huánuco: el río Huallaga está tranquilo en Tingo María \(a 3\d km\) y no hay avisos de SENAMHI\.$/);
});

test("rios1 paso 4: otra estación del río en alerta a 150 km o menos va en un chip y no sube la zona", () => {
  const UCAYALI = {
    ...HUALLAGA, rio_ana: "ucayali", rio: "Ucayali", nombre: "Río Ucayali", departamento: "Loreto, Ucayali", estaciones: ["Contamana", "Pucallpa"],
    cauce_lejos: { type: "MultiLineString", coordinates: [[[-74.52, -8.37], [-75.0, -7.35], [-73.84, -5.04]]] },
  };
  const contamanaEst = { estacion: "Contamana", rio: "Ucayali", lat: -7.3522, lon: -75.0008, valor: 130.91, unidad: "m.s.n.m", umbral_alerta: 131.78, umbral_emergencia: 132.62 };
  const pucallpaEst = { estacion: "Pucallpa", rio: "Ucayali", lat: -8.37, lon: -74.52, valor: 146.15, unidad: "m.s.n.m.", umbral_alerta: 146, umbral_emergencia: 147 };
  const trazados = riosTrazados(aligerar([UCAYALI]), [contamanaEst, pucallpaEst], [], []);
  const z = calcularZona({ p: P_CALMA, trazados, origen: [-7.3333, -75.0167], depto: "Loreto", ahora: AHORA });
  assert.equal(z.medidor.c.estacion, "Contamana");
  assert.equal(z.nivel, "normal"); // antes: ALERTA por Pucallpa, a 128 km
  const chip = z.chips.find((c) => c.clave === "otra_estacion");
  assert.match(chip.texto, /^En Pucallpa \(a 12\d km\) el río Ucayali está en alerta$/);
  assert.equal(chip.nivel, "alerta");
  // en Pucallpa, la alerta es la tuya
  const pucallpa = calcularZona({ p: P_CALMA, trazados, origen: [-8.3791, -74.5539], depto: "Ucayali", ahora: AHORA });
  assert.equal(pucallpa.nivel, "alerta");
  assert.match(pucallpa.titular.texto, /^Alerta: el río Ucayali pasó su nivel de alerta/);
  assert.equal(pucallpa.chips.some((c) => c.clave === "otra_estacion"), false);
});

test("estación lejana: su alerta pinta como mucho 'atentos' y su 'cerca del nivel' no le quita el lugar a un río medido cerca", () => {
  const alerta = estadoZona({ caudal: { ...CHOSICA, valor: 120 }, ahora: AHORA });
  assert.equal(alerta.nivel, "alerta");
  assert.equal(acotarLejana(alerta, { ...CHOSICA, km: 30 }), alerta); // a 50 km o menos, tal cual
  const lejos = acotarLejana(alerta, { ...CHOSICA, km: 116 });
  assert.equal(lejos.nivel, "atentos");
  assert.equal(lejos.senales[0].lejos, true);
  assert.equal(lejos.senales[0].nivelReal, "alerta");
  const atento = estadoZona({ caudal: { ...CHOSICA, valor: 90 }, ahora: AHORA });
  assert.equal(atento.nivel, "atentos");
  assert.equal(acotarLejana(atento, { ...CHOSICA, km: 66 }).nivel, "sin_senales");

  // Jaén: el Marañón medido a 14 km manda sobre el Huancabamba "cerca del nivel" a 66 km
  const cerca = { estacion: "Cerca", rio: "Rimac", valor: 20, unidad: "m³/s", umbral_alerta: 100, umbral_emergencia: 150, lat: -12.05, lon: -77.0 };
  const lejana = { ...OBRAJILLO, valor: 35 }; // 87 % de su nivel de alerta, a ~80 km
  const cauces = aligerar([{ ...RIMAC, estaciones: ["Cerca"] }, CHILLON]);
  const z = calcularZona({ p: P_LIMA, trazados: riosTrazados(cauces, [cerca, lejana], [], []), origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.principal.rio.id, "rimac");
  assert.equal(z.nivel, "normal");
  // con Obrajillo en alerta, el Chillón pasa adelante, pero en "atentos" y diciendo dónde
  const z2 = calcularZona({ p: P_LIMA, trazados: riosTrazados(cauces, [cerca, { ...OBRAJILLO, valor: 45 }], [], []), origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z2.principal.rio.id, "chillon");
  assert.equal(z2.nivel, "aviso");
  assert.match(z2.titular.texto, /^Atentos en Lima: el río Chillón está en alerta en Obrajillo \(a \d+ km\), según ANA\.$/);
  assert.equal(z2.instruccion, null);
});

test("rios3: con conSinLectura los ríos sin lectura de hoy siguen siendo candidatos (el mapa no cambia)", () => {
  const cauces = aligerar([RIMAC, CHILLON, SIN_ESTACION]);
  assert.equal(riosTrazados(cauces, [], [], []).length, 0);
  const todos = riosTrazados(cauces, [], [], [], { conSinLectura: true });
  assert.deepEqual(todos.map((x) => x.rio.id), ["rimac", "chillon", "biabo"]);
  assert.ok(todos.every((x) => x.sinLectura && x.lecturas.length === 0 && x.estado.nivel === "sin_senales"));
  assert.deepEqual(todos[0].rio.estaciones, ["Chosica"]);
  assert.equal(todos[0].rio.estacion_ana, "Chosica");
  const conLectura = riosTrazados(cauces, [CHOSICA], [], [], { conSinLectura: true });
  assert.equal(conLectura.find((x) => x.rio.id === "rimac").sinLectura, false);
});

test("web_estados1: con ANA caída la tarjeta no dice 'Tranquilo' por la lluvia: dice desde cuándo falta la medición", () => {
  const trazados = riosTrazados(aligerar([RIMAC]), [], [], [], { conSinLectura: true });
  // usePanorama viejo: la lluvia evaluable dejaba el nivel en "normal" sin una sola lectura del río
  const z = calcularZona({ p: P_LIMA, trazados, origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.principal.rio.id, "rimac");
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.etiqueta, "Sin datos");
  assert.equal(z.titular.origen, "sin_medicion");
  assert.equal(z.titular.texto, "Sin medición reciente de ANA del río Rímac.");
  // el hook pide el historial (lib/consultasRio.js), con las estaciones del trazo por si el río tiene muchas
  assert.deepEqual(z.medidor.pedir, { rio: "Rimac", estaciones: ["Chosica"] });
  assert.equal(z.caudal, null);
  // con el historial: la estación más cercana y desde cuándo
  const ahora = new Date("2026-12-18T15:00:00-05:00");
  const ultimas = { "rio:Rimac": [{ ...CHOSICA, fecha: "2026-12-01", hora: "19:00" }] };
  const h = calcularZona({ p: P_LIMA, trazados, origen: LIMA, depto: "Lima", ahora, ultimas });
  assert.equal(h.titular.texto, "Sin medición de ANA del río Rímac desde el 1 dic.");
  assert.equal(h.medidor.ultima.texto, "Última lectura: 1 dic 19:00 (hace 16 días)");
  assert.equal(h.medidor.pedir, null);
  assert.equal(h.ultimaLectura.estacion, "Chosica");
  // una lectura de hace dos días no sostiene la calma
  const vieja = riosTrazados(aligerar([RIMAC]), [{ ...CHOSICA, fecha: "2026-12-16", hora: "07:00" }], [], []);
  assert.equal(estadoLectura({ ...CHOSICA, fecha: "2026-12-16", hora: "07:00" }, ahora).fresca, false);
  assert.equal(calcularZona({ p: P_LIMA, trazados: vieja, origen: LIMA, depto: "Lima", ahora }).nivel, "sin_dato");
  // la forma nueva de usePanorama: ríos conocidos sin medición, sin río cercano
  const p = { ...P_LIMA, riosConocidos: 12, riosConDato: 0, riosMedidos: 0, anaDesde: "2026-12-02T17:00:00Z" };
  const sinRio = calcularZona({ p, trazados, origen: [-12.5, -76.0], depto: "Lima", ahora });
  assert.equal(sinRio.nivel, "sin_dato");
  // ANA llega al resto del país y Lima no publica hace más de 30 h: la frase de titular.py _falta_larga
  assert.equal(sinRio.titular.texto, "No sabemos cómo están los ríos de Lima: los caudales de ANA no llegan a SIFEC desde el 2 dic.");
  // la consulta de caudales falló: no se deduce calma
  const err = calcularZona({ p: P_LIMA, trazados: [], origen: [-12.5, -76.0], depto: "Lima", consultas: { caudales: "error" }, ahora });
  assert.equal(err.nivel, "sin_dato");
  assert.equal(err.titular.texto, "No se pudo consultar los ríos de ANA. Revisa tu conexión.");
  assert.equal(err.titular.origen, "error");
});

test("cargando: 'Consultando', nunca 'Sin datos' mientras llegan las consultas", () => {
  const z = calcularZona({ p: { alertas: null, nivelLocal: "sin_dato", local: "Consultando las alertas…" }, origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.etiqueta, "Consultando");
  assert.equal(z.titular.origen, "cargando");
  assert.equal(z.titular.texto, "Consultando las alertas…");
  const rios = calcularZona({ p: P_LIMA, trazados: null, origen: LIMA, depto: "Lima", consultas: { caudales: "cargando" }, ahora: AHORA });
  assert.equal(rios.titular.texto, "Consultando los ríos de ANA…");
  assert.equal(rios.etiqueta, "Consultando");
  // con un aviso en el departamento, se esperan sus polígonos (si no, pasaría de ALERTA a Aviso al llegar)
  const pAviso = { ...P_LIMA, alertas: [{ zona: "Lima", tipo: "aviso", nivel: "alerta" }], nivelLocal: "alerta", avisosAqui: [{ nivel: "alerta" }] };
  const avisos = calcularZona({ p: pAviso, trazados: [], origen: LIMA, depto: "Lima", consultas: { avisos: "cargando" }, ahora: AHORA });
  assert.equal(avisos.titular.texto, "Consultando los avisos de SENAMHI…");
  // si la consulta de los polígonos falla, vale el nivel del departamento
  assert.equal(calcularZona({ p: pAviso, trazados: [], origen: LIMA, depto: "Lima", consultas: { avisos: "error" }, ahora: AHORA }).nivel, "alerta");
  // un río en alerta ya cargado no espera al resto
  const trazados = riosTrazados(aligerar([RIMAC]), [{ ...CHOSICA, lat: -12.05, lon: -77.0, valor: 120 }], [], []);
  const fuerte = calcularZona({ p: P_LIMA, trazados, origen: LIMA, depto: "Lima", consultas: { zonas: "cargando", caudales: "cargando" }, ahora: AHORA });
  assert.equal(fuerte.nivel, "alerta");
});

test("rios7: un vigilado a más de 30 km no es tu río (ni el medidor ni el titular de la BD hablan de él)", () => {
  const bd = { departamento: "Cajamarca", titular: "Cajamarca: el río Mashcón está tranquilo.", nivel: "normal", generado_en: AHORA.toISOString(), origen: "reglas" };
  const jaen = calcularZona({ p: P_CALMA, rios: [MASHCON_V], trazados: [], origen: [-5.7081, -78.8081], depto: "Cajamarca", titularBd: bd, ahora: AHORA });
  assert.equal(jaen.principal, null);
  assert.equal(jaen.medidor, null);
  assert.doesNotMatch(jaen.titular.texto, /Mashc/);
  assert.equal(jaen.titular.interpretado, undefined);
  assert.match(jaen.chips[0].texto, /^El río vigilado más cercano está a \d+ km \(Mashcón\)$/);
  // en Cajamarca el vigilado sigue mandando y el texto de la BD vale
  const caj = calcularZona({ p: P_CALMA, rios: [MASHCON_V], trazados: [], caudales: [CAUDAL], origen: [-7.16, -78.498], depto: "Cajamarca", titularBd: bd, ahora: AHORA });
  assert.equal(caj.principal.rio.id, "mashcon");
  assert.equal(caj.titular.texto, bd.titular);
  assert.equal(caj.titular.interpretado, "reglas");
});

test("web_estados10: el titular de la BD de otro departamento no se muestra", () => {
  const bd = { departamento: "Cajamarca", titular: "Cajamarca: aviso amarillo de SENAMHI por lluvias.", nivel: "normal", generado_en: AHORA.toISOString(), origen: "reglas" };
  const lima = calcularZona({ p: P_LIMA, rios: [], trazados: [], origen: [-12.5, -76.0], depto: "Lima", titularBd: bd, ahora: AHORA });
  assert.equal(lima.titular.interpretado, undefined);
  assert.equal(lima.resumenBd, null);
  assert.equal(lima.titular.texto, "Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI.");
  // el mismo texto, del departamento correcto, sí (con o sin tildes en el nombre)
  const bdLima = { ...bd, departamento: "LIMA", titular: "Lima: sin avisos de SENAMHI." };
  assert.equal(calcularZona({ p: P_LIMA, trazados: [], origen: [-12.5, -76.0], depto: "Lima", titularBd: bdLima, ahora: AHORA }).titular.texto, bdLima.titular);
});

test("alertas2: el aviso de lluvia vale donde está la persona (dentroDe), solo con las áreas que ya empezaron", () => {
  const area = (nivel, lonMin, lonMax, extra = {}) => ({
    tipo: "lluvia24h", anio: 2026, numero: null, tema: "lluvia", nivel, inicio: EN(-6), fin: EN(18), en_curso: true,
    geojson: { type: "Polygon", coordinates: [[[lonMin, -12.2], [lonMax, -12.2], [lonMax, -11.9], [lonMin, -11.9], [lonMin, -12.2]]] },
    ...extra,
  });
  const naranjaOeste = area(3, -77.2, -77.1);
  const amarilloAqui = area(2, -77.1, -76.9);
  assert.equal(nivelAvisoPunto([naranjaOeste], LIMA, AHORA).nivel, null);
  assert.equal(nivelAvisoPunto([naranjaOeste, amarilloAqui], LIMA, AHORA).nivel, "aviso");
  assert.equal(nivelAvisoPunto([naranjaOeste, area(4, -77.1, -76.9)], LIMA, AHORA).nivel, "emergencia");
  assert.equal(nivelAvisoPunto(null, LIMA, AHORA), null); // sin polígonos no se sabe
  assert.equal(nivelAvisoPunto([amarilloAqui], null, AHORA), null);
  // vencido, de otro tema o que todavía no empieza: no cuenta (contrato 5: como alerta.desde, el área
  // del domingo de un aviso no sube el punto el sábado, aunque otra área del mismo aviso ya rija)
  assert.equal(avisosQueCuentan([area(2, -77.1, -76.9, { fin: EN(-1) })], AHORA).length, 0);
  assert.equal(avisosQueCuentan([area(2, -77.1, -76.9, { tema: "temperatura" })], AHORA).length, 0);
  const tarde = area(3, -77.1, -76.9, { tipo: "aviso", numero: 401, inicio: EN(10), fin: EN(34) });
  assert.equal(avisosQueCuentan([tarde], AHORA).length, 0);
  const yaRige = { ...tarde, inicio: EN(-2), geojson: naranjaOeste.geojson };
  assert.deepEqual(avisosQueCuentan([tarde, yaRige], AHORA), [yaRige]);
  assert.equal(nivelAvisoPunto([tarde, yaRige], LIMA, AHORA).nivel, null);

  // Lima con un aviso naranja en otra provincia: la zona no pasa a ALERTA; el aviso va como contexto
  const p = { ...P_LIMA, alertas: [{ zona: "Lima", tipo: "aviso", nivel: "alerta" }], nivelLocal: "alerta", avisosAqui: [{ nivel: "alerta" }], nivelSinAvisos: "normal" };
  const z = calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [naranjaOeste, amarilloAqui], ahora: AHORA });
  assert.equal(z.nivel, "aviso");
  assert.equal(z.titular.texto, "Hoy en Lima: aviso amarillo de SENAMHI por lluvias.");
  assert.match(z.contexto, /^A \d+,\d km del centro de Lima rige un aviso naranja de SENAMHI por lluvias$/);
  assert.equal(z.chips.at(-1).clave, "contexto");
  // fuera de toda área: el nivel sin avisos, y la calma lo dice
  const fuera = calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [naranjaOeste], ahora: AHORA });
  assert.equal(fuera.nivel, "normal");
  assert.equal(fuera.titular.texto, "Tranquilo en Lima: no hay alertas de ríos y el aviso de SENAMHI por lluvias no cubre el centro de la ciudad.");
  // con los avisos de SENAMHI sin leer en la última revisión no hay calma (la app: Semaforo.nivelZona): el
  // titular dice qué falló y lo que se sabe de los ríos, y el aviso conocido sigue como contexto
  const salud = { avisos: { ts: AHORA.toISOString(), ok: false, fallas: ["tabla"], desde: null } };
  const caidos = calcularZona({ p: { ...p, salud }, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [naranjaOeste], ahora: AHORA });
  assert.equal(caidos.nivel, "sin_dato");
  assert.equal(caidos.etiqueta, "Sin datos");
  assert.equal(caidos.titular.origen, "fuente_caida");
  assert.equal(
    caidos.titular.texto,
    "SIFEC no pudo leer los avisos de SENAMHI en su última revisión (hoy 02:00): puede haber avisos nuevos que no se muestran. " +
      "En Lima, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de sus estaciones de SENAMHI."
  );
  assert.equal(caidos.chips.at(-1).clave, "contexto");
  // una falla menor (una parte no se leyó) mantiene la calma, pero no afirma nada de los avisos
  const menor = calcularZona({ p: { ...p, salud: { avisos: { ...salud.avisos, fallas: ["lluvia24h"] } } }, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [naranjaOeste], ahora: AHORA });
  assert.equal(menor.titular.texto, "Tranquilo en Lima: no hay alertas de ríos.");
  // sin el polígono que explica el nivel del departamento, se mantiene el del departamento
  assert.equal(calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", avisos: [amarilloAqui], ahora: AHORA }).nivel, "alerta");
  // sin ríos medidos (forma vieja de p, sin nivelSinAvisos) no se pinta verde
  assert.equal(nivelSinAvisos({}), "sin_dato");
  assert.equal(nivelSinAvisos({ riosConDato: 3 }), "normal");
  assert.equal(nivelSinAvisos({ nivelSinAvisos: "aviso" }), "aviso");
  const sinRios = calcularZona({ p: { ...p, nivelSinAvisos: undefined }, trazados: [], origen: LIMA, depto: "Lima", avisos: [naranjaOeste], ahora: AHORA });
  assert.equal(sinRios.nivel, "sin_dato");
  assert.equal(sinRios.titular.texto, "El aviso de SENAMHI por lluvias no cubre el centro de la ciudad; aquí SIFEC no tiene ríos de ANA con medición que pueda revisar.");
});

test("alertas1 y alertas3: el aviso hidrológico del río cercano sube la zona y el titular lo nombra; uno indeterminado nunca desaparece", () => {
  const TUMBES = {
    ...RIMAC, rio_ana: "tumbes", rio: "Tumbes", nombre: "Río Tumbes", departamento: "Tumbes", km: 130, estaciones: ["El Tigre"],
    cauce_lejos: { type: "MultiLineString", coordinates: [[[-80.46, -3.77], [-80.455, -3.6], [-80.45, -3.5]]] },
  };
  const elTigre = { estacion: "El Tigre", rio: "Tumbes", lat: -3.7688, lon: -80.4568, valor: 426.91, unidad: "m³/s", umbral_alerta: 700, umbral_emergencia: 1000 };
  const estaciones = [{ cod: "200202", nombre: "EL TIGRE", tipo: "H", lat: -3.76848, lon: -80.45685 }];
  const rojo = { ca: 1686, ce: "200202", numero: 1686, nivel: 4, sentido: "crecida", titulo: "AVISO HIDROLÓGICO - ESTACIÓN EL TIGRE", fin: EN(21) };
  const tumbes = [-3.5669, -80.4515];
  const con = (h) => riosTrazados(aligerar([TUMBES]), [elTigre], [{ rio_ana: "tumbes", avisos_hidro: [h] }], []);
  const z = calcularZona({ p: P_CALMA, trazados: con(rojo), origen: tumbes, depto: "Tumbes", estaciones, ahora: AHORA });
  assert.equal(z.nivel, "emergencia"); // antes: el semáforo seguía en "Tranquilo"
  assert.match(z.titular.texto, /^Emergencia: aviso hidrológico rojo de SENAMHI para el río Tumbes en El Tigre \(a 2\d km\)\.$/);
  assert.ok(z.instruccion);
  assert.equal(ubicarAvisoHidro(rojo, { estaciones }).nombre, "El Tigre");
  // sin la tabla de estaciones, por el nombre del título y las lecturas de ANA
  assert.equal(ubicarAvisoHidro({ ...rojo, ce: null }, { lecturas: [elTigre] }).nombre, "El Tigre");
  // "indeterminado" (no dice si es crecida o descenso): atentos, con su color y la frase
  const ind = calcularZona({ p: P_CALMA, trazados: con({ ...rojo, sentido: "indeterminado" }), origen: tumbes, depto: "Tumbes", estaciones, ahora: AHORA });
  assert.equal(ind.nivel, "aviso");
  assert.equal(ind.titular.texto, "Atentos en Tumbes: SENAMHI emitió un aviso hidrológico rojo para el río Tumbes; no indica si es crecida o descenso.");
  // de descenso: no cuenta
  const desc = calcularZona({ p: P_CALMA, trazados: con({ ...rojo, sentido: "descenso" }), origen: tumbes, depto: "Tumbes", estaciones, ahora: AHORA });
  assert.equal(desc.nivel, "normal");
  // la estación del aviso a más de 50 km: no sube tu zona, va en un chip
  const lejos = avisosHidroCerca([rojo], [-3.0, -80.45], { estaciones, kmRio: 130, ahora: AHORA });
  assert.equal(lejos.locales.length, 0);
  assert.equal(lejos.otros[0].nombre, "El Tigre");
  assert.ok(lejos.otros[0].km > 80);
  // sin estación ubicable: cuenta si el río es corto, va aparte si es largo
  const sinLugar = { ...rojo, ce: null, titulo: "AVISO HIDROLÓGICO" };
  assert.equal(avisosHidroCerca([sinLugar], tumbes, { kmRio: 130, ahora: AHORA }).locales.length, 1);
  assert.equal(avisosHidroCerca([sinLugar], tumbes, { kmRio: 1138, ahora: AHORA }).locales.length, 0);
  // sin origen, todos son locales (como antes)
  assert.equal(avisosHidroCerca([rojo], null, { ahora: AHORA }).locales.length, 1);
});

test("rios12: sin río cercano, el medidor y el titular usan la estación suelta a 15 km o menos (lago Titicaca)", () => {
  const enafer = { estacion: "Muelle Enafer", rio: "Titicaca", lat: -15.83647, lon: -70.016, valor: 3808.27, unidad: "m.s.n.m", umbral_alerta: 3809, umbral_emergencia: 3810.25 };
  const puno = [-15.8402, -70.0219];
  const s = medidorSuelto([enafer], puno);
  assert.equal(s.c.estacion, "Muelle Enafer");
  assert.ok(s.km < 1);
  assert.equal(s.rio.nombre, "Lago Titicaca");
  assert.equal(medidorSuelto([enafer], [-15.4997, -70.1336]), null); // Juliaca, a 40 km
  // con nivel de alerta manda sobre una sin él aunque esté más cerca
  const sinNivel = { estacion: "Otra", rio: "Titicaca", lat: -15.8402, lon: -70.0219, valor: 3808, unidad: "m.s.n.m" };
  assert.equal(medidorSuelto([sinNivel, enafer], puno).c.estacion, "Muelle Enafer");
  const z = calcularZona({ p: P_CALMA, trazados: [], sueltas: [enafer], origen: puno, depto: "Puno", ahora: AHORA });
  assert.equal(z.medidor.suelta, true);
  assert.equal(z.medidor.c.estacion, "Muelle Enafer");
  assert.equal(z.caudal.estacion, "Muelle Enafer");
  assert.equal(z.principal.rio.centro_lat, enafer.lat); // "ver en el mapa" encuadra la estación
  assert.equal(z.titular.texto, "Tranquilo en Puno: el lago Titicaca está en su nivel normal y no hay avisos de SENAMHI.");
  assert.equal(z.hayRios, false);
});

test("rios2: la zona estimada solo 'cubre' el lugar si es de su tramo", () => {
  assert.equal(zonaCubre({ metrosRio: 600, zona: { dentro: false, metros: 56_000 } }), false); // Huánuco
  assert.equal(zonaCubre({ metrosRio: 800, zona: { dentro: false, metros: 700 } }), true); // Lima
  assert.equal(zonaCubre({ metrosRio: 15_900, zona: { dentro: false, metros: 15_500 } }), true); // Cusco
  assert.equal(zonaCubre({ metrosRio: 400, zona: { dentro: false, metros: 2_500 } }), false);
  assert.equal(zonaCubre({ metrosRio: 400, zona: { dentro: true, metros: 0 } }), true);
  assert.equal(zonaCubre({ metrosRio: 400, zona: null }), false);
});

test("rios16 y unslop1: artículo de la quebrada, rótulos en tipo oración y texto oscuro sobre naranja y gris", () => {
  assert.equal(nombreRio({ nombre: "Quebrada Ingenio" }), "quebrada Ingenio");
  assert.equal(elRio({ nombre: "Quebrada Ingenio" }), "la quebrada Ingenio");
  assert.equal(delRio({ nombre: "Quebrada Ingenio" }), "de la quebrada Ingenio");
  assert.equal(delRio({ nombre: "Río Rímac" }), "del río Rímac");
  assert.equal(elRio({ nombre: "Lago Titicaca" }), "el lago Titicaca");
  const quebrada = { ...RIO, nombre: "Quebrada Ingenio", trazado: true };
  assert.equal(chipsDistancia({ metrosRio: 2_000, zona: null }, quebrada)[0].despues, " de la quebrada Ingenio (trazo de ANA)");
  for (const t of Object.values(ETIQUETA_NIVEL)) assert.notEqual(t, t.toUpperCase());
  // texto oscuro sobre los rellenos claros; blanco solo sobre el rojo
  for (const n of ["normal", "aviso", "alerta", "sin_dato"]) assert.equal(TONOS[n].sobre, "#171717");
  assert.equal(TONOS.emergencia.sobre, "#FFFFFF");
});

test("río medido hoy sin nivel de alerta de ANA: no se dice 'sin ríos' ni 'Sin datos' mientras carga", () => {
  const sinUmbral = { ...CHOSICA, umbral_alerta: null, umbral_emergencia: null };
  const trazados = riosTrazados(aligerar([RIMAC]), [sinUmbral], [], [], { conSinLectura: true });
  const pSinDato = { ...P_LIMA, nivelLocal: "sin_dato", motivoSinDato: "sin_cobertura" };
  const z = calcularZona({ p: pSinDato, trazados, caudales: [sinUmbral], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.principal.rio.id, "rimac");
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.origen, "sin_cobertura");
  assert.equal(z.titular.texto, "El río Rímac no tiene un nivel de alerta de ANA con el que comparar su medición.");
  assert.equal(z.medidor.c.estacion, "Chosica"); // el medidor sigue mostrando su valor
  // mientras usePanorama consulta sus ríos se dice "Consultando", no "Sin datos"
  const pCargando = { ...pSinDato, motivoSinDato: "rios_cargando", local: "Consultando los ríos de ANA…" };
  const c = calcularZona({ p: pCargando, trazados, caudales: [sinUmbral], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(c.titular.origen, "cargando");
  assert.equal(c.etiqueta, "Consultando");
  // con el departamento en calma, la calma no nombra un río que no se puede comparar
  const n = calcularZona({ p: P_LIMA, trazados, caudales: [sinUmbral], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(n.titular.texto, "Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI.");
});

test("fuentes y notas: la hora de los ríos es la de la medición; las fuentes caídas van bajo el titular", () => {
  const ahora = new Date("2026-12-18T15:00:00-05:00");
  assert.equal(textoUltimaLectura({ fecha: "2026-12-01", hora: "19:00" }, ahora), "Última lectura: 1 dic 19:00 (hace 16 días)");
  assert.equal(textoUltimaLectura({ fecha: "2026-12-18", hora: "06:00" }, ahora), "Última lectura: hoy 06:00 (hace 9 h)");
  assert.equal(textoUltimaLectura({}, ahora), null);
  const f = lineaFuentes({ porGps: true, anaUltima: "2026-12-02T00:00:00Z", anaVieja: true, ahora });
  assert.equal(f[1].texto, "ríos ANA sin actualizar desde 1 dic 19:00");
  assert.equal(f[1].mal, true);
  const fallas = [
    { servicio: "avisos", codigo: "avisos", texto: "SIFEC no pudo leer los avisos de SENAMHI." },
    { servicio: "rios", codigo: "rios", texto: "SIFEC no pudo leer los avisos hidrológicos de SENAMHI." },
    { servicio: "ingesta", codigo: "lluvia24h", texto: "lluvia de 24 h" },
    { servicio: "pronostico", codigo: "pronostico", texto: "pronóstico" },
    { servicio: "ingesta", codigo: "ana", texto: "ANA no respondió en la última actualización." },
  ];
  assert.deepEqual(notasZona({ fallasFuentes: fallas }), ["SIFEC no pudo leer los avisos de SENAMHI.", "ANA no respondió en la última actualización."]);
  assert.equal(notasZona({ fallasFuentes: fallas }, { hayRio: true }).length, 3);
  assert.deepEqual(notasZona({}), []);
  // con los avisos de SENAMHI sin leer no hay calma: el titular dice qué falló y lo que se sabe de los ríos
  // (la app: Semaforo.fraseZona), y la nota no lo repite
  const salud = { avisos: { ts: "2026-12-18T19:48:00Z", ok: false, fallas: ["tabla"], desde: null } };
  const mashcon = { ...CAUDAL, departamento: "Cajamarca" };
  const z = calcularZona({ p: { ...P_CALMA, salud, fallasFuentes: fallas.slice(0, 1) }, rios: [MASHCON_V], trazados: [], caudales: [mashcon], origen: [-7.16, -78.498], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.origen, "fuente_caida");
  assert.equal(
    z.titular.texto,
    "SIFEC no pudo leer los avisos de SENAMHI. Ningún río de ANA está en alerta en Cajamarca: su estación con nivel de alerta, medida en las últimas 30 horas, no lo pasa."
  );
  assert.deepEqual(z.notas, []);
  // con una falla menor el río medido sigue sosteniendo la calma, sin "no hay avisos"
  const menor = { avisos: { ...salud.avisos, fallas: ["lluvia24h"] } };
  const m = calcularZona({ p: { ...P_CALMA, salud: menor }, rios: [MASHCON_V], trazados: [], caudales: [mashcon], origen: [-7.16, -78.498], depto: "Cajamarca", ahora: AHORA });
  assert.equal(m.titular.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo.");
});

// ---------------------------------------------------------------------------
// Revisión de la tarjeta (bloqueantes y mayores): ANA atrasada, avisos hidrológicos sin ubicar, un
// nivel fuerte que no espera, el río en alerta lejos, fallas que no son calma
// ---------------------------------------------------------------------------
import { ETIQUETA_FALLO, ETIQUETA_SIN_RED, LECTURA_ATRASADA_H, alertasRioLejanas, estacionDeAlerta } from "./zonaAhora.js";
import { hhmmPeru } from "./tiempo.js";

const HACE = (h) => new Date(AHORA.getTime() - h * 3_600_000);
const lecturaDeHace = (c, h) => ({ ...c, fecha: fechaPeru(HACE(h)), hora: hhmmPeru(HACE(h)) });
// un área de aviso de lluvia de SENAMHI vigente sobre Lima (nivel 2 amarillo, 3 naranja, 4 rojo)
const avisoSobreLima = (nivel) => ({
  tipo: "lluvia24h", anio: 2026, numero: null, tema: "lluvia", nivel, inicio: EN(-6), fin: EN(18), en_curso: true,
  geojson: { type: "Polygon", coordinates: [[[-77.1, -12.2], [-76.9, -12.2], [-76.9, -11.9], [-77.1, -11.9], [-77.1, -12.2]]] },
});

test("ANA atrasada (salud): una lectura vale 3 h, no 30, y la tarjeta dice que ANA no envía datos", () => {
  // la ventana del titular del servidor con ANA caída (titular.py FRESCO_H)
  assert.equal(LECTURA_ATRASADA_H, 3);
  const chosica10 = lecturaDeHace(CHOSICA, 10);
  const trazados = riosTrazados(aligerar([RIMAC]), [chosica10], [], [], { conSinLectura: true });
  // con ANA al día, una lectura de hace 10 h vale (la ventana es de 30 h)
  const bien = calcularZona({ p: P_LIMA, trazados, caudales: [chosica10], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(bien.nivel, "normal");
  assert.equal(bien.anaAtrasada, false);
  assert.equal(bien.medidor.fresca, true);
  // ANA sin enviar datos: el latido de la ingesta trae la falla de ANA y su medición más nueva es de hace 10 h
  const ultima = HACE(10).toISOString();
  const pAtr = { ...P_LIMA, salud: { ingesta: { viejo: false, fallas: ["ana:timeout"] } }, frescura: { ana: { ultima, edadH: 10 } } };
  const z = calcularZona({ p: pAtr, trazados, caudales: [chosica10], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.anaAtrasada, true);
  assert.equal(z.nivel, "sin_dato"); // antes: "Tranquilo" con una lectura de hace 10 h y ANA caída
  assert.equal(z.titular.origen, "sin_medicion");
  assert.match(z.titular.texto, /^Sin medición reciente de ANA del río Rímac: ANA no envía datos desde (ayer a )?las \d\d:\d\d\.$/);
  assert.equal(z.medidor.fresca, false); // el medidor se dibuja vacío, con la última lectura y su edad
  assert.ok(z.medidor.ultima);
  const ana = z.fuentes.find((f) => f.texto.startsWith("ríos ANA"));
  assert.match(ana.texto, /^ríos ANA sin actualizar desde /);
  assert.equal(ana.mal, true);
  // si usePanorama trae p.anaAtrasada, manda
  const conBandera = calcularZona({ p: { ...P_LIMA, anaAtrasada: true }, trazados, caudales: [chosica10], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(conBandera.nivel, "sin_dato");
  assert.match(conBandera.titular.texto, /\(último dato del río: .+\)\.$/); // otra medición que la más nueva del país
  // una de hace 4 h tampoco vale con ANA atrasada (con la ventana de 6 h la tarjeta seguía en verde); al día, sí
  const chosica4 = lecturaDeHace(CHOSICA, 4);
  const trazados4 = riosTrazados(aligerar([RIMAC]), [chosica4], [], [], { conSinLectura: true });
  const z4 = calcularZona({ p: { ...P_LIMA, anaAtrasada: true }, trazados: trazados4, caudales: [chosica4], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z4.nivel, "sin_dato");
  assert.equal(z4.medidor.fresca, false);
  assert.equal(calcularZona({ p: P_LIMA, trazados: trazados4, caudales: [chosica4], origen: LIMA, depto: "Lima", ahora: AHORA }).nivel, "normal");
});

import { deCuando } from "./tiempo.js";

test("un río en alerta con su medición vieja: la hora de su último dato va una sola vez", () => {
  // ANA atrasada (su medición más nueva del país, de hace 4 h) y el Mashcón en alerta con una lectura de hace 18 h
  const c = lecturaDeHace({ ...CAUDAL, valor: 16, departamento: "Cajamarca", lat: -7.15, lon: -78.5 }, 18);
  const iso = momentoLectura(c);
  const rios = [{ rio: RIO, estado: estadoZona({ caudal: c, ahora: AHORA, ventanaH: LECTURA_ATRASADA_H }) }];
  const p = { ...P_CALMA, nivelLocal: "alerta", anaAtrasada: true, riosConocidos: 1, riosConDato: 0, frescura: { ana: { ultima: HACE(4).toISOString() }, anaDepto: { ultima: iso } } };
  const z = calcularZona({ p, rios, trazados: [], caudales: [c], origen: [-7.15, -78.501], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "alerta");
  // antes: "... (ANA, <día> 08:00). Último dato de ANA de ayer a las 08:00; puede haber cambiado." y además la nota
  // "Sin medición reciente de ANA del río Mashcón desde ayer a las 08:00."
  assert.equal(z.titular.texto, `Alerta: el río Mashcón pasó su nivel de alerta (ANA). Último dato de ANA ${deCuando(iso, HOY)}; puede haber cambiado.`);
  assert.equal(z.titular.diceDato, true);
  assert.ok(!z.notas.some((n) => n.startsWith("Sin medición reciente")), JSON.stringify(z.notas));
  const hora = hhmmPeru(new Date(iso));
  assert.equal([z.titular.texto, ...z.notas].join(" ").split(hora).length - 1, 1);
  // con ANA al día y la medición de hace 1 h, la hora entre paréntesis, como siempre
  const c1 = lecturaDeHace({ ...CAUDAL, valor: 16, departamento: "Cajamarca", lat: -7.15, lon: -78.5 }, 1);
  const alDia = calcularZona({
    p: { ...P_CALMA, nivelLocal: "alerta", anaAtrasada: false, riosConocidos: 1, riosConDato: 1 },
    rios: [{ rio: RIO, estado: estadoZona({ caudal: c1, ahora: AHORA }) }], trazados: [], caudales: [c1], origen: [-7.15, -78.501], porGps: true, depto: "Cajamarca", ahora: AHORA,
  });
  assert.equal(alDia.titular.texto, `Alerta: el río Mashcón pasó su nivel de alerta (ANA, ${hhmmPeru(new Date(momentoLectura(c1)))}).`);
  assert.equal(alDia.titular.diceDato, undefined);
});

test("avisos hidrológicos sin ubicar: se espera la tabla de estaciones; si falló, cuentan como 'atentos' y lo dicen", () => {
  const LARGO = { ...RIMAC, km: 400 }; // en un río largo, un aviso sin estación ubicable no cuenta entero
  const amarillo = { ca: 9, ce: "999999", numero: 9, nivel: 2, sentido: "crecida", titulo: "AVISO HIDROLÓGICO - ESTACIÓN PUENTE LEJANO", fin: EN(12) };
  const trazados = riosTrazados(aligerar([LARGO]), [CHOSICA], [{ rio_ana: "rimac", avisos_hidro: [amarillo] }], []);
  const base = { p: P_LIMA, trazados, caudales: [CHOSICA], origen: LIMA, depto: "Lima", ahora: AHORA };
  // la tabla todavía no llega: "Consultando", no "Tranquilo"
  const cargando = calcularZona({ ...base, estaciones: null, consultas: { estaciones: "cargando" } });
  assert.equal(cargando.titular.origen, "cargando");
  assert.equal(cargando.etiqueta, "Consultando");
  assert.equal(cargando.titular.texto, "Consultando los avisos hidrológicos de SENAMHI…");
  // la tabla no se pudo leer: puede ser de tu tramo; atentos, con la estación, y nunca "no hay avisos"
  const error = calcularZona({ ...base, estaciones: null, consultas: { estaciones: "error" } });
  assert.equal(error.nivel, "aviso");
  assert.equal(error.titular.texto, "Atentos en Lima: aviso hidrológico amarillo de SENAMHI para el río Rímac en Puente Lejano; SIFEC no pudo ubicar su estación.");
  assert.doesNotMatch(error.titular.texto, /no hay avisos/);
  assert.equal(error.chips.some((c) => c.clave === "hidro"), false); // el titular ya lo dice
  // la tabla llegó y la estación no está en ella: de otro tramo (chip), y la calma solo habla de la lluvia
  const listo = calcularZona({ ...base, estaciones: [], consultas: { estaciones: "listo" } });
  assert.equal(listo.nivel, "normal");
  assert.match(listo.titular.texto, / y no hay avisos de SENAMHI por lluvias aquí\.$/);
  assert.equal(listo.chips.find((c) => c.clave === "otra_estacion").texto, "En Puente Lejano rige un aviso hidrológico amarillo de SENAMHI para el río Rímac");
});

test("el aviso hidrológico de tu río va en un chip cuando el titular habla del aviso de lluvia", () => {
  const amarillo = { ca: 7, ce: "155555", numero: 7, nivel: 2, sentido: "crecida", titulo: "AVISO HIDROLÓGICO - ESTACIÓN CHOSICA", fin: EN(12) };
  const estaciones = [{ cod: "155555", nombre: "CHOSICA", tipo: "H", lat: CHOSICA.lat, lon: CHOSICA.lon }];
  const trazados = riosTrazados(aligerar([RIMAC]), [CHOSICA], [{ rio_ana: "rimac", avisos_hidro: [amarillo] }], []);
  const p = { ...P_LIMA, alertas: [{ zona: "Lima", tipo: "aviso", nivel: "aviso", referencia: "SENAMHI aviso 400" }], nivelLocal: "aviso", avisosAqui: [{ nivel: "aviso", referencia: "SENAMHI aviso 400" }] };
  const z = calcularZona({ p, trazados, caudales: [CHOSICA], origen: LIMA, depto: "Lima", estaciones, ahora: AHORA });
  assert.equal(z.titular.texto, "Hoy en Lima: aviso amarillo de SENAMHI por lluvias.");
  const chip = z.chips.find((c) => c.clave === "hidro");
  assert.match(chip.texto, /^Aviso hidrológico amarillo de SENAMHI para el río Rímac en Chosica \(a \d+ km\)$/);
  assert.equal(chip.nivel, "aviso");
  // sin el aviso de lluvia, el titular nombra el aviso hidrológico y no hay chip repetido
  const solo = calcularZona({ p: P_LIMA, trazados, caudales: [CHOSICA], origen: LIMA, depto: "Lima", estaciones, ahora: AHORA });
  assert.equal(solo.titular.texto, "Atentos en Lima: aviso hidrológico amarillo de SENAMHI para el río Rímac.");
  assert.equal(solo.chips.some((c) => c.clave === "hidro"), false);
});

test("un nivel fuerte ya sabido no espera: el aviso del punto se dice aunque falten los ríos o alerta_actual", () => {
  const cargandoRios = { caudales: "cargando", cauces: "cargando" };
  // aviso rojo sobre el punto mientras ANA sigue cargando
  const rojo = calcularZona({ p: P_LIMA, trazados: null, origen: LIMA, depto: "Lima", avisos: [avisoSobreLima(4)], consultas: cargandoRios, ahora: AHORA });
  assert.equal(rojo.nivel, "emergencia");
  assert.equal(rojo.titular.texto, "Emergencia en Lima: aviso rojo de SENAMHI por lluvias.");
  assert.ok(rojo.instruccion);
  // aviso naranja del departamento con sus polígonos ya llegados (no cubren nada visible): vale el del departamento
  const pAviso = { ...P_LIMA, alertas: [{ zona: "Lima", tipo: "aviso", nivel: "alerta" }], nivelLocal: "alerta", avisosAqui: [{ nivel: "alerta" }] };
  const depto = calcularZona({ p: pAviso, trazados: null, origen: LIMA, depto: "Lima", avisos: [], consultas: cargandoRios, ahora: AHORA });
  assert.equal(depto.nivel, "alerta");
  assert.equal(depto.titular.texto, "Alerta en Lima: aviso naranja de SENAMHI por lluvias.");
  // alerta_actual no respondió: el aviso del punto igual se dice y una nota cuenta lo que falta
  const pError = { alertas: null, nivelLocal: "sin_dato", errores: { alertas: true }, local: "No se pudo consultar las alertas. Revisa tu conexión." };
  const sinAlertas = calcularZona({ p: pError, trazados: [], origen: LIMA, depto: "Lima", avisos: [avisoSobreLima(2)], ahora: AHORA });
  assert.equal(sinAlertas.nivel, "aviso");
  assert.equal(sinAlertas.nivelPunto, "aviso");
  assert.equal(sinAlertas.titular.texto, "Hoy en Lima: aviso amarillo de SENAMHI por lluvias.");
  assert.ok(sinAlertas.notas.includes("No se pudo consultar las demás alertas (ríos de ANA y lluvia medida). Revisa tu conexión."));
  // sin polígono que cubra el punto, el error se dice como error
  const nada = calcularZona({ p: pError, trazados: [], origen: LIMA, depto: "Lima", avisos: [], ahora: AHORA });
  assert.equal(nada.titular.origen, "error");
  assert.equal(nada.etiqueta, ETIQUETA_FALLO);
  assert.equal(calcularZona({ p: pError, trazados: [], origen: LIMA, depto: "Lima", avisos: [], enLinea: false, ahora: AHORA }).etiqueta, ETIQUETA_SIN_RED);
});

test("alertas12: un río de ANA en alerta lejos del punto no pone en alerta a todo el departamento", () => {
  const caudales = [
    { estacion: "Pucallpa", rio: "Ucayali", lat: -8.37, lon: -74.52, valor: 146.15, unidad: "m.s.n.m.", umbral_alerta: 146, umbral_emergencia: 147 },
    { estacion: "Pucallpa", rio: "Aguaytía", lat: -9.0, lon: -75.5, valor: 1, unidad: "m³/s" }, // homónima de otro río
  ];
  assert.equal(estacionDeAlerta({ referencia: "Pucallpa (Ucayali)" }, caudales).rio, "Ucayali");
  assert.equal(estacionDeAlerta({ referencia: "Pucallpa" }, caudales), null); // dos homónimas sin río: no se adivina
  assert.equal(estacionDeAlerta({ referencia: "Nauta (Marañón)" }, caudales), null);
  assert.equal(estacionDeAlerta(null, caudales), null);
  const fila = { zona: "Ucayali", tipo: "caudal", nivel: "alerta", referencia: "Pucallpa (Ucayali)" };
  const atalaya = [-10.73, -73.76]; // a ~275 km de Pucallpa
  const lejanas = alertasRioLejanas([fila], caudales, atalaya);
  assert.equal(lejanas.length, 1);
  assert.equal(lejanas[0].rio, "Río Ucayali");
  assert.equal(lejanas[0].estacion, "Pucallpa");
  assert.ok(lejanas[0].km > 250 && lejanas[0].km < 300, `${lejanas[0].km}`);
  assert.deepEqual(alertasRioLejanas([fila], caudales, [-8.3791, -74.5539]), []); // en Pucallpa no es lejana
  assert.deepEqual(alertasRioLejanas([{ ...fila, tipo: "aviso" }], caudales, atalaya), []);
  assert.deepEqual(alertasRioLejanas([fila], caudales, null), []);

  const p = { ...P_CALMA, alertas: [fila], nivelLocal: "alerta", riosAqui: [fila], local: "En Ucayali: un río pasó su nivel de alerta." };
  const z = calcularZona({ p, trazados: [], caudales, origen: atalaya, depto: "Ucayali", ahora: AHORA });
  assert.equal(z.nivel, "aviso"); // antes: ALERTA y "Aléjate de la orilla" a 275 km
  assert.equal(z.titular.origen, "rio_lejos");
  assert.match(z.titular.texto, /^Atentos en Ucayali: el río Ucayali está en alerta en Pucallpa \(a \d+ km\), según ANA\.$/);
  assert.equal(z.instruccion, null);
  // en Pucallpa la alerta es la tuya
  const enPucallpa = calcularZona({ p, trazados: [], caudales, origen: [-8.3791, -74.5539], depto: "Ucayali", ahora: AHORA });
  assert.equal(enPucallpa.nivel, "alerta");
  assert.equal(enPucallpa.titular.texto, "Alerta en Ucayali: un río pasó su nivel de alerta (ANA).");
  // si la estación no se puede ubicar (caudal_actual falló), cuenta para todo el departamento, como antes
  assert.equal(calcularZona({ p, trazados: [], caudales: [], origen: atalaya, depto: "Ucayali", consultas: { caudales: "error" }, ahora: AHORA }).nivel, "alerta");
  // mientras caudal_actual llega no se afirma ALERTA (puede ser lejana)
  const c = calcularZona({ p, trazados: null, caudales: [], origen: atalaya, depto: "Ucayali", consultas: { caudales: "cargando" }, ahora: AHORA });
  assert.equal(c.titular.origen, "cargando");
  // con un aviso amarillo en la zona manda el aviso y el río lejano va en un chip
  const avisoFila = { zona: "Ucayali", tipo: "aviso", nivel: "aviso", referencia: "SENAMHI aviso 400" };
  const pAviso = { ...p, alertas: [fila, avisoFila], avisosAqui: [avisoFila] };
  const conAviso = calcularZona({ p: pAviso, trazados: [], caudales, origen: atalaya, depto: "Ucayali", ahora: AHORA });
  assert.equal(conAviso.titular.texto, "Hoy en Ucayali: aviso amarillo de SENAMHI por lluvias.");
  assert.match(conAviso.chips.find((x) => x.clave === "rio_lejos").texto, /^El río Ucayali está en alerta en Pucallpa \(a \d+ km\), según ANA$/);
});

test("fallas que no son calma: ríos vigilados sin consultar, medición de ANA que falló, chip sin nombre", () => {
  // la calma de un trazo medido a 40 km no habla de tu río si los ríos vigilados no se pudieron consultar
  const trazados = riosTrazados(aligerar([RIMAC]), [CHOSICA], [], [], { conSinLectura: true });
  const rios = Object.defineProperties([], { error: { value: true }, cargando: { value: false } });
  const z = calcularZona({ p: P_LIMA, rios, trazados, caudales: [CHOSICA], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.origen, "error");
  assert.equal(z.titular.texto, "No se pudo consultar los ríos vigilados de Lima. Revisa tu conexión.");
  assert.equal(z.etiqueta, ETIQUETA_FALLO);
  // con la estación de tu tramo cerca, su calma sí vale
  const cerca = calcularZona({ p: P_LIMA, rios, trazados, caudales: [CHOSICA], origen: [-11.94, -76.7], depto: "Lima", ahora: AHORA });
  assert.equal(cerca.nivel, "normal");
  // la consulta de caudales falló y el titular habla de otra cosa: la nota dice que falló, no "sin medición"
  const pAviso = { ...P_LIMA, alertas: [{ zona: "Lima", tipo: "aviso", nivel: "aviso" }], nivelLocal: "aviso", avisosAqui: [{ nivel: "aviso" }] };
  const sinLectura = riosTrazados(aligerar([RIMAC]), [], [], [], { conSinLectura: true });
  const err = calcularZona({ p: pAviso, trazados: sinLectura, origen: LIMA, depto: "Lima", consultas: { caudales: "error" }, ahora: AHORA });
  assert.equal(err.titular.origen, "aviso");
  assert.ok(err.notas.includes("No se pudo consultar la medición de ANA. Revisa tu conexión."), JSON.stringify(err.notas));
  assert.equal(err.notas.some((n) => /^Sin medición reciente/.test(n)), false);
  // sin el latido de los avisos (usePanorama avisosSinConfirmar) la calma no afirma "no hay avisos"
  const sinConfirmar = calcularZona({ p: { ...P_LIMA, avisosSinConfirmar: true }, trazados, caudales: [CHOSICA], origen: [-11.94, -76.7], depto: "Lima", ahora: AHORA });
  assert.equal(sinConfirmar.titular.texto, "Tranquilo en Lima: el río Rímac está tranquilo.");
  // un río sin nombre no rompe el chip
  assert.equal(chipsDistancia({ metrosRio: 42_000, zona: null }, { id: "x", nombre: null })[0].texto, "El río vigilado más cercano está a 42 km (sin nombre)");
});

// ---------------------------------------------------------------------------
// contrato 5 en el punto, lugar de la calma, avisos que todavía no rigen, ríos sin
// estación, la red hidrométrica de SENAMHI y lo que viene
// ---------------------------------------------------------------------------
import { areasDeFila, filasEnPunto, numeroHidro, proximaZona, puntoEnCiudad, senamhiDelRio, textoAvisoLluvia } from "./zonaAhora.js";
import { DIAS, diaSemana } from "./tiempo.js";

// un área de aviso_vigente: un rectángulo [lonMin, lonMax] x [latMin, latMax]
// (los avisos numerados llegan con tipo "meteorologico"; el de 24 h, "lluvia24h")
const areaAviso = (nivel, [lonMin, lonMax], [latMin, latMax], extra = {}) => ({
  tipo: "meteorologico", anio: 2026, numero: 522, tema: "lluvia", nivel, inicio: EN(-6), fin: EN(18), en_curso: true, departamentos: ["Lima"],
  geojson: { type: "Polygon", coordinates: [[[lonMin, latMin], [lonMax, latMin], [lonMax, latMax], [lonMin, latMax], [lonMin, latMin]]] },
  ...extra,
});
// una fila 'aviso' de alerta_actual del modelo por zona (contrato 5)
const filaAviso = (nivel, extra = {}) => ({ tipo: "aviso", referencia: "SENAMHI aviso 522", zona: "Lima", nivel, detalle: "", cobertura: 0.1, en_capital: false, ...extra });
// "domingo 20" del día de una hora ISO
const diaDe = (iso) => {
  const dia = fechaPeru(new Date(iso));
  return `${DIAS[diaSemana(dia)]} ${Number(dia.slice(8))}`;
};

test("contrato 5 en el punto: dentro de un área, su nivel; fuera de todas, una fila parcial no sube; en la ciudad, la que llega a ella cuenta entera", () => {
  const rojoLejos = areaAviso(4, [-76.5, -76.3], [-12.3, -12.1]); // a ~60 km al este de Lima
  const amarilloAqui = areaAviso(2, [-77.1, -76.9], [-12.2, -11.9]);
  // el departamento: rojo en una parte (fila parcial) y amarillo que cubre bastante (entera)
  const filas = [filaAviso("emergencia"), filaAviso("aviso", { cobertura: 0.6 })];
  const p = { ...P_LIMA, alertas: filas, nivelLocal: "aviso", nivelSinAvisos: "normal", avisosAqui: [{ referencia: "SENAMHI aviso 522", nivel: "emergencia", nivelEfectivo: "aviso", parcial: true }] };
  // en Lima (dentro del amarillo): aviso, y el rojo de la otra parte va como contexto
  const z = calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [rojoLejos, amarilloAqui], ahora: AHORA });
  assert.equal(z.nivel, "aviso");
  assert.equal(z.titular.texto, "Hoy en Lima: aviso amarillo de SENAMHI por lluvias.");
  assert.match(z.contexto, /^En otras partes de Lima rige un aviso rojo de SENAMHI por lluvias$/);
  // dentro del área roja: emergencia, aunque la fila del departamento sea parcial
  const enRojo = calcularZona({ p, trazados: [], origen: [-12.2, -76.4], porGps: true, depto: "Lima", avisos: [rojoLejos, amarilloAqui], ahora: AHORA });
  assert.equal(enRojo.nivel, "emergencia");
  assert.equal(enRojo.titular.texto, "Emergencia en Lima: aviso rojo de SENAMHI por lluvias.");
  // fuera de toda área (y lejos de la ciudad): ninguna fila sube el punto
  const fuera = calcularZona({ p, trazados: [], origen: [-11.5, -77.6], porGps: true, depto: "Lima", avisos: [rojoLejos, amarilloAqui], ahora: AHORA });
  assert.equal(fuera.nivel, "normal");
  // el lugar de la calma: con el departamento en aviso, "tu ubicación" y no "Lima"
  assert.equal(fuera.titular.texto, "Tranquilo en tu ubicación: no hay alertas de ríos y el aviso de SENAMHI por lluvias no llega hasta aquí.");

  // una fila que llega a la ciudad de referencia (en_capital) cuenta entera para quien está en ella,
  // aunque su área pase a 1 km del centro sin cubrirlo
  const naranjaJunto = areaAviso(3, [-77.03, -76.95], [-12.1, -12.0]);
  const enCapital = [filaAviso("alerta", { en_capital: true })];
  const pCap = { ...p, alertas: enCapital, nivelLocal: "alerta", avisosAqui: [] };
  assert.equal(puntoEnCiudad(LIMA, "Lima"), true);
  assert.equal(puntoEnCiudad([-11.5, -77.6], "Lima"), false);
  assert.equal(calcularZona({ p: pCap, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [naranjaJunto], ahora: AHORA }).nivel, "alerta");
  const lejosCap = calcularZona({ p: pCap, trazados: [], origen: [-11.5, -77.6], porGps: true, depto: "Lima", avisos: [naranjaJunto], ahora: AHORA });
  assert.equal(lejosCap.nivel, "normal");

  // sin sus áreas a la vista (el aviso no está en aviso_vigente), la regla efectiva del departamento:
  // la parcial cuenta como aviso y se dice que el rojo es "en parte del departamento"
  const sinAreas = calcularZona({ p: { ...p, alertas: [filaAviso("emergencia")] }, trazados: [], origen: LIMA, depto: "Lima", avisos: [], ahora: AHORA });
  assert.equal(sinAreas.nivel, "aviso");
  assert.equal(sinAreas.titular.texto, "Hoy en Lima: aviso rojo de SENAMHI por lluvias en parte del departamento.");
  // sin las columnas nuevas (filas de antes), con su nivel entero
  const vieja = { tipo: "aviso", referencia: "SENAMHI aviso 522", zona: "Lima", nivel: "alerta" };
  assert.equal(calcularZona({ p: { ...p, alertas: [vieja] }, trazados: [], origen: LIMA, depto: "Lima", avisos: [], ahora: AHORA }).nivel, "alerta");

  // las áreas de una fila: por su número de aviso o la de 24 h; sin referencia, todas
  const de24 = areaAviso(3, [-77.1, -76.9], [-12.2, -11.9], { tipo: "lluvia24h", numero: null });
  assert.deepEqual(areasDeFila(filaAviso("alerta"), [de24, amarilloAqui]), [amarilloAqui]);
  assert.deepEqual(areasDeFila(filaAviso("alerta", { referencia: "SENAMHI lluvia 24h" }), [de24, amarilloAqui]), [de24]);
  assert.equal(areasDeFila({ tipo: "aviso", nivel: "alerta" }, [de24, amarilloAqui]).length, 2);
  // el texto de un aviso agrupado (titular.py _texto_avisos, sin repetir el departamento)
  assert.equal(textoAvisoLluvia({ nivel: "alerta", oficial: "emergencia", parcial: true }), "aviso naranja de SENAMHI por lluvias (rojo en parte del departamento)");
  assert.equal(textoAvisoLluvia({ nivel: "aviso", oficial: "aviso", parcial: false }), "aviso amarillo de SENAMHI por lluvias");
});

test("contrato 5 en el punto: un área que empieza más tarde no sube nada ahora (fila de antes de alerta.desde)", () => {
  const manana = areaAviso(4, [-77.1, -76.9], [-12.2, -11.9], { inicio: EN(30), fin: EN(54), en_curso: false });
  const p = { ...P_LIMA, alertas: [{ tipo: "aviso", referencia: "SENAMHI aviso 522", zona: "Lima", nivel: "emergencia" }], nivelLocal: "emergencia", nivelSinAvisos: "normal" };
  const x = filasEnPunto(p.alertas, { origen: LIMA, areas: [], futuras: [manana] });
  assert.equal(x[0].como, "proximo");
  assert.equal(x[0].nivel, null);
  const z = calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", ciudad: "Lima", avisos: [manana], ahora: AHORA });
  assert.equal(z.nivel, "normal");
  // lo que viene se dice en una línea aparte, y la calma dice "vigentes ahora"
  assert.equal(z.proxima.texto, `SENAMHI prevé lluvias de nivel rojo el ${diaDe(EN(30))} en Lima`);
  assert.equal(z.proxima.fuente, "avisos");
  assert.match(z.titular.texto, /^Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI vigentes ahora\.$/);
});

test("filas aviso_hidro y caudal con su estación: cerca cuentan enteras, lejos a lo más 'aviso', y el mismo aviso de un río cercano no se cuenta dos veces", () => {
  const HUANUCO_P = { ...P_CALMA, nivelSinAvisos: "normal" };
  const hidro = (lat, lon, extra = {}) => ({
    tipo: "aviso_hidro", referencia: "SENAMHI hidro N.º 1935", zona: "Huánuco", nivel: "alerta", lat, lon, cobertura: null, en_capital: false,
    detalle: "SENAMHI emitió un aviso hidrológico naranja por crecida del río PACHITEA (estación PUERTO INCA); el río subió. Registró 4,1 m (umbral rojo: 4,5 m).",
    ...extra,
  });
  assert.equal(numeroHidro("SENAMHI hidro N.º 1935"), 1935);
  assert.equal(numeroHidro("SENAMHI hidro N.º 5 de 2025"), 5);
  assert.equal(numeroHidro("SENAMHI aviso 522"), null);
  // la estación a ~20 km: cuenta entera, con el río y la estación
  const cerca = calcularZona({ p: { ...HUANUCO_P, alertas: [hidro(-9.75, -76.25)] }, trazados: [], origen: HUANUCO, depto: "Huánuco", ahora: AHORA });
  assert.equal(cerca.nivel, "alerta");
  assert.match(cerca.titular.texto, /^Alerta en Huánuco: aviso hidrológico naranja de SENAMHI para el río Pachitea en Puerto Inca \(a 2\d km\)\.$/);
  assert.ok(cerca.instruccion);
  // a ~130 km: a lo más "atentos", con dónde
  const lejos = calcularZona({ p: { ...HUANUCO_P, alertas: [hidro(-9.4, -75.15)] }, trazados: [], origen: HUANUCO, depto: "Huánuco", ahora: AHORA });
  assert.equal(lejos.nivel, "aviso");
  assert.match(lejos.titular.texto, /^Atentos en Huánuco: aviso hidrológico naranja de SENAMHI para el río Pachitea en Puerto Inca \(a 1\d\d km\)\.$/);
  assert.equal(lejos.titular.origen, "rio_lejos");
  // el mismo aviso que ya trae un río cercano (rio_cauce_senal): lo cuenta el río, una sola vez
  const x = filasEnPunto([hidro(-9.75, -76.25)], { origen: HUANUCO, hidroDeRios: new Set([1935]) });
  assert.equal(x[0].como, "rio");
  assert.equal(x[0].nivel, null);
  // una fila de ANA con su punto (lat/lon del worker): lejos, sin necesitar caudal_actual
  const ucayali = { tipo: "caudal", referencia: "Requena (Ucayali)", zona: "Ucayali", nivel: "alerta", lat: -5.06, lon: -73.85, cobertura: null, en_capital: false };
  const pucallpa = calcularZona({ p: { ...P_CALMA, alertas: [ucayali], nivelSinAvisos: "normal" }, trazados: [], origen: [-8.3791, -74.5539], depto: "Ucayali", ahora: AHORA });
  assert.equal(pucallpa.nivel, "aviso");
  assert.match(pucallpa.titular.texto, /^Atentos en Ucayali: el río Ucayali está en alerta en Requena \(a \d+ km\), según ANA\.$/);
});

test("lugar de la calma (regla del chip del mapa): el departamento si su nivel es el de la tarjeta; si no, tu ubicación o la ciudad", () => {
  const p = { ...P_CALMA, alertas: [{ tipo: "aviso", zona: "Ucayali", nivel: "alerta" }], nivelLocal: "alerta" };
  const opciones = { nivelLocal: "normal", avisosAqui: [], riosAqui: [], fuera: { nivel: "alerta" }, ciudad: "Pucallpa", ahora: AHORA };
  assert.equal(
    titularCorto(p, [], "Ucayali", opciones).texto,
    "Tranquilo en Pucallpa: no hay alertas de ríos y el aviso de SENAMHI por lluvias no cubre el centro de la ciudad."
  );
  assert.equal(
    titularCorto(p, [], "Ucayali", { ...opciones, porGps: true }).texto,
    "Tranquilo en tu ubicación: no hay alertas de ríos y el aviso de SENAMHI por lluvias no llega hasta aquí."
  );
  // el departamento en calma: se nombra el departamento
  assert.equal(titularCorto(P_CALMA, [], "Ucayali", { ciudad: "Pucallpa", ahora: AHORA }).texto, "Tranquilo en Ucayali: no hay alertas de ríos ni avisos de SENAMHI.");
  // con un aviso que todavía no rige: "vigentes ahora"
  assert.equal(
    titularCorto(P_CALMA, [], "Ucayali", { ciudad: "Pucallpa", hayProximo: true, ahora: AHORA }).texto,
    "Tranquilo en Ucayali: no hay alertas de ríos ni avisos de SENAMHI vigentes ahora."
  );
});

test("aviso hidrológico de tu río que todavía no rige: no sube la zona; va en un chip con desde cuándo", () => {
  const rojo = { ca: 9, numero: 1950, nivel: 4, sentido: "crecida", inicio: EN(29), fin: EN(53), titulo: "AVISO HIDROLOGICO - ESTACION CHOSICA" };
  const { locales, otros, pendientes, proximos } = avisosHidroCerca([rojo], LIMA, { kmRio: 135, ahora: AHORA });
  assert.deepEqual([locales.length, otros.length, pendientes.length, proximos.length], [0, 0, 0, 1]);
  const trazados = riosTrazados(aligerar([RIMAC]), [{ ...CHOSICA, fecha: HOY, hora: "01:00" }], [{ rio_ana: "rimac", avisos_hidro: [rojo] }], []);
  const z = calcularZona({ p: P_LIMA, trazados, caudales: [CHOSICA], origen: [-11.94, -76.7], depto: "Lima", ahora: AHORA });
  assert.equal(z.nivel, "normal");
  const chip = z.chips.find((c) => c.clave === "hidro_proximo");
  assert.match(chip.texto, /^Aviso hidrológico rojo de SENAMHI para el río Rímac desde el \S+ \d+ \d\d:\d\d$/);
  assert.equal(chip.punteado, true);
  assert.equal(z.chips.some((c) => c.clave === "otra_estacion" || c.clave === "hidro"), false); // nunca "rige"
  assert.match(z.titular.texto, /no hay avisos de SENAMHI vigentes ahora\.$/);
  // ya empezado, sube como siempre
  const despues = new Date(Date.parse(EN(30)));
  const t2 = riosTrazados(aligerar([RIMAC]), [{ ...CHOSICA, fecha: fechaPeru(despues), hora: hhmmPeru(despues) }], [{ rio_ana: "rimac", avisos_hidro: [rojo] }], []);
  assert.equal(calcularZona({ p: P_LIMA, trazados: t2, caudales: [CHOSICA], origen: [-11.94, -76.7], depto: "Lima", ahora: despues }).nivel, "emergencia");
});

// el Moche en Trujillo: un trazo sin estación de ANA ni de SENAMHI (se cargará así), a ~2 km al sur
const TRUJILLO = [-8.1091, -79.0215];
const MOCHE = {
  rio_ana: "moche", rio: "Moche", nombre: "Río Moche", departamento: "La Libertad", km: 102, fuente: "OpenStreetMap",
  estaciones: [], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-79.08, -8.127], [-79.0, -8.127], [-78.95, -8.12]]] },
};

test("ríos sin estación (el Moche en Trujillo): se nombran con su distancia y que no tienen estación; nunca dan calma ni medidor", () => {
  const trazados = riosTrazados(aligerar([MOCHE]), [], [], [], { conSinLectura: true });
  assert.equal(trazados.length, 1);
  assert.equal(trazados[0].soloTrazo, true);
  // el mapa (sin conSinLectura) no lo resalta como río con datos
  assert.equal(riosTrazados(aligerar([MOCHE]), [], [], []).length, 0);
  const pLL = { ...P_CALMA, local: "En La Libertad: ninguno de sus ríos vigilados pasa su nivel de alerta." };
  const z = calcularZona({ p: pLL, trazados, origen: TRUJILLO, depto: "La Libertad", ciudad: "Trujillo", ahora: AHORA });
  assert.equal(z.principal, null);
  assert.equal(z.medidor, null); // nada que esperar: el medidor no se dibuja ni se consulta
  assert.equal(z.cercano.rio.id, "moche");
  assert.ok(z.sinEstacion && z.sinEstacion.metros > 1500 && z.sinEstacion.metros < 2500);
  assert.match(z.chips[0].texto, /^A \d+(,\d+)? km del río Moche$/);
  assert.equal(z.chips[1].clave, "sin_estacion");
  assert.equal(z.chips[1].texto, "El río Moche no tiene estación de medición de ANA ni de SENAMHI");
  assert.equal(z.chips.some((c) => c.clave === "sin_zonas"), false);
  // el titular no habla del agua del Moche: la calma es la del departamento (sus alertas)
  assert.doesNotMatch(z.titular.texto, /Moche/);
  // sin otra cosa que revisar en el departamento, lo dice (nunca "SIFEC no vigila ríos")
  const sinCobertura = { ...pLL, nivelLocal: "sin_dato", motivoSinDato: "sin_cobertura", nivelSinAvisos: "sin_dato" };
  const z2 = calcularZona({ p: sinCobertura, trazados, origen: TRUJILLO, depto: "La Libertad", ciudad: "Trujillo", ahora: AHORA });
  assert.equal(z2.nivel, "sin_dato");
  assert.equal(z2.titular.texto, "El río Moche no tiene estación de medición de ANA ni de SENAMHI: SIFEC no puede decir cómo está.");
});

// estaciones de la red hidrométrica de SENAMHI (hidro_senamhi_actual)
// (como llegan: la estación en mayúsculas, el río con mayúscula inicial)
const SENAMHI_TARUCA = { codigo: "230801", estacion: "PUENTE TARUCA", rio: "Huallaga", departamento: "Huánuco", lat: -9.86, lon: -76.16, fecha_hora: EN(-1), valor: 2.1, unidad: "m", nivel_alerta: "normal" };

test("red hidrométrica de SENAMHI: hace las veces de ANA sin medición fresca (normal -> calma 'según la hidrometría de SENAMHI'; marcada -> literal, sin nivel)", () => {
  // ANA sin medición fresca del Huallaga (Taruca de hace 40 h)
  const viejas = HUALLAGA_EST.map((c) => lecturaDeHace(c, 40));
  const trazados = riosTrazados(aligerar([HUALLAGA]), viejas, [], [], { conSinLectura: true });
  const base = { p: { ...P_CALMA, frescura: {} }, trazados, caudales: viejas, origen: HUANUCO, depto: "Huánuco", ahora: AHORA };
  const sinSenamhi = calcularZona(base);
  assert.equal(sinSenamhi.nivel, "sin_dato");
  // todas en normal: calma con la estación y su hora
  const normal = calcularZona({ ...base, hidroSenamhi: [SENAMHI_TARUCA] });
  assert.equal(normal.nivel, "normal");
  assert.equal(
    normal.titular.texto,
    `Tranquilo en Huánuco: el río Huallaga está en nivel normal según la hidrometría de SENAMHI (estación Puente Taruca, ${horaPeru(EN(-1), HOY)}) y no hay avisos de SENAMHI.`
  );
  assert.equal(normal.titular.senal, "senamhi");
  // ANA sigue faltando, y se dice una vez: Huánuco sin datos hace 40 h y ANA sin atraso en el país es el corte
  // largo de la zona sola (lib/salud.js corteLargoZona), con su fecha, como el del país con la red de SENAMHI
  assert.equal(normal.notaAna, textoCorteLargo(momentoLectura(viejas[0]), HOY, "Huánuco"));
  assert.match(normal.notaAna, /^En Huánuco, los caudales de ANA no llegan a SIFEC desde el \d+ \w+\.$/);
  assert.ok(!normal.notas.some((n) => /ANA/.test(n)));
  assert.equal(normal.anaLarga, true);
  // una marcada en naranja: se dice literal y el nivel queda donde lo deja ANA (nunca "Tranquilo")
  const naranja = calcularZona({ ...base, hidroSenamhi: [{ ...SENAMHI_TARUCA, nivel_alerta: "naranja" }] });
  assert.equal(naranja.nivel, "sin_dato");
  assert.doesNotMatch(naranja.titular.texto, /Tranquilo/);
  assert.equal(naranja.chips.find((c) => c.clave === "senamhi").texto, "SENAMHI marca en naranja su estación Puente Taruca, del río Huallaga");
  // una lectura de SENAMHI vieja (más de 3 h) no hace las veces de nada
  assert.equal(calcularZona({ ...base, hidroSenamhi: [{ ...SENAMHI_TARUCA, fecha_hora: EN(-5) }] }).nivel, "sin_dato");
  // otro río: no cuenta
  assert.equal(senamhiDelRio([{ ...SENAMHI_TARUCA, rio: "Pachitea" }], trazados[0].rio, HUANUCO, AHORA), null);
  // con ANA fresca, una estación de SENAMHI marcada a 50 km o menos es un chip, no un nivel
  const frescas = riosTrazados(aligerar([HUALLAGA]), HUALLAGA_EST, [], []);
  const conAna = calcularZona({ p: P_CALMA, trazados: frescas, origen: HUANUCO, depto: "Huánuco", ahora: AHORA, hidroSenamhi: [{ ...SENAMHI_TARUCA, nivel_alerta: "amarillo" }] });
  assert.equal(conAna.nivel, "normal");
  assert.equal(conAna.titular.texto, "Tranquilo en Huánuco: el río Huallaga está tranquilo y no hay avisos de SENAMHI.");
  assert.equal(conAna.chips.find((c) => c.clave === "senamhi").texto, "SENAMHI marca en amarillo su estación Puente Taruca, del río Huallaga");
});

test("lo que viene: una línea con la previsión de SENAMHI si sube el nivel de la tarjeta (filas que todavía no empiezan, el titular del servidor o las áreas de mañana)", () => {
  const prox = (nivel, extra = {}) => ({ tipo: "aviso", referencia: "SENAMHI aviso 530", zona: "Cajamarca", nivel, detalle: "", desde: EN(30), hasta: EN(54), cobertura: 0.6, en_capital: true, ...extra });
  const caj = { p: P_CALMA, rios: [MASHCON_V], trazados: [], caudales: [CAUDAL], origen: [-7.16, -78.498], depto: "Cajamarca", ciudad: "Cajamarca", ahora: AHORA };
  // de las filas de alerta (lib/nivel.js previsionDe): la frase del titular y del push; también si
  // llegan con usePanorama (p.proximas)
  assert.equal(calcularZona({ ...caj, p: { ...P_CALMA, proximas: [prox("emergencia")] } }).proxima.fuente, "alertas");
  const z = calcularZona({ ...caj, proximas: [prox("emergencia")] });
  assert.equal(z.nivel, "normal");
  assert.equal(z.proxima.texto, `SENAMHI prevé lluvias de nivel rojo el ${diaDe(EN(30))}`);
  assert.equal(z.proxima.fuente, "alertas");
  assert.equal(z.titular.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo y no hay avisos de SENAMHI vigentes ahora.");
  // parcial: "en parte de Cajamarca"
  const parcial = calcularZona({ ...caj, proximas: [prox("emergencia", { cobertura: 0.1, en_capital: false })] });
  assert.equal(parcial.proxima.texto, `SENAMHI prevé lluvias de nivel rojo el ${diaDe(EN(30))} en parte de Cajamarca`);
  // sin filas: la previsión del titular del servidor (titular_zona.insumos.prevision)
  const bd = { departamento: "Cajamarca", titular: "x", nivel: "normal", generado_en: AHORA.toISOString(), insumos: { prevision: { texto: "SENAMHI prevé lluvias de nivel naranja el domingo 20", nivel: "alerta", dia: fechaPeru(new Date(EN(30))) } } };
  assert.equal(proximaZona({ titularBd: bd, depto: "Cajamarca", ahora: AHORA }).texto, "SENAMHI prevé lluvias de nivel naranja el domingo 20");
  // lo que no sube el nivel de la tarjeta no se dice
  assert.equal(proximaZona({ proximas: [prox("aviso")], depto: "Cajamarca", nivel: "aviso", ahora: AHORA }), null);
  // con filas, mandan ellas (comparadas con el nivel de la tarjeta, no con el del departamento)
  const pPrev = { prevision: { texto: "SENAMHI prevé lluvias de nivel rojo el domingo 20", nivel: "emergencia" }, proximas: [prox("alerta")] };
  assert.equal(proximaZona({ p: pPrev, depto: "Cajamarca", ahora: AHORA }).texto, `SENAMHI prevé lluvias de nivel naranja el ${diaDe(EN(30))}`);
  assert.equal(proximaZona({ p: { prevision: pPrev.prevision }, depto: "Cajamarca", ahora: AHORA }).fuente, "panorama");
  // nada que venga: sin línea y la calma de siempre
  const nada = calcularZona({ ...caj, proximas: [] });
  assert.equal(nada.proxima, null);
  assert.equal(nada.titular.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo y no hay avisos de SENAMHI.");
  // de las áreas de los días que vienen: dentro, el nivel en el punto; fuera, "en parte de"
  const manana = areaAviso(4, [-77.1, -76.9], [-12.2, -11.9], { inicio: EN(30), fin: EN(54) });
  assert.equal(proximaZona({ avisos: [manana], origen: LIMA, depto: "Lima", ciudad: "Lima", ahora: AHORA }).texto, `SENAMHI prevé lluvias de nivel rojo el ${diaDe(EN(30))} en Lima`);
  assert.equal(proximaZona({ avisos: [manana], origen: [-11.5, -77.6], porGps: true, depto: "Lima", ahora: AHORA }).texto, `SENAMHI prevé lluvias de nivel rojo el ${diaDe(EN(30))} en parte de Lima`);
  // de otro departamento o a más de 3 días: no
  assert.equal(proximaZona({ avisos: [{ ...manana, departamentos: ["Ica"] }], origen: LIMA, depto: "Lima", ahora: AHORA }), null);
  assert.equal(proximaZona({ avisos: [{ ...manana, inicio: EN(80) }], origen: LIMA, depto: "Lima", ahora: AHORA }), null);
});

test("ANA sin enviar datos: el estado del río vigilado se recalcula con la ventana de 3 h (una lectura de hace 4 h no es 'sin señales')", () => {
  const c = lecturaDeHace(CAUDAL, 4);
  const vig = { rio: RIO, estado: estadoZona({ caudal: c, ahora: AHORA }), senal: { avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro: [] } };
  assert.equal(vig.estado.sinMedicion, false); // con la de 30 h, vale
  const z = calcularZona({ p: { ...P_CALMA, anaAtrasada: true }, rios: [vig], trazados: [], caudales: [c], origen: [-7.16, -78.498], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.principal.estado.sinMedicion, true);
  assert.equal(z.principal.estado.t, null);
  assert.notEqual(z.nivel, "normal");
});

// ---------------------------------------------------------------------------
// Ríos de ANA de la zona en el orden de la app (dominio/Semaforo.kt RiosZona): la lluvia sola sostiene la
// calma solo sin estaciones de ANA, una estación de nivel bajo no es cobertura, los lectores de SENAMHI
// caídos quitan la calma y una lectura vale 30 h
// ---------------------------------------------------------------------------
import { LECTURA_VIGENTE_H, fraseRios, momentoLectura, riosDesactualizados, riosZona } from "./zonaAhora.js";
import { anaAtrasada, coberturaRios, fallasDeSalud, lecturaMasNueva, ultimaLecturaPais } from "./salud.js";

// Loreto (CASO7 de la app): Enapu vigila la vaciante (su nivel de emergencia, 105, queda bajo el de alerta, 106)
const ENAPU = { estacion: "Enapu", rio: "Amazonas", departamento: "Loreto", fecha: HOY, hora: "01:00", valor: 108.2, umbral_alerta: 106, umbral_emergencia: 105 };
const IQUITOS = [-3.7491, -73.2538];
const CHOSICA_LIMA = { ...CHOSICA, departamento: "Lima" };
const SIN_UMBRAL = { ...CHOSICA, umbral_alerta: null, umbral_emergencia: null };
const LEJOS_DEL_RIMAC = [-12.5, -76.0];
// usePanorama con la forma nueva: sin estaciones de ANA medidas y con la lluvia de 3 estaciones revisada
const P_NUEVA = {
  ...P_CALMA, frescura: null, riosConocidos: 0, riosConDato: 0, riosMedidos: 0, riosBajas: 0, nivelSinAvisos: "normal",
  lluviaZona: { estaciones: 3, revisada: true, cargando: false },
};

test("riosZona: el orden de la app (cubiertos, ANA sin datos, solo nivel bajo, sin nivel de alerta, sin estaciones)", () => {
  const base = { depto: "Lima", ahora: AHORA };
  assert.equal(LECTURA_VIGENTE_H, 30);
  // la consulta de caudales falló (una falla de SIFEC, no de ANA) o todavía no llega
  const sinLeer = riosZona({ ...base, estadoCaudales: "error", caudales: [CHOSICA_LIMA] });
  assert.equal(sinLeer.estado, "sin_leer");
  assert.equal(sinLeer.cobertura, null);
  assert.equal(riosZona({ ...base, estadoCaudales: "cargando" }).estado, "pendientes");
  // una estación del departamento con nivel de alerta medida en la ventana
  const cub = riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 2)] });
  assert.deepEqual([cub.estado, cub.cobertura, cub.conocidos, cub.medidos, cub.ventanaH], ["cubiertos", 1, 1, 1, 30]);
  // la ventana: 30 h (una estación diaria: la de ayer vale hasta que llega la de hoy; de hace 29 h vale, de
  // hace 31 h no) y 3 h con ANA sin enviar datos (LECTURA_ATRASADA_H)
  assert.equal(riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 25)] }).estado, "cubiertos");
  assert.equal(riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 29)] }).estado, "cubiertos");
  const vieja = riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 31)] });
  assert.equal(vieja.estado, "ana_sin_datos");
  assert.equal(vieja.ultima, momentoLectura(lecturaDeHace(CHOSICA_LIMA, 31)));
  assert.equal(riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 4)], ventanaH: LECTURA_ATRASADA_H }).estado, "ana_sin_datos");
  assert.equal(riosZona({ ...base, caudales: [lecturaDeHace(CHOSICA_LIMA, 2)], ventanaH: LECTURA_ATRASADA_H }).estado, "cubiertos");
  // un río con trazo y estaciones de ANA que no midieron: ANA no envía datos, aunque caudal_actual llegue vacía
  const trazados = riosTrazados(aligerar([RIMAC]), [], [], [], { conSinLectura: true });
  const sinDatos = riosZona({ ...base, trazados });
  assert.deepEqual([sinDatos.estado, sinDatos.conocidos, sinDatos.medidos], ["ana_sin_datos", 1, 0]);
  // lo que usePanorama ya contó manda (riosConocidos con el historial de lectura_caudal, riosConDato)
  assert.equal(riosZona({ ...base, conocidos: 12, cobertura: 0 }).estado, "ana_sin_datos");
  assert.equal(riosZona({ ...base, conocidos: 12, cobertura: 3 }).estado, "cubiertos");
  // Loreto: solo midió la estación de vaciante
  const loreto = riosZona({ depto: "Loreto", caudales: [ENAPU], ahora: AHORA });
  assert.deepEqual([loreto.estado, loreto.cobertura, loreto.conocidos, loreto.medidos], ["solo_bajas", 0, 1, 1]);
  assert.equal(riosZona({ depto: "Loreto", caudales: [ENAPU], cobertura: 0, bajas: 1, ahora: AHORA }).estado, "solo_bajas");
  // sin medir: ANA no envía datos
  assert.equal(riosZona({ depto: "Loreto", caudales: [{ ...ENAPU, valor: null }], ahora: AHORA }).estado, "ana_sin_datos");
  // midió una estación de un río del departamento, pero sin nivel de alerta
  const sinUmbral = riosTrazados(aligerar([RIMAC]), [SIN_UMBRAL], [], []);
  assert.equal(riosZona({ ...base, trazados: sinUmbral }).estado, "sin_umbral");
  // sin nada medido, mientras los cauces o los ríos vigilados llegan (o si fallaron) no se sabe qué ríos hay
  assert.equal(riosZona({ ...base, estadoListas: "cargando" }).estado, "pendientes");
  assert.equal(riosZona({ ...base, estadoListas: "error" }).estado, "sin_leer");
  assert.equal(riosZona(base).estado, "sin_estaciones");
  // un río de otro departamento no cuenta
  assert.equal(riosZona({ depto: "Ica", trazados, ahora: AHORA }).estado, "sin_estaciones");
});

test("fraseRios: los textos de la app, «medida en las últimas 30 horas» (3 con ANA atrasada)", () => {
  const f = (estado, extra = {}, opciones = {}) => fraseRios({ estado, ventanaH: 30, cobertura: 0, ...extra }, { depto: "Lima", ahora: AHORA, ...opciones });
  assert.equal(f("cubiertos", { cobertura: 1 }), "Ningún río de ANA está en alerta en Lima: su estación con nivel de alerta, medida en las últimas 30 horas, no lo pasa.");
  // sin ventanaH, la de siempre
  assert.equal(fraseRios({ estado: "cubiertos", cobertura: 1 }, { depto: "Lima" }), f("cubiertos", { cobertura: 1 }));
  assert.equal(
    f("cubiertos", { cobertura: 4, ventanaH: 3 }),
    "Ningún río de ANA está en alerta en Lima: ninguna de sus 4 estaciones con nivel de alerta, medidas en las últimas 3 horas, lo pasa."
  );
  assert.equal(f("sin_leer"), "No se pudieron leer los ríos de ANA de Lima: no se puede decir que los ríos estén normales.");
  assert.equal(f("pendientes"), "Aún se están leyendo los ríos de ANA de Lima.");
  const el18 = new Date("2026-12-18T15:00:00-05:00");
  assert.equal(f("ana_sin_datos", {}, { anaDesde: "2026-12-02T17:00:00Z", ahora: el18 }), "En Lima: ANA no envía mediciones de sus ríos desde el 2 dic.");
  assert.equal(f("ana_sin_datos", { ultima: "2026-12-02T17:00:00Z" }, { ahora: el18 }), "En Lima: ANA no envía mediciones de sus ríos desde el 2 dic.");
  assert.equal(f("ana_sin_datos"), "En Lima: ANA no envía mediciones de sus ríos.");
  // con la ingesta de SIFEC detenida la falla es nuestra: desde su última vuelta, nunca "ANA no envía"
  assert.equal(
    f("ana_sin_datos", { sifecDetenido: true, sifecDesde: "2026-12-18T19:00:00Z", ultima: "2026-12-02T17:00:00Z" }, { ahora: el18 }),
    "En Lima: SIFEC no actualiza los ríos de ANA desde las 14:00."
  );
  assert.equal(f("ana_sin_datos", { sifecDetenido: true }), "En Lima: SIFEC no actualiza los ríos de ANA.");
  assert.equal(
    f("solo_bajas"),
    "En Lima, las estaciones de ANA medidas en las últimas 30 horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales."
  );
  assert.equal(
    f("sin_umbral"),
    "En Lima, ANA no tiene estaciones con nivel de alerta medidas en las últimas 30 horas: no se puede decir que los ríos estén normales."
  );
  const lluvia = (x) => ({ lluvia: { cuenta: false, estaciones: 0, leida: true, cargando: false, ...x } });
  assert.equal(
    f("sin_estaciones", {}, lluvia({ cuenta: true, estaciones: 1 })),
    "En Lima, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de su estación de SENAMHI."
  );
  assert.equal(
    f("sin_estaciones", {}, lluvia({ cuenta: true, estaciones: 3 })),
    "En Lima, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de sus 3 estaciones de SENAMHI."
  );
  assert.equal(
    f("sin_estaciones", {}, lluvia({ leida: false })),
    "En Lima no se pudo revisar la lluvia de las estaciones de SENAMHI, y ANA no tiene estaciones de ríos con nivel de alerta."
  );
  // la lluvia todavía no llega: no es "no se pudo revisar"
  assert.equal(
    f("sin_estaciones", {}, lluvia({ leida: false, cargando: true })),
    "En Lima, ANA no tiene estaciones de ríos con nivel de alerta; aún se está consultando la lluvia de las estaciones de SENAMHI."
  );
  assert.equal(f("sin_estaciones", {}, lluvia({})), "En Lima, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar.");
  assert.equal(fraseRios(null), null);
});

test("zona con la forma nueva de usePanorama: la lluvia sola sostiene la calma solo sin estaciones de ANA", () => {
  // sin ríos de ANA en el departamento y con la lluvia revisada: calma
  const lluvia = calcularZona({ p: P_NUEVA, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(lluvia.nivel, "normal");
  assert.equal(lluvia.titular.texto, "Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI.");
  assert.equal(lluvia.riosZona.estado, "sin_estaciones");
  assert.equal(lluvia.riosZona.frase, "En Lima, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de sus 3 estaciones de SENAMHI.");
  // un río con estaciones de ANA que no midieron: la lluvia ya no basta (antes: verde por la lluvia)
  const trazados = riosTrazados(aligerar([RIMAC]), [], [], [], { conSinLectura: true });
  const sinDatos = calcularZona({ p: P_NUEVA, trazados, origen: LEJOS_DEL_RIMAC, depto: "Lima", ahora: AHORA });
  assert.equal(sinDatos.nivel, "sin_dato");
  assert.equal(sinDatos.titular.origen, "sin_medicion");
  assert.equal(sinDatos.titular.texto, "En Lima: ANA no envía mediciones de sus ríos.");
  assert.deepEqual(sinDatos.coberturaRios, { conocidos: 1, medidos: 0, anaSinDatos: true, cobertura: 0, estado: "ana_sin_datos" });
  // con la última lectura de la zona (de hace 40 h, fuera de la ventana) dice desde cuándo
  const vieja = lecturaDeHace(CHOSICA_LIMA, 40);
  const conUltima = calcularZona({ p: P_NUEVA, trazados: [], caudales: [vieja], origen: LEJOS_DEL_RIMAC, depto: "Lima", ahora: AHORA });
  assert.equal(conUltima.riosZona.ultima, momentoLectura(vieja));
  // ANA al día en el resto del país: como titular.py _falta_larga, con la fecha de la última lectura de Lima
  // (AHORA es hoy a las 02:00: la fecha se calcula, "desde el 20 dic" solo valía el día en que se escribió)
  assert.equal(conUltima.titular.texto, `No sabemos cómo están los ríos de Lima: ${caudalesNoLlegan(momentoLectura(vieja), HOY)}.`);
  assert.match(conUltima.titular.texto, /: los caudales de ANA no llegan a SIFEC desde el \d+ [a-z]{3}( \d{4})?\.$/);
  // midió una estación sin nivel de alerta: tampoco hay calma
  const sinUmbral = calcularZona({ p: P_NUEVA, trazados: riosTrazados(aligerar([RIMAC]), [SIN_UMBRAL], [], []), origen: LEJOS_DEL_RIMAC, depto: "Lima", ahora: AHORA });
  assert.equal(sinUmbral.nivel, "sin_dato");
  assert.equal(sinUmbral.titular.origen, "sin_cobertura");
  assert.equal(
    sinUmbral.titular.texto,
    "En Lima, ANA no tiene estaciones con nivel de alerta medidas en las últimas 30 horas: no se puede decir que los ríos estén normales."
  );
  // la lluvia sin revisar y sin estaciones de ANA: lo dice como la app (una falla, con Reintentar)
  const pSin = {
    ...P_NUEVA, nivelLocal: "sin_dato", nivelSinAvisos: "sin_dato", motivoSinDato: "lluvia_sin_revisar",
    lluviaZona: { estaciones: 0, revisada: false, cargando: false },
  };
  const sinLluvia = calcularZona({ p: pSin, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(sinLluvia.titular.origen, "error");
  assert.equal(sinLluvia.titular.texto, "En Lima no se pudo revisar la lluvia de las estaciones de SENAMHI, y ANA no tiene estaciones de ríos con nivel de alerta.");
  // con estaciones de ANA medidas, la calma no depende de la lluvia
  const cubierta = calcularZona({ p: { ...P_NUEVA, riosConocidos: 2, riosConDato: 2, lluviaZona: { estaciones: 0, revisada: false } }, trazados, origen: LEJOS_DEL_RIMAC, depto: "Lima", ahora: AHORA });
  assert.equal(cubierta.nivel, "normal");
  assert.equal(cubierta.riosZona.estado, "cubiertos");
});

test("CASO7 de la app: en Loreto, con solo la estación de vaciante medida, la zona no es Normal", () => {
  // usePanorama (lib/salud.js coberturaRios) no la cuenta como cobertura
  assert.deepEqual(coberturaRios([ENAPU], "Loreto", { ahora: AHORA.getTime() }), {
    conocidos: 0, medidos: 0, conDato: 0, bajas: 1, ultima: null, bajasConocidas: 1, ultimaBajas: momentoLectura(ENAPU),
  });
  const p = { ...P_NUEVA, riosBajas: 1 };
  const z = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.etiqueta, "Sin datos");
  assert.equal(z.titular.origen, "sin_cobertura");
  assert.equal(
    z.titular.texto,
    "En Loreto, las estaciones de ANA medidas en las últimas 30 horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales."
  );
  assert.equal(z.riosZona.estado, "solo_bajas");
  // lo que marca la hidrometría de SENAMHI del departamento no se esconde detrás de la falta de ANA (titular.py
  // _con_marca también la agrega a esta falta)
  const nauta = (nivel_alerta) => ({ codigo: "x", estacion: "NAUTA", rio: "Marañón", departamento: "Loreto", lat: -4.5, lon: -73.58, fecha_hora: EN(-1), valor: 1, unidad: "m", nivel_alerta });
  const marcada = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [nauta("amarillo")], ahora: AHORA });
  assert.equal(marcada.nivel, "sin_dato");
  assert.equal(marcada.titular.texto, z.titular.texto);
  assert.deepEqual(marcada.chips.filter((c) => c.clave === "senamhi"), [{ clave: "senamhi", texto: "SENAMHI marca en amarillo su estación Nauta, del río Marañón" }]);
  // el titular de la BD fresco ya la dice (titular.py _con_marca, con su corto): el chip no la repite; si la
  // hidrometría cambió de color después del titular, sí
  const bd = (color) => ({
    departamento: "Loreto", titular: `Loreto: ANA solo midió estaciones de río bajo; SENAMHI marca en ${color} el río Marañón.`,
    nivel: "sin_dato", generado_en: AHORA.toISOString(), origen: "reglas",
  });
  for (const color of ["amarillo", "rojo"]) {
    const dicha = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [nauta(color)], titularBd: bd(color), ahora: AHORA });
    assert.equal(dicha.titular.texto, bd(color).titular);
    assert.equal(dicha.chips.some((c) => c.clave === "senamhi"), false);
  }
  const cambio = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [nauta("rojo")], titularBd: bd("amarillo"), ahora: AHORA });
  assert.deepEqual(cambio.chips.filter((c) => c.clave === "senamhi"), [{ clave: "senamhi", texto: "SENAMHI marca en rojo su estación Nauta, del río Marañón" }]);
  // toda en normal hace las veces de ANA (titular.py senamhi_sin_marca): la calma, sin chip
  const normal = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [nauta("normal")], ahora: AHORA });
  assert.equal(normal.nivel, "normal");
  assert.equal(normal.chips.some((c) => c.clave === "senamhi"), false);
  // con una estación de crecida medida, sí
  const crecida = { ...ENAPU, estacion: "Tamshiyacu", umbral_alerta: 117, umbral_emergencia: 118, valor: 110 };
  const ok = calcularZona({ p: { ...p, riosConocidos: 1, riosConDato: 1 }, trazados: [], caudales: [ENAPU, crecida], origen: IQUITOS, depto: "Loreto", ahora: AHORA });
  assert.equal(ok.nivel, "normal");
  assert.equal(ok.riosZona.frase, "Ningún río de ANA está en alerta en Loreto: su estación con nivel de alerta, medida en las últimas 30 horas, no lo pasa.");
});

test("cauces que no se pudieron consultar: la calma de las estaciones del departamento vale y la falla se dice", () => {
  const p = { ...P_NUEVA, riosConocidos: 2, riosConDato: 2 };
  const z = calcularZona({ p, trazados: null, origen: LIMA, depto: "Lima", consultas: { cauces: "error" }, ahora: AHORA });
  assert.equal(z.nivel, "normal");
  assert.equal(z.riosZona.estado, "cubiertos");
  assert.ok(z.notas.includes("No se pudo consultar los ríos cercanos: falta la distancia al río y su medidor. Revisa tu conexión."), JSON.stringify(z.notas));
  // sin nada medido no se sabe qué ríos hay: una falla de SIFEC (con Reintentar), no "ANA no envía"
  const nada = calcularZona({ p: P_NUEVA, trazados: null, origen: LIMA, depto: "Lima", consultas: { cauces: "error" }, ahora: AHORA });
  assert.equal(nada.nivel, "sin_dato");
  assert.equal(nada.titular.origen, "error");
  assert.equal(nada.titular.texto, "No se pudo consultar los ríos de ANA. Revisa tu conexión.");
  assert.equal(nada.riosZona.frase, "No se pudieron leer los ríos de ANA de Lima: no se puede decir que los ríos estén normales.");
  assert.equal(nada.notas.some((n) => n.startsWith("No se pudo consultar los ríos cercanos")), false);
});

test("lectores de SENAMHI caídos: los avisos siempre quitan la calma; los hidrológicos, solo con ríos en la zona", () => {
  const rios = { ts: AHORA.toISOString(), ok: false, fallas: ["lista"], desde: null };
  const p = { ...P_NUEVA, riosConocidos: 2, riosConDato: 2, salud: { rios } };
  const z = calcularZona({ p, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.origen, "fuente_caida");
  const [falla] = fallasDeSalud({ rios }, { hoy: HOY, conDia: true });
  assert.match(falla.texto, /en su última revisión \(hoy 02:00\)/);
  assert.equal(
    z.titular.texto,
    `${falla.texto} Ningún río de ANA está en alerta en Lima: ninguna de sus 2 estaciones con nivel de alerta, medidas en las últimas 30 horas, lo pasa.`
  );
  // sin ríos en el departamento la lluvia sostiene la calma: los avisos hidrológicos no hablan de esta zona,
  // pero no se afirma que no los haya (solo los de lluvia)
  const sinRios = calcularZona({ p: { ...P_NUEVA, salud: { rios } }, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(sinRios.nivel, "normal");
  assert.equal(sinRios.titular.texto, "Tranquilo en Lima: no hay alertas de ríos ni avisos de SENAMHI por lluvias.");
  // mientras la red hidrométrica de SENAMHI carga, o si no se pudo consultar, no se sabe si la zona tiene
  // ríos: sin calma (antes, "Tranquilo" hasta que llegaba)
  for (const hidroSenamhi of ["cargando", "error"]) {
    const z2 = calcularZona({ p: { ...P_NUEVA, salud: { rios } }, trazados: [], origen: LIMA, depto: "Lima", consultas: { hidroSenamhi }, ahora: AHORA });
    assert.equal(z2.nivel, "sin_dato", hidroSenamhi);
    assert.equal(z2.titular.origen, "fuente_caida", hidroSenamhi);
  }
  // una estación de la red hidrométrica de SENAMHI en el departamento también es un río (titular.py con_rios)
  const chosicaSenamhi = { codigo: "155001", estacion: "CHOSICA", rio: "Rímac", departamento: "Lima", lat: -11.93, lon: -76.69, fecha_hora: EN(-1), valor: 1.2, unidad: "m", nivel_alerta: "normal" };
  const conSenamhi = calcularZona({ p: { ...P_NUEVA, salud: { rios } }, trazados: [], origen: LIMA, depto: "Lima", hidroSenamhi: [chosicaSenamhi], ahora: AHORA });
  assert.equal(conSenamhi.nivel, "sin_dato");
  assert.equal(conSenamhi.titular.origen, "fuente_caida");
  assert.match(conSenamhi.titular.texto, /^SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión \(hoy 02:00\)/);
  // la de otro departamento no
  const otroDepto = calcularZona({ p: { ...P_NUEVA, salud: { rios } }, trazados: [], origen: LIMA, depto: "Lima", hidroSenamhi: [{ ...chosicaSenamhi, departamento: "Junín" }], ahora: AHORA });
  assert.equal(otroDepto.nivel, "normal");
  // la tarea de los avisos detenida: "no revisa", tampoco hay calma
  const viejo = { ts: HACE(5).toISOString(), ok: false, fallas: [], desde: HACE(5).toISOString(), viejo: true };
  const parada = calcularZona({ p: { ...P_NUEVA, salud: { avisos: viejo } }, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(parada.nivel, "sin_dato");
  assert.match(parada.titular.texto, /^SIFEC no revisa los avisos de SENAMHI desde .+: puede haber avisos nuevos que no se muestran\. En Lima, /);
  // sin latido de los avisos (no se sabe) la calma sigue, sin afirmar "no hay avisos"
  const sinLatido = calcularZona({ p: { ...P_NUEVA, avisosSinConfirmar: true }, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(sinLatido.nivel, "normal");
  assert.equal(sinLatido.titular.texto, "Tranquilo en Lima: no hay alertas de ríos.");
});

// ---------------------------------------------------------------------------
// La calma y sus fuentes: un río de otro departamento, la ingesta de SIFEC detenida, la hidrometría de
// SENAMHI del departamento y las estaciones de vaciante
// ---------------------------------------------------------------------------
import { desdeCuando } from "./tiempo.js";

// Jaén (Cajamarca): el Marañón se mide en Bagua (Amazonas); Cajamarca tiene sus propias estaciones de ANA
const JAEN = [-5.708, -78.808];
const BAGUA = { estacion: "Bagua", rio: "Marañón", departamento: "Amazonas", valor: 900, unidad: "m³/s", umbral_alerta: 3000, umbral_emergencia: 4000, lat: -5.64, lon: -78.53 };
const JESUS_TUNEL = { ...CAUDAL, estacion: "Jesús Túnel", rio: "Cajamarquino", departamento: "Cajamarca", lat: -7.2, lon: -78.4 };
const MARANON = { id: "maranon", nombre: "Río Marañón", estacion_ana: "Bagua", rio_ana: "Marañón", departamento: "Amazonas", cauce: { type: "LineString", coordinates: [[-78.79, -5.8], [-78.79, -5.6]] } };
// usePanorama: Cajamarca con una estación de ANA conocida y ninguna lectura en la ventana
const P_CAJ_SIN_ANA = {
  ...P_CALMA, nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion", riosConocidos: 1, riosConDato: 0, riosMedidos: 0, riosBajas: 0,
  lluviaZona: { estaciones: 2, revisada: true, cargando: false },
};

test("un río cercano medido en otro departamento no sostiene la calma de este (la app: Semaforo.nivelZona)", () => {
  const bagua = lecturaDeHace(BAGUA, 1);
  const rios = [{ rio: MARANON, estado: estadoZona({ caudal: bagua, ahora: AHORA }) }];
  // las estaciones de Cajamarca, de hace 40 h (fuera de la ventana de 30 h)
  const z = calcularZona({ p: P_CAJ_SIN_ANA, rios, trazados: [], caudales: [bagua, lecturaDeHace(JESUS_TUNEL, 40)], origen: JAEN, depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.principal.lectura.estacion, "Bagua");
  assert.equal(z.riosZona.estado, "ana_sin_datos");
  assert.equal(z.nivel, "sin_dato"); // antes: "Tranquilo en Cajamarca: el río Marañón está tranquilo..."
  assert.equal(z.titular.origen, "sin_medicion");
  // Bagua mide (ANA llega al país) y Cajamarca no hace 40 h: titular.py _falta_larga, con la fecha de Cajamarca
  // (calculada: AHORA es hoy a las 02:00)
  const desdeCajamarca = caudalesNoLlegan(momentoLectura(lecturaDeHace(JESUS_TUNEL, 40)), HOY);
  assert.equal(z.titular.texto, `No sabemos cómo están los ríos de Cajamarca: ${desdeCajamarca}.`);
  // un vigilado de Cajamarca medido en Amazonas tampoco: Cajamarca no tiene estaciones con nivel de alerta medidas
  const vigilado = [{ rio: { ...MARANON, departamento: "Cajamarca" }, estado: rios[0].estado }];
  const v = calcularZona({ p: P_CAJ_SIN_ANA, rios: vigilado, trazados: [], caudales: [bagua, lecturaDeHace(JESUS_TUNEL, 40)], origen: JAEN, depto: "Cajamarca", ahora: AHORA });
  assert.equal(v.nivel, "sin_dato");
  assert.doesNotMatch(v.titular.texto, /Tranquilo/);
  // con Cajamarca medida, la calma vale y nombra al Marañón
  const pCubierta = { ...P_CAJ_SIN_ANA, nivelLocal: "normal", motivoSinDato: null, riosConDato: 1, riosMedidos: 1 };
  const cubierta = calcularZona({ p: pCubierta, rios, trazados: [], caudales: [bagua, lecturaDeHace(JESUS_TUNEL, 2)], origen: JAEN, depto: "Cajamarca", ahora: AHORA });
  assert.equal(cubierta.nivel, "normal");
  assert.equal(cubierta.titular.texto, "Tranquilo en Cajamarca: el río Marañón está tranquilo y no hay avisos de SENAMHI.");
});

test("la ingesta de SIFEC detenida: la falta de mediciones es nuestra, no de ANA (y la nota no se repite)", () => {
  // la ingesta no corre desde hace 8 h (su latido viejo); la última lectura de Cajamarca es de esa vuelta
  const ts = HACE(8).toISOString();
  const viejo = { ts, ok: false, fallas: [], desde: ts, viejo: true };
  const bien = { ts: HACE(0.3).toISOString(), ok: true, fallas: [], desde: null, viejo: false };
  const armar = (salud) => ({
    ...P_CAJ_SIN_ANA, salud, anaAtrasada: true, fallasFuentes: fallasDeSalud(salud, { hoy: HOY, conDia: true }),
    frescura: { ana: { ultima: ts, edadH: 8 }, anaDepto: { ultima: ts, edadH: 8 } },
  });
  const jesus = lecturaDeHace(JESUS_TUNEL, 8);
  const sifec = `SIFEC no actualiza los ríos de ANA ${desdeCuando(ts, HOY)}`;
  // solo la ingesta detenida
  const pIngesta = armar({ ingesta: viejo, avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien });
  assert.deepEqual(pIngesta.fallasFuentes.map((f) => f.texto), [`${sifec}.`]);
  const z = calcularZona({ p: pIngesta, trazados: [], caudales: [jesus], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.riosZona.estado, "ana_sin_datos");
  assert.equal(z.riosZona.sifecDetenido, true);
  assert.equal(z.titular.texto, `En Cajamarca: ${sifec}.`);
  assert.equal(z.riosZona.frase, `En Cajamarca: ${sifec}.`);
  assert.deepEqual(z.notas, []); // la nota de lib/salud.js dice lo mismo que el titular
  // con tu río sin medición reciente: el titular de tu río, con su último dato, y tampoco culpa a ANA
  const c9 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 9);
  const rio = calcularZona({ p: pIngesta, rios: [{ rio: RIO, estado: estadoZona({ caudal: c9, ahora: AHORA }) }], trazados: [], caudales: [c9], origen: [-7.16, -78.498], depto: "Cajamarca", ahora: AHORA });
  assert.equal(rio.titular.origen, "sin_medicion");
  assert.match(rio.titular.texto, new RegExp(`^Sin medición reciente de ANA del río Mashcón: ${sifec} \\(último dato del río: .+\\)\\.$`));
  assert.equal(rio.notas.some((n) => n.startsWith("SIFEC no actualiza los ríos")), false);
  // el worker entero detenido: lo mismo en el titular; la nota del worker (todo puede estar atrasado) sigue
  const pWorker = armar({ ingesta: viejo, avisos: viejo, rios: viejo, pronostico: viejo, lluvia_nacional: viejo });
  const w = calcularZona({ p: pWorker, trazados: [], caudales: [jesus], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(w.titular.texto, `En Cajamarca: ${sifec}.`);
  assert.doesNotMatch(w.titular.texto, /ANA no envía/);
  assert.deepEqual(w.notas, [`SIFEC no actualiza sus datos ${desdeCuando(ts, HOY)}: lo que ves puede estar atrasado.`]);
  // con la ingesta al día y ANA sin responder, sí es ANA
  const pAna = armar({ ingesta: { ...bien, ok: false, fallas: ["ana:timeout"] }, avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien });
  const ana = calcularZona({ p: pAna, trazados: [], caudales: [jesus], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.match(ana.titular.texto, /^En Cajamarca: ANA no envía mediciones de sus ríos desde .+\.$/);
  assert.equal(ana.riosZona.sifecDetenido, false);
});

test("el relevo de ANA y la ingesta detenida: SIFEC solo se culpa si dejó de traer lo que ANA enviaba (titular.py _motivo_ana)", () => {
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length && !extra.viejo, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  const otros = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien };
  // como usePanorama: anaAtrasada y fallasFuentes de lib/salud.js con la lectura más nueva del país
  const armar = (salud, anaPais) => {
    const atrasada = anaAtrasada(salud, anaPais, AHORA.getTime());
    return {
      ...P_CAJ_SIN_ANA, salud, anaAtrasada: atrasada, fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true }),
      frescura: { ana: { ultima: anaPais } },
    };
  };
  const zona = (p, caudales) => calcularZona({ p, trazados: [], caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  const jesus40 = lecturaDeHace(JESUS_TUNEL, 40);
  const noLlegan = `En Cajamarca: no llegan mediciones de ANA de sus ríos ${desdeCuando(momentoLectura(jesus40), HOY)}.`;

  // R1: el relevo trajo los ríos hace 1 h; la ingesta de Railway no corre hace 8 h; Cajamarca no reporta hace 40 h
  // (ANA llega al resto del país: titular.py _falta_larga, con la fecha de Cajamarca)
  const r1 = zona(armar({ ...otros, ingesta: latido(8, { viejo: true }), ana: latido(0.5) }, HACE(1).toISOString()), [jesus40]);
  assert.equal(r1.riosZona.sifecDetenido, false);
  assert.equal(r1.titular.texto, `No sabemos cómo están los ríos de Cajamarca: ${caudalesNoLlegan(momentoLectura(jesus40), HOY)}.`);
  assert.equal(r1.riosZona.frase, r1.titular.texto);
  assert.deepEqual(r1.notas, []); // la ingesta detenida solo atrasa la lluvia de 24 h (la dicen sus barras)
  // nunca culpa a SIFEC
  assert.ok(![r1.titular.texto, r1.riosZona.frase].some((t) => /SIFEC no (actualiza|pudo)/.test(t)));
  // R3: sin relevo, la ingesta detenida hace 4 h, cuando Cajamarca ya no tenía datos: no es SIFEC (la nota sí lo
  // es) y, sin que la ingesta haya anotado que ANA no respondió, tampoco se culpa a ANA (titular.py _motivo_ana
  // sin motivo: "no llegan datos nuevos de ANA")
  const r3 = zona(armar({ ...otros, ingesta: latido(4, { viejo: true }) }, HACE(4).toISOString()), [jesus40]);
  assert.equal(r3.riosZona.sifecDetenido, false);
  assert.equal(r3.titular.texto, noLlegan);
  assert.deepEqual(r3.notas, [`SIFEC no actualiza los ríos de ANA ${desdeCuando(HACE(4).toISOString(), HOY)}.`]);
  // P1: el relevo no escribe hace 7 h y la ingesta de Railway, que vuelve a consultar a ANA, no llega
  const jesus7 = lecturaDeHace(JESUS_TUNEL, 7);
  const p1 = armar({ ...otros, ingesta: latido(0.3, { fallas: ["ana:timeout"] }), ana: latido(7, { viejo: true }) }, HACE(7).toISOString());
  assert.deepEqual(p1.fallasFuentes.map((f) => f.codigo), ["relevo"]);
  const z1 = zona(p1, [jesus7]);
  assert.equal(z1.riosZona.sifecDetenido, true);
  assert.equal(z1.titular.texto, `En Cajamarca: SIFEC no actualiza los ríos de ANA ${desdeCuando(HACE(7).toISOString(), HOY)}.`);
  assert.deepEqual(z1.notas, []); // la nota de lib/salud.js dice lo mismo que el titular
  assert.ok(![z1.titular.texto, ...z1.notas].some((t) => /ANA no (respondió|envía)/.test(t)));
  // D7: la lectura de hace 7 h la trajo el relevo 40 min después, en su última vuelta: "desde" es cuando llegó
  // (frescura.ana.captura, ts_captura; titular.py ana_desde), como la nota de lib/salud.js
  const captura = HACE(7 - 40 / 60).toISOString();
  const s7 = { ...otros, ingesta: latido(0.3, { fallas: ["ana:timeout"] }), ana: latido(7 - 40 / 60, { viejo: true }) };
  const p7 = {
    ...P_CAJ_SIN_ANA, salud: s7, anaAtrasada: true, frescura: { ana: { ultima: HACE(7).toISOString(), captura } },
    fallasFuentes: fallasDeSalud(s7, { anaUltima: HACE(7).toISOString(), anaCaptura: captura, atrasada: true, hoy: HOY, conDia: true }),
  };
  const z7 = zona(p7, [jesus7]);
  assert.equal(z7.riosZona.sifecDesde, captura);
  assert.equal(z7.titular.texto, `En Cajamarca: SIFEC no actualiza los ríos de ANA ${desdeCuando(captura, HOY)}.`);
  assert.deepEqual(p7.fallasFuentes.map((f) => f.texto), [`SIFEC no actualiza los ríos de ANA ${desdeCuando(captura, HOY)}.`]);
  assert.deepEqual(z7.notas, []);
});

// El relevo comunitario (backend/ingesta/relevo_comunidad.py: el latido 'ana' con resumen.fuente "comunidad").
// Detenido cuando todavía traía los caudales de ANA cuenta como el relevo detenido (titular.py RELEVO_PARADO), con
// las palabras de titular.py SIN_TELEFONOS: no es una falla de SIFEC ni de ANA.
import { incluyeFrase } from "./zonaAhora.js";
import { SIN_TELEFONOS } from "./salud.js";

test("el relevo comunitario detenido: desde cuándo ningún teléfono confirma los caudales de ANA, nunca 'SIFEC no actualiza' (titular.py SIN_TELEFONOS)", () => {
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length && !extra.viejo, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  const otros = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien };
  // como usePanorama: anaAtrasada y fallasFuentes de lib/salud.js con la lectura más nueva del país
  const armar = (salud, anaPais) => {
    const atrasada = anaAtrasada(salud, anaPais, AHORA.getTime());
    return {
      ...P_CAJ_SIN_ANA, salud, anaAtrasada: atrasada, fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true }),
      frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: anaPais } },
    };
  };
  const zona = (p, caudales) => calcularZona({ p, trazados: [], caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  // los teléfonos confirmaron por última vez hace 7 h; la ingesta de Railway, que vuelve a consultar a ANA, no llega;
  // la tarea del relevo comunitario dice que hoy faltan teléfonos (lib/salud.js faltanTelefonos)
  const tarea = latido(0.1, { sinTelefonos: true });
  const salud = { ...otros, ingesta: latido(0.3, { fallas: ["ana:timeout"] }), ana: latido(7, { viejo: true, fuente: "comunidad" }), ana_comunidad: tarea };
  const p = armar(salud, HACE(7).toISOString());
  const sinTelefonos = `${SIN_TELEFONOS} ${desdeCuando(HACE(7).toISOString(), HOY)}`;
  assert.ok(sinTelefonos.startsWith("ningún teléfono con la app SIFEC confirma los caudales de ANA desde "));
  assert.deepEqual(p.fallasFuentes.map((f) => [f.codigo, f.texto]), [["relevo", `N${sinTelefonos.slice(1)}.`]]);
  const z = zona(p, [lecturaDeHace(JESUS_TUNEL, 7)]);
  assert.equal(z.riosZona.sifecDetenido, true);
  assert.equal(z.riosZona.sinTelefonos, true);
  assert.equal(z.titular.texto, `En Cajamarca: ${sinTelefonos}.`);
  assert.equal(z.riosZona.frase, z.titular.texto);
  // la nota de lib/salud.js dice lo mismo que el titular (con su mayúscula): no se repite
  assert.deepEqual(z.notas, []);
  assert.ok(![z.titular.texto, z.riosZona.frase].some((t) => /SIFEC no|relevo|\bPC\b|ANA no (respondió|envía)/.test(t)));
  // con tu río sin medición reciente: el titular de tu río, con su último dato, y la nota tampoco se repite
  const c9 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 9);
  const rio = calcularZona({ p, rios: [{ rio: RIO, estado: estadoZona({ caudal: c9, ahora: AHORA }) }], trazados: [], caudales: [c9], origen: [-7.16, -78.498], depto: "Cajamarca", ahora: AHORA });
  assert.equal(rio.titular.origen, "sin_medicion");
  assert.match(rio.titular.texto, new RegExp(`^Sin medición reciente de ANA del río Mashcón: ${sinTelefonos} \\(último dato del río: .+\\)\\.$`));
  assert.equal(rio.notas.some((n) => /^Ningún teléfono/.test(n)), false);
  // la ingesta detenida sin nadie que traiga los ríos (el latido de la comunidad, de hace días, ya no los traía): la
  // falla es de SIFEC, como hoy
  const ts = HACE(8).toISOString();
  const pIngesta = armar({ ...otros, ingesta: latido(8, { viejo: true, desde: ts }), ana: latido(72, { viejo: true, fuente: "comunidad" }), ana_comunidad: tarea }, ts);
  const zi = zona(pIngesta, [lecturaDeHace(JESUS_TUNEL, 8)]);
  assert.equal(zi.riosZona.sifecDetenido, true);
  assert.equal(zi.riosZona.sinTelefonos, false);
  assert.equal(zi.titular.texto, `En Cajamarca: SIFEC no actualiza los ríos de ANA ${desdeCuando(ts, HOY)}.`);
  // detenido por otra causa (la tarea no corre, o corre y no dice que falten teléfonos: el buzón se llenó, los
  // teléfonos no coinciden): la falla es nuestra, con la hora de lo último que llegó
  for (const otra of [undefined, latido(0.6, { viejo: true, sinTelefonos: true }), latido(0.1, { sinTelefonos: false })]) {
    const pOtra = armar({ ...salud, ana_comunidad: otra }, HACE(7).toISOString());
    const zo = zona(pOtra, [lecturaDeHace(JESUS_TUNEL, 7)]);
    assert.equal(zo.riosZona.sifecDetenido, true);
    assert.equal(zo.riosZona.sinTelefonos, false);
    assert.equal(zo.titular.texto, `En Cajamarca: SIFEC no actualiza los ríos de ANA ${desdeCuando(HACE(7).toISOString(), HOY)}.`);
    assert.deepEqual(pOtra.fallasFuentes.map((x) => x.texto), [`SIFEC no actualiza los ríos de ANA ${desdeCuando(HACE(7).toISOString(), HOY)}.`]);
  }
  // escribió hace poco pero lo último que mandaron los teléfonos es de hace 7 h (alDia): detenido desde entonces
  const conAlDia = { ...salud, ana: latido(0.2, { viejo: true, fuente: "comunidad", alDia: HACE(7).toISOString() }) };
  const za = zona(armar(conAlDia, HACE(7).toISOString()), [lecturaDeHace(JESUS_TUNEL, 7)]);
  assert.equal(za.riosZona.sinTelefonos, true);
  assert.equal(za.titular.texto, `En Cajamarca: ${sinTelefonos}.`);
  // fraseRios, con la marca de riosZona
  const f = (extra) => fraseRios({ estado: "ana_sin_datos", ventanaH: 3, cobertura: 0, ...extra }, { depto: "Lima", ahora: new Date("2026-12-18T15:00:00-05:00") });
  assert.equal(f({ sifecDetenido: true, sinTelefonos: true, sifecDesde: "2026-12-18T19:00:00Z" }), "En Lima: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 14:00.");
  assert.equal(f({ sifecDetenido: true, sinTelefonos: true }), "En Lima: ningún teléfono con la app SIFEC confirma los caudales de ANA.");
  assert.equal(f({ sifecDetenido: true, sifecDesde: "2026-12-18T19:00:00Z" }), "En Lima: SIFEC no actualiza los ríos de ANA desde las 14:00.");
});

test("incluyeFrase: lo que el titular ya dice, con la primera letra de la nota en minúscula (tras dos puntos) y, con sinPunto, sin su punto final", () => {
  const nota = "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 13:35.";
  const delRio = "Sin medición reciente de ANA del río Mashcón: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 13:35 (último dato del río: 12:00).";
  assert.equal(incluyeFrase("En Cajamarca: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 13:35.", nota), true);
  assert.equal(incluyeFrase(nota, nota), true);
  assert.equal(incluyeFrase("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 13:35.", "SIFEC no actualiza los ríos de ANA desde las 13:35."), true);
  // el titular que sigue después de la nota: solo con sinPunto (las notas de calcularZona); sin él, como
  // PanelZona compara desde antes (el texto entero, con su punto)
  assert.equal(incluyeFrase(delRio, nota, { sinPunto: true }), true);
  assert.equal(incluyeFrase(delRio, nota), false);
  const sifec = "SIFEC no actualiza los ríos de ANA desde las 13:35.";
  const delRioSifec = "Sin medición reciente de ANA del río Mashcón: SIFEC no actualiza los ríos de ANA desde las 13:35 (último dato del río: 12:00).";
  assert.equal(incluyeFrase(delRioSifec, sifec, { sinPunto: true }), delRioSifec.includes(sifec.replace(/\.$/, "")));
  assert.equal(incluyeFrase(delRioSifec, sifec), delRioSifec.includes(sifec));
  // otra hora u otra cosa: no
  assert.equal(incluyeFrase("En Cajamarca: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 12:00.", nota, { sinPunto: true }), false);
  assert.equal(incluyeFrase("Tranquilo en Cajamarca: no hay alertas de ríos.", nota, { sinPunto: true }), false);
  assert.equal(incluyeFrase(null, nota), false);
});

test("ANA le responde al relevo, pero sin nada nuevo en más de 3 h: sin calma y sin culpar a SIFEC (titular.py ana_caida)", () => {
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length && !extra.viejo, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  // el relevo al día leyó ANA sin fallas; la ingesta de Railway al día no la consulta ni anota su falla
  const salud = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: bien, ana: latido(0.5) };
  const jesus4 = lecturaDeHace(JESUS_TUNEL, 4);
  const anaPais = momentoLectura(jesus4);
  // como usePanorama: ANA atrasada por la hora del dato y la ventana de 3 h deja a Cajamarca sin estaciones medidas
  const atrasada = anaAtrasada(salud, anaPais, AHORA.getTime());
  assert.equal(atrasada, true);
  assert.equal(coberturaRios([jesus4], "Cajamarca", { ahora: AHORA.getTime(), atrasada }).conDato, 0);
  const p = {
    ...P_CAJ_SIN_ANA, salud, anaAtrasada: atrasada, fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true }),
    frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: anaPais } },
  };
  assert.deepEqual(p.fallasFuentes, []); // ningún lector falló
  const z = calcularZona({ p, trazados: [], caudales: [jesus4], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato"); // antes: "Tranquilo en Cajamarca: no hay alertas de ríos ni avisos de SENAMHI."
  // ANA le responde al relevo sin nada nuevo: no se culpa a ANA (titular.py: "no llegan datos nuevos de ANA")
  assert.equal(z.titular.texto, `En Cajamarca: no llegan mediciones de ANA de sus ríos ${desdeCuando(anaPais, HOY)}.`);
  assert.equal(z.riosZona.sifecDetenido, false);
  assert.deepEqual(z.notas, []);
  // tu río, de hace 5 h, por GPS: sin medición reciente (antes: "Tranquilo en Cajamarca: el río Mashcón está tranquilo...")
  const c5 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 5);
  const p5 = { ...p, frescura: { ana: { ultima: momentoLectura(c5) }, anaDepto: { ultima: momentoLectura(c5) } } };
  const rio = calcularZona({ p: p5, rios: [{ rio: RIO, estado: estadoZona({ caudal: c5, ahora: AHORA }) }], trazados: [], caudales: [c5], origen: [-7.16, -78.498], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(rio.nivel, "sin_dato");
  assert.equal(rio.titular.texto, `Sin medición reciente de ANA del río Mashcón: no llegan datos nuevos de ANA ${desdeCuando(momentoLectura(c5), HOY)}.`);
  assert.equal(rio.medidor.fresca, false);
});

test("sin calma a las 3 h 2 min ni por una estación sin nivel de alerta medida hace 1 h (titular.py ana_caida y SQL_ANA)", () => {
  const latido = (h) => ({ ts: HACE(h).toISOString(), ok: true, fallas: [], desde: null, viejo: false });
  const bien = latido(0.3);
  const otros = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: bien };
  const limaSinUmbral = { ...SIN_UMBRAL, departamento: "Lima" };
  // el relevo al día, o la ingesta que lee ANA sin fallas
  for (const salud of [{ ...otros, ana: latido(0.5) }, otros]) {
    for (const caudales of [[lecturaDeHace(JESUS_TUNEL, 3 + 2 / 60)], [lecturaDeHace(JESUS_TUNEL, 4), lecturaDeHace(limaSinUmbral, 1)]]) {
      // como usePanorama
      const anaPais = ultimaLecturaPais(caudales);
      assert.equal(anaPais, lecturaMasNueva(caudales, { depto: "Cajamarca" }));
      const atrasada = anaAtrasada(salud, anaPais, AHORA.getTime());
      assert.equal(atrasada, true); // antes: false, y la ventana de 30 h daba la calma
      assert.equal(coberturaRios(caudales, "Cajamarca", { ahora: AHORA.getTime(), atrasada }).conDato, 0);
      const p = {
        ...P_CAJ_SIN_ANA, salud, anaAtrasada: atrasada, fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true }),
        frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: anaPais } },
      };
      const z = calcularZona({ p, trazados: [], caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
      assert.equal(z.nivel, "sin_dato");
      // ningún lector anotó que ANA no respondió: no se la culpa
      assert.equal(z.titular.texto, `En Cajamarca: no llegan mediciones de ANA de sus ríos ${desdeCuando(anaPais, HOY)}.`);
    }
  }
});

test("la ingesta de Railway detenida con el relevo de ANA al día: los ríos no se dan por desactualizados", () => {
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length && !extra.viejo, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  const conRelevo = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: latido(8, { viejo: true }), ana: latido(0.5) };
  // usePanorama: desactualizado sale del latido 'ingesta' (3 h o más)
  assert.equal(riosDesactualizados({ desactualizado: true, salud: conRelevo }), false);
  assert.equal(riosDesactualizados({ desactualizado: true, salud: { ...conRelevo, ana: latido(3, { viejo: true }) } }), true);
  assert.equal(riosDesactualizados({ desactualizado: true, salud: { ...conRelevo, ana: undefined } }), true);
  assert.equal(riosDesactualizados({ desactualizado: false, salud: conRelevo }), false);
  assert.equal(riosDesactualizados({ desactualizado: true }), true); // la forma vieja de `p`
  // el relevo trajo la lectura de tu río hace 1 h
  const c1 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 1);
  const p = {
    ...P_CALMA, desactualizado: true, salud: conRelevo, riosConocidos: 1, riosConDato: 1, riosMedidos: 1,
    frescura: { ana: { ultima: momentoLectura(c1) }, anaDepto: { ultima: momentoLectura(c1) } },
  };
  const rios = [{ rio: RIO, estado: estadoZona({ caudal: c1, ahora: AHORA }) }];
  const entrada = { p, rios, trazados: [], caudales: [c1], origen: [-7.16, -78.498], depto: "Cajamarca", ciudad: "Cajamarca", ahora: AHORA };
  const z = calcularZona(entrada);
  assert.equal(z.nivel, "normal");
  assert.equal(z.titular.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo y no hay avisos de SENAMHI."); // sin "Puede haber cambiado."
  assert.deepEqual(z.fuentes[1], { texto: `ríos ANA ${horaPeru(momentoLectura(c1), HOY)}`, mal: false });
  assert.equal(z.medidor.viejo, false);
  // sin el relevo, la ingesta detenida sí deja los ríos sin actualizar
  const sin = calcularZona({ ...entrada, p: { ...p, salud: { ...conRelevo, ana: undefined } } });
  assert.equal(sin.titular.texto, "Tranquilo en Cajamarca: el río Mashcón está tranquilo y no hay avisos de SENAMHI. Puede haber cambiado.");
  assert.deepEqual(sin.fuentes[1], { texto: `ríos ANA sin actualizar desde ${horaPeru(momentoLectura(c1), HOY)}`, mal: true });
  assert.equal(sin.medidor.viejo, true);
  // con el worker entero detenido ('sifec') tampoco se actualizan los avisos de SENAMHI: un nivel fuerte sí
  // puede haber cambiado, aunque los ríos estén al día (en calma, el titular ya dice que SIFEC no actualiza)
  const v8 = latido(8, { viejo: true });
  const caido = { avisos: v8, rios: v8, pronostico: v8, lluvia_nacional: v8, ingesta: v8, ana: latido(0.5) };
  const fallas = fallasDeSalud(caido, { anaUltima: momentoLectura(c1), hoy: HOY, conDia: true });
  assert.deepEqual(fallas.map((f) => f.codigo), ["sifec"]);
  assert.match(titularCorto({ ...P_CALMA, desactualizado: true, salud: caido, fallasFuentes: fallas }, [conCaudal(19)], "Cajamarca").texto, / Puede haber cambiado\.$/);
  // solo la ingesta detenida: no
  assert.doesNotMatch(titularCorto({ ...P_CALMA, desactualizado: true, salud: conRelevo }, [conCaudal(19)], "Cajamarca").texto, /Puede haber cambiado/);
  const w = calcularZona({ ...entrada, p: { ...p, salud: caido, fallasFuentes: fallas } });
  assert.match(w.titular.texto, /^SIFEC no actualiza sus datos .+: lo que ves puede estar atrasado\./);
  assert.deepEqual(w.fuentes[1], { texto: `ríos ANA ${horaPeru(momentoLectura(c1), HOY)}`, mal: false });
  assert.equal(w.medidor.viejo, false);
});

test("hidrometría de SENAMHI: hace las veces de ANA solo con todo el departamento en normal (titular.py senamhi_sin_marca)", () => {
  const PUERTO_INCA = { ...SENAMHI_TARUCA, codigo: "230802", estacion: "PUERTO INCA", rio: "Pachitea", lat: -9.38, lon: -74.97 };
  // tu río (el Huallaga) sin medición fresca de ANA
  const viejas = HUALLAGA_EST.map((c) => lecturaDeHace(c, 40));
  const trazados = riosTrazados(aligerar([HUALLAGA]), viejas, [], [], { conSinLectura: true });
  const base = { p: { ...P_CALMA, frescura: {} }, trazados, caudales: viejas, origen: HUANUCO, depto: "Huánuco", ahora: AHORA };
  const normal = calcularZona({ ...base, hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  assert.equal(normal.nivel, "normal");
  assert.match(normal.titular.texto, /^Tranquilo en Huánuco: el río Huallaga está en nivel normal según la hidrometría de SENAMHI \(estación Puente Taruca, /);
  // otra estación del departamento en amarillo (en otro río): no hay reemplazo
  const amarillo = calcularZona({ ...base, hidroSenamhi: [SENAMHI_TARUCA, { ...PUERTO_INCA, nivel_alerta: "amarillo" }] });
  assert.equal(amarillo.nivel, "sin_dato");
  assert.doesNotMatch(amarillo.titular.texto, /Tranquilo/);
  // una de otro departamento no cuenta
  assert.equal(calcularZona({ ...base, hidroSenamhi: [SENAMHI_TARUCA, { ...PUERTO_INCA, departamento: "Pasco", nivel_alerta: "rojo" }] }).nivel, "normal");

  // sin río cercano: las del departamento, todas en normal, sostienen la calma de Huánuco sin ANA
  const pHuanuco = { ...P_CALMA, nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion", riosConocidos: 3, riosConDato: 0, riosMedidos: 0, riosBajas: 0, frescura: {}, lluviaZona: { estaciones: 0, revisada: true, cargando: false } };
  const lejos = { p: pHuanuco, trazados: [], origen: HUANUCO, depto: "Huánuco", ahora: AHORA };
  assert.equal(calcularZona(lejos).nivel, "sin_dato");
  const depto = calcularZona({ ...lejos, hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  assert.equal(depto.nivel, "normal");
  // de qué ríos habla: los del departamento, no los de tu ubicación
  assert.equal(depto.titular.texto, "Tranquilo en Huánuco: los ríos de Huánuco están en nivel normal según la hidrometría de SENAMHI (2 estaciones) y no hay avisos de SENAMHI.");
  assert.equal(depto.titular.senal, "senamhi");
  const gps = calcularZona({ ...lejos, porGps: true, hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  assert.equal(gps.titular.texto, "Tranquilo en tu ubicación: los ríos de Huánuco están en nivel normal según la hidrometría de SENAMHI (2 estaciones) y no hay avisos de SENAMHI.");
  // alguna en amarillo, naranja o rojo: no hay calma (ANA sigue faltando) y lo que marca va en un chip, como
  // el servidor lo agrega a la falta de ANA (titular.py _marca_senamhi)
  for (const nivel_alerta of ["amarillo", "naranja", "rojo"]) {
    const marcada = calcularZona({ ...lejos, hidroSenamhi: [SENAMHI_TARUCA, { ...PUERTO_INCA, nivel_alerta }] });
    assert.equal(marcada.nivel, "sin_dato", nivel_alerta);
    assert.equal(marcada.titular.texto, "En Huánuco: ANA no envía mediciones de sus ríos.");
    assert.deepEqual(marcada.chips.find((c) => c.clave === "senamhi"), { clave: "senamhi", texto: `SENAMHI marca en ${nivel_alerta} su estación Puerto Inca, del río Pachitea` });
  }
  // la más alta primero, con cuántas más y en qué colores; las viejas no cuentan
  const TINGO = { ...PUERTO_INCA, codigo: "230803", estacion: "TINGO MARIA", rio: "Huallaga" };
  const varias = calcularZona({
    ...lejos,
    hidroSenamhi: [{ ...SENAMHI_TARUCA, nivel_alerta: "amarillo" }, { ...PUERTO_INCA, nivel_alerta: "naranja" }, { ...TINGO, nivel_alerta: "amarillo" }, { ...TINGO, codigo: "x", estacion: "VIEJA", nivel_alerta: "rojo", fecha_hora: EN(-5) }],
  });
  assert.equal(varias.chips.find((c) => c.clave === "senamhi").texto, "SENAMHI marca en naranja su estación Puerto Inca, del río Pachitea (y 2 estaciones más en amarillo)");
  // con ANA cubriendo el departamento la calma de ANA sigue (titular.py no la cambia), pero lo que marca
  // SENAMHI no queda escondido detrás de ella: va en el chip
  const conAna = calcularZona({ ...lejos, p: { ...pHuanuco, nivelLocal: "normal", motivoSinDato: null, riosConDato: 2 }, hidroSenamhi: [SENAMHI_TARUCA, { ...PUERTO_INCA, nivel_alerta: "rojo" }] });
  assert.equal(conAna.nivel, "normal");
  assert.equal(conAna.titular.texto, "Tranquilo en Huánuco: no hay alertas de ríos ni avisos de SENAMHI.");
  assert.deepEqual(conAna.chips.filter((c) => c.clave === "senamhi"), [{ clave: "senamhi", texto: "SENAMHI marca en rojo su estación Puerto Inca, del río Pachitea" }]);
  // todas en normal: nada que decir
  const conAnaNormal = calcularZona({ ...lejos, p: { ...pHuanuco, nivelLocal: "normal", motivoSinDato: null, riosConDato: 2 }, hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  assert.equal(conAnaNormal.chips.some((c) => c.clave === "senamhi"), false);
  // lecturas viejas (más de 3 h) no cuentan; la consulta de los ríos que falló no tiene reemplazo
  assert.equal(calcularZona({ ...lejos, hidroSenamhi: [{ ...SENAMHI_TARUCA, fecha_hora: EN(-5) }] }).nivel, "sin_dato");
  const fallida = calcularZona({ ...lejos, hidroSenamhi: [SENAMHI_TARUCA], consultas: { caudales: "error" } });
  assert.equal(fallida.nivel, "sin_dato");
  assert.equal(fallida.titular.origen, "error");
  // con ANA cubriendo el departamento no hace falta: la calma de siempre
  const cubierto = calcularZona({ ...lejos, p: { ...pHuanuco, nivelLocal: "normal", motivoSinDato: null, riosConDato: 2 }, hidroSenamhi: [SENAMHI_TARUCA] });
  assert.equal(cubierto.titular.texto, "Tranquilo en Huánuco: no hay alertas de ríos ni avisos de SENAMHI.");
});

test("la calma nombra tu río solo con su estación de crecida medida, nunca con una de vaciante", () => {
  // Iquitos: el Amazonas se mide en Enapu (vaciante); Loreto está cubierta por Tamshiyacu (crecida)
  const AMAZONAS = { id: "amazonas", nombre: "Río Amazonas", estacion_ana: "Enapu", rio_ana: "Amazonas", departamento: "Loreto", cauce: { type: "LineString", coordinates: [[-73.245, -3.8], [-73.245, -3.7]] } };
  const tamshiyacu = { ...ENAPU, estacion: "Tamshiyacu", umbral_alerta: 117, umbral_emergencia: 118, valor: 110 };
  const p = { ...P_NUEVA, riosConocidos: 1, riosConDato: 1, riosMedidos: 1, riosBajas: 1 };
  const z = calcularZona({ p, rios: [{ rio: AMAZONAS, estado: estadoZona({ caudal: ENAPU, ahora: AHORA }) }], trazados: [], caudales: [ENAPU, tamshiyacu], origen: IQUITOS, depto: "Loreto", ahora: AHORA });
  assert.equal(z.principal.lectura.estacion, "Enapu");
  assert.equal(z.nivel, "normal");
  assert.equal(z.titular.texto, "Tranquilo en Loreto: no hay alertas de ríos ni avisos de SENAMHI."); // antes: "el río Amazonas está sin señales de crecida"
});

// ---------------------------------------------------------------------------
// Corte largo de ANA (más de 30 h sin lecturas en el país; desde el 19 dic de 2026 ANA no le responde al
// worker, fuera del Perú): una sola mención por vista, con la fecha del país; el nivel no cambia
// ---------------------------------------------------------------------------
import { CORTE_ANA, resumenServidor } from "./zonaAhora.js";
import { anaEnCorteLargo, caudalesNoLlegan, textoCorteLargo } from "./salud.js";
import { resumenSinRepetir, sinDatosEstacion } from "./lenguaje.js";

// la ingesta consulta a ANA y no llega; la lectura más nueva del país es de hace `horas`
function pCorte(horas, base = P_CAJ_SIN_ANA, { deptoH = horas + 5 } = {}) {
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  const salud = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: latido(0.3, { fallas: ["ana:timeout"] }) };
  const anaPais = HACE(horas).toISOString();
  const atrasada = anaAtrasada(salud, anaPais, AHORA.getTime());
  // como usePanorama
  return {
    ...base, salud, anaAtrasada: atrasada,
    anaLarga: anaEnCorteLargo(salud, { ultimaPais: anaPais, atrasada, ahora: AHORA.getTime() }),
    fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true, ahora: AHORA.getTime() }),
    avisos: [],
    frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: HACE(deptoH).toISOString() } },
  };
}
// lo que dice la tarjeta (y su pie) sobre ANA
const dichoTarjeta = (z) => [z.titular.texto, ...z.notas, z.notaAna, ...z.chips.map((c) => c.texto), ...z.fuentes.map((f) => f.texto), z.proxima].filter(Boolean).join(" ");
const vecesAna = (t) => (t.match(/\bANA\b/g) ?? []).length;

test("corte largo de ANA, ríos sin cubrir: 'No sabemos cómo están los ríos de X: los caudales de ANA no llegan a SIFEC desde...' y nada más", () => {
  // el departamento sin lecturas desde un día antes que el país (como Cajamarca el 18 dic y el país el 19)
  const p = pCorte(40, P_CAJ_SIN_ANA, { deptoH: 64 });
  const anaPais = p.frescura.ana.ultima;
  assert.equal(p.anaLarga, true);
  const z = calcularZona({ p, trazados: [], caudales: [lecturaDeHace(JESUS_TUNEL, 45)], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.origen, "sin_medicion");
  assert.equal(z.titular.texto, `No sabemos cómo están los ríos de Cajamarca: ${caudalesNoLlegan(anaPais, HOY)}.`);
  assert.equal(z.anaLarga, true);
  // ni "ANA no respondió" arriba ni la nota del corte: el titular ya lo dice
  assert.deepEqual(z.notas, []);
  assert.equal(z.notaAna, null);
  // el pie no dice otra fecha de los ríos de ANA
  assert.ok(!z.fuentes.some((f) => /ANA/.test(f.texto)));
  const dicho = dichoTarjeta(z);
  assert.equal(vecesAna(dicho), 1);
  assert.doesNotMatch(dicho, /ANA no respondió|SIFEC no pudo revisar/);
  // una sola fecha: la del país, no la del departamento
  const elDia = (iso) => caudalesNoLlegan(iso, HOY).replace("los caudales de ANA no llegan a SIFEC desde ", "");
  assert.notEqual(elDia(anaPais), elDia(p.frescura.anaDepto.ultima));
  assert.ok(dicho.includes(elDia(anaPais)));
  assert.ok(!dicho.includes(elDia(p.frescura.anaDepto.ultima)));
  // el corte corto (5 h): los textos de siempre, con el mismo nivel
  const corto = calcularZona({ p: pCorte(5), trazados: [], caudales: [lecturaDeHace(JESUS_TUNEL, 10)], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(corto.nivel, z.nivel);
  assert.match(corto.titular.texto, /^En Cajamarca: ANA no envía mediciones de sus ríos /);
  assert.match(corto.notas[0], /^ANA no respondió en la última actualización/);
  assert.equal(corto.notaAna, null);
  assert.equal(corto.anaLarga, false);
});

test("corte largo de ANA: el límite de las 30 h (hasta 30 h, corto; desde 30 h y 1 min, largo)", () => {
  const zona = (h) => calcularZona({ p: pCorte(h), trazados: [], caudales: [], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  const justo = zona(30);
  assert.equal(justo.anaLarga, false);
  assert.match(justo.titular.texto, /^En Cajamarca: ANA no envía mediciones de sus ríos/);
  const pasado = zona(30 + 1 / 60);
  assert.equal(pasado.anaLarga, true);
  assert.match(pasado.titular.texto, /^No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el /);
  assert.equal(justo.nivel, pasado.nivel);
});

test("corte largo de ANA con tu río cerca: el titular nombra el río con la fecha del país; la estación, su propia fecha", () => {
  const c45 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 45);
  const p = pCorte(40);
  const rios = [{ rio: RIO, estado: estadoZona({ caudal: c45, ahora: AHORA }) }];
  const z = calcularZona({ p, rios, trazados: [], caudales: [c45], origen: [-7.16, -78.498], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.texto, `No sabemos cómo está el río Mashcón: ${caudalesNoLlegan(p.frescura.ana.ultima, HOY)}.`);
  // sin "Sin medición reciente de ANA del río Mashcón desde..." (otra fecha) ni la nota del corte
  assert.deepEqual(z.notas, []);
  assert.equal(z.notaAna, null);
  assert.equal(vecesAna(dichoTarjeta(z)), 1);
  // el medidor dice la estación con la fecha de su última lectura, sin "hace"
  assert.equal(z.medidor.fresca, false);
  const estacion = sinDatosEstacion("Mashcón", momentoLectura(c45), HOY);
  assert.equal(estacion, `Estación Mashcón (ANA): sin datos desde el ${horaPeru(momentoLectura(c45), HOY)}.`);
  assert.doesNotMatch(estacion, /hace/);
  // el corte corto, como siempre
  const corto = calcularZona({ p: pCorte(5), rios, trazados: [], caudales: [c45], origen: [-7.16, -78.498], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.match(corto.titular.texto, /^Sin medición reciente de ANA del río Mashcón: ANA no envía datos /);
});

test("corte largo de ANA con un aviso: el nivel lo explica el aviso; ANA va una vez, después, en la nota del corte", () => {
  const base = { ...P_LIMA, nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion", riosConocidos: 12, riosConDato: 0, riosMedidos: 0, riosBajas: 0 };
  const zona = (h) => calcularZona({ p: pCorte(h, base), trazados: [], origen: LIMA, depto: "Lima", avisos: [avisoSobreLima(2)], ahora: AHORA });
  const p40 = pCorte(40, base);
  const z = zona(40);
  const corto = zona(5);
  assert.equal(z.nivel, corto.nivel);
  assert.equal(z.titular.texto, corto.titular.texto);
  assert.doesNotMatch(z.titular.texto, /ANA/);
  // nada de ANA arriba (con Reintentar): la nota del corte va aparte, después del nivel
  assert.ok(!z.notas.some((n) => /ANA/.test(n)));
  assert.equal(z.notaAna, textoCorteLargo(p40.frescura.ana.ultima, HOY));
  assert.match(z.notaAna, /^Los caudales de ANA no llegan a SIFEC desde el \d+ \w+\.$/);
  assert.equal(vecesAna(dichoTarjeta(z)), 1);
  // el corte corto lo dice arriba, como siempre, y sin nota del corte
  assert.ok(corto.notas.some((n) => /^ANA no respondió en la última actualización/.test(n)));
  assert.equal(corto.notaAna, null);
});

test("corte largo de ANA con la red hidrométrica de SENAMHI: los ríos se dicen por SENAMHI y ANA va después, una vez", () => {
  const PUERTO_INCA = { ...SENAMHI_TARUCA, codigo: "230802", estacion: "PUERTO INCA", rio: "Pachitea", lat: -9.38, lon: -74.97 };
  const pHuanuco = {
    ...P_CALMA, nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion", riosConocidos: 3, riosConDato: 0, riosMedidos: 0, riosBajas: 0,
    lluviaZona: { estaciones: 0, revisada: true, cargando: false },
  };
  const lejos = (h) => ({ p: pCorte(h, pHuanuco), trazados: [], origen: HUANUCO, depto: "Huánuco", ahora: AHORA });
  // todas en normal: la calma de SENAMHI (el mismo nivel que en un corte corto) y la nota del corte después
  const z = calcularZona({ ...lejos(40), hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  const corto = calcularZona({ ...lejos(5), hidroSenamhi: [SENAMHI_TARUCA, PUERTO_INCA] });
  assert.equal(z.nivel, "normal");
  assert.equal(corto.nivel, "normal");
  assert.equal(z.titular.texto, "Tranquilo en Huánuco: los ríos de Huánuco están en nivel normal según la hidrometría de SENAMHI (2 estaciones) y no hay avisos de SENAMHI.");
  assert.equal(z.riosZona.frase, "Los ríos de Huánuco se revisan con la red hidrométrica de SENAMHI (2 estaciones): están en nivel normal.");
  assert.match(z.notaAna, /^Los caudales de ANA no llegan a SIFEC desde el /);
  assert.deepEqual(z.notas, []);
  assert.equal(vecesAna(dichoTarjeta(z)), 1);
  // en el corte corto la frase de los ríos no cambia
  assert.match(corto.riosZona.frase, /^En Huánuco: ANA no envía mediciones de sus ríos/);
  // alguna en amarillo: nada cubre los ríos; lo que marca SENAMHI, en su chip
  const marcada = calcularZona({ ...lejos(40), hidroSenamhi: [SENAMHI_TARUCA, { ...PUERTO_INCA, nivel_alerta: "amarillo" }] });
  assert.equal(marcada.nivel, "sin_dato");
  assert.equal(marcada.titular.texto, `No sabemos cómo están los ríos de Huánuco: ${caudalesNoLlegan(pCorte(40).frescura.ana.ultima, HOY)}.`);
  assert.equal(marcada.notaAna, null);
  assert.deepEqual(marcada.chips.find((c) => c.clave === "senamhi"), { clave: "senamhi", texto: "SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea" });
  assert.equal(vecesAna(dichoTarjeta(marcada)), 1);
});

test("fraseRios en un corte largo: sin cubrir, cubierto por SENAMHI y con el relevo detenido (la falla de SIFEC se queda)", () => {
  const AHORA22 = new Date("2026-12-22T01:00:00-05:00");
  const corte = { larga: true, ultima: "2026-12-19T05:00:00Z", atrasada: true };
  const f = (extra = {}, opciones = {}) => fraseRios({ estado: "ana_sin_datos", ventanaH: 3, cobertura: 0, ultima: "2026-12-18T23:00:00Z", ...extra }, { depto: "Cajamarca", ahora: AHORA22, corte, ...opciones });
  assert.equal(f(), "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic.");
  assert.equal(
    f({}, { senamhi: { estaciones: 3 }, depto: "Loreto" }),
    "Los ríos de Loreto se revisan con la red hidrométrica de SENAMHI (3 estaciones): están en nivel normal."
  );
  assert.equal(f({}, { senamhi: { estaciones: 1 }, depto: "Loreto" }), "Los ríos de Loreto se revisan con la red hidrométrica de SENAMHI (1 estación): están en nivel normal.");
  assert.equal(
    f({}, { senamhi: { estacion: "Puente Taruca", hora: "00:40", rio: { nombre: "Río Huallaga" } }, depto: "Huánuco" }),
    "El río Huallaga se revisa con la red hidrométrica de SENAMHI (estación Puente Taruca, 00:40): está en nivel normal."
  );
  // con el relevo o la ingesta de SIFEC detenidos, el texto de siempre
  assert.equal(f({ sifecDetenido: true, sifecDesde: "2026-12-21T19:00:00Z" }), "En Cajamarca: SIFEC no actualiza los ríos de ANA desde ayer a las 14:00.");
  // corto: el de siempre
  assert.equal(f({}, { corte: { ...corte, larga: false } }), "En Cajamarca: ANA no envía mediciones de sus ríos desde el 18 dic.");
});

test("lineaFuentes: en un corte largo los ríos de ANA no van en el pie (la nota del corte dice su fecha)", () => {
  const base = { porGps: false, ciudad: "Cajamarca", desactualizado: false, lluviaActualizada: null, anaUltima: "2026-12-19T04:00:00Z", anaVieja: true, ahora: new Date("2026-12-22T01:00:00-05:00") };
  assert.ok(lineaFuentes(base).some((f) => /ríos ANA sin actualizar desde 18 dic 23:00/.test(f.texto)));
  assert.ok(!lineaFuentes({ ...base, anaLarga: true }).some((f) => /ANA/.test(f.texto)));
});

test("CORTE_ANA: el resumen del servidor no repite el corte que la tarjeta ya dijo", () => {
  const titular = "Atentos en Cajamarca: 3 avisos de SENAMHI por lluvias.";
  const detalle = "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic. En la última hora no llovió en ninguna de sus 4 estaciones de SENAMHI con dato.";
  const r = resumenSinRepetir(titular, detalle, [], { omitir: (o) => CORTE_ANA.test(o) });
  assert.doesNotMatch(r, /ANA/);
  assert.match(r, /no llovió en ninguna de sus 4 estaciones/);
  for (const t of ["ANA no responde desde las 07:36", "ANA no publica datos de sus estaciones en Piura", "ríos sin datos de ANA desde el 19 dic", "No llegan datos nuevos de ANA desde ayer.", "En Lima: ANA no envía mediciones de sus ríos."])
    assert.ok(CORTE_ANA.test(t), t);
  assert.ok(!CORTE_ANA.test("El río Mashcón pasó su nivel de alerta (ANA)."));
});

test("resumenServidor: no repite lo que ya dicen los chips y las notas de la tarjeta (Huallape, Cajamarca, 22 dic)", () => {
  // producción: el chip "SENAMHI marca en naranja su estación Huallape, del río Chinchipe" y la misma oración
  // en "Qué dicen las fuentes hoy" (el detalle de titular.py)
  const huallape = { codigo: "472A571A", estacion: "HUALLAPE", rio: "Chinchipe", departamento: "Cajamarca", lat: -5.45077, lon: -78.69579, fecha_hora: EN(-1), valor: null, unidad: null, nivel_alerta: "naranja" };
  const marca = "SENAMHI marca en naranja su estación Huallape, del río Chinchipe.";
  const lluvia = "En la última hora llovió en 1 de sus 26 estaciones de SENAMHI (lo más: 0,2 mm en JAEN GORE).";
  const p = { ...pCorte(80), nivelLocal: "aviso", avisosAqui: [{ nivel: "aviso", detalle: "x", referencia: "SENAMHI aviso 529" }], local: "En Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo)." };
  const bd = {
    departamento: "Cajamarca", nivel: "aviso", origen: "reglas", generado_en: AHORA.toISOString(),
    titular: "Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo).",
    titular_corto: "Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo); ríos sin datos de ANA desde el 19 dic.",
    detalle: `Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo). No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic. ${marca} ${lluvia}`,
  };
  const z = calcularZona({ p, trazados: [], origen: [-7.16, -78.51], depto: "Cajamarca", hidroSenamhi: [huallape], titularBd: bd, ahora: AHORA });
  assert.notEqual(z.titular.texto, bd.titular);
  assert.ok(z.chips.some((c) => c.clave === "senamhi" && `${c.texto}.` === marca), JSON.stringify(z.chips));
  assert.equal(z.anaLarga, true);
  // ni la marca (el chip), ni el corte de ANA (la tarjeta lo dice una vez), ni la frase de la zona: solo la lluvia
  assert.equal(resumenServidor(z, p), lluvia);
  // una nota de la tarjeta tampoco se repite
  assert.equal(resumenServidor({ ...z, notas: [lluvia] }, p), "");
  // mientras la tarjeta carga solo se ve su silueta: sus chips no cuentan
  assert.equal(resumenServidor({ ...z, titular: { ...z.titular, origen: "cargando" } }, p), `${marca} ${lluvia}`);
  // sin resumen o con el mismo titular de la tarjeta, nada
  assert.equal(resumenServidor({ ...z, resumenBd: null }, p), "");
  assert.equal(resumenServidor({ ...z, resumenBd: { ...bd, titular: z.titular.texto } }, p), "");
});

// ---------------------------------------------------------------------------
// Sin latido decide la hora de ANA (titular.py ana_caida); el corte largo de un solo departamento; lo que
// marca SENAMHI en otro río que el del titular de la BD
// ---------------------------------------------------------------------------
import { corteLargoZona, saludDeLatidos } from "./salud.js";

// `p` como lo arma usePanorama con el latido que llegó (o no) y la lectura de Cajamarca de hace `h` horas
function pComoPanorama(latido, h, { depto = "Cajamarca", base = P_CAJ_SIN_ANA } = {}) {
  const ahora = AHORA.getTime();
  const c = lecturaDeHace(JESUS_TUNEL, h);
  const salud = saludDeLatidos(latido ?? [], ahora);
  const anaPais = ultimaLecturaPais([c]);
  const atrasada = anaAtrasada(salud, anaPais, ahora);
  const cob = coberturaRios([c], depto, { ahora, atrasada });
  return {
    c,
    p: {
      ...base, nivelLocal: cob.conDato ? "normal" : "sin_dato", motivoSinDato: cob.conDato ? null : "rios_sin_medicion",
      riosConocidos: cob.conocidos, riosConDato: cob.conDato, riosMedidos: cob.medidos, avisosSinConfirmar: !salud.avisos,
      salud, anaAtrasada: atrasada, anaLarga: anaEnCorteLargo(salud, { ultimaPais: anaPais, atrasada, ahora }),
      fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true, ahora }),
      frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: cob.ultima } },
    },
  };
}

test("sin latido (no llegó, su consulta falló o todavía carga) decide la hora de ANA: sin calma falsa y sin culpar a nadie", () => {
  // usePanorama: saludDeLatidos(latido ?? []) con [] (no llegó), null (la consulta falló) o undefined (carga)
  for (const latido of [[], null, undefined]) {
    const zona = (h) => {
      const { p, c } = pComoPanorama(latido, h);
      return { p, z: calcularZona({ p, trazados: [], caudales: [c], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA }) };
    };
    // de hace 2 h: al día, la calma de siempre
    const a2 = zona(2);
    assert.equal(a2.z.nivel, "normal");
    assert.match(a2.z.titular.texto, /^Tranquilo en Cajamarca: /);
    // de hace 7 h: antes "Tranquilo en Cajamarca: no hay alertas de ríos." (la ventana de 30 h); ahora sin dato,
    // con un texto que no culpa a ANA ni a SIFEC (no se sabe quién la lee)
    const a7 = zona(7);
    assert.equal(a7.p.anaAtrasada, true);
    assert.equal(a7.z.nivel, "sin_dato");
    assert.equal(a7.z.titular.texto, `En Cajamarca: no llegan mediciones de ANA de sus ríos ${desdeCuando(a7.p.frescura.ana.ultima, HOY)}.`);
    assert.equal(a7.z.riosZona.frase, a7.z.titular.texto);
    assert.equal(a7.z.riosZona.sinLector, true);
    assert.deepEqual(a7.z.notas, []);
    assert.equal(a7.z.notaAna, null);
    assert.ok(CORTE_ANA.test(a7.z.titular.texto)); // el resumen del servidor no lo repite
    // de hace 40 h: el corte largo, con la fecha del país
    const a40 = zona(40);
    assert.equal(a40.p.anaLarga, true);
    assert.equal(a40.z.nivel, "sin_dato");
    assert.equal(a40.z.titular.texto, `No sabemos cómo están los ríos de Cajamarca: ${caudalesNoLlegan(a40.p.frescura.ana.ultima, HOY)}.`);
    for (const { z } of [a7, a40]) assert.doesNotMatch(dichoTarjeta(z), /ANA no (envía|respondió)|SIFEC no (actualiza|pudo)/);
  }
  // con el latido de la ingesta que anotó la falla de ANA, el texto de siempre ("ANA no envía", "ANA no respondió")
  const conFalla = [{ servicio: "ingesta", ts: HACE(0.3).toISOString(), resumen: { fallas: ["ana:timeout"] } }];
  const { p, c } = pComoPanorama(conFalla, 7);
  const z = calcularZona({ p, trazados: [], caudales: [c], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.titular.texto, `En Cajamarca: ANA no envía mediciones de sus ríos ${desdeCuando(p.frescura.ana.ultima, HOY)}.`);
  assert.match(z.notas[0], /^ANA no respondió en la última actualización/);
  // tu río sin medición reciente y sin latido: tampoco "ANA no envía datos"
  const c7 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 7);
  const pr = pComoPanorama(null, 7).p;
  const rio = calcularZona({ p: pr, rios: [{ rio: RIO, estado: estadoZona({ caudal: c7, ahora: AHORA }) }], trazados: [], caudales: [c7], origen: [-7.16, -78.498], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(rio.nivel, "sin_dato");
  assert.match(rio.titular.texto, /^Sin medición reciente de ANA del río Mashcón: no llegan datos nuevos de ANA /);
  // sin la lectura más nueva del país (la forma vieja de `p`, o todavía no llega) no se deduce atraso
  assert.equal(calcularZona({ p: { ...P_NUEVA, salud: {} }, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA }).anaAtrasada, false);
});

test("corte largo de un solo departamento (ANA llega al resto del país): la tarjeta lo dice una vez, con la fecha del departamento", () => {
  // el país al día (una lectura de hace 1 h en Lima); Cajamarca sin datos hace 40 h (titular.py _falta_larga)
  const latido = (h, extra = {}) => ({ ts: HACE(h).toISOString(), ok: !extra.fallas?.length, fallas: [], desde: null, viejo: false, ...extra });
  const bien = latido(0.3);
  const salud = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: bien };
  const jesus40 = lecturaDeHace(JESUS_TUNEL, 40);
  const lima1 = lecturaDeHace(CHOSICA_LIMA, 1);
  const anaPais = ultimaLecturaPais([jesus40, lima1]);
  const desde = momentoLectura(jesus40);
  assert.equal(anaAtrasada(salud, anaPais, AHORA.getTime()), false);
  assert.equal(corteLargoZona(desde, { ahora: AHORA.getTime() }), true);
  const p = {
    ...P_CAJ_SIN_ANA, salud, anaAtrasada: false, anaLarga: false, fallasFuentes: [], avisos: [], anaDesde: desde,
    frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: desde } },
  };
  const caudales = [jesus40, lima1];
  const frase = `No sabemos cómo están los ríos de Cajamarca: ${caudalesNoLlegan(desde, HOY)}.`;
  // sin río cerca: el titular (ya era así)
  const z = calcularZona({ p, trazados: [], caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.texto, frase);
  assert.equal(z.notaAna, null);
  assert.equal(z.anaLarga, true); // PanelZona no lo repite (resumen del servidor) y el medidor dice la fecha de su estación
  assert.ok(!z.fuentes.some((f) => /ANA/.test(f.texto))); // el pie no dice otra fecha
  assert.equal(vecesAna(dichoTarjeta(z)), 1);
  // tu río cerca, sin medición: como el corte del país (antes "Sin medición de ANA del río Mashcón desde...")
  const c45 = lecturaDeHace({ ...CAUDAL, departamento: "Cajamarca" }, 45);
  const rios = [{ rio: RIO, estado: estadoZona({ caudal: c45, ahora: AHORA }) }];
  const r = calcularZona({ p, rios, trazados: [], caudales: [...caudales, c45], origen: [-7.16, -78.498], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(r.nivel, "sin_dato");
  assert.equal(r.titular.texto, `No sabemos cómo está el río Mashcón: ${caudalesNoLlegan(desde, HOY)}.`);
  assert.deepEqual(r.notas, []);
  assert.equal(r.notaAna, null);
  assert.equal(r.medidor.fresca, false);
  assert.equal(vecesAna(dichoTarjeta(r)), 1);
  // con un aviso que explica el nivel: el aviso arriba y el corte de la zona después, una vez (antes, nada en la
  // tarjeta: lo decía solo "Qué dicen las fuentes", con otras palabras)
  const base = { ...P_LIMA, nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion", riosConocidos: 12, riosConDato: 0, riosMedidos: 0, riosBajas: 0 };
  const chosica45 = lecturaDeHace(CHOSICA_LIMA, 45);
  const pLima = { ...base, salud, anaAtrasada: false, anaLarga: false, fallasFuentes: [], anaDesde: momentoLectura(chosica45), frescura: { ana: { ultima: momentoLectura(lecturaDeHace(JESUS_TUNEL, 1)) }, anaDepto: { ultima: momentoLectura(chosica45) } } };
  const conAviso = calcularZona({ p: pLima, trazados: [], caudales: [chosica45, lecturaDeHace(JESUS_TUNEL, 1)], origen: LIMA, depto: "Lima", avisos: [avisoSobreLima(2)], ahora: AHORA });
  assert.doesNotMatch(conAviso.titular.texto, /ANA/);
  assert.equal(conAviso.notaAna, textoCorteLargo(momentoLectura(chosica45), HOY, "Lima"));
  assert.match(conAviso.notaAna, /^En Lima, los caudales de ANA no llegan a SIFEC desde el \d+ \w+\.$/);
  assert.equal(vecesAna(dichoTarjeta(conAviso)), 1);
  // hasta 30 h no es un corte largo: los textos de siempre
  const jesus20 = lecturaDeHace(JESUS_TUNEL, 20);
  const corto = calcularZona({
    p: { ...p, anaDesde: momentoLectura(jesus20), frescura: { ...p.frescura, anaDepto: { ultima: momentoLectura(jesus20) } } },
    trazados: [], caudales: [jesus20, lima1], origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA,
  });
  assert.equal(corto.anaLarga, false);
  assert.equal(corto.notaAna, null);
});

import { frasesEstado } from "./nivel.js";

test("corte largo de Cajamarca sola con un río con trazo medido en Loreto: la regla y la fecha de usePanorama (como Alertas y el servidor)", () => {
  // el país al día (Chosica, hace 1 h); las estaciones de Cajamarca sin publicar hace 60 h; el Marañón (un trazo que
  // cruza Amazonas, Cajamarca y Loreto) medido en San Regis, en Loreto. riosZona cuenta ese río como de Cajamarca:
  // medido hace 2 h, la zona no quedaba "sin datos" y la tarjeta no decía el corte; medido hace 32 h, lo decía con
  // la fecha de San Regis y no con la de Cajamarca
  const bien = { ts: HACE(0.3).toISOString(), ok: true, fallas: [], desde: null, viejo: false };
  const salud = { avisos: bien, rios: bien, pronostico: bien, lluvia_nacional: bien, ingesta: bien };
  const jesus60 = lecturaDeHace(JESUS_TUNEL, 60);
  const lima1 = lecturaDeHace(CHOSICA_LIMA, 1);
  const desde = momentoLectura(jesus60);
  const cruza = {
    rio_ana: "maranon_cruza", rio: "Marañón", nombre: "Río Marañón", departamento: "Amazonas, Cajamarca, Loreto", km: 1700, fuente: "ANA - GeoSNIRH",
    estaciones: ["San Regis"], estaciones_senamhi: [], vigilado: false,
    cauce_lejos: { type: "MultiLineString", coordinates: [[[-78.6, -5.7], [-77.5, -5.0], [-76.0, -4.6], [-73.95, -4.51]]] },
  };
  const sanRegis = { estacion: "San Regis", rio: "Marañón", departamento: "Loreto", valor: 9000, unidad: "m³/s", umbral_alerta: 20000, umbral_emergencia: 25000, lat: -4.51, lon: -73.95 };
  const frase = `No sabemos cómo están los ríos de Cajamarca: ${caudalesNoLlegan(desde, HOY)}.`;
  for (const h of [2, 32]) {
    const caudales = [jesus60, lima1, lecturaDeHace(sanRegis, h)];
    const trazados = riosTrazados(aligerar([cruza]), caudales, [], []);
    assert.equal(trazados[0].lecturas.length, 1);
    // como usePanorama: frasesEstado con las estaciones de Cajamarca (lib/salud.js coberturaRios)
    const ahora = AHORA.getTime();
    const anaPais = ultimaLecturaPais(caudales);
    assert.equal(anaAtrasada(salud, anaPais, ahora), false);
    const cob = coberturaRios(caudales, "Cajamarca", { ahora, atrasada: false });
    const f = frasesEstado([], "Cajamarca", { riosConocidos: cob.conocidos, riosConDato: cob.conDato, riosBajas: cob.bajas, anaUltima: cob.ultima, lluvia: 2, lluviaRevisada: true }, false, { hoy: HOY, ahora });
    assert.equal(f.anaLargaZona, true);
    assert.equal(f.anaDesde, desde);
    const p = {
      ...P_CAJ_SIN_ANA, salud, anaAtrasada: false, anaLarga: false, fallasFuentes: [], avisos: [], local: f.local, anaDesde: f.anaDesde, anaLargaZona: f.anaLargaZona,
      frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: cob.ultima } },
    };
    const z = calcularZona({ p, trazados, caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
    assert.equal(z.riosZona.estado, h === 2 ? "sin_umbral" : "ana_sin_datos");
    assert.equal(z.nivel, "sin_dato");
    assert.equal(z.titular.texto, frase, `${h} h`);
    assert.equal(z.riosZona.frase, frase);
    assert.equal(z.anaLarga, true);
    assert.equal(z.notaAna, null);
    assert.equal(vecesAna(dichoTarjeta(z)), 1);
    // con un aviso que explica el nivel: el corte va en la nota, con la misma fecha
    const conAviso = calcularZona({ p: { ...p, nivelLocal: "aviso" }, trazados, caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
    assert.doesNotMatch(conAviso.titular.texto, /ANA/);
    assert.equal(conAviso.notaAna, textoCorteLargo(desde, HOY, "Cajamarca"), `${h} h`);
    assert.equal(vecesAna(dichoTarjeta(conAviso)), 1);
  }
});

test("ANA atrasada en el país y Cajamarca sin datos hace más de 30 h: solo se culpa a ANA si su lector anotó que no respondió", () => {
  // como titular.py _motivo_ana: "ANA no responde" solo con esa anotación; sin ella, "no llegan datos nuevos de ANA".
  // Antes la tarjeta decía "ANA no envía mediciones de sus ríos..." con cualquier latido del lector, mientras el
  // estado (lib/nivel.js) y el servidor no la culpaban
  const latido = (fallas = []) => ({ ts: HACE(0.3).toISOString(), ok: !fallas.length, fallas, desde: null, viejo: false });
  const otros = { avisos: latido(), rios: latido(), pronostico: latido(), lluvia_nacional: latido() };
  const jesus40 = lecturaDeHace(JESUS_TUNEL, 40);
  const lima10 = lecturaDeHace(CHOSICA_LIMA, 10);
  const caudales = [jesus40, lima10];
  const ahora = AHORA.getTime();
  const anaPais = ultimaLecturaPais(caudales);
  const desde = momentoLectura(jesus40);
  const armar = (salud) => {
    const atrasada = anaAtrasada(salud, anaPais, ahora);
    const cob = coberturaRios(caudales, "Cajamarca", { ahora, atrasada });
    const f = frasesEstado([], "Cajamarca", { riosConocidos: cob.conocidos, riosConDato: cob.conDato, riosBajas: cob.bajas, anaUltima: cob.ultima, anaAtrasada: atrasada, lluvia: 2, lluviaRevisada: true }, false, { hoy: HOY, ahora });
    return {
      ...P_CAJ_SIN_ANA, salud, anaAtrasada: atrasada, anaLarga: false, avisos: [], local: f.local, anaDesde: f.anaDesde, anaLargaZona: f.anaLargaZona,
      fallasFuentes: fallasDeSalud(salud, { anaUltima: anaPais, atrasada, hoy: HOY, conDia: true, ahora }),
      frescura: { ana: { ultima: anaPais }, anaDepto: { ultima: cob.ultima } },
    };
  };
  const zona = (p) => calcularZona({ p, trazados: [], caudales, origen: [-7.16, -78.51], depto: "Cajamarca", ahora: AHORA });
  // la ingesta leyó a ANA sin anotar fallas: la misma frase y la misma fecha (la de Cajamarca) que el estado
  const sano = armar({ ...otros, ingesta: latido() });
  assert.equal(sano.anaAtrasada, true);
  assert.equal(sano.anaLargaZona, false); // con ANA atrasada en el país no es el corte de la zona sola
  assert.deepEqual(sano.fallasFuentes, []);
  const z = zona(sano);
  const frase = `En Cajamarca: no llegan mediciones de ANA de sus ríos ${desdeCuando(desde, HOY)}.`;
  assert.equal(z.nivel, "sin_dato");
  assert.equal(z.titular.texto, frase);
  assert.equal(z.riosZona.frase, frase);
  assert.ok(sano.local.startsWith(frase), sano.local);
  assert.ok(![z.titular.texto, ...z.notas, z.notaAna].some((t) => /ANA no (envía|respond)/.test(t ?? "")));
  // el relevo al día la leyó sin fallas aunque la ingesta de Railway no llegue a ANA: tampoco
  const relevo = zona(armar({ ...otros, ingesta: latido(["ana:timeout"]), ana: latido() }));
  assert.equal(relevo.titular.texto, frase);
  // la ingesta anotó que ANA no respondió: ahí sí, y la nota con la medición más nueva del país
  const caida = armar({ ...otros, ingesta: latido(["ana:timeout"]) });
  assert.deepEqual(caida.fallasFuentes.map((f) => f.codigo), ["ana"]);
  const zc = zona(caida);
  assert.equal(zc.titular.texto, `En Cajamarca: ANA no envía mediciones de sus ríos ${desdeCuando(desde, HOY)}.`);
  assert.deepEqual(zc.notas, [`ANA no respondió en la última actualización: la medición más nueva de sus ríos es ${deCuando(anaPais, HOY)}.`]);
});

test("lo que marca SENAMHI: el titular de la BD lo dice solo con el mismo color y el mismo río (Loreto, L5)", () => {
  const p = { ...P_NUEVA, riosBajas: 1 };
  const estacion = (estacion, rio, nivel_alerta) => ({ codigo: estacion, estacion, rio, departamento: "Loreto", lat: -4.5, lon: -73.58, fecha_hora: EN(-1), valor: 1, unidad: "m", nivel_alerta });
  const bd = { departamento: "Loreto", titular: "Loreto: ANA solo midió estaciones de río bajo; SENAMHI marca en rojo el río Marañón.", nivel: "sin_dato", generado_en: AHORA.toISOString(), origen: "reglas" };
  const zona = (hidroSenamhi) => calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi, titularBd: bd, ahora: AHORA });
  // la BD dijo rojo en el Marañón (Nauta); ahora Nauta está en normal y Requena, en el Ucayali, en rojo: el mismo
  // color, otro río. Antes no había chip (solo se comparaba el color)
  const l5 = zona([estacion("NAUTA", "Marañón", "normal"), estacion("REQUENA", "Ucayali", "rojo")]);
  assert.equal(l5.titular.texto, bd.titular);
  assert.deepEqual(l5.chips.filter((c) => c.clave === "senamhi"), [{ clave: "senamhi", texto: "SENAMHI marca en rojo su estación Requena, del río Ucayali" }]);
  // el mismo río y color: ya dicho (en su forma corta o larga)
  assert.equal(zona([estacion("NAUTA", "Marañón", "rojo")]).chips.some((c) => c.clave === "senamhi"), false);
  const larga = { ...bd, titular: "Loreto: ANA solo midió estaciones de río bajo; SENAMHI marca en rojo su estación Nauta, del río Marañón." };
  const z = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [estacion("NAUTA", "Marañón", "rojo")], titularBd: larga, ahora: AHORA });
  assert.equal(z.titular.texto, larga.titular);
  assert.equal(z.chips.some((c) => c.clave === "senamhi"), false);
  // sin río: la estación (titular.py _marca_senamhi corto)
  const sinRio = { ...bd, titular: "Loreto: ANA solo midió estaciones de río bajo; SENAMHI marca en rojo su estación Requena." };
  const s = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [estacion("REQUENA", "", "rojo")], titularBd: sinRio, ahora: AHORA });
  assert.equal(s.chips.some((c) => c.clave === "senamhi"), false);
  // otra estación sin río con el mismo color: sí
  const otra = calcularZona({ p, trazados: [], caudales: [ENAPU], origen: IQUITOS, depto: "Loreto", hidroSenamhi: [estacion("TAMSHIYACU", "", "rojo")], titularBd: sinRio, ahora: AHORA });
  assert.deepEqual(otra.chips.filter((c) => c.clave === "senamhi"), [{ clave: "senamhi", texto: "SENAMHI marca en rojo su estación Tamshiyacu" }]);
});

// ---------------------------------------------------------------------------
// Avisos de SENAMHI sin leer (su lector parado): el departamento queda en "sin_dato" (lib/nivel.js, como
// backend/ingesta/titular.py) y la tarjeta sigue diciendo qué no se pudo leer y lo que se sabe de los ríos
// ---------------------------------------------------------------------------
import { nivelLocalDe } from "./zonaAhora.js";

test("avisos de SENAMHI sin leer: p.nivelLocal ya dice sin_dato y la tarjeta dice lo mismo que antes", () => {
  const salud = { avisos: { ts: AHORA.toISOString(), ok: false, fallas: ["tabla"], desde: null } };
  // como usePanorama: avisosCaidos = lectorFalla(salud, "avisos")
  const f = frasesEstado([], "Lima", { riosConocidos: 2, riosConDato: 2, lluvia: 3, lluviaRevisada: true, avisosCaidos: true }, false, { hoy: HOY, ahora: AHORA.getTime() });
  assert.equal(f.nivelLocal, "sin_dato");
  assert.equal(f.motivoSinDato, "avisos_sin_leer");
  const p = { ...P_NUEVA, riosConocidos: 2, riosConDato: 2, salud, local: f.local, nivelLocal: f.nivelLocal, motivoSinDato: f.motivoSinDato, nivelSinAvisos: f.nivelSinAvisos };
  // la tarjeta parte de lo medido ("normal") y dice la falla: el mismo nivel y el mismo texto que con el
  // p.nivelLocal de antes ("normal"), nunca "SIFEC no tiene ríos con nivel de alerta..."
  const antes = { ...p, nivelLocal: "normal", motivoSinDato: null };
  for (const origen of [LIMA, null]) {
    const z = calcularZona({ p, trazados: [], origen, depto: "Lima", ahora: AHORA });
    const z0 = calcularZona({ p: antes, trazados: [], origen, depto: "Lima", ahora: AHORA });
    assert.equal(z.nivel, "sin_dato");
    assert.equal(z.titular.origen, "fuente_caida");
    assert.equal(z.titular.texto, z0.titular.texto);
    assert.match(z.titular.texto, /^SIFEC no pudo leer los avisos de SENAMHI/);
  }
  assert.equal(nivelLocalDe(p), "normal");
  assert.equal(nivelLocalDe({ nivelLocal: "sin_dato", motivoSinDato: "rios_sin_medicion" }), "sin_dato");
  assert.equal(nivelLocalDe({ nivelLocal: "aviso" }), "aviso");
  assert.equal(nivelLocalDe(null), "sin_dato");
  // un p armado sin el latido: el motivo basta para no dar calma
  const sinSalud = calcularZona({ p: { ...p, salud: undefined }, trazados: [], origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(sinSalud.nivel, "sin_dato");
  assert.equal(sinSalud.titular.origen, "fuente_caida");
});

// ---------------------------------------------------------------------------
// El medidor de otro río: en Huancavelica el chip nombra el Ichu (sin estación, a ~150 m) y el medidor es
// del Mantaro (la estación La Mejorada de ANA, a ~29 km). Una línea lo dice; el río medido no cambia
// ---------------------------------------------------------------------------
import { lineaOtroRio } from "./zonaAhora.js";

const HUANCAVELICA = [-12.7861, -74.9736];
const ICHU = {
  rio_ana: "ichu", rio: "Ichu", nombre: "Río Ichu", departamento: "Huancavelica", km: 60, fuente: "OpenStreetMap",
  estaciones: [], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-75.0, -12.7848], [-74.95, -12.7848]]] },
};
const MANTARO = {
  rio_ana: "mantaro", rio: "Mantaro", nombre: "Río Mantaro", departamento: "Huancavelica, Junín", km: 700, fuente: "ANA - GeoSNIRH",
  estaciones: ["La Mejorada"], estaciones_senamhi: [], vigilado: false,
  cauce_lejos: { type: "MultiLineString", coordinates: [[[-75.05, -12.55], [-74.93, -12.53], [-74.85, -12.56]]] },
};
const LA_MEJORADA = { estacion: "La Mejorada", rio: "Mantaro", lat: -12.53, lon: -74.93, valor: 109.48, unidad: "m³/s", umbral_alerta: 600, umbral_emergencia: 800, tendencia: "Estable" };

test("medidor de otro río (Huancavelica): el chip sigue con el Ichu y el medidor dice que el Mantaro es el río con medición más cercano", () => {
  const trazados = riosTrazados(aligerar([ICHU, MANTARO]), [LA_MEJORADA], [], [], { conSinLectura: true });
  const pH = { ...P_CALMA, local: "En Huancavelica: ninguno de sus ríos vigilados pasa su nivel de alerta." };
  const z = calcularZona({ p: pH, trazados, caudales: [LA_MEJORADA], origen: HUANCAVELICA, depto: "Huancavelica", ciudad: "Huancavelica", ahora: AHORA });
  assert.equal(z.cercano.rio.id, "ichu");
  assert.match(z.chips[0].texto, /^A 1\d0 m del río Ichu$/);
  assert.equal(z.chips.find((c) => c.clave === "sin_estacion").texto, "El río Ichu no tiene estación de medición de ANA ni de SENAMHI");
  // el río medido no cambia: el Mantaro, con La Mejorada
  assert.equal(z.medidor.rio.id, "mantaro");
  assert.equal(z.medidor.estacion, "La Mejorada");
  assert.ok(z.medidor.km > 28.5 && z.medidor.km < 29.5, `${z.medidor.km}`);
  assert.equal(z.medidor.otroRio, "El río con medición más cercano: el Mantaro, estación La Mejorada de ANA, a 29 km.");
  // junto al Mantaro, el chip y el medidor hablan del mismo río: sin línea
  const enElMantaro = calcularZona({ p: pH, trazados, caudales: [LA_MEJORADA], origen: [-12.532, -74.93], depto: "Huancavelica", ahora: AHORA });
  assert.equal(enElMantaro.cercano.rio.id, "mantaro");
  assert.equal(enElMantaro.medidor.rio.id, "mantaro");
  assert.equal(enElMantaro.medidor.otroRio, null);
  // en el corte de ANA (La Mejorada sin lectura de hoy) el Mantaro no tiene medición: la línea no lo dice
  const vieja = { ...LA_MEJORADA, fecha: "2026-10-11", hora: "08:00" };
  const enCorte = calcularZona({ p: pH, trazados: riosTrazados(aligerar([ICHU, MANTARO]), [vieja], [], [], { conSinLectura: true }), caudales: [vieja], origen: HUANCAVELICA, depto: "Huancavelica", ciudad: "Huancavelica", ahora: AHORA });
  assert.equal(enCorte.medidor.rio.id, "mantaro");
  assert.equal(enCorte.medidor.fresca, false);
  assert.match(enCorte.medidor.otroRio, /^El río con estación de ANA más cercano: el Mantaro, estación La Mejorada, a 29 km\.$/);
  assert.doesNotMatch(enCorte.medidor.otroRio, /medición/);
});

test("lineaOtroRio: por qué el medidor es de ese río (el de medición más cercano, el de nivel más alto, el vigilado o la estación suelta)", () => {
  const ichu = { rio: { id: "ichu", nombre: "Río Ichu" }, metros: 150 };
  const mantaro = { rio: { id: "mantaro", nombre: "Río Mantaro" }, metros: 25_000, trazado: true, estado: { nivel: "sin_senales" } };
  const est = { estacion: "La Mejorada", km: 28.7 };
  assert.equal(
    lineaOtroRio({ cercano: ichu, principal: mantaro, candidatos: [mantaro], ...est, fresca: true }),
    "El río con medición más cercano: el Mantaro, estación La Mejorada de ANA, a 29 km."
  );
  assert.equal(lineaOtroRio({ cercano: ichu, principal: mantaro, candidatos: [mantaro], fresca: true }), "El río con medición más cercano: el Mantaro.");
  // sin una lectura que valga hoy (el corte de ANA; el medidor dice debajo "sin datos desde..."): no se dice "medición"
  assert.equal(
    lineaOtroRio({ cercano: ichu, principal: mantaro, candidatos: [mantaro], ...est, fresca: false }),
    "El río con estación de ANA más cercano: el Mantaro, estación La Mejorada, a 29 km."
  );
  assert.equal(lineaOtroRio({ cercano: ichu, principal: mantaro, candidatos: [mantaro], ...est }), lineaOtroRio({ cercano: ichu, principal: mantaro, candidatos: [mantaro], ...est, fresca: false }));
  // un río sin estación elegido por su aviso hidrológico (sin lectura nunca es "fresca")
  const biabo = { rio: { id: "biabo", nombre: "Río Biabo", estaciones: [] }, metros: 9_000, trazado: true, estado: { nivel: "alerta", avisoHidro: { numero: 1 } } };
  assert.equal(lineaOtroRio({ cercano: ichu, principal: biabo, candidatos: [biabo] }), "El río más cercano con aviso hidrológico de SENAMHI: el Biabo.");
  // el mismo río, o el chip que no nombra un río cercano (a más de 30 km ya dice que queda lejos): sin línea
  assert.equal(lineaOtroRio({ cercano: { rio: mantaro.rio, metros: 25_000 }, principal: mantaro, candidatos: [mantaro], ...est }), null);
  assert.equal(lineaOtroRio({ cercano: { ...ichu, metros: 40_000 }, principal: mantaro, candidatos: [mantaro], ...est }), null);
  assert.equal(lineaOtroRio({ cercano: null, principal: mantaro }), null);
  assert.equal(lineaOtroRio({ cercano: ichu, principal: null }), null);
  // otro río con medición más cerca, pero el del medidor tiene el nivel más alto
  const cachi = { rio: { id: "cachi", nombre: "Río Cachi" }, metros: 5_000, trazado: true, estado: { nivel: "sin_senales" } };
  const enAlerta = { ...mantaro, estado: { nivel: "alerta" } };
  assert.equal(lineaOtroRio({ cercano: ichu, principal: enAlerta, candidatos: [cachi, enAlerta], ...est }), "El río cercano con el nivel más alto: el Mantaro, estación La Mejorada de ANA, a 29 km.");
  // a igual nivel manda el río vigilado (el Mashcón), aunque un trazo con medición quede más cerca
  const chonta = { rio: { id: "chonta", nombre: "Río Chonta" }, metros: 500, trazado: true, estado: { nivel: "sin_senales" } };
  const mashcon = { rio: { id: "mashcon", nombre: "Río Mashcón" }, metros: 3_000, estado: { nivel: "sin_senales" } };
  assert.match(
    lineaOtroRio({ cercano: { rio: chonta.rio, metros: 500 }, principal: mashcon, candidatos: [mashcon, chonta], estacion: "Mashcón", km: 3.8, fresca: true }),
    /^El río vigilado más cercano: el Mashcón, estación Mashcón de ANA, a 3[,.]8 km\.$/
  );
  // sin río con medición a 30 km o menos: la estación suelta (el lago Titicaca en Puno)
  const titicaca = { rio: { id: null, nombre: "Lago Titicaca", suelta: true }, metros: null, suelta: true };
  const coata = { rio: { id: "coata", nombre: "Río Coata" }, metros: 9_000 };
  assert.equal(
    lineaOtroRio({ cercano: coata, principal: titicaca, candidatos: [], estacion: "Muelle Enafer", km: 0.8, fresca: true }),
    "La medición más cercana: el lago Titicaca, estación Muelle Enafer de ANA, a 800 m."
  );
  assert.equal(
    lineaOtroRio({ cercano: coata, principal: titicaca, candidatos: [], estacion: "Muelle Enafer", km: 0.8, fresca: false }),
    "La estación de ANA más cercana: el lago Titicaca, estación Muelle Enafer, a 800 m."
  );
  // una quebrada se nombra como tal
  assert.equal(
    lineaOtroRio({ cercano: ichu, principal: { ...mantaro, rio: { id: "ingenio", nombre: "Quebrada Ingenio" } }, candidatos: [], fresca: true }),
    "El río con medición más cercano: la quebrada Ingenio."
  );
});

// ---------------------------------------------------------------------------------------
// Lecturas de ANA que mandaron teléfonos con la app SIFEC (el relevo comunitario): la tarjeta lo dice
// ---------------------------------------------------------------------------------------
import { DETALLE_TELEFONOS, FUENTE_TELEFONOS, SEGUN_TELEFONOS } from "./lenguaje.js";

test("titular: la lectura que mandaron teléfonos con la app SIFEC no se dice '(ANA)' a secas", () => {
  const tel = (valor) => ({ rio: RIO, estado: estadoZona({ caudal: { ...CAUDAL, valor, origen: "comunidad" }, ahora: AHORA }) });
  const alerta = titularCorto({ ...P_CALMA, nivelLocal: "aviso" }, [tel(15.4)], "Cajamarca");
  assert.equal(alerta.texto, `Alerta: el río Mashcón pasó su nivel de alerta (${FUENTE_TELEFONOS}, 02:03).`);
  const emergencia = titularCorto({ ...P_CALMA, nivelLocal: "aviso" }, [tel(19)], "Cajamarca");
  assert.equal(emergencia.texto, `Emergencia: el río Mashcón pasó su nivel de emergencia (${FUENTE_TELEFONOS}, 02:03).`);
  // los ríos del departamento, por la marca de su alerta (o la de riosAqui)
  const nauta = { nivel: "emergencia", referencia: "Nauta (Marañón)", detalle: `Nivel 120 m, subiendo${DETALLE_TELEFONOS}` };
  const uno = titularCorto({ ...P_CALMA, nivelLocal: "emergencia", riosAqui: [nauta] }, [], "Loreto");
  assert.equal(uno.texto, `Emergencia en Loreto: un río pasó su nivel de emergencia (${FUENTE_TELEFONOS}).`);
  const dos = titularCorto({ ...P_CALMA, nivelLocal: "alerta", riosAqui: [{ nivel: "alerta", referencia: "a" }, { nivel: "alerta", referencia: "b", telefonos: true }] }, [], "Tumbes");
  assert.equal(dos.texto, `Alerta en Tumbes: 2 ríos pasaron su nivel de alerta (${FUENTE_TELEFONOS}).`);
  // los muy bajos (lib/nivel.js bajosTelefonos)
  const bajos = titularCorto({ ...P_CALMA, nivelLocal: "aviso", bajosAqui: 2, bajosTelefonos: true, riosAqui: [] }, [], "Loreto");
  assert.equal(bajos.texto, `En Loreto: 2 ríos están muy bajos ${SEGUN_TELEFONOS} (vaciante).`);
  // ANA directo, como siempre
  assert.equal(titularCorto({ ...P_CALMA, nivelLocal: "aviso" }, [conCaudal(15.4)], "Cajamarca").texto, "Alerta: el río Mashcón pasó su nivel de alerta (ANA, 02:03).");
});

test("titular: una medición vieja que mandaron teléfonos dice de dónde llegó y de cuándo es", () => {
  const c = lecturaDeHace({ ...CAUDAL, valor: 16, departamento: "Cajamarca", lat: -7.15, lon: -78.5, origen: "comunidad" }, 18);
  const iso = momentoLectura(c);
  const rios = [{ rio: RIO, estado: estadoZona({ caudal: c, ahora: AHORA, ventanaH: LECTURA_ATRASADA_H }) }];
  const p = { ...P_CALMA, nivelLocal: "alerta", anaAtrasada: true, riosConocidos: 1, riosConDato: 0, frescura: { ana: { ultima: HACE(4).toISOString() }, anaDepto: { ultima: iso } } };
  const z = calcularZona({ p, rios, trazados: [], caudales: [c], origen: [-7.15, -78.501], porGps: true, depto: "Cajamarca", ahora: AHORA });
  assert.equal(z.titular.texto, `Alerta: el río Mashcón pasó su nivel de alerta (${FUENTE_TELEFONOS}). Último dato de ANA ${deCuando(iso, HOY)}; puede haber cambiado.`);
});

test("un río de ANA en alerta lejos del punto que mandaron teléfonos: el titular y el chip lo dicen", () => {
  const caudales = [{ estacion: "Pucallpa", rio: "Ucayali", lat: -8.37, lon: -74.52, valor: 146.15, unidad: "m.s.n.m.", umbral_alerta: 146, umbral_emergencia: 147, origen: "comunidad" }];
  const fila = { zona: "Ucayali", tipo: "caudal", nivel: "alerta", referencia: "Pucallpa (Ucayali)", detalle: `Nivel 146.15 m.s.n.m., subiendo${DETALLE_TELEFONOS}` };
  const atalaya = [-10.73, -73.76];
  const p = { ...P_CALMA, alertas: [fila], nivelLocal: "alerta", riosAqui: [fila], local: "En Ucayali: un río pasó su nivel de alerta." };
  const z = calcularZona({ p, trazados: [], caudales, origen: atalaya, depto: "Ucayali", ahora: AHORA });
  assert.equal(z.titular.origen, "rio_lejos");
  assert.match(z.titular.texto, new RegExp(`^Atentos en Ucayali: el río Ucayali está en alerta en Pucallpa \\(a \\d+ km\\), ${SEGUN_TELEFONOS}\\.$`));
  const enPucallpa = calcularZona({ p, trazados: [], caudales, origen: [-8.3791, -74.5539], depto: "Ucayali", ahora: AHORA });
  assert.equal(enPucallpa.titular.texto, `Alerta en Ucayali: un río pasó su nivel de alerta (${FUENTE_TELEFONOS}).`);
  const avisoFila = { zona: "Ucayali", tipo: "aviso", nivel: "aviso", referencia: "SENAMHI aviso 400" };
  const conAviso = calcularZona({ p: { ...p, alertas: [fila, avisoFila], avisosAqui: [avisoFila] }, trazados: [], caudales, origen: atalaya, depto: "Ucayali", ahora: AHORA });
  assert.match(conAviso.chips.find((x) => x.clave === "rio_lejos").texto, new RegExp(`^El río Ucayali está en alerta en Pucallpa \\(a \\d+ km\\), ${SEGUN_TELEFONOS}$`));
});

test("la estación lejana de tu río que mandaron teléfonos: 'atentos' y de dónde llegó la lectura", () => {
  const cerca = { estacion: "Cerca", rio: "Rimac", valor: 20, unidad: "m³/s", umbral_alerta: 100, umbral_emergencia: 150, lat: -12.05, lon: -77.0 };
  const cauces = aligerar([{ ...RIMAC, estaciones: ["Cerca"] }, CHILLON]);
  const z = calcularZona({ p: P_LIMA, trazados: riosTrazados(cauces, [cerca, { ...OBRAJILLO, valor: 45, origen: "comunidad" }], [], []), origen: LIMA, depto: "Lima", ahora: AHORA });
  assert.equal(z.nivel, "aviso");
  assert.match(z.titular.texto, new RegExp(`^Atentos en Lima: el río Chillón está en alerta en Obrajillo \\(a \\d+ km\\), ${SEGUN_TELEFONOS}\\.$`));
});
