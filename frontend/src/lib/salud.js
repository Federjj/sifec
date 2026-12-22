// Salud de las fuentes y frescura de los datos (módulo puro, node --test). Lo usa hooks/usePanorama.js.
//
// Dos relojes distintos que la web confundía:
//   - el latido de cada tarea del worker (tabla latido: servicio, ts, resumen.fallas) dice si SIFEC
//     pudo leer la fuente en su última vuelta. Se escribe en cada vuelta, aunque la fuente fallara.
//   - la lectura más nueva (fecha + hora de ANA en caudal_actual o lectura_caudal) dice de cuándo
//     es el dato. Es la que vale para decir "ríos ANA 18:09" o "sin medición desde el 1 dic".
import { mismoDepto } from "./departamento.js";
import { MESES_CORTOS, deCuando, desdeCuando, fechaPeru, horaPeru, isoPeru, momentoPeru, sufijoAnio } from "./tiempo.js";

const HORA_MS = 3_600_000;

// Cada cuánto corre cada tarea (backend/tareas.py intervalo_s), en minutos.
export const CADENCIA_MIN = {
  ingesta: 60,
  avisos: 60,
  pronostico: 60,
  rios: 60,
  hidrometria: 60,
  lluvia_nacional: 30,
  titular: 30,
  // cada 5 min, aunque SENAMHI lo publica cada 10
  nowcast: 5,
  push: 5,
  enfen: 360,
  // el relevo de ANA: una PC en el Perú lee ANA cada hora (el worker de Railway no llega a ANA)
  ana: 60,
};
// Un latido con más de 3 vueltas sin llegar está viejo: el worker de esa tarea se cayó. El del relevo de
// ANA, con más de RELEVO_VIEJO_H, como en el titular.
export const VUELTAS = 3;
// Ventanas de las lecturas de ANA: "medido" es de las últimas 3 h; "con dato", de las últimas 30 h, mientras
// ANA responda: una estación que reporta una vez al día (Pucallpa, a las 07:00) sigue valiendo hasta la
// lectura del día siguiente (backend/ingesta/titular.py DIARIA_H; la app: Cauces.MEDICION_VIEJA_MS).
// Con ANA caída solo valen las de 3 h, como en el titular (titular.py FRESCO_H): un dato de ayer no dice
// cómo está el río hoy.
export const VENTANA_MEDIDOS_H = 3;
export const VENTANA_CON_DATO_H = 30;
// Con la última lectura de ANA del país más vieja que esto, ANA está atrasada (titular.py FRESCO_H y
// ana_caida): si hay datos más nuevos, alguien sí los trajo.
export const ANA_ATRASADA_H = 3;
// El relevo de ANA (backend/ingesta/titular.py LATIDO_VIEJO_H, _motivo_ana): su latido está viejo pasado
// esto y, detenido, todavía era el que leía ANA si su última vuelta no es más de esto anterior a la
// lectura de ANA más nueva del país.
export const RELEVO_VIEJO_H = 2;

const tiempo = (iso) => Date.parse(iso ?? "");

// fallando_desde: un ISO o, si el worker lo guarda por parte, un objeto o una lista de ISO (se toma el
// más viejo, como la app y backend/ingesta/titular.py _primera_fecha). null si no trae ninguno.
function fechaMinima(v) {
  if (v == null) return null;
  if (typeof v === "string") return Number.isFinite(tiempo(v)) ? v : null;
  const lista = Array.isArray(v) ? v : typeof v === "object" ? Object.values(v) : [];
  let mejor = null;
  for (const x of lista) {
    const f = fechaMinima(x);
    if (f && (!mejor || tiempo(f) < tiempo(mejor))) mejor = f;
  }
  return mejor;
}

// { [servicio]: { ts, ok, fallas, desde, viejo } } a partir de las filas de latido.
//   ok     sin fallas en la última vuelta y con el latido al día
//   desde  desde cuándo falla, si se sabe: resumen.fallando_desde (si el worker lo escribe; por parte,
//          el más viejo) o, con el latido viejo, la hora de su última vuelta; null si está bien o no se sabe
export function saludDeLatidos(latidos, ahora = Date.now()) {
  const salud = {};
  for (const l of latidos ?? []) {
    if (!l?.servicio) continue;
    const fallas = Array.isArray(l.resumen?.fallas) ? l.resumen.fallas.map(String) : [];
    const t = tiempo(l.ts);
    const limite = l.servicio === "ana" ? RELEVO_VIEJO_H * HORA_MS : VUELTAS * (CADENCIA_MIN[l.servicio] ?? 60) * 60_000;
    const viejo = !Number.isFinite(t) || ahora - t > limite;
    const ok = !fallas.length && !viejo;
    const desde = ok ? null : fechaMinima(l.resumen?.fallando_desde) ?? (viejo && Number.isFinite(t) ? l.ts : null);
    salud[l.servicio] = { ts: l.ts ?? null, ok, fallas, desde, viejo };
  }
  return salud;
}

