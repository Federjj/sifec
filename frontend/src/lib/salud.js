// Salud de las fuentes y frescura de los datos (módulo puro, node --test). Lo usa hooks/usePanorama.js.
//
// Dos relojes distintos que la web confundía:
//   - el latido de cada tarea del worker (tabla latido: servicio, ts, resumen.fallas) dice si SIFEC
//     pudo leer la fuente en su última vuelta. Se escribe en cada vuelta, aunque la fuente fallara.
//   - la lectura más nueva (fecha + hora de ANA en caudal_actual o lectura_caudal) dice de cuándo
//     es el dato. Es la que vale para decir "ríos ANA 18:09" o "sin medición desde el 1 dic".
import { mismoDepto } from "./departamento.js";
import { deCuando, desdeCuando, fechaPeru, horaPeru, isoPeru } from "./tiempo.js";

const HORA_MS = 3_600_000;

// Cada cuánto corre cada tarea (backend/celery_app.py), en minutos.
export const CADENCIA_MIN = {
  ingesta: 60,
  avisos: 60,
  pronostico: 60,
  rios: 60,
  hidrometria: 60,
  lluvia_nacional: 30,
  titular: 30,
  nowcast: 10,
  push: 5,
  enfen: 360,
};
// Un latido con más de 3 vueltas sin llegar está viejo: el worker de esa tarea se cayó.
export const VUELTAS = 3;
// Ventanas de las lecturas de ANA: "medido" es de las últimas 6 h; "con dato" admite las estaciones que
// ANA publica una vez al día (a las 06:00) más el atraso de la ingesta, mientras ANA responda. Con ANA
// caída solo valen las de 6 h (un dato de ayer no dice cómo está el río hoy).
export const VENTANA_MEDIDOS_H = 6;
export const VENTANA_CON_DATO_H = 30;
// Con la última lectura de ANA del país más vieja que esto, una falla de ANA en el latido se cree:
// si hay datos más nuevos, otra vuelta (u otro worker) sí los trajo.
export const ANA_ATRASADA_H = 3;

const tiempo = (iso) => Date.parse(iso ?? "");

// { [servicio]: { ts, ok, fallas, desde, viejo } } a partir de las filas de latido.
//   ok     sin fallas en la última vuelta y con el latido al día
//   desde  desde cuándo falla, si se sabe: resumen.fallando_desde (si el worker lo escribe) o, con el
//          latido viejo, la hora de su última vuelta; null si está bien o no se sabe
export function saludDeLatidos(latidos, ahora = Date.now()) {
  const salud = {};
  for (const l of latidos ?? []) {
    if (!l?.servicio) continue;
    const fallas = Array.isArray(l.resumen?.fallas) ? l.resumen.fallas.map(String) : [];
    const t = tiempo(l.ts);
    const viejo = !Number.isFinite(t) || ahora - t > VUELTAS * (CADENCIA_MIN[l.servicio] ?? 60) * 60_000;
    const ok = !fallas.length && !viejo;
    const desde = ok ? null : l.resumen?.fallando_desde ?? (viejo && Number.isFinite(t) ? l.ts : null);
    salud[l.servicio] = { ts: l.ts ?? null, ok, fallas, desde, viejo };
  }
  return salud;
}

// Fallas que significan que SIFEC no pudo leer lo principal de la fuente (no una parte menor).
const CRITICAS = {
  avisos: ["tabla", "tabla incompleta"],
  pronostico: ["pagina", "catalogo"],
  rios: ["lista", "lista_rara", "vigentes_ilegibles"],
  lluvia_nacional: ["umbrales"],
};
// Si el lector de `servicio` falló en su última vuelta o dejó de correr. false sin latido (no se sabe):
// sirve para decir "no se pudo leer", nunca para afirmar que se leyó bien (para eso, estadoLector).
export function lectorFalla(salud, servicio) {
  const s = salud?.[servicio];
  if (!s) return false;
  return s.viejo || s.fallas.some((f) => (CRITICAS[servicio] ?? []).includes(f));
}

// Lo que se sabe del lector de `servicio`: "falla" (lectorFalla), "ok" (leyó lo principal en su
// última vuelta, al día) o "desconocido" (sin latido: aún no llegó, no se pudo consultar o la tarea
// nunca corrió).
export function estadoLector(salud, servicio) {
  if (lectorFalla(salud, servicio)) return "falla";
  return salud?.[servicio] ? "ok" : "desconocido";
}

// true si no se puede confirmar que el lector leyó bien (falló o no se sabe): para no afirmar "no hay
// avisos" sin saber si SIFEC los pudo leer. Decir que falló sigue siendo cosa de lectorFalla.
export const lectorSinConfirmar = (salud, servicio) => estadoLector(salud, servicio) !== "ok";

