// Lógica pura del histórico por estación (/historico): parámetros de la ruta, rangos, series
// para el gráfico, escala del eje y el CSV. Sin React ni Supabase (node --test).
import { MESES, diaLegible, fechaPeru, hhmmPeru } from "./tiempo.js";
import { claveNombre } from "./zonaRio.js";

export const RANGOS = [
  { id: "24h", label: "24 horas", dias: 1 },
  { id: "7d", label: "7 días", dias: 7 },
  { id: "30d", label: "30 días", dias: 30 },
];
export const RANGO_DEFECTO = "7d";
const DIA_MS = 86_400_000;

// Parámetros de la ruta (?tipo=rio|lluvia&id=...&rio=...&rango=24h|7d|30d) validados.
// `errores` lista lo que faltó o no se entendió; `avisos` lo que se corrigió solo. `vacio`: la ruta
// sin tipo, estación ni río (/historico sola): la página dice una sola cosa (elegir una estación en
// el mapa) en vez de listar lo que falta.
export function validarParametros(search) {
  const q = new URLSearchParams(search ?? "");
  const tipo = q.get("tipo");
  const id = (q.get("id") ?? "").trim();
  const rio = (q.get("rio") ?? "").trim() || null;
  const rangoPedido = q.get("rango");
  const errores = [];
  const avisos = [];
  if (tipo !== "rio" && tipo !== "lluvia") errores.push("Falta decir qué histórico quieres ver: de un río o de la lluvia de una estación.");
  if (!id) errores.push("Falta la estación.");
  if (id.length > 80) errores.push("El nombre de la estación es demasiado largo.");
  let rango = RANGO_DEFECTO;
  if (rangoPedido && RANGOS.some((r) => r.id === rangoPedido)) rango = rangoPedido;
  else if (rangoPedido) avisos.push("Ese rango no existe: se muestran los últimos 7 días.");
  return { tipo, id, rio, rango, errores, avisos, ok: errores.length === 0, vacio: !tipo && !id && !rio };
}

// Lo escrito sin tildes, con sus mayúsculas: "Mashcón" -> "Mashcon".
const sinTildes = (s) => String(s ?? "").normalize("NFD").replace(/[\u0300-\u036f]/g, "").trim();

// La fila de caudal_actual (`conocidas`) de la estación pedida, sin mirar tildes, mayúsculas ni
// puntuación (lib/zonaRio.js claveNombre): "Mashcón" escrito a mano encuentra la estación "Mashcón" del
// río "Mashcon". null si no está.
export function estacionConocida({ id, rio = null } = {}, conocidas = []) {
  const k = claveNombre(id);
  if (!k) return null;
  const kr = rio ? claveNombre(rio) : null;
  return (conocidas ?? []).find((c) => c && claveNombre(c.estacion) === k && (!kr || claveNombre(c.rio) === kr)) ?? null;
}

// Con qué estación y río consultar lectura_caudal, que compara exacto ("Mashcón" no encuentra
// "Mashcon"): [{ estacion, rio }] sin repetir, a lo más 4 (rio null si no se pidió). Si caudal_actual
// conoce la estación, primero como la escribe ANA y después como vino en la dirección; si no, como vino
// y sin tildes. Las lecturas de todas se juntan con unirLecturas.
export function formasConsulta({ id, rio = null } = {}, conocidas = []) {
  const estacion = String(id ?? "").trim();
  if (!estacion) return [];
  const r = rio ? String(rio).trim() : null;
  const c = estacionConocida({ id: estacion, rio: r }, conocidas);
  const estaciones = c ? [c.estacion, estacion] : [estacion, sinTildes(estacion)];
  const rios = !r ? [null] : c ? [c.rio ?? r, r] : [r, sinTildes(r)];
  const out = [];
  const vistas = new Set();
  for (const e of estaciones)
    for (const x of rios) {
      const clave = `${e}|${x ?? ""}`;
      if (!e || vistas.has(clave)) continue;
      vistas.add(clave);
      out.push({ estacion: e, rio: x });
    }
  return out;
}

const momentoFila = (f) => `${f?.fecha ?? ""} ${String(f?.hora ?? "").slice(0, 5)}`;

