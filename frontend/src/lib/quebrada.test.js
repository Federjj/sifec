import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  ACCION_QUEBRADA, APARTE_QUEBRADA, PENDIENTE_QUEBRADA, SIN_LECTURA_QUEBRADA, faltaQuebrada, filaQuebrada, metrosHaciaArriba,
  momentoAviso, puntoQuebrada, textoQuebrada, trasFalloQuebrada,
} from "./quebrada.js";

// 22-12-2026 a las 04:45 de Lima: rige el aviso 355 (del 21 dic a las 13:00 al 22 dic a las 13:00), como
// lo devolvió quebrada_en en producción ese día.
const AHORA = Date.parse("2026-12-22T09:45:00Z");
const AVISO_355 = {
  fecha: "2026-12-21",
  numero: 355,
  inicio: "2026-12-21T18:00:00+00:00",
  fin: "2026-12-22T18:00:00+00:00",
  leido_en: "2026-12-22T09:34:26.229007+00:00",
};
const fila = (extra = {}) => ({
  estado: "con_zonas",
  nivel: null,
  color: null,
  distancia_m: null,
  departamento: null,
  provincia: null,
  distrito: null,
  ...AVISO_355,
  ...extra,
});
// dentro de una zona naranja (-77.2018, -10.8571, distrito Ambar)
const AMBAR = { nivel: 3, color: "naranja", distancia_m: 0, departamento: "Lima", provincia: "Huaura", distrito: "Ambar" };
const DATOS_355 = "Aviso N.° 355, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima).";
const opciones = (extra = {}) => ({ ahora: AHORA, ...extra });

test("dentro de una zona, con GPS: arriba, con el color del aviso, qué hacer, el distrito y que es aparte", () => {
  const t = textoQuebrada(fila(AMBAR), opciones({ porGps: true }));
  assert.equal(t.estado, "dentro");
  assert.equal(t.destacado, true);
  assert.equal(t.nivel, 3);
  assert.equal(t.color, "naranja");
  assert.equal(t.tono, "alerta");
  assert.equal(t.frase, "Estás en una zona de aviso naranja por posible activación de quebradas (huaicos) de SENAMHI.");
  assert.equal(t.accion, ACCION_QUEBRADA[3]);
  assert.equal(t.lugar, "La zona está en el distrito de Ambar, provincia de Huaura.");
  assert.equal(t.aparte, APARTE_QUEBRADA);
  assert.equal(t.datos, DATOS_355);
  assert.equal(t.lectura, "Leído a las 04:34.");
  assert.equal(t.lecturaVieja, false);
  assert.equal(t.conFuente, true);
  assert.equal(t.nota, null);
});

test("dentro de una zona, desde el centro de la ciudad: lo dice", () => {
  const t = textoQuebrada(fila(AMBAR), opciones({ ciudad: "Cajamarca" }));
  assert.equal(t.frase, "El centro de Cajamarca está en una zona de aviso naranja por posible activación de quebradas (huaicos) de SENAMHI.");
  // sin la ciudad (no debería pasar) no se dice "Estás"
  assert.match(textoQuebrada(fila(AMBAR), opciones()).frase, /^El centro de la ciudad elegida está en una zona/);
});

test("distancia 0 es dentro (hasta 225 m del borde, la precisión del dato): nunca 'a unos 0 m'", () => {
  const t = textoQuebrada(fila({ ...AMBAR, distancia_m: 0 }), opciones({ porGps: true }));
  assert.equal(t.estado, "dentro");
  assert.doesNotMatch(t.frase, /\d+ m\b/);
});

