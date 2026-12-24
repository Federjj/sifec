import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import {
  FRASES_RIO_PAIS, cerrarFrase, desdeLectura, estadoConFrase, resumenLluvia, resumenSinRepetir, sinDatosEstacion, textoRio, textosSinMedicion,
} from "./lenguaje.js";

test("cerrarFrase: un solo punto al final del detalle de un aviso", () => {
  // el detalle del aviso hidrológico ya trae su punto: antes salía "(estación Cacao).. Ver el aviso oficial"
  assert.equal(
    cerrarFrase("SENAMHI emitió un aviso hidrológico amarillo por crecida del río Chunchuca (estación Cacao)."),
    "SENAMHI emitió un aviso hidrológico amarillo por crecida del río Chunchuca (estación Cacao).",
  );
  assert.equal(cerrarFrase("Lluvias de ligera a moderada intensidad, del 22 al 23 dic"), "Lluvias de ligera a moderada intensidad, del 22 al 23 dic.");
  assert.equal(cerrarFrase("  ¿Llueve?  "), "¿Llueve?");
  assert.equal(cerrarFrase("Sigue lloviendo…"), "Sigue lloviendo…");
  assert.equal(cerrarFrase(null), "");
  assert.equal(cerrarFrase("   "), "");
});

const MASHCON = { estacion: "Mashcón", rio: "Mashcon", unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, tendencia: "Ascendente" };

test("estadoConFrase: no repite la etiqueta cuando la frase ya empieza con ella", () => {
  const tranquilo = textoRio({ ...MASHCON, valor: 2.83 });
  assert.equal(tranquilo.etiqueta, "Tranquilo");
  assert.ok(tranquilo.frase.startsWith("Tranquilo."));
  assert.equal(estadoConFrase(tranquilo), tranquilo.frase); // antes: "Tranquilo. Tranquilo. Lleva..."
  // en alerta la frase no dice la etiqueta: va adelante
  const alerta = textoRio({ ...MASHCON, valor: 15 });
  assert.equal(estadoConFrase(alerta), `En alerta. ${alerta.frase}`);
  // río muy bajo (vaciante): "Río muy bajo por la temporada seca..." ya la dice
  const bajo = textoRio({ estacion: "X", rio: "Amazonas", unidad: "m", valor: 1.2, umbral_alerta: 2, umbral_emergencia: 1.5 });
  assert.equal(bajo.etiqueta, "Río muy bajo");
  assert.equal(estadoConFrase(bajo), bajo.frase);
  // "Cerca del nivel de alerta" no repite "Atento"
  const atento = textoRio({ ...MASHCON, valor: 12 });
  assert.equal(estadoConFrase(atento), `Atento. ${atento.frase}`);
  assert.equal(estadoConFrase(null), "");
});

// titular_zona de Cajamarca (tarea 'titular' del worker, reglas): el detalle repite el titular entero
const TITULAR =
  "Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo). 1 río está cerca de su nivel de alerta de ANA (criterio de SIFEC). El Niño costero: alerta según el ENFEN (comunicado).";
const DETALLE =
  "Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo). 1 río está cerca de su nivel de alerta de ANA (criterio de SIFEC). En la última hora llovió en 1 de sus 25 estaciones de SENAMHI (lo más: 0,2 mm en LA MUCHAL). El Niño costero: alerta según el ENFEN (comunicado). Fuentes (hora de Perú): avisos de SENAMHI leídos el 18 dic 23:18; caudales de ANA del 18 dic 22:00.";

test("resumenSinRepetir: el detalle que repite el titular va solo, una vez", () => {
  const r = resumenSinRepetir(TITULAR, DETALLE);
  assert.equal(r, DETALLE);
  assert.equal(r.split("El Niño costero").length, 2); // una sola vez
});

test("resumenSinRepetir: omite lo que la web ya dijo (con o sin el 'En' del principio)", () => {
  const local = "En Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo).";
  const r = resumenSinRepetir(TITULAR, DETALLE, [local]);
  assert.ok(r.startsWith("1 río está cerca de su nivel de alerta de ANA"), r);
  assert.ok(!r.includes("3 avisos"));
  assert.ok(r.includes("En la última hora llovió en 1 de sus 25 estaciones"));
  assert.ok(r.endsWith("caudales de ANA del 18 dic 22:00."));
});

