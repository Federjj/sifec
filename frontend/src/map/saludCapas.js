// Lo que la nota de una capa del mapa tiene que decir cuando SIFEC no pudo leer su fuente (módulo
// puro: lo prueba saludCapas.test.js).
//
// El worker escribe en la tabla latido, en cada vuelta de cada tarea, si pudo leer la fuente
// (lib/salud.js). Sin mirarlo, una capa vacía decía "No hay avisos de SENAMHI para hoy." aunque lo
// que fallaba era el lector de SIFEC: en un sistema de alerta es un falso negativo. Aquí se eligen,
// de las fallas de lib/salud.js (los mismos textos que la hoja "Tu zona ahora" y Alertas), las que
// tocan a cada capa:
//   avisos       el lector de avisos de SENAMHI (también el del aviso de lluvia de 24 h)
//   avisosClima  el lector de avisos de SENAMHI, sin el de 24 h (es de lluvia: no toca a los de
//                calor, frío y viento)
//   rio          el lector de avisos hidrológicos de SENAMHI y la lectura de ANA (atrasada o caída: ANA
//                sin responder, el relevo de ANA o la ingesta detenidos)
//   zona         lo mismo que rio más el de avisos (las señales de la zona salen de los tres)
// Con varias tareas caídas a la vez (el worker entero) va un solo texto, el de lib/salud.js.
// El pronóstico usa lib/pronostico.js notaPronostico con lectorFalla (ver layers/pronostico.js).
// La red hidrométrica de SENAMHI (capa hidroSenamhi, latido 'hidrometria') tiene su propia función,
// fallasHidroSenamhi: lib/salud.js no la cuenta entre las fuentes de "Tu zona ahora".
import { anaAtrasada, fallasDeSalud, lectorFalla, lectorSinConfirmar, saludDeLatidos } from "../lib/salud.js";
import { desdeCuando, fechaPeru, horaPeru } from "../lib/tiempo.js";

const FUENTES = {
  avisos: { servicios: ["avisos"], codigos: ["avisos", "aviso24h"] },
  avisosClima: { servicios: ["avisos"], codigos: ["avisos"] },
  rio: { servicios: ["rios", "ingesta"], codigos: ["rios", "ana", "relevo"] },
  zona: { servicios: ["rios", "avisos", "ingesta"], codigos: ["rios", "avisos", "ana", "relevo"] },
};

// Fallas que no impiden leer lo principal de la fuente: con solo estas, "no hay avisos" sigue
// siendo cierto para el resto (el aviso de 24 h se dice aparte). En la red hidrométrica, sin los
// valores de la hora o con un nivel desconocido los niveles de las demás estaciones siguen valiendo.
const MENORES = new Set(["aviso24h", "hidro_valores", "hidro_nivel"]);

// [{ codigo, texto }] de lo que no se pudo leer para la capa `capa` (una clave de FUENTES),
// sin repetir; [] si todo anda bien o si no hay latido (sin latido no se afirma nada).
//   latidos    filas de la tabla latido (lib/queries.js getLatido) o null si no se pudo pedir
//   anaUltima  la lectura de ANA más nueva que tiene la capa (lib/salud.js lecturaMasNueva), para
//              decir de cuándo es el dato si ANA no respondió
export function fallasCapa(latidos, capa, { anaUltima = null, ahora = Date.now() } = {}) {
  const f = FUENTES[capa];
  if (!f || !Array.isArray(latidos) || !latidos.length) return [];
  const salud = saludDeLatidos(latidos, ahora);
  const atrasada = f.servicios.includes("ingesta") && anaAtrasada(salud, anaUltima, ahora);
  const todas = fallasDeSalud(salud, { anaUltima, atrasada, hoy: fechaPeru(ahora), conDia: true });
  const caida = f.servicios.some((s) => salud[s]?.viejo);
  const out = [];
  for (const x of todas) {
    const toca =
      f.codigos.includes(x.codigo) ||
      (x.codigo === "viejo" && f.servicios.includes(x.servicio)) ||
      (x.codigo === "sifec" && caida);
    if (toca && !out.some((o) => o.texto === x.texto)) out.push({ codigo: x.codigo, texto: x.texto });
  }
  return out;
}

// Si alguna de las fallas impide leer lo principal de la fuente (no solo el aviso de 24 h).
export const fallaPrincipal = (fallas = []) => fallas.some((f) => !MENORES.has(f.codigo));

// El lector del pronóstico falló o dejó de correr (lib/salud.js lectorFalla); false sin latido.
export function pronosticoSinLeer(latidos, ahora = Date.now()) {
  if (!Array.isArray(latidos) || !latidos.length) return false;
  return lectorFalla(saludDeLatidos(latidos, ahora), "pronostico");
}

// La nota de la capa seguida de lo que no se pudo leer.
export function notaConFallas(nota, fallas = []) {
  return [nota, ...fallas.map((f) => f.texto)].filter(Boolean).join(" ");
}