test("cerca: 'a X m o menos', con X los metros redondeados hacia arriba a la centena, y 'a 1 km o menos' desde 901 m", () => {
  const cerca = (m, o = { porGps: true }) => textoQuebrada(fila({ nivel: 2, color: "amarillo", distancia_m: m, provincia: "Piura", distrito: "Las Lomas" }), opciones(o));
  const t = cerca(226);
  assert.equal(t.estado, "cerca");
  assert.equal(t.destacado, true);
  assert.equal(t.tono, "aviso");
  // una cota: antes "a unos 300 m" por 226 m y "a unos 400 m" por 301 m (agrandaba la distancia)
  assert.equal(t.frase, "Hay una zona de aviso amarillo de huaicos a 300 m o menos de tu ubicación.");
  assert.equal(t.accion, ACCION_QUEBRADA[2]);
  assert.equal(t.lugar, "La zona está en el distrito de Las Lomas, provincia de Piura.");
  assert.equal(t.aparte, APARTE_QUEBRADA);
  assert.equal(cerca(301).frase, "Hay una zona de aviso amarillo de huaicos a 400 m o menos de tu ubicación.");
  assert.equal(cerca(461).frase, "Hay una zona de aviso amarillo de huaicos a 500 m o menos de tu ubicación.");
  assert.equal(cerca(300).frase, "Hay una zona de aviso amarillo de huaicos a 300 m o menos de tu ubicación.");
  assert.equal(cerca(900).frase, "Hay una zona de aviso amarillo de huaicos a 900 m o menos de tu ubicación.");
  assert.equal(cerca(999).frase, "Hay una zona de aviso amarillo de huaicos a 1 km o menos de tu ubicación.");
  assert.equal(cerca(1000).frase, "Hay una zona de aviso amarillo de huaicos a 1 km o menos de tu ubicación.");
  assert.equal(cerca(954, { ciudad: "Piura" }).frase, "Hay una zona de aviso amarillo de huaicos a 1 km o menos del centro de Piura.");
  assert.equal(cerca(461, { ciudad: "Piura" }).frase, "Hay una zona de aviso amarillo de huaicos a 500 m o menos del centro de Piura.");
  // nunca "a unos": la distancia no se redondea a otra cifra que la diga más lejos
  for (const m of [226, 301, 461, 900, 999]) assert.doesNotMatch(cerca(m).frase, /a unos/);
});

test("metrosHaciaArriba: siempre a la centena de arriba", () => {
  assert.deepEqual([226, 300, 301, 461, 954, 999, 1000].map(metrosHaciaArriba), [300, 300, 400, 500, 1000, 1000, 1000]);
});

test("una zona sin distancia (no debería pasar) no se da por dentro", () => {
  const t = textoQuebrada(fila({ nivel: 4, color: "rojo", distancia_m: null }), opciones({ porGps: true }));
  assert.equal(t.estado, "cerca");
  assert.equal(t.tono, "emergencia");
  assert.equal(t.frase, "Hay una zona de aviso rojo de huaicos a 1 km o menos de tu ubicación.");
  assert.equal(t.accion, ACCION_QUEBRADA[4]);
});

test("el color sale del nivel aunque la fila no lo traiga; sin distrito ni provincia no hay lugar", () => {
  const t = textoQuebrada(fila({ nivel: 3, color: null, distancia_m: 0 }), opciones({ porGps: true }));
  assert.equal(t.color, "naranja");
  assert.match(t.frase, /zona de aviso naranja/);
  assert.equal(t.lugar, null);
  assert.equal(textoQuebrada(fila({ nivel: 3, distancia_m: 0, provincia: "Oyon" }), opciones()).lugar, "La zona está en la provincia de Oyon.");
});

test("los nombres de SENAMHI van tal cual, aunque vengan cortados o sin tildes", () => {
  const t = textoQuebrada(fila({ nivel: 2, distancia_m: 0, provincia: "Santa Cruz", distrito: "Santa Cruz de Toled" }), opciones({ porGps: true }));
  assert.equal(t.lugar, "La zona está en el distrito de Santa Cruz de Toled, provincia de Santa Cruz.");
});

test("con zonas pero ninguna a 1 km o menos (nivel null): en gris, más abajo, sin calma", () => {
  const t = textoQuebrada(fila(), opciones({ ciudad: "Cajamarca" }));
  assert.equal(t.estado, "lejos");
  assert.equal(t.destacado, false);
  assert.equal(t.tono, null);
  // dónde: en el país (más lejos que 1 km); la distancia, con el borde incluido (quebrada_en: 1000 m o menos)
  assert.equal(t.frase, "SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos del centro de Cajamarca.");
  assert.equal(t.nota, "Un huaico también puede bajar fuera de esas zonas.");
  assert.equal(t.accion, null);
  assert.equal(t.aparte, null);
  assert.equal(t.datos, DATOS_355);
  assert.equal(t.lectura, "Leído a las 04:34.");
  assert.equal(t.conFuente, true);
  assert.equal(
    textoQuebrada(fila(), opciones({ porGps: true })).frase,
    "SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos de tu ubicación."
  );
});

