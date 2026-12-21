// Fechas y horas siempre en hora de Perú (no la del dispositivo: un celular con otra
// zona horaria mostraría las horas corridas). Un solo estilo de fecha en toda la web: "14 set",
// con el año solo cuando no es el año en curso ("30 dic 2025"); las funciones que reciben `hoy`
// ("AAAA-MM-DD") lo usan para decidirlo (así las pruebas no dependen del reloj).
const PERU = "America/Lima";
const DIA_MS = 86_400_000;

export const MESES = [
  "enero", "febrero", "marzo", "abril", "mayo", "junio",
  "julio", "agosto", "setiembre", "octubre", "noviembre", "diciembre",
];
export const MESES_CORTOS = ["ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "set", "oct", "nov", "dic"];

// "AAAA-MM-DD" de hoy (o de una fecha) en Perú.
export function fechaPeru(d = new Date()) {
  return new Date(d).toLocaleDateString("en-CA", { timeZone: PERU });
}

// "AAAA-MM-DD" más n días (fechas de Perú, sin horario de verano).
const masDias = (iso, n) => fechaPeru(Date.parse(`${iso}T12:00:00-05:00`) + n * DIA_MS);

// " 2025" si la fecha "AAAA-MM-DD" no es del año de `hoy`; "" si lo es.
export function sufijoAnio(iso, hoy = fechaPeru()) {
  const anio = String(iso ?? "").slice(0, 4);
  return /^\d{4}$/.test(anio) && anio !== String(hoy).slice(0, 4) ? ` ${anio}` : "";
}

// "14 set" ("14 set 2025" si es de otro año).
function diaMes(iso, hoy) {
  const [, m, d] = iso.split("-").map(Number);
  return `${d} ${MESES_CORTOS[m - 1]}${sufijoAnio(iso, hoy)}`;
}

// "14:05" si es de hoy; "21 set 14:05" si es de otro día ("21 set 2025 14:05" si es de otro año).
export function horaPeru(fecha, hoy = fechaPeru()) {
  const d = new Date(fecha);
  const hhmm = hhmmPeru(d);
  const iso = fechaPeru(d);
  if (iso === hoy) return hhmm;
  return `${diaMes(iso, hoy)} ${hhmm}`;
}

// "AAAA-MM-DD" -> "hoy", "ayer" o "14 set" ("14 set 2025" si es de otro año; fechas que ya vienen
// en hora de Perú).
export function diaLegible(iso, hoy = fechaPeru()) {
  if (!iso) return "";
  if (iso === hoy) return "hoy";
  if (iso === masDias(hoy, -1)) return "ayer";
  return diaMes(iso, hoy);
}

// "hoy 13:00", "mañana 13:00" o "24 set 23:59" (inicio y fin de un aviso).
export function momentoPeru(fecha, hoy = fechaPeru()) {
  const d = new Date(fecha);
  const iso = fechaPeru(d);
  const dia = iso === masDias(hoy, 1) ? "mañana" : diaLegible(iso, hoy);
  return `${dia} ${hhmmPeru(d)}`;
}

// Fecha "AAAA-MM-DD" y hora "HH:MM" de Perú (lecturas de ANA: lectura_caudal.fecha y .hora) -> ISO
// en UTC. null si falta la fecha o no se entiende.
export function isoPeru(fecha, hora = "00:00") {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(String(fecha ?? ""))) return null;
  const m = /^(\d{1,2}):(\d{2})/.exec(String(hora ?? "00:00")) ?? [null, "0", "00"];
  const t = Date.parse(`${fecha}T${m[1].padStart(2, "0")}:${m[2]}:00-05:00`);
  return Number.isFinite(t) ? new Date(t).toISOString() : null;
}

// Cuándo fue algo, para meterlo en una frase: "las 18:09" (hoy), "ayer a las 18:09" u "el 1 dic"
// (antes de ayer la hora sobra). La una lleva artículo singular: "la 01:05". Las dos de abajo le
// ponen la preposición.
function momentoFrase(fecha, hoy) {
  const d = new Date(fecha);
  const iso = fechaPeru(d);
  const hhmm = hhmmPeru(d);
  const las = `${hhmm.startsWith("01:") ? "la" : "las"} ${hhmm}`;
  if (iso === hoy) return las;
  if (iso === masDias(hoy, -1)) return `ayer a ${las}`;
  return `el ${diaMes(iso, hoy)}`;
}
// "desde las 18:09", "desde ayer a las 18:09", "desde el 1 dic"
export const desdeCuando = (fecha, hoy = fechaPeru()) => `desde ${momentoFrase(fecha, hoy)}`;
// "de las 18:09", "de ayer a las 18:09", "del 1 dic"
export const deCuando = (fecha, hoy = fechaPeru()) => `de ${momentoFrase(fecha, hoy)}`.replace(/^de el /, "del ");

// Horas enteras desde una fecha (para avisar de datos desactualizados).
export function horasDesde(fecha) {
  return Math.floor((Date.now() - new Date(fecha).getTime()) / 3_600_000);
}

// Días enteros desde una fecha "AAAA-MM-DD".
export function diasDesde(iso) {
  return Math.floor((Date.parse(fechaPeru()) - Date.parse(iso)) / DIA_MS);
}

export const DIAS = ["domingo", "lunes", "martes", "miércoles", "jueves", "viernes", "sábado"];
export const DIAS_CORTOS = ["dom", "lun", "mar", "mié", "jue", "vie", "sáb"];

// Día de la semana de una fecha "AAAA-MM-DD" de Perú (al mediodía: nunca cae en otro día).
export const diaSemana = (iso) => new Date(`${iso}T12:00:00-05:00`).getUTCDay();

// "AAAA-MM-DD" -> "miércoles 23 de setiembre" ("... de setiembre de 2025" si es de otro año)
export function fechaLarga(iso, hoy = fechaPeru()) {
  const [anio, m, d] = iso.split("-").map(Number);
  return `${DIAS[diaSemana(iso)]} ${d} de ${MESES[m - 1]}${sufijoAnio(iso, hoy) ? ` de ${anio}` : ""}`;
}

// "AAAA-MM-DD" -> "mié 23"
export function diaCorto(iso) {
  const d = Number(iso.split("-")[2]);
  return `${DIAS_CORTOS[diaSemana(iso)]} ${d}`;
}

// "AAAA-MM-DD" -> "mié 23 set" ("jue 1 ene 2027" si es de otro año)
export function diaMesCorto(iso, hoy = fechaPeru()) {
  const m = Number(iso.split("-")[1]);
  return `${diaCorto(iso)} ${MESES_CORTOS[m - 1]}${sufijoAnio(iso, hoy)}`;
}

// "13:10" en hora de Perú, siempre sin la fecha.
export function hhmmPeru(fecha) {
  return new Date(fecha).toLocaleTimeString("es-PE", { timeZone: PERU, hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
}

// Milisegundos -> "hace 8 min", "hace 2 h 45 min", "hace 3 días".
export function textoHace(ms) {
  const min = Math.max(0, Math.floor(ms / 60_000));
  if (min < 1) return "hace menos de 1 min";
  if (min < 60) return `hace ${min} min`;
  const h = Math.floor(min / 60);
  if (h >= 48) return `hace ${Math.floor(h / 24)} días`;
  return min % 60 ? `hace ${h} h ${min % 60} min` : `hace ${h} h`;
}