test("resumenSinRepetir: la misma oración con la fuente nombrada al final (Ucayali) sale una vez", () => {
  // la web (lib/nivel.js) y el servidor (titular_zona) dicen lo mismo; el servidor agrega "según ANA"
  const local = "En Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta.";
  const titular =
    "Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA. El Niño costero: alerta según el ENFEN (comunicado).";
  const detalle =
    "Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA. En la última hora no llovió en ninguna de sus 2 estaciones de SENAMHI con dato. El Niño costero: alerta según el ENFEN (comunicado).";
  const r = resumenSinRepetir(titular, detalle, [local]);
  assert.ok(!r.includes("1 río en alerta"), r);
  // lo demás va con su texto exacto (la fuente que no es la del final, también)
  assert.equal(r, "En la última hora no llovió en ninguna de sus 2 estaciones de SENAMHI con dato. El Niño costero: alerta según el ENFEN (comunicado).");
  // una fuente distinta en medio de la oración sí la hace otra oración
  assert.equal(resumenSinRepetir("Ucayali: 1 río en alerta según ANA en Pucallpa.", "", [local]), "Ucayali: 1 río en alerta según ANA en Pucallpa.");
  // y sin lo de la web, la oración del servidor queda tal cual, con su "según ANA"
  assert.ok(resumenSinRepetir(titular, detalle).startsWith("Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA."));
});

test("resumenSinRepetir: un detalle distinto (redactado aparte) va después del titular, sin repetir oraciones", () => {
  const r = resumenSinRepetir("Piura: aviso rojo de SENAMHI por lluvias. El Niño costero: alerta.", "El Niño costero: alerta. Lluvias intensas en la sierra de Piura hasta el domingo.");
  assert.equal(r, "Piura: aviso rojo de SENAMHI por lluvias. El Niño costero: alerta. Lluvias intensas en la sierra de Piura hasta el domingo.");
  assert.equal(resumenSinRepetir("Lima: sin avisos.", null), "Lima: sin avisos.");
  assert.equal(resumenSinRepetir(null, "Solo detalle."), "Solo detalle.");
  // nada nuevo: cadena vacía (la hoja no dibuja el párrafo)
  assert.equal(resumenSinRepetir("En Lima: 2 avisos.", "", ["En Lima: 2 avisos."]), "");
  // un decimal con coma o un "0,2 mm" no corta la oración
  assert.equal(resumenSinRepetir("Llovió 0,2 mm en La Muchal. Nada más.", "").split(". ").length, 2);
});

test("resumenLluvia: la cifra y 'mm' van con espacio duro (no se separan al cortar la línea)", () => {
  const ahora = new Date().toISOString();
  const filas = [
    { cod: "A", estacion: { nombre: "LA MUCHAL" }, precip_mm: 5.5, medido_en: ahora },
    { cod: "B", estacion: { nombre: "GRANJA PORCON" }, precip_mm: 0, medido_en: ahora },
  ];
  const r = resumenLluvia(filas, "Cajamarca");
  assert.ok(r.frase.includes("La Muchal 5,5\u00A0mm"), r.frase);
});

test("sinDatosEstacion: la estación con la fecha de su propia última lectura, sin 'hace' (la fecha ya lo dice)", () => {
  const hoy = "2026-12-21";
  // 18 dic 18:00 en Lima
  assert.equal(sinDatosEstacion("Mashcón", "2026-12-18T23:00:00Z", hoy), "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.");
  assert.equal(sinDatosEstacion("Mashcón", "2026-12-20T23:00:00Z", hoy), "Estación Mashcón (ANA): sin datos desde ayer a las 18:00.");
  assert.equal(sinDatosEstacion("Mashcón", "2026-12-21T13:00:00Z", hoy), "Estación Mashcón (ANA): sin datos desde las 08:00.");
  // de otro año, con el año
  assert.equal(sinDatosEstacion("Mashcón", "2025-12-18T23:00:00Z", hoy), "Estación Mashcón (ANA): sin datos desde el 18 dic 2025 18:00.");
  // sin fecha, como antes
  assert.equal(sinDatosEstacion("Mashcón", null, hoy), "Estación Mashcón (ANA): sin medición reciente.");
  assert.equal(sinDatosEstacion(null, null, hoy), "ANA no tiene una medición reciente de esta estación.");
  assert.equal(sinDatosEstacion(null, "2026-12-18T23:00:00Z", hoy), "ANA no tiene datos de esta estación desde el 18 dic 18:00.");
  assert.doesNotMatch(sinDatosEstacion("Mashcón", "2026-12-18T23:00:00Z", hoy), /hace/);
  assert.equal(desdeLectura("2026-12-18T23:00:00Z", hoy), "desde el 18 dic 18:00");
});