test("sin zonas: 'de hoy' solo si el aviso es de hoy; antes de las 13:00 rige el de ayer", () => {
  const ayer = textoQuebrada(fila({ estado: "sin_zonas" }), opciones({ porGps: true }));
  assert.equal(ayer.estado, "sin_zonas");
  assert.equal(ayer.destacado, false);
  assert.equal(ayer.tono, null);
  assert.equal(ayer.frase, "El aviso de huaicos de SENAMHI que rige ahora no marca zonas.");
  assert.equal(ayer.nota, "Aun así, puede bajar un huaico si llueve fuerte.");
  assert.equal(ayer.datos, DATOS_355);
  assert.equal(ayer.conFuente, true);

  // 22 dic a las 16:10 de Lima: rige el 356, de hoy
  const tarde = Date.parse("2026-12-22T21:10:00Z");
  const hoy = textoQuebrada(
    {
      estado: "sin_zonas",
      fecha: "2026-12-22",
      numero: 356,
      inicio: "2026-12-22T18:00:00+00:00",
      fin: "2026-12-23T18:00:00+00:00",
      leido_en: "2026-12-22T20:05:00+00:00",
    },
    { ahora: tarde, porGps: true }
  );
  assert.equal(hoy.frase, "El aviso de huaicos de SENAMHI de hoy no marca zonas.");
  assert.equal(hoy.datos, "Aviso N.° 356, vigente desde hoy a las 13:00 hasta mañana a las 13:00 (hora de Lima).");
  assert.equal(hoy.lectura, "Leído a las 15:05.");
});

test("pendiente: todavía no llega el de hoy; sin datos del anterior (ya venció) ni leyenda", () => {
  const t = textoQuebrada(
    { estado: "pendiente", fecha: "2026-12-22", numero: 356, inicio: "2026-12-22T18:00:00+00:00", fin: "2026-12-23T18:00:00+00:00", leido_en: null },
    { ahora: Date.parse("2026-12-22T19:00:00Z") }
  );
  assert.equal(t.estado, "pendiente");
  assert.equal(t.frase, PENDIENTE_QUEBRADA);
  // lo que se sabe: que no lo tenemos (no que SENAMHI no lo haya publicado)
  assert.equal(t.frase, "Todavía no tenemos el aviso de huaicos de hoy de SENAMHI. Lo revisamos cada media hora.");
  assert.doesNotMatch(t.frase, /SENAMHI todavía no publica/);
  assert.equal(t.datos, null);
  assert.equal(t.lectura, null);
  assert.equal(t.conFuente, false);
  assert.equal(t.destacado, false);
});

test("sin lectura: lo dice, con la última lectura si la hay (de hoy, de otro día o ninguna)", () => {
  const hoy = textoQuebrada(fila({ estado: "sin_lectura", leido_en: "2026-12-22T07:10:00Z" }), opciones());
  assert.equal(hoy.estado, "sin_lectura");
  assert.equal(hoy.frase, SIN_LECTURA_QUEBRADA);
  assert.equal(hoy.frase, "No pudimos leer el aviso de huaicos de SENAMHI.");
  assert.equal(hoy.lectura, "Última lectura: 02:10.");
  assert.equal(hoy.datos, null);
  assert.equal(hoy.conFuente, false);
  assert.equal(hoy.destacado, false);

  const ayer = textoQuebrada(fila({ estado: "sin_lectura", leido_en: "2026-12-22T04:10:00Z" }), opciones());
  assert.equal(ayer.lectura, "Última lectura: 21 dic 23:10.");

  const nunca = textoQuebrada(fila({ estado: "sin_lectura", leido_en: null }), opciones());
  assert.equal(nunca.frase, SIN_LECTURA_QUEBRADA);
  assert.equal(nunca.lectura, null);
});