// Las lecturas de las consultas de formasConsulta en una sola lista, sin repetir una fecha y hora, de
// la más vieja a la más nueva.
export function unirLecturas(partes = []) {
  const porMomento = new Map();
  for (const filas of partes ?? []) for (const f of filas ?? []) if (f && !porMomento.has(momentoFila(f))) porMomento.set(momentoFila(f), f);
  return [...porMomento.values()].sort((a, b) => momentoFila(a).localeCompare(momentoFila(b)));
}

// La primera lectura guardada entre varias ({ fecha, hora } o null): la más vieja, o null.
export function primeraLectura(lecturas = []) {
  const con = (lecturas ?? []).filter((f) => f?.fecha);
  return con.length ? con.reduce((a, b) => (momentoFila(b) < momentoFila(a) ? b : a)) : null;
}

// El h1 de la página: "Histórico: río Mashcón", "Histórico: estación 472A0D2E" o, con el nombre de la
// estación de lluvia ya leído (`nombre`), "Histórico: Weberbauer". Sin parámetros válidos, "Histórico
// por estación". Lo usa también el marco que se ve mientras baja la página (lib/rutas.js).
export function tituloHistorico(q, nombre = null) {
  if (!q?.ok) return "Histórico por estación";
  if (q.tipo === "rio") return `Histórico: ${q.rio ? `río ${q.rio}` : q.id}`;
  return `Histórico: ${nombre || `estación ${q.id}`}`;
}

// Desde cuándo pedir (ISO) para un rango, y la fecha de Perú "AAAA-MM-DD" para lectura_caudal.
export function desdeRango(rango, ahora = Date.now()) {
  const dias = RANGOS.find((r) => r.id === rango)?.dias ?? 7;
  const ms = ahora - dias * DIA_MS;
  return { ms, iso: new Date(ms).toISOString(), fecha: fechaPeru(new Date(ms)) };
}

// Fila de lectura_caudal (fecha de Perú + "HH:MM") -> instante en ms.
export const instanteCaudal = (f) => Date.parse(`${f.fecha}T${(f.hora ?? "00:00").slice(0, 5)}:00-05:00`);

// Serie del caudal: [{ t, v }] ordenada, solo con valor y dentro del rango; y los umbrales (de la
// última fila que los traiga, o de `actual` si se pasa la fila de caudal_actual).
export function serieCaudal(filas = [], { desdeMs = 0, actual = null } = {}) {
  const puntos = filas
    .filter((f) => f.valor != null)
    .map((f) => ({ t: instanteCaudal(f), v: Number(f.valor), estado: f.estado ?? null }))
    .filter((p) => Number.isFinite(p.t) && p.t >= desdeMs)
    .sort((a, b) => a.t - b.t);
  const conUmbral = [...filas].reverse().find((f) => f.umbral_alerta != null) ?? null;
  const unidad = actual?.unidad ?? filas.find((f) => f.unidad)?.unidad ?? null;
  return {
    puntos,
    unidad,
    umbralAlerta: actual?.umbral_alerta ?? conUmbral?.umbral_alerta ?? null,
    umbralEmergencia: actual?.umbral_emergencia ?? conUmbral?.umbral_emergencia ?? null,
  };
}

// Serie de la lluvia horaria: [{ t, mm, temp }] ordenada (mm nulo = sin dato, no "no llovió").
export function serieLluvia(filas = [], { desdeMs = 0 } = {}) {
  const puntos = filas
    .map((f) => ({ t: Date.parse(f.medido_en), mm: f.precip_mm == null ? null : Number(f.precip_mm), temp: f.temp_c == null ? null : Number(f.temp_c) }))
    .filter((p) => Number.isFinite(p.t) && p.t >= desdeMs)
    .sort((a, b) => a.t - b.t);
  const conLluvia = puntos.filter((p) => p.mm != null);
  return {
    puntos,
    totalMm: conLluvia.reduce((s, p) => s + p.mm, 0),
    maxMm: conLluvia.length ? Math.max(...conLluvia.map((p) => p.mm)) : null,
    horasConDato: conLluvia.length,
  };
}

// Resumen del caudal: último, máximo y mínimo del rango.
export function resumenCaudal(puntos = []) {
  if (!puntos.length) return null;
  const ultimo = puntos[puntos.length - 1];
  const max = puntos.reduce((m, p) => (p.v > m.v ? p : m), puntos[0]);
  const min = puntos.reduce((m, p) => (p.v < m.v ? p : m), puntos[0]);
  return { ultimo, max, min };
}