// Fallas que significan que SIFEC no pudo leer lo principal de la fuente (no una parte menor). 'migracion':
// faltan las tablas (backend/ingesta/titular.py FALLAS_AVISOS y FALLAS_HIDRO). En la red hidrométrica,
// sin la lista de estaciones no se guarda nada (map/saludCapas.js fallasHidroSenamhi dice cada una).
const CRITICAS = {
  avisos: ["tabla", "tabla incompleta", "migracion"],
  pronostico: ["pagina", "catalogo"],
  rios: ["lista", "lista_rara", "vigentes_ilegibles", "migracion"],
  lluvia_nacional: ["umbrales"],
  hidrometria: ["migracion", "estaciones"],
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

// Si los datos de ANA no están llegando: la lectura más nueva del país con nivel de alerta
// (ultimaLecturaPais) tiene más de 3 h (o no hay ninguna), como titular.py ana_caida: solo la hora. Con la
// edad exacta: la de edadHoras va redondeada y a las 3 h 2 min todavía daba 3,0. El latido no decide:
// faltando (no llegó, su consulta falló o todavía carga) una lectura de hace 7 h seguía valiendo 30 h y
// daba la calma. Solo elige el texto (fallasDeSalud: ANA no respondió, el relevo o la ingesta detenidos);
// sin él, el texto no culpa a nadie. `salud` queda en la firma por quienes la llaman. Mientras los caudales
// no llegan no se llama: no es atraso ni calma (usePanorama, Array.isArray(caudales)).
export function anaAtrasada(salud, ultimaPais, ahora = Date.now()) {
  const t = tiempo(ultimaPais);
  return !Number.isFinite(t) || ahora - t > ANA_ATRASADA_H * HORA_MS;
}

// Si hay latido de quien lee ANA (la ingesta o el relevo): sin él no se sabe de quién es la falla y los
// textos de ANA atrasada son neutros ("no llegan datos nuevos de ANA desde..."), sin culpar a ANA ni a SIFEC.
export const lectorAnaConocido = (salud) => Boolean(salud?.ingesta || salud?.ana);

// Un corte largo de ANA (titular.py ana_larga): la lectura más nueva del país (ultimaLecturaPais) tiene más
// de VENTANA_CON_DATO_H horas. Ya no es una vuelta que falló: son días sin datos (desde el 19 dic de 2026
// ANA no le responde al worker, fuera del Perú). Sin ninguna lectura no se sabe desde cuándo: no es largo.
export function anaCorteLargo(ultimaPais, ahora = Date.now()) {
  const t = tiempo(ultimaPais);
  return Number.isFinite(t) && ahora - t > VENTANA_CON_DATO_H * HORA_MS;
}

// Un corte largo de un solo departamento: ANA llega al resto del país (no está atrasada), pero las estaciones
// del departamento no publican hace más de VENTANA_CON_DATO_H horas (`desde`: su lectura más nueva). titular.py
// lo dice como el corte largo, con esa fecha ("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA
// no llegan a SIFEC desde el 18 dic.", _falta_larga): las vistas también, una sola vez. Con ANA atrasada en todo
// el país manda el corte del país (anaEnCorteLargo). Sin fecha no se sabe desde cuándo: no es largo.
export const corteLargoZona = (desde, { atrasada = false, ahora = Date.now() } = {}) => !atrasada && anaCorteLargo(desde, ahora);

// El corte largo que se dice como tal: ANA atrasada, la lectura más nueva del país con más de
// VENTANA_CON_DATO_H horas y sin el relevo de ANA ni la ingesta detenidos (ahí la falla es de SIFEC y sus
// textos "SIFEC no actualiza los ríos de ANA..." se quedan, como titular.py con RELEVO_DETENIDO). `captura`:
// cuándo llegó lo último de ANA (capturaMasNueva). Lo calcula usePanorama (p.anaLarga).
export function anaEnCorteLargo(salud, { ultimaPais = null, captura = null, atrasada = false, ahora = Date.now() } = {}) {
  if (!atrasada || !anaCorteLargo(ultimaPais, ahora)) return false;
  const ingestaParada = Boolean(salud?.ingesta?.viejo) && !relevoAlDia(salud);
  return !ingestaParada && !relevoDetenido(salud, captura ?? ultimaPais);
}

// "el 19 dic" ("el 19 dic 2025" si es de otro año), en hora de Perú y sin la hora: la fecha del corte largo,
// como titular.py _falta_larga (_dia_con_anio). Una sola fecha: la de la lectura más nueva del país.
function elDia(iso, hoy) {
  const dia = fechaPeru(new Date(iso));
  const [, m, d] = dia.split("-").map(Number);
  return `el ${d} ${MESES_CORTOS[m - 1]}${sufijoAnio(dia, hoy)}`;
}

// " desde el 19 dic" (o "" sin fecha): desde cuándo no llegan los caudales de ANA
export const desdeElDia = (iso, hoy = fechaPeru()) => (Number.isFinite(tiempo(iso)) ? ` desde ${elDia(iso, hoy)}` : "");

// "los caudales de ANA no llegan a SIFEC desde el 19 dic": el corte largo sin decir de quién es la falla, con
// la fecha de la lectura más nueva del país (`ultima`); sin fecha, sin "desde". La misma frase de titular.py
// _falta_larga ("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el
// 19 dic.").
export const caudalesNoLlegan = (ultima, hoy = fechaPeru()) => `los caudales de ANA no llegan a SIFEC${desdeElDia(ultima, hoy)}`;

// "Los caudales de ANA no llegan a SIFEC desde el 19 dic.": la nota del corte largo, una sola vez en cada vista.
// Con `depto`, la de un corte de un solo departamento (corteLargoZona), con la fecha de sus estaciones: "En
// Cajamarca, los caudales de ANA no llegan a SIFEC desde el 18 dic." (ANA sí llega al resto del país).
export const textoCorteLargo = (ultima, hoy = fechaPeru(), depto = null) => {
  const t = caudalesNoLlegan(ultima, hoy);
  return depto ? `En ${depto}, ${t}.` : `${t.charAt(0).toUpperCase()}${t.slice(1)}.`;
};

// La lectura de ANA más nueva del país, como titular.py SQL_ANA: solo de estaciones con nivel de alerta (una
// sin él, medida hace 1 h, no dice que lleguen las que el semáforo usa). caudal_actual trae solo ayer y hoy:
// sin ninguna, `respaldo`, la última del historial, también con nivel de alerta (lib/queries.js
// getUltimaLecturaCaudal). Un respaldo no anterior a todo lo de caudal_actual no se usa: sería de una estación
// sin nivel de alerta. ISO o null.
export function ultimaLecturaPais(caudales, respaldo = null) {
  const ultima = lecturaMasNueva(caudales, { conUmbral: true });
  if (ultima || !respaldo) return ultima;
  const t = tiempo(lecturaMasNueva(caudales));
  return Number.isFinite(t) && tiempo(respaldo) >= t ? null : respaldo;
}

// Lo que se sabe de ANA en el país, como lo decide usePanorama: la lectura más nueva (ultimaLecturaPais) y si
// está atrasada (anaAtrasada). Sin los caudales (cargan o su consulta falló) no se decide: ni atraso ni calma.
// Con caudal_actual sin ninguna lectura con nivel de alerta, la fecha sale del historial (`respaldo`: undefined
// mientras llega, null si no hay ninguna): mientras llega tampoco se decide (`esperando`, como la zona espera la
// suya); antes, un instante con los textos de un corte corto ("ANA no respondió en la última actualización...")
// antes de los del corte largo. Si su consulta falló (`errorRespaldo`) sin una fecha de antes, `error`: no se
// sabe desde cuándo no llegan (no se dice "ANA no envía..." ni un corte corto que puede ser largo).
//   -> { ultima (ISO o null), atrasada, esperando, error }
export function anaDelPais(caudales, { respaldo = undefined, errorRespaldo = false, ahora = Date.now() } = {}) {
  if (!Array.isArray(caudales)) return { ultima: null, atrasada: false, esperando: false, error: false };
  const sinLectura = !lecturaMasNueva(caudales, { conUmbral: true });
  if (sinLectura && respaldo === undefined) return { ultima: null, atrasada: false, esperando: !errorRespaldo, error: Boolean(errorRespaldo) };
  const ultima = ultimaLecturaPais(caudales, sinLectura ? respaldo : null);
  return { ultima, atrasada: anaAtrasada(null, ultima, ahora), esperando: false, error: false };
}

// Cuándo llegó a SIFEC la lectura de ANA más nueva (ts_captura de caudal_actual, de las estaciones con nivel
// de alerta, como titular.py SQL_ANA y ana_desde). null si las filas no la traen.
export function capturaMasNueva(caudales) {
  let mejor = null;
  for (const c of caudales ?? []) {
    if (c?.valor == null || c.umbral_alerta == null) continue;
    const t = tiempo(c.ts_captura);
    if (Number.isFinite(t) && (!mejor || t > tiempo(mejor))) mejor = c.ts_captura;
  }
  return mejor;
}

// El relevo de ANA (latido 'ana', backend/ingesta/relevo_ana.py) lee ANA mientras está al día: la ingesta
// de Railway no la consulta y su latido no dice nada de los ríos.
export const relevoAlDia = (salud) => Boolean(salud?.ana && !salud.ana.viejo);

// Quien anotó que ANA no respondió en su última vuelta (el relevo al día o la ingesta al día, con una falla
// "ana:..."), o null; también null si el relevo al día la leyó sin fallas (la ingesta de Railway que la
// consulta igual no llega a ANA). Es el "ANA no responde" de titular.py _motivo_ana y la falla 'ana' de
// fallasDeSalud: sin esa anotación los textos de ANA atrasada no la culpan ("no llegan datos nuevos de ANA").
export function lectorSinAna(salud) {
  if (!salud) return null;
  const ing = salud.ingesta;
  const relevo = relevoAlDia(salud) ? salud.ana : null;
  if (relevo && !(relevo.fallas ?? []).length) return null;
  return [relevo, ing && !ing.viejo ? ing : null].find((l) => (l?.fallas ?? []).some((f) => f.startsWith("ana:"))) ?? null;
}

// El relevo de ANA dejó de escribir cuando todavía era el que la leía: su latido está viejo y su última
// vuelta no es más de RELEVO_VIEJO_H anterior a lo último que llegó de ANA (`ultimaPais`: la captura más
// nueva del país, como titular.py ana_desde, o la lectura más nueva; sin ninguna, también). Los ríos no se
// actualizan por una falla de SIFEC, no de ANA (titular.py _motivo_ana: "no pudimos leer los datos de ANA").
// Un relevo que se dejó de usar hace tiempo no cuenta.
export function relevoDetenido(salud, ultimaPais) {
  const r = salud?.ana;
  const t = tiempo(r?.ts);
  if (!r?.viejo || !Number.isFinite(t)) return false;
  const u = tiempo(ultimaPais);
  return !Number.isFinite(u) || t >= u - RELEVO_VIEJO_H * HORA_MS;
}

// Estación de nivel bajo (vaciante): su nivel de emergencia queda por debajo del de alerta (Enapu en
// Loreto: 106 y 105). Vigila que el río no baje: no dice nada de una crecida (la app: Rios.deNivelBajo).
export const deNivelBajo = (c) =>
  c?.umbral_alerta != null && c?.umbral_emergencia != null && Number(c.umbral_emergencia) < Number(c.umbral_alerta);

// Ríos de ANA de `depto` en caudal_actual: estaciones con nivel de alerta de crecida (conocidos), con
// lectura de las últimas 3 h (medidos) y con lectura dentro de la ventana del semáforo (conDato: 30 h, o
// 3 h con ANA atrasada; la cobertura de la app, Rios.coberturaAna), y la lectura más nueva de esas
// estaciones (ultima). Las de nivel bajo no cuentan en ninguna: `bajas` dice cuántas de ellas midieron
// en la ventana (con conDato en 0, la zona "solo tiene nivel de alerta por río bajo": lib/zonaAhora.js).
// `bajasConocidas` y `ultimaBajas`: las de nivel bajo con o sin lectura y la más nueva de ellas; sin
// ninguna medida en la ventana, ANA no envía (lib/zonaAhora.js riosZona "ana_sin_datos"; titular.py
// cuenta su lectura en ana_deptos), no es una zona sin estaciones.
export function coberturaRios(caudales, depto, { ahora = Date.now(), atrasada = false } = {}) {
  const ventana = (atrasada ? VENTANA_MEDIDOS_H : VENTANA_CON_DATO_H) * HORA_MS;
  const conocidos = new Set();
  const medidos = new Set();
  const conDato = new Set();
  const bajas = new Set();
  const bajasConocidas = new Set();
  const deCrecida = [];
  const deBajas = [];
  for (const c of caudales ?? []) {
    if (!depto || c?.umbral_alerta == null || !mismoDepto(c.departamento, depto)) continue;
    const clave = `${c.estacion}|${c.rio ?? ""}`;
    const bajo = deNivelBajo(c);
    if (!bajo) {
      conocidos.add(clave);
      deCrecida.push(c);
    } else {
      bajasConocidas.add(clave);
      deBajas.push(c);
    }
    if (c.valor == null) continue;
    const edad = ahora - tiempo(momentoLectura(c));
    if (!Number.isFinite(edad)) continue;
    if (bajo) {
      if (edad <= ventana) bajas.add(clave);
      continue;
    }
    if (edad <= VENTANA_MEDIDOS_H * HORA_MS) medidos.add(clave);
    if (edad <= ventana) conDato.add(clave);
  }
  return {
    conocidos: conocidos.size,
    medidos: medidos.size,
    conDato: conDato.size,
    bajas: bajas.size,
    ultima: lecturaMasNueva(deCrecida, { depto, conUmbral: true }),
    bajasConocidas: bajasConocidas.size,
    ultimaBajas: lecturaMasNueva(deBajas, { depto, conUmbral: true }),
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
  hidrometria: { fuente: "SENAMHI", texto: "la red hidrométrica de SENAMHI", cola: "las lecturas pueden estar atrasadas" },
};

// "desde las 14:05" si se sabe desde cuándo falla; si no, "en su última revisión (hoy 19:48)", con el día
// como la app (Tiempo.diaHora): "(ayer 19:48)", "(14 dic 19:48)". Sin `conDia`, "(19:48)".
const cuandoFalla = (s, hoy, conDia = false) => {
  if (s.desde) return desdeCuando(s.desde, hoy);
  if (!s.ts) return "en su última revisión";
  return `en su última revisión (${conDia ? momentoPeru(s.ts, hoy) : horaPeru(s.ts, hoy)})`;
};
const conCola = (texto, cola) => (cola ? `${texto}: ${cola}.` : `${texto}.`);

// Lo que se dice cuando el lector de `servicio` falla (lectorFalla), como la app (Salud.textoFalla): "SIFEC
// no pudo leer el pronóstico de SENAMHI desde las 08:00." ("no revisa" con la tarea detenida; los avisos y
// los avisos hidrológicos dicen además qué puede faltar). null si no falla o sin latido. `conDia`: la hora
// de la última revisión con el día, "(hoy 19:48)" (cuandoFalla).
export function textoFalla(salud, servicio, { hoy = fechaPeru(), conDia = false } = {}) {
  if (!lectorFalla(salud, servicio)) return null;
  const s = salud[servicio];
  const q = QUE_LEE[servicio];
  return conCola(`SIFEC ${s.viejo ? "no revisa" : "no pudo leer"} ${q?.texto ?? servicio} ${cuandoFalla(s, hoy, conDia)}`, q?.cola);
}

// Qué no se pudo leer, en palabras: [{ servicio, codigo, fuente, texto, ts, desde }], lo más grave
// primero. `anaUltima`: la lectura de ANA más nueva del país; `anaCaptura`: cuándo llegó lo último de ANA
// (capturaMasNueva; null si no se sabe); `atrasada`: anaAtrasada(...); `conDia`, como en textoFalla. Los
// ríos de ANA (servicio 'ingesta'): 'ana' si ANA no respondió ("ANA no respondió ..."), 'relevo' si se
// detuvo el relevo que la leía ("SIFEC no actualiza los ríos de ANA desde..."; la hora es la de lo último
// que llegó, como titular.py ana_desde) y 'viejo' si se detuvo la ingesta sin relevo. Con el relevo, la
// ingesta detenida solo atrasa la lluvia de 24 h ('lluvia24h', como cuando SENAMHI no responde).
// `ahora` (milisegundos): con él, un corte largo de ANA (anaCorteLargo) va como 'ana' con `larga` y el texto
// de textoCorteLargo ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), sin decir de quién es la
// falla; sin él, siempre el de una vuelta que falló.
export function fallasDeSalud(salud, { anaUltima = null, anaCaptura = null, atrasada = false, hoy = fechaPeru(), conDia = false, ahora = null } = {}) {
  if (!salud) return [];
  const out = [];
  const agregar = (servicio, codigo, texto, extra = {}) =>
    out.push({ servicio, codigo, fuente: QUE_LEE[servicio]?.fuente ?? "SIFEC", texto, ts: salud[servicio]?.ts ?? null, desde: salud[servicio]?.desde ?? null, ...extra });
  const relevo = salud.ana;
  // lo último que llegó de ANA (titular.py ana_desde: la captura, o la lectura si no se sabe)
  const llegoAna = anaCaptura ?? anaUltima;
  const relevoParado = relevoDetenido(salud, llegoAna);
  const conRelevo = relevoAlDia(salud) || relevoParado;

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
  } else if (viejos.length === 1 && viejos[0] === "ingesta" && conRelevo) {
    // los ríos los lee el relevo: lo que deja de llegar es la lluvia de 24 h de SENAMHI
    agregar("ingesta", "lluvia24h", `SIFEC no actualiza la lluvia de las últimas 24 h ${desdeCuando(salud.ingesta.ts, hoy)}.`, { fuente: "SIFEC" });
  } else if (viejos.length === 1) {
    const s = viejos[0];
    const q = QUE_LEE[s];
    const verbo = s === "avisos" || s === "rios" || s === "pronostico" ? "revisa" : "actualiza";
    agregar(s, "viejo", conCola(`SIFEC no ${verbo} ${q.texto} ${desdeCuando(salud[s].ts, hoy)}`, q.cola), { fuente: "SIFEC" });
  }

  // ANA (titular.py _motivo_ana): con el relevo detenido la falla es de SIFEC; si no, ANA no respondió si
  // quien la leyó en su última vuelta (el relevo al día o la ingesta) lo anotó, salvo que el relevo al día
  // la haya leído sin fallas (la ingesta de Railway que la consulta igual no llega a ANA)
  const ing = salud.ingesta;
  const lectorAna = lectorSinAna(salud);
  if (atrasada && relevoParado) {
    const desde = llegoAna ?? relevo.ts;
    agregar("ingesta", "relevo", `SIFEC no actualiza los ríos de ANA ${desdeCuando(desde, hoy)}.`, { fuente: "SIFEC", ts: relevo.ts, desde });
  } else if (atrasada && lectorAna) {
    const larga = ahora != null && anaCorteLargo(anaUltima, ahora);
    agregar(
      "ingesta",
      "ana",
      larga
        ? textoCorteLargo(anaUltima, hoy)
        : anaUltima
          ? `ANA no respondió en la última actualización: la medición más nueva de sus ríos es ${deCuando(anaUltima, hoy)}.`
          : "ANA no respondió en la última actualización: los ríos pueden estar atrasados.",
      { fuente: "ANA", ts: lectorAna.ts, desde: lectorAna.desde, ...(larga ? { larga: true } : {}) }
    );
  }
  if (ing && !ing.viejo) {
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
      agregar("avisos", "avisos", conCola(`SIFEC no pudo leer los avisos de SENAMHI ${cuandoFalla(avisos, hoy, conDia)}`, QUE_LEE.avisos.cola));
    }
    if (avisos.fallas.includes("lluvia24h")) {
      agregar("avisos", "aviso24h", `SIFEC no pudo leer el aviso de SENAMHI de lluvia para las próximas 24 h ${cuandoFalla(avisos, hoy, conDia)}: puede no mostrarse.`);
    }
  }
  const rios = salud.rios;
  if (rios && !rios.viejo && rios.fallas.some((f) => CRITICAS.rios.includes(f))) {
    agregar("rios", "rios", conCola(`SIFEC no pudo leer los avisos hidrológicos de SENAMHI ${cuandoFalla(rios, hoy, conDia)}`, QUE_LEE.rios.cola));
  }
  const nacional = salud.lluvia_nacional;
  if (nacional && !nacional.viejo && nacional.fallas.includes("umbrales")) {
    agregar("lluvia_nacional", "lluvia_hora", "SENAMHI no respondió en la última consulta de lluvia por estación: la lluvia de la última hora puede estar atrasada.");
  }
  const pron = salud.pronostico;
  if (pron && !pron.viejo && pron.fallas.some((f) => CRITICAS.pronostico.includes(f))) {
    agregar("pronostico", "pronostico", `SIFEC no pudo leer el pronóstico nuevo de SENAMHI ${cuandoFalla(pron, hoy, conDia)}.`);
  }
  return out;
}