test("la consulta falló en este equipo (sin fila): no pudimos leerlo, sin calma", () => {
  for (const f of [null, undefined, [], {}.nada]) {
    const t = textoQuebrada(f, opciones({ porGps: true }));
    assert.equal(t.estado, "sin_lectura");
    assert.equal(t.frase, SIN_LECTURA_QUEBRADA);
    assert.equal(t.lectura, null);
    assert.equal(t.destacado, false);
  }
});

test("un estado que esta versión no conoce: como sin lectura", () => {
  const t = textoQuebrada(fila({ estado: "otro" }), opciones());
  assert.equal(t.estado, "sin_lectura");
  assert.equal(t.frase, SIN_LECTURA_QUEBRADA);
  assert.equal(t.lectura, "Última lectura: 04:34.");
});

test("un aviso que ya venció no se muestra como el que rige", () => {
  const t = textoQuebrada(fila(AMBAR), { ahora: Date.parse("2026-12-22T18:00:00Z"), porGps: true });
  assert.equal(t.estado, "sin_lectura");
  assert.equal(t.destacado, false);
  assert.equal(t.frase, SIN_LECTURA_QUEBRADA);
  assert.equal(t.lectura, null);
  // un minuto antes, todavía rige
  assert.equal(textoQuebrada(fila(AMBAR), { ahora: Date.parse("2026-12-22T17:59:00Z"), porGps: true }).estado, "dentro");
});

test("lectura de más de 90 min (una zona cerca, aunque la lectura sea vieja): se marca y dice su edad", () => {
  const vieja = textoQuebrada(fila({ ...AMBAR, leido_en: "2026-12-22T08:14:00Z" }), opciones({ porGps: true }));
  assert.equal(vieja.estado, "dentro");
  assert.equal(vieja.lecturaVieja, true);
  // la edad va en el texto (antes solo el color y el reloj, que un lector de pantalla no dice)
  assert.equal(vieja.lectura, "Leído a las 03:14 (hace 1 h 31 min).");
  const justa = textoQuebrada(fila({ ...AMBAR, leido_en: "2026-12-22T08:15:00Z" }), opciones({ porGps: true }));
  assert.equal(justa.lecturaVieja, false);
  assert.equal(justa.lectura, "Leído a las 03:15.");
  // leída ayer
  const deAyer = textoQuebrada(fila({ ...AMBAR, leido_en: "2026-12-21T23:50:00Z" }), opciones({ porGps: true }));
  assert.equal(deAyer.lectura, "Leído ayer a las 18:50 (hace 9 h 55 min).");
  assert.equal(deAyer.lecturaVieja, true);
  // también lejos o sin zonas
  assert.equal(textoQuebrada(fila({ leido_en: "2026-12-22T06:45:00Z" }), opciones()).lectura, "Leído a la 01:45 (hace 3 h).");
  assert.equal(textoQuebrada(fila({ estado: "sin_zonas", leido_en: "2026-12-22T06:45:00Z" }), opciones()).lectura, "Leído a la 01:45 (hace 3 h).");
});