// Si no se puede confirmar que el lector de avisos leyó bien en su última vuelta: sin latido (no se
// pudo pedir: null) o sin el de la tarea de avisos (lib/salud.js lectorSinConfirmar).
export function avisosSinConfirmar(latidos, ahora = Date.now()) {
  if (!Array.isArray(latidos)) return true;
  return lectorSinConfirmar(saludDeLatidos(latidos, ahora), "avisos");
}

// Nota de una capa de avisos cuando no hay ninguno para el día elegido: con el lector caído no se
// dice "No hay avisos" (sería un falso negativo), se dice qué falló; sin poder confirmar su última
// revisión (`sinConfirmar`), se dice lo que SIFEC tiene y que no se pudo comprobar. `de` acota de qué
// avisos habla ("de lluvia"): cada capa muestra solo los suyos y no puede decir que no hay ninguno.
export function notaSinAvisos(para, fallas = [], { sinConfirmar = false, de = "" } = {}) {
  if (fallaPrincipal(fallas)) return notaConFallas("", fallas);
  const avisos = de ? `avisos de SENAMHI ${de}` : "avisos de SENAMHI";
  if (sinConfirmar) {
    return notaConFallas(`SIFEC no tiene ${avisos} para ${para}. No se pudo comprobar cuándo los revisó por última vez.`, fallas);
  }
  return notaConFallas(`No hay ${avisos} para ${para}.`, fallas);
}

// Nota de la capa de zonas: si ningún río vigilado tiene señales pero alguna fuente de esas
// señales no se pudo leer, la zona queda "sin revisar", no "sin señales".
export function notaZonasConFallas(nota, { sinSenales = false, fallas = [] } = {}) {
  if (!fallas.length) return nota;
  if (sinSenales && fallaPrincipal(fallas)) {
    return notaConFallas("Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar.", fallas);
  }
  return notaConFallas(nota, fallas);
}

// La nota que devuelve render(): con alguna falla, un objeto { texto, estado: "falla" } para que el
// panel de capas la muestre sin abrir la descripción (LayersPanel.jsx); sin fallas, el texto.
export function notaCapa(texto, fallas = []) {
  return fallas.length ? { texto, estado: "falla" } : texto;
}

// [{ codigo, texto }] de lo que SIFEC no pudo leer de la red hidrométrica de SENAMHI (latido
// 'hidrometria' de backend/ingesta/hidrometria.py); [] si anda bien o si no hay latido (sin latido no
// se afirma nada):
//   sifec          el worker entero no corre (el mismo texto de lib/salud.js)
//   hidro_viejo    la tarea no corre hace más de 3 vueltas: las lecturas pueden estar atrasadas
//   hidro_tablas   faltan las tablas (falla 'migracion'): la capa queda vacía
//   hidro_lista    no se pudo leer la lista de estaciones (falla 'estaciones'): no se guardó nada
//   hidro_valores  sin los valores de la hora (falla 'reporte'): las lecturas nuevas traen solo el
//                  nivel de alerta (menor: los niveles valen)
//   hidro_nivel    un nivel de alerta que SIFEC no conoce (falla 'nivel'): esas estaciones quedan sin
//                  nivel (menor)
export function fallasHidroSenamhi(latidos, { ahora = Date.now() } = {}) {
  if (!Array.isArray(latidos) || !latidos.length) return [];
  const salud = saludDeLatidos(latidos, ahora);
  const s = salud.hidrometria;
  if (!s) return [];
  const hoy = fechaPeru(ahora);
  if (s.viejo) {
    const worker = fallasDeSalud(salud, { hoy, conDia: true }).find((x) => x.codigo === "sifec");
    if (worker) return [{ codigo: "sifec", texto: worker.texto }];
    return [
      {
        codigo: "hidro_viejo",
        texto: s.ts
          ? `SIFEC no actualiza la red hidrométrica de SENAMHI ${desdeCuando(s.ts, hoy)}: las lecturas pueden estar atrasadas.`
          : "SIFEC no está actualizando la red hidrométrica de SENAMHI: las lecturas pueden estar atrasadas.",
      },
    ];
  }
  // "desde las 14:05" si se sabe desde cuándo falla; si no, "en su última revisión (19:48)" (como lib/salud.js)
  const cuando = s.desde ? desdeCuando(s.desde, hoy) : `en su última revisión (${horaPeru(s.ts, hoy)})`;
  const out = [];
  if (s.fallas.includes("migracion")) out.push({ codigo: "hidro_tablas", texto: "SIFEC todavía no guarda la red hidrométrica de SENAMHI." });
  if (s.fallas.includes("estaciones"))
    out.push({ codigo: "hidro_lista", texto: `SIFEC no pudo leer la red hidrométrica de SENAMHI ${cuando}: las lecturas pueden estar atrasadas.` });
  if (s.fallas.includes("reporte"))
    out.push({
      codigo: "hidro_valores",
      texto: `SIFEC no pudo leer los valores de la red hidrométrica de SENAMHI ${cuando}: las lecturas nuevas traen solo el nivel de alerta.`,
    });
  if (s.fallas.includes("nivel"))
    out.push({ codigo: "hidro_nivel", texto: `SIFEC no reconoce el nivel de alerta de algunas estaciones de SENAMHI ${cuando}: quedan sin nivel.` });
  return out;
}