test("textosSinMedicion (el medidor sin medición): la fecha de la estación solo en un corte largo de ANA", () => {
  const hoy = "2026-12-21";
  // la última lectura del historial (lib/consultasRio.js), con su texto de siempre
  const ultima = { valor: 0.13, unidad: "m³/s", iso: "2026-12-18T23:00:00Z", texto: "Última lectura: 18 dic 18:00 (hace 3 días)" };
  // corte corto (30 h o menos) o el relevo detenido: los textos de siempre
  assert.deepEqual(textosSinMedicion({ estacion: "Mashcón", ultima, hoy }), {
    sinMedicion: "Estación Mashcón (ANA): sin medición reciente.",
    linea: "Última lectura: 18 dic 18:00 (hace 3 días) · 0,13 m³/s",
    leer: " Última lectura: 18 dic 18:00 (hace 3 días).",
  });
  // corte largo: la estación con la fecha de su última lectura, sin "hace"; el reloj, solo cuánto marcó
  const largo = textosSinMedicion({ estacion: "Mashcón", ultima, corteLargo: true, hoy });
  assert.deepEqual(largo, {
    sinMedicion: "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.",
    linea: "Última lectura: 0,13 m³/s",
    leer: " Última lectura: 0,13 m³/s.",
  });
  assert.doesNotMatch(Object.values(largo).join(" "), /hace|ANA no respondió/);
  // sin el historial, la fecha de la fila vieja de hoy; sin nada, sin fecha
  const vieja = { estacion: "Mashcón", fecha: "2026-12-18", hora: "18:00", valor: 0.13 };
  assert.equal(textosSinMedicion({ estacion: "Mashcón", c: vieja, corteLargo: true, hoy }).sinMedicion, "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.");
  assert.deepEqual(textosSinMedicion({ estacion: "Mashcón", corteLargo: true, hoy }), { sinMedicion: "Estación Mashcón (ANA): sin medición reciente.", linea: null, leer: "" });
  assert.equal(textosSinMedicion({ estacion: "Mashcón", c: vieja, hoy }).sinMedicion, "Estación Mashcón (ANA): sin medición reciente.");
  // sin estación
  assert.equal(textosSinMedicion({ hoy }).sinMedicion, "ANA no tiene una medición reciente de esta estación.");
  assert.equal(textosSinMedicion({ ultima, corteLargo: true, hoy }).sinMedicion, "ANA no tiene datos de esta estación desde el 18 dic 18:00.");
  // un nivel en m s. n. m. ya termina en punto: el lector de pantalla no lee "m s. n. m.."
  const lago = { valor: 114.57, unidad: "msnm", iso: "2026-12-18T11:00:00Z", texto: "Última lectura: 18 dic 06:00 (hace 4 días)" };
  assert.equal(textosSinMedicion({ estacion: "Enapu Perú", ultima: lago, corteLargo: true, hoy }).leer, " Última lectura: 114,57 m s. n. m.");
  assert.doesNotMatch(textosSinMedicion({ estacion: "Enapu Perú", ultima: lago, hoy }).leer, /\.\.$/);
});

test("resumenSinRepetir: `omitir` deja fuera las oraciones que la vista ya dijo con otras palabras", () => {
  const r = resumenSinRepetir("Cajamarca: 3 avisos de SENAMHI.", "ANA no responde desde el 19 dic. Llueve poco.", [], { omitir: (o) => /ANA/.test(o) });
  assert.doesNotMatch(r, /ANA/);
  assert.match(r, /Llueve poco\./);
  // sin `omitir`, como antes
  assert.match(resumenSinRepetir("Cajamarca: 3 avisos de SENAMHI.", "ANA no responde desde el 19 dic. Llueve poco."), /ANA no responde/);
});