test("fechas de otro día: hoy, ayer, mañana, otra fecha y otro año", () => {
  assert.equal(momentoAviso("2026-12-22T18:00:00Z", "2026-12-22"), "hoy a las 13:00");
  assert.equal(momentoAviso("2026-12-21T18:00:00Z", "2026-12-22"), "ayer a las 13:00");
  assert.equal(momentoAviso("2026-12-23T18:00:00Z", "2026-12-22"), "mañana a las 13:00");
  assert.equal(momentoAviso("2026-12-20T18:00:00Z", "2026-12-22"), "el 20 dic a las 13:00");
  assert.equal(momentoAviso("2027-01-01T18:00:00Z", "2026-12-31"), "mañana a las 13:00");
  assert.equal(momentoAviso("2027-01-01T18:00:00Z", "2026-12-29"), "el 1 ene 2027 a las 13:00");
  // la una, en singular
  assert.equal(momentoAviso("2026-12-22T06:05:00Z", "2026-12-22"), "hoy a la 01:05");
  // 23:30 de Lima ya es otro día en UTC: cuenta el día de Lima
  assert.equal(momentoAviso("2026-12-23T04:30:00Z", "2026-12-22"), "hoy a las 23:30");
  assert.equal(momentoAviso(null, "2026-12-22"), null);
  assert.equal(momentoAviso("no es fecha", "2026-12-22"), null);

  // el aviso del 31 dic, visto esa tarde: rige hasta el 1 de enero
  const t = textoQuebrada(
    { ...fila({ estado: "sin_zonas" }), fecha: "2026-12-31", numero: 365, inicio: "2026-12-31T18:00:00Z", fin: "2027-01-01T18:00:00Z", leido_en: "2026-12-31T19:00:00Z" },
    { ahora: Date.parse("2026-12-31T20:00:00Z") }
  );
  assert.equal(t.datos, "Aviso N.° 365, vigente desde hoy a las 13:00 hasta mañana a las 13:00 (hora de Lima).");
});

test("datos del aviso con lo que falte", () => {
  assert.equal(textoQuebrada(fila({ numero: null }), opciones()).datos, "Aviso de SENAMHI, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima).");
  assert.equal(textoQuebrada(fila({ inicio: null }), opciones()).datos, "Aviso N.° 355, vigente hasta hoy a las 13:00 (hora de Lima).");
  assert.equal(textoQuebrada(fila({ inicio: null, fin: null }), opciones()).datos, "Aviso N.° 355.");
  assert.equal(textoQuebrada(fila({ numero: null, inicio: null, fin: null }), opciones()).datos, null);
  assert.equal(textoQuebrada(fila({ leido_en: null }), opciones()).lectura, null);
  assert.equal(textoQuebrada(fila({ leido_en: null }), opciones()).lecturaVieja, false);
});

test("ningún estado dice verde, calma ni 'sin peligro'; solo dentro o cerca llevan color", () => {
  const filas = [
    fila(AMBAR),
    fila({ nivel: 2, distancia_m: 461 }),
    fila(),
    fila({ estado: "sin_zonas" }),
    fila({ estado: "pendiente" }),
    fila({ estado: "sin_lectura" }),
    null,
  ];
  for (const f of filas) {
    for (const o of [{ porGps: true }, { ciudad: "Lima" }]) {
      const t = textoQuebrada(f, opciones(o));
      const todo = [t.frase, t.accion, t.lugar, t.aparte, t.nota, t.datos, t.lectura].filter(Boolean).join(" ");
      assert.doesNotMatch(todo, /verde|calma|tranquil|sin peligro|no hay peligro|segur/i);
      assert.equal(Boolean(t.tono), t.destacado);
      assert.equal(t.destacado, t.estado === "dentro" || t.estado === "cerca");
    }
  }
});

test("la respuesta de PostgREST: una lista de una fila", () => {
  assert.deepEqual(filaQuebrada([{ estado: "sin_zonas" }]), { estado: "sin_zonas" });
  assert.deepEqual(filaQuebrada({ estado: "pendiente" }), { estado: "pendiente" });
  assert.equal(filaQuebrada([]), null);
  assert.equal(filaQuebrada(null), null);
  // textoQuebrada acepta la lista tal cual
  assert.equal(textoQuebrada([fila(AMBAR)], opciones({ porGps: true })).estado, "dentro");
});

test("la función aún no existe (PGRST202): se oculta; un error de red no", () => {
  assert.equal(faltaQuebrada({ code: "PGRST202", message: "Could not find the function public.quebrada_en" }), true);
  assert.equal(faltaQuebrada({ code: "42883" }), true);
  assert.equal(faltaQuebrada({ code: "", message: "TypeError: Failed to fetch" }), false);
  assert.equal(faltaQuebrada({ code: "PGRST205" }), false);
  assert.equal(faltaQuebrada(null), false);
});