// ISO (UTC) de una lectura de ANA: fecha y hora vienen en hora de Perú.
export const momentoLectura = (c) => isoPeru(c?.fecha, c?.hora);

// La lectura con valor más nueva de `caudales` (del país o de `depto`). `conUmbral`: solo estaciones
// con nivel de alerta (las que el semáforo puede evaluar). ISO o null.
export function lecturaMasNueva(caudales, { depto = null, conUmbral = false } = {}) {
  let mejor = null;
  let tMejor = -Infinity;
  for (const c of caudales ?? []) {
    if (c?.valor == null || (conUmbral && c.umbral_alerta == null)) continue;
    if (depto && !mismoDepto(c.departamento, depto)) continue;
    const iso = momentoLectura(c);
    const t = tiempo(iso);
    if (Number.isFinite(t) && t > tMejor) {
      tMejor = t;
      mejor = iso;
    }
  }
  return mejor;
}

// Horas (con un decimal) desde `iso`; null si no hay fecha.
export function edadHoras(iso, ahora = Date.now()) {
  const t = tiempo(iso);
  return Number.isFinite(t) ? Math.max(0, Math.round(((ahora - t) / HORA_MS) * 10) / 10) : null;
}

export const frescura = (ultima, ahora = Date.now()) => ({ ultima: ultima ?? null, edadH: edadHoras(ultima, ahora) });

// Si los datos de ANA no están llegando: la ingesta anotó una falla de ANA (cualquier día) o dejó de
// correr, y además la lectura más nueva del país tiene más de 3 h (o no hay ninguna). Sin latido de la
// ingesta no se afirma nada.
export function anaAtrasada(salud, ultimaPais, ahora = Date.now()) {
  const s = salud?.ingesta;
  if (!s || !(s.viejo || s.fallas.some((f) => f.startsWith("ana:")))) return false;
  const edad = edadHoras(ultimaPais, ahora);
  return edad == null || edad > ANA_ATRASADA_H;
}

// Ríos de ANA de `depto` en caudal_actual: estaciones con nivel de alerta (conocidos), con lectura de
// las últimas 6 h (medidos) y con lectura dentro de la ventana del semáforo (conDato: 30 h, o 6 h con
// ANA atrasada), y la lectura más nueva de esas estaciones (ultima).
export function coberturaRios(caudales, depto, { ahora = Date.now(), atrasada = false } = {}) {
  const ventana = (atrasada ? VENTANA_MEDIDOS_H : VENTANA_CON_DATO_H) * HORA_MS;
  const conocidos = new Set();
  const medidos = new Set();
  const conDato = new Set();
  for (const c of caudales ?? []) {
    if (!depto || c?.umbral_alerta == null || !mismoDepto(c.departamento, depto)) continue;
    const clave = `${c.estacion}|${c.rio ?? ""}`;
    conocidos.add(clave);
    if (c.valor == null) continue;
    const edad = ahora - tiempo(momentoLectura(c));
    if (!Number.isFinite(edad)) continue;
    if (edad <= VENTANA_MEDIDOS_H * HORA_MS) medidos.add(clave);
    if (edad <= ventana) conDato.add(clave);
  }
  return {
    conocidos: conocidos.size,
    medidos: medidos.size,
    conDato: conDato.size,
    ultima: lecturaMasNueva(caudales, { depto, conUmbral: true }),
  };
}

// Las tareas cuyo latido se revisa para decir qué no se pudo leer (las demás no cambian lo que la web
// afirma: titular, push, nowcast y enfen tienen sus propios avisos o no se muestran).
const NUCLEO = ["ingesta", "lluvia_nacional", "avisos", "rios", "pronostico"];

const QUE_LEE = {
  ingesta: { fuente: "ANA", texto: "los ríos de ANA" },
  lluvia_nacional: { fuente: "SENAMHI", texto: "la lluvia de la última hora" },
  avisos: { fuente: "SENAMHI", texto: "los avisos de SENAMHI", cola: "puede haber avisos nuevos que no se muestran" },
  rios: { fuente: "SENAMHI", texto: "los avisos hidrológicos de SENAMHI", cola: "puede haber avisos de crecida que no se muestran" },
  pronostico: { fuente: "SENAMHI", texto: "el pronóstico de SENAMHI" },
};

// "desde las 14:05" si se sabe desde cuándo falla; si no, "en su última revisión (19:48)".
const cuandoFalla = (s, hoy) => (s.desde ? desdeCuando(s.desde, hoy) : `en su última revisión (${horaPeru(s.ts, hoy)})`);
const conCola = (texto, cola) => (cola ? `${texto}: ${cola}.` : `${texto}.`);