test("resumenSinRepetir: con el titular de la tarjeta en `yaDicho`, su oración no se repite (departamento sin lecturas de ANA)", () => {
  // Ucayali sin lecturas desde el 17 dic y ANA al día en el resto del país: la tarjeta y el servidor dicen lo mismo
  const tarjeta = "No sabemos cómo están los ríos de Ucayali: los caudales de ANA no llegan a SIFEC desde el 17 dic.";
  const local = "En Ucayali: no llegan mediciones de ANA de sus ríos desde el 17 dic. Su estación de lluvia con dato reciente no pasa la referencia de SENAMHI.";
  const titular =
    "Ucayali: sin avisos de SENAMHI; su estación de lluvia con dato reciente no pasa la referencia de SENAMHI. No sabemos cómo están los ríos de Ucayali: los caudales de ANA no llegan a SIFEC desde el 17 dic. ENFEN: sin comunicado leído.";
  const detalle =
    "Ucayali: sin avisos de SENAMHI; su estación de lluvia con dato reciente no pasa la referencia de SENAMHI. No sabemos cómo están los ríos de Ucayali: los caudales de ANA no llegan a SIFEC desde el 17 dic. En la última hora no llovió en su estación de SENAMHI con dato. ENFEN: sin comunicado leído. Fuentes (hora de Perú): lluvia de SENAMHI hasta las 09:30 del 22 dic.";
  const r = resumenSinRepetir(titular, detalle, [local, tarjeta]);
  assert.doesNotMatch(r, /No sabemos cómo están los ríos/);
  assert.match(r, /^Ucayali: sin avisos de SENAMHI; .* En la última hora no llovió en su estación de SENAMHI con dato\. ENFEN: sin comunicado leído\./);
  // sin el titular de la tarjeta se repetía
  assert.match(resumenSinRepetir(titular, detalle, [local]), /No sabemos cómo están los ríos de Ucayali/);
});

test("«Cómo se lee esto» (PanelZona): el límite de la zona estimada sigue a «una estimación de SIFEC hecha con el relieve» sin repetirla", async () => {
  assert.match(FRASES_RIO_PAIS.limite, /^En una crecida grande el agua puede llegar más lejos/);
  assert.doesNotMatch(FRASES_RIO_PAIS.limite, /estim/i);
  const src = await readFile(new URL("../components/PanelZona.jsx", import.meta.url), "utf8");
  const desde = src.indexOf("Las zonas junto al río.");
  const parrafo = src.slice(desde, src.indexOf("</p>", desde)).replace(/\s+/g, " ");
  assert.match(parrafo, /con borde punteado son una estimación de SIFEC hecha con el relieve\. \{FRASES_RIO_PAIS\.limite\} Ninguna es un mapa oficial/);
  // el azul también por la hidrometría de SENAMHI en nivel normal cerca (lib/cauces.js tonoZona, SENAMHI_CERCA_KM),
  // como la leyenda
  assert.match(parrafo, /o, sin ella, una estación de SENAMHI del mismo río, a 40 km o menos, lo marca en nivel normal/);
  assert.match(parrafo, /ni de SENAMHI cerca que lo diga/);
});

// ---------------------------------------------------------------------------------------
// Lecturas de ANA que mandaron teléfonos con la app SIFEC (el relevo comunitario): nunca "(ANA)" a secas
// ---------------------------------------------------------------------------------------
import {
  DESDE_TELEFONOS, DETALLE_TELEFONOS, DETALLE_UN_TELEFONO, FUENTE_TELEFONOS, ORIGEN_TELEFONOS, SEGUN_TELEFONOS, SEGUN_TELEFONOS_CORTO, cuandoLectura, deTelefonos,
  etiquetaEstacion, fuenteLectura, fuenteSerie, lecturaRio,
} from "./lenguaje.js";
import { diaLegible } from "./tiempo.js";