test("el punto se redondea a 4 decimales y da la clave de la caché", () => {
  assert.deepEqual(puntoQuebrada([-7.16114, -78.51263]), { lat: -7.1611, lon: -78.5126, clave: "quebrada:-78.5126,-7.1611" });
  // el GPS que afina unos metros no cambia la clave
  assert.equal(puntoQuebrada([-12.05001, -77.03002]).clave, puntoQuebrada([-12.04996, -77.02998]).clave);
  assert.equal(puntoQuebrada([-12.05, -77.03]).clave, "quebrada:-77.0300,-12.0500");
  for (const malo of [null, undefined, [], [null, -77], [-12, undefined], ["x", -77], [-95, -77], [-12, 190]]) assert.equal(puntoQuebrada(malo), null);
});

test("una consulta que falla no borra lo que se veía del mismo grupo (el GPS que afina); de otro grupo, sí", () => {
  const e = new Error("Failed to fetch");
  const gruesa = puntoQuebrada([-10.857, -77.2015]).clave;
  const fina = puntoQuebrada([-10.8571, -77.2018]).clave;
  const visto = { clave: gruesa, grupo: "gps", fila: fila(AMBAR), error: null, oculto: false, t: 1 };
  // el GPS afina y la consulta del punto nuevo falla: antes quedaba sin fila ("No pudimos leer...") y el aviso
  // destacado que se estaba viendo desaparecía
  const afina = trasFalloQuebrada(visto, { clave: fina, grupo: "gps", error: e, t: 2 });
  assert.equal(afina.clave, fina);
  assert.equal(afina.fila, visto.fila);
  assert.equal(afina.error, e);
  assert.equal(afina.t, 2);
  assert.equal(textoQuebrada(afina.fila, opciones({ porGps: true })).estado, "dentro");
  // la recarga del mismo punto, igual
  const mismo = trasFalloQuebrada(visto, { clave: gruesa, grupo: "gps", error: e, t: 3 });
  assert.deepEqual(mismo, { ...visto, error: e, t: 3 });
  // otro grupo (del centro de la ciudad al GPS, u otra ciudad): no se muestra lo de otro lugar
  for (const grupo of ["Huacho", null]) {
    assert.deepEqual(trasFalloQuebrada(visto, { clave: fina, grupo, error: e, t: 4 }), { clave: fina, grupo, fila: null, error: e, oculto: false, t: 4 });
  }
  // sin nada que se viera (la primera consulta, o la función que no existe en la BD): sin fila
  assert.deepEqual(trasFalloQuebrada(null, { clave: fina, grupo: "gps", error: e, t: 5 }), { clave: fina, grupo: "gps", fila: null, error: e, oculto: false, t: 5 });
  const oculto = { clave: gruesa, grupo: "gps", fila: null, error: null, oculto: true, t: 1 };
  assert.equal(trasFalloQuebrada(oculto, { clave: fina, grupo: "gps", error: e, t: 6 }).fila, null);
  assert.equal(trasFalloQuebrada(oculto, { clave: fina, grupo: "gps", error: e, t: 6 }).oculto, false);
  // el mismo punto oculto sigue oculto (como antes)
  assert.equal(trasFalloQuebrada(oculto, { clave: gruesa, grupo: "gps", error: e, t: 7 }).oculto, true);
});

test("en alerta o emergencia, 'A dónde acudir' va antes que el aviso de huaicos destacado (PanelZona)", () => {
  // components/PanelZona.jsx: después de la tarjeta del nivel, primero a dónde acudir (fuerte) y luego el aviso
  // de huaicos, que no cambia el nivel; antes iba al revés. Sin React en estas pruebas: el orden del JSX
  const jsx = readFileSync(new URL("../components/PanelZona.jsx", import.meta.url), "utf8");
  const detalle = jsx.indexOf("<DetalleZona");
  const acudir = jsx.indexOf("{fuerte && acudir}");
  const arriba = jsx.indexOf('posicion="arriba"');
  const abajo = jsx.indexOf('posicion="abajo"');
  assert.ok(detalle > 0 && acudir > 0 && arriba > 0 && abajo > 0);
  assert.ok(detalle < acudir && acudir < arriba && arriba < abajo, `${detalle} ${acudir} ${arriba} ${abajo}`);
  assert.ok(jsx.indexOf("{!fuerte && acudir}") > abajo);
});
