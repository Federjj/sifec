import test from "node:test";
import assert from "node:assert/strict";
import { anaAtrasada, fallasDeSalud, saludDeLatidos } from "./salud.js";
import { TEXTO_SIN_REVISAR, botonAlertas } from "./botonAlertas.js";

const AHORA = Date.parse("2026-12-10T12:00:00-05:00");
const HOY = "2026-12-10";
const hace = (min) => new Date(AHORA - min * 60_000).toISOString();

// latido de las tareas del núcleo, todas al día salvo lo que se cambie (como en vacioAlertas.test.js)
function latidos(cambios = {}) {
  const base = {
    ingesta: { ts: hace(20), resumen: { fallas: [] } },
    lluvia_nacional: { ts: hace(10), resumen: { fallas: [], alertas: 0 } },
    avisos: { ts: hace(25), resumen: { fallas: [] } },
    rios: { ts: hace(25), resumen: { fallas: [] } },
    pronostico: { ts: hace(30), resumen: { fallas: [] } },
  };
  return Object.entries({ ...base, ...cambios }).map(([servicio, l]) => ({ servicio, ...l }));
}

// un `p` de usePanorama sin alertas en todo el país, armado con lib/salud.js
function panorama({ filas = latidos(), anaUltima = hace(40), ...resto } = {}) {
  const salud = saludDeLatidos(filas, AHORA);
  const atrasada = anaAtrasada(salud, anaUltima, AHORA);
  return {
    alertas: [],
    cuantasTotal: 0,
    salud,
    anaAtrasada: atrasada,
    fallasFuentes: fallasDeSalud(salud, { anaUltima, atrasada, hoy: HOY }),
    frescura: { ana: { ultima: anaUltima } },
    lluviaActualizada: hace(10),
    lluviaDesactualizada: false,
    errores: {},
    ...resto,
  };
}
const boton = (p) => botonAlertas(p, { ahora: AHORA });

test("botón de alertas: consultando, no se pudo y con alertas", () => {
  assert.deepEqual(boton({ alertas: null, errores: {} }), { texto: "Consultando las alertas…", estado: "cargando", activo: false });
  assert.equal(boton({ alertas: null, errores: { alertas: true } }).texto, "No se pudo consultar las alertas");
  assert.equal(boton({ alertas: null, local: "No se pudo consultar las alertas. Revisa tu conexión." }).estado, "error");
  assert.deepEqual(boton(panorama({ alertas: [{}], cuantasTotal: 3 })), { texto: "Ver alertas (3)", estado: "ver", activo: true });
});

test("botón de alertas: 'No hay alertas ahora' solo con todo revisado", () => {
  assert.deepEqual(boton(panorama()), { texto: "No hay alertas ahora", estado: "ninguna", activo: false });
  // ANA sin enviar datos: los ríos quedan sin revisar
  const ana = panorama({ filas: latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } }), anaUltima: "2026-12-01T19:00:00.000Z" });
  assert.deepEqual(boton(ana), { texto: TEXTO_SIN_REVISAR, estado: "duda", activo: false });
  // los avisos de SENAMHI sin leer
  const avisos = panorama({ filas: latidos({ avisos: { ts: hace(25), resumen: { fallas: ["tabla"] } } }) });
  assert.equal(boton(avisos).estado, "duda");
  // datos viejos o sin conexión
  assert.equal(boton(panorama({ desactualizado: true })).estado, "duda");
  assert.equal(boton(panorama({ sinConexion: true })).estado, "duda");
  // el latido todavía no llega: no se afirma nada
  assert.equal(boton(panorama({ salud: {}, listos: { latido: false, caudales: true } })).estado, "cargando");
});