// Qué no se pudo leer, en palabras: [{ servicio, codigo, fuente, texto, ts, desde }], lo más grave
// primero. `anaUltima`: la lectura de ANA más nueva del país; `atrasada`: anaAtrasada(...).
// El texto de ANA empieza con "ANA no respondió" (lib/zonaAhora.js lo reconoce así).
export function fallasDeSalud(salud, { anaUltima = null, atrasada = false, hoy = fechaPeru() } = {}) {
  if (!salud) return [];
  const out = [];
  const agregar = (servicio, codigo, texto, extra = {}) =>
    out.push({ servicio, codigo, fuente: QUE_LEE[servicio]?.fuente ?? "SIFEC", texto, ts: salud[servicio]?.ts ?? null, desde: salud[servicio]?.desde ?? null, ...extra });

  // Varias tareas sin latido: se cayó el worker entero; un solo aviso en vez de uno por fuente.
  const viejos = NUCLEO.filter((s) => salud[s]?.viejo);
  if (viejos.length >= 2) {
    const ultimo = viejos.map((s) => salud[s].ts).filter(Boolean).sort().pop();
    out.push({
      servicio: "worker",
      codigo: "sifec",
      fuente: "SIFEC",
      texto: ultimo
        ? `SIFEC no actualiza sus datos ${desdeCuando(ultimo, hoy)}: lo que ves puede estar atrasado.`
        : "SIFEC no está actualizando sus datos: lo que ves puede estar atrasado.",
      ts: ultimo ?? null,
      desde: ultimo ?? null,
    });
  } else if (viejos.length === 1) {
    const s = viejos[0];
    const q = QUE_LEE[s];
    const verbo = s === "avisos" || s === "rios" || s === "pronostico" ? "revisa" : "actualiza";
    agregar(s, "viejo", conCola(`SIFEC no ${verbo} ${q.texto} ${desdeCuando(salud[s].ts, hoy)}`, q.cola), { fuente: "SIFEC" });
  }

  const ing = salud.ingesta;
  if (ing && !ing.viejo) {
    if (atrasada && ing.fallas.some((f) => f.startsWith("ana:"))) {
      agregar(
        "ingesta",
        "ana",
        anaUltima
          ? `ANA no respondió en la última actualización: la medición más nueva de sus ríos es ${deCuando(anaUltima, hoy)}.`
          : "ANA no respondió en la última actualización: los ríos pueden estar atrasados.",
        { fuente: "ANA" }
      );
    }
    const series = ing.fallas.find((f) => f.startsWith("senamhi:series:"));
    if (series) {
      const [malas, total] = series.split(":").pop().split("/").map(Number);
      if (malas > 0 && malas === total) {
        agregar("ingesta", "lluvia24h", "SENAMHI no respondió en la última actualización: la lluvia de las últimas 24 h puede estar atrasada.", { fuente: "SENAMHI" });
      }
    }
  }
  const avisos = salud.avisos;
  if (avisos && !avisos.viejo) {
    if (avisos.fallas.some((f) => CRITICAS.avisos.includes(f))) {
      agregar("avisos", "avisos", conCola(`SIFEC no pudo leer los avisos de SENAMHI ${cuandoFalla(avisos, hoy)}`, QUE_LEE.avisos.cola));
    }
    if (avisos.fallas.includes("lluvia24h")) {
      agregar("avisos", "aviso24h", `SIFEC no pudo leer el aviso de SENAMHI de lluvia para las próximas 24 h ${cuandoFalla(avisos, hoy)}: puede no mostrarse.`);
    }
  }
  const rios = salud.rios;
  if (rios && !rios.viejo && rios.fallas.some((f) => CRITICAS.rios.includes(f))) {
    agregar("rios", "rios", conCola(`SIFEC no pudo leer los avisos hidrológicos de SENAMHI ${cuandoFalla(rios, hoy)}`, QUE_LEE.rios.cola));
  }
  const nacional = salud.lluvia_nacional;
  if (nacional && !nacional.viejo && nacional.fallas.includes("umbrales")) {
    agregar("lluvia_nacional", "lluvia_hora", "SENAMHI no respondió en la última consulta de lluvia por estación: la lluvia de la última hora puede estar atrasada.");
  }
  const pron = salud.pronostico;
  if (pron && !pron.viejo && pron.fallas.some((f) => CRITICAS.pronostico.includes(f))) {
    agregar("pronostico", "pronostico", `SIFEC no pudo leer el pronóstico nuevo de SENAMHI ${cuandoFalla(pron, hoy)}.`);
  }
  return out;
}