// Escala "bonita" del eje Y que cubre los valores (y los umbrales, si hay): {min, max, ticks}.
export function escalaY(valores = [], { desdeCero = true, pasos = 4 } = {}) {
  const v = valores.filter((x) => Number.isFinite(x));
  if (!v.length) return { min: 0, max: 1, ticks: [0, 0.25, 0.5, 0.75, 1] };
  let min = desdeCero ? Math.min(0, ...v) : Math.min(...v);
  let max = Math.max(...v);
  if (max === min) max = min + (min === 0 ? 1 : Math.abs(min) * 0.1);
  const bruto = (max - min) / pasos;
  const pot = 10 ** Math.floor(Math.log10(bruto));
  const paso = [1, 2, 2.5, 5, 10].map((k) => k * pot).find((p) => p >= bruto) ?? 10 * pot;
  min = Math.floor(min / paso) * paso;
  max = Math.ceil(max / paso) * paso;
  const ticks = [];
  for (let y = min; y <= max + paso / 1e6; y += paso) ticks.push(Number(y.toFixed(10)));
  return { min, max, ticks };
}

// Marcas del eje X: una por día (a medianoche de Perú) si el rango es de días; cada 6 h en 24 h.
export function ticksTiempo(desdeMs, hastaMs, rango) {
  const ticks = [];
  if (!(hastaMs > desdeMs)) return ticks;
  const paso = rango === "24h" ? 6 * 3_600_000 : rango === "7d" ? DIA_MS : 5 * DIA_MS;
  // alinear a la hora de Perú (UTC-5)
  const desfase = 5 * 3_600_000;
  let t = Math.ceil((desdeMs - desfase) / paso) * paso + desfase;
  for (; t <= hastaMs; t += paso) ticks.push(t);
  return ticks;
}

// "22 de setiembre de 2026" (fecha de Perú de un instante o de "AAAA-MM-DD")
export function fechaLargaConAnio(x) {
  const iso = typeof x === "string" && /^\d{4}-\d{2}-\d{2}/.test(x) ? x.slice(0, 10) : fechaPeru(new Date(x));
  const [a, m, d] = iso.split("-").map(Number);
  return `${d} de ${MESES[m - 1]} de ${a}`;
}

// "01/12 06:00": fecha y hora de Perú de ancho fijo (día y mes con dos cifras) para las marcas y el
// globo del gráfico: components/GraficoSerie.jsx corta la fecha con slice(0, 5) y la hora con
// slice(6). Antes el día iba sin cero ("1/12 06:00") y el eje de 24 h decía "6:00".
export function horaCorta(ms) {
  const d = new Date(ms);
  const [, m, dd] = fechaPeru(d).split("-");
  return `${dd}/${m} ${hhmmPeru(d)}`;
}

// "hoy 14:00", "ayer 09:00", "13 oct 09:00" (lib/tiempo.js diaLegible, como el resto de la web) para
// los textos y la tabla de la página.
export function momentoCorto(ms, hoy = fechaPeru()) {
  const d = new Date(ms);
  return `${diaLegible(fechaPeru(d), hoy)} ${hhmmPeru(d)}`;
}

// CSV con punto y coma (Excel en español lo abre bien), valores escapados, UTF-8 con BOM.
export function aCsv(columnas, filas) {
  const celda = (v) => {
    if (v == null) return "";
    const s = String(v);
    return /[;"\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  const lineas = [columnas.map((c) => celda(c.titulo)).join(";")];
  for (const f of filas) lineas.push(columnas.map((c) => celda(typeof c.valor === "function" ? c.valor(f) : f[c.valor])).join(";"));
  return `﻿${lineas.join("\r\n")}\r\n`;
}

// Nombre del archivo: "sifec_rio_mashcon_7d.csv".
export function nombreCsv(tipo, id, rango) {
  const limpio = (id ?? "").normalize("NFD").replace(/[̀-ͯ]/g, "").toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^_|_$/g, "");
  return `sifec_${tipo}_${limpio || "estacion"}_${rango}.csv`;
}