test("lecturas de los teléfonos: de dónde llegó una lectura de ANA (su origen o la marca de su alerta)", () => {
  assert.equal(ORIGEN_TELEFONOS, "comunidad");
  assert.equal(DESDE_TELEFONOS, "desde teléfonos con la app SIFEC");
  assert.equal(FUENTE_TELEFONOS, "ANA, desde teléfonos con la app SIFEC");
  const c = { ...MASHCON, valor: 15.4, fecha: "2026-10-03", hora: "10:00" };
  const tel = { ...c, origen: "comunidad" };
  assert.equal(deTelefonos(tel), true);
  // origen null o sin la columna (una base sin la migración del relevo comunitario): de ANA directo
  for (const x of [c, { ...c, origen: null }, { ...c, origen: "otro" }, null, undefined]) assert.equal(deTelefonos(x), false);
  // la alerta de un río que escribió el relevo comunitario trae la marca al final de su detalle (guardar.py)
  for (const d of [DETALLE_TELEFONOS, DETALLE_UN_TELEFONO]) assert.equal(deTelefonos({ tipo: "caudal", detalle: `Caudal 80 m³/s, subiendo${d}` }), true);
  assert.equal(deTelefonos({ tipo: "caudal", detalle: "Caudal 80 m³/s, subiendo" }), false);
  assert.equal(deTelefonos({ telefonos: true }), true);
  assert.equal(fuenteLectura(tel), FUENTE_TELEFONOS);
  assert.equal(fuenteLectura(c), "ANA");
  assert.equal(fuenteLectura(null), "ANA");
  // la etiqueta y la hora de la medición dicen de dónde llegó
  assert.equal(etiquetaEstacion(tel), "Estación Mashcón (ANA, desde teléfonos con la app SIFEC): río en alerta");
  assert.equal(etiquetaEstacion(c), "Estación Mashcón (ANA): río en alerta");
  const dia = diaLegible("2026-10-03");
  assert.equal(lecturaRio(tel), `${dia} 10:00 (ANA, desde teléfonos con la app SIFEC)`);
  assert.equal(lecturaRio(c), `${dia} 10:00 (ANA)`);
  assert.equal(lecturaRio({ ...c, hora: null }), `${dia} (ANA)`);
  assert.equal(cuandoLectura(tel), `${dia} 10:00`);
  assert.equal(cuandoLectura({}), null);
  assert.equal(lecturaRio({}), null);
  // el histórico de una estación (pages/Historico.jsx): la fuente de la serie
  assert.equal(fuenteSerie([c, { ...c, origen: null }]), "ANA");
  assert.equal(fuenteSerie([tel, tel]), FUENTE_TELEFONOS);
  assert.equal(fuenteSerie([c, tel]), "ANA (algunas lecturas, desde teléfonos con la app SIFEC)");
  assert.equal(fuenteSerie([]), "ANA");
  assert.equal(fuenteSerie(null), "ANA");
});

test("lecturas de los teléfonos: las mismas palabras y la misma marca que el servidor", async (t) => {
  const leer = (ruta) => readFile(new URL(ruta, import.meta.url), "utf8").catch(() => null);
  const [guardar, titular, relevo] = await Promise.all(
    ["guardar", "titular", "relevo_comunidad"].map((m) => leer(`../../../backend/ingesta/${m}.py`))
  );
  if (!guardar || !titular || !relevo) return t.skip("sin la carpeta backend/");
  assert.ok(guardar.includes(`DETALLE_COMUNIDAD = "${DETALLE_TELEFONOS}"`));
  assert.ok(guardar.includes(`DETALLE_UN_TELEFONO = "${DETALLE_UN_TELEFONO}"`));
  assert.ok(titular.includes(`SEGUN_TELEFONOS = "${SEGUN_TELEFONOS}"`));
  assert.ok(titular.includes(`SEGUN_TELEFONOS_CORTO = "${SEGUN_TELEFONOS_CORTO}"`));
  assert.ok(relevo.includes(`FUENTE = "${ORIGEN_TELEFONOS}"`));
});

test("resumenSinRepetir: la oración que nombra a los teléfonos al final es la misma que la de la web", () => {
  const local = "En Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta.";
  const enfen = "El Niño costero: alerta según el ENFEN (comunicado).";
  for (const fuente of [SEGUN_TELEFONOS, SEGUN_TELEFONOS_CORTO, `(${FUENTE_TELEFONOS})`]) {
    const titular = `Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta ${fuente}. ${enfen}`;
    assert.equal(resumenSinRepetir(titular, "", [local]), enfen, fuente);
    // la de la web también puede nombrarlos (lib/nivel.js describir)
    assert.equal(resumenSinRepetir(titular, "", [`En Cajamarca: aviso naranja de SENAMHI por lluvias y 1 río en alerta ${SEGUN_TELEFONOS}.`]), enfen);
  }
  // el río lejano, con la fuente al final después de una coma
  const lejos = `Ucayali: río Ucayali en alerta en Atalaya, a 276 km de Pucallpa, ${SEGUN_TELEFONOS}.`;
  assert.equal(resumenSinRepetir(lejos, "", ["En Ucayali: río Ucayali en alerta en Atalaya, a 276 km de Pucallpa."]), "");
});
