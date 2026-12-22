// Red hidrométrica de SENAMHI (vista hidro_senamhi_actual; la llena la tarea 'hidrometria' del worker,
// backend/ingesta/hidrometria.py): ~140 estaciones de río con su última lectura de las últimas 48 h, el
// nivel de alerta que les da SENAMHI (normal, amarillo, naranja o rojo), la tendencia frente al día
// anterior, el umbral rojo y la anomalía. Módulo puro (lo prueba hidroSenamhi.test.js con node --test):
// lo único que habla con la base, getHidroSenamhiActual, carga el cliente de Supabase recién cuando se
// llama (como lib/acudir.js).
//
// Lo que estos colores son y lo que no (backend/ingesta/titular.py: NIVELES_HIDRO_SENAMHI, FRESCO_H y
// _marca_senamhi): NO son alertas en ningún lado (la tarea no crea filas en `alerta`). Solo hacen las
// veces de ANA cuando ANA no tiene una lectura fresca: si todas las estaciones de SENAMHI del
// departamento con lectura de las últimas FRESCO_SENAMHI_H horas y con nivel están en normal, los ríos
// se pueden decir normales "según SENAMHI"; si alguna está en amarillo, naranja o rojo, ANA sigue
// faltando y se dice literal lo que marca SENAMHI («SENAMHI marca en rojo su estación Puerto Inca, del
// río Pachitea»), sin decir crecida. nivelSemaforo es solo el color del mapa, nunca un nivel de SIFEC.
//
// fecha_hora es la hora del valor que se muestra o, si valor es null, la de la última lectura (que
// entonces trae solo el nivel de alerta): la frescura se mide con ella, como en titular.py.
import { cached, filas, siExiste } from "./consultaCache.js";
import { licenciaCorta, lista } from "./cauces.js";
import { haversineKm } from "./geo.js";
import { cifra } from "./formato.js";
import { nombreEstacion, nombreRioAna, unidadRio } from "./lenguaje.js";
import { deCuando, fechaPeru, momentoPeru } from "./tiempo.js";
import { claveRio } from "./zonaRio.js";
import { NIVEL_HEX } from "../map/palette.js";
import { ENLACES_SENAMHI } from "../map/enlacesSenamhi.js";

const HORA_MS = 3_600_000;

// Una lectura de hace más de esto ya no dice cómo está el río ahora (titular.py FRESCO_H; el mismo
// umbral que ANA_ATRASADA_H de lib/salud.js).
export const FRESCO_SENAMHI_H = 3;
// Niveles de SENAMHI (hidro_senamhi_actual.nivel_alerta), de menor a mayor (titular.py NIVELES_HIDRO_SENAMHI).
export const NIVELES_SENAMHI = ["normal", "amarillo", "naranja", "rojo"];
// El color del semáforo que toca a cada nivel, solo para pintar el mapa (no es un nivel de SIFEC).
export const SEMAFORO_SENAMHI = { normal: "normal", amarillo: "aviso", naranja: "alerta", rojo: "emergencia" };
// Tendencia frente al día anterior (leyenda del observatorio: A, LA, E, LD y D), en palabras.
export const TENDENCIA_SENAMHI = {
  ascenso: "subiendo",
  ligero_ascenso: "subiendo un poco",
  estable: "estable",
  ligero_descenso: "bajando un poco",
  descenso: "bajando",
};
// La página del observatorio donde SENAMHI publica esta red («Monitoreo hidrológico»; la misma que cita
// backend/connectors/senamhi_hidrometria.py en WEB): la de map/enlacesSenamhi.js.
export const ENLACE_MONITOREO_SENAMHI = ENLACES_SENAMHI.monitoreoHidrologico;
// La línea de la fuente en los popups.
export const FUENTE_RED_HIDRO = "SENAMHI, red hidrométrica";

// Clave de la consulta en la caché (lib/consultaCache.js): un "Reintentar" la olvida con olvidar(clave).
export const CLAVE_HIDRO_SENAMHI = "hidro_senamhi";
export const COLUMNAS_HIDRO_SENAMHI =
  "codigo,estacion,rio,cuenca,departamento,lat,lon,fecha_hora,valor,unidad,umbral_rojo,tendencia,anomalia_pct,nivel_alerta,variable";

// Las estaciones con su última lectura (una fila por estación, ~140: una sola página). Solo lectura;
// caché de 5 min como las demás señales (cached: una sola consulta aunque la pidan el mapa y "Tu zona
// ahora" a la vez; un error no se guarda). [] si la vista aún no existe (migración pendiente), como
// hace siExiste en las demás consultas.
export function getHidroSenamhiActual() {
  return cached(
    CLAVE_HIDRO_SENAMHI,
    async () => {
      const { supabase } = await import("./supabaseClient.js");
      const r = await siExiste(() => filas(supabase.from("hidro_senamhi_actual").select(COLUMNAS_HIDRO_SENAMHI).order("codigo")));
      return r ?? [];
    },
    5 * 60_000
  );
}

// Nombre de una estación de SENAMHI como se lee: 'PUERTO INCA' -> 'Puerto Inca', 'SANTA MARÍA DE NANAY'
// -> 'Santa María de Nanay' (lib/lenguaje.js nombreEstacion, con las palabras menores en minúscula como
// titular.py _nombre_propio).
const MENORES = new Set(["de", "del", "la", "las", "los", "el", "y"]);
export function nombreEstacionSenamhi(nombre) {
  const t = nombreEstacion(String(nombre ?? "").trim());
  return t
    .split(" ")
    .map((p, i) => (i > 0 && MENORES.has(p.toLowerCase()) ? p.toLowerCase() : p))
    .join(" ");
}

// El nivel de SENAMHI de una fila, o null si no trae uno conocido.
const nivelDe = (fila) => {
  const n = String(fila?.nivel_alerta ?? "").trim().toLowerCase();
  return NIVELES_SENAMHI.includes(n) ? n : null;
};

// Lo que marca SENAMHI, literal: 'SENAMHI marca en rojo su estación Puerto Inca, del río Pachitea' (sin
// punto final), 'nivel normal' o 'sin nivel de alerta'. No dice de cuándo es: con fresca en false, quien
// lo muestre dice la hora (el popup del mapa) o no lo usa (el titular solo mira las frescas).
function textoNivel(fila, nivel) {
  if (!nivel) return "sin nivel de alerta";
  if (nivel === "normal") return "nivel normal";
  const nombre = nombreEstacionSenamhi(fila?.estacion);
  const rio = String(fila?.rio ?? "").trim();
  return `SENAMHI marca en ${nivel} ${nombre ? `su estación ${nombre}` : "una estación"}${rio ? `, del río ${rio}` : ""}`;
}

// Estado de una estación para el mapa y los textos (`ahora`: Date, milisegundos o ISO):
//   color          relleno del marcador: el del nivel (map/palette.js NIVEL_HEX) si la lectura es fresca;
//                  si no (o sin nivel), el gris de NIVEL_HEX.sin_dato
//   fresca         fecha_hora de hace FRESCO_SENAMHI_H horas o menos (una hora futura cuenta como fresca,
//                  como en titular.py)
//   edadH          horas desde fecha_hora (null sin fecha)
//   nivelSemaforo  'normal' | 'aviso' | 'alerta' | 'emergencia' del nivel de SENAMHI, aunque la lectura no
//                  sea fresca (null sin nivel): SOLO para el color; para pintar, usar `color`
//   nivel          el nivel de SENAMHI tal cual ('normal' | 'amarillo' | 'naranja' | 'rojo') o null
//   texto          textoNivel: lo que marca SENAMHI, literal
export function estadoHidroSenamhi(fila, ahora = new Date()) {
  const t = Date.parse(fila?.fecha_hora ?? "");
  const ms = new Date(ahora).getTime();
  const edadH = Number.isFinite(t) && Number.isFinite(ms) ? Math.max(0, (ms - t) / HORA_MS) : null;
  const fresca = edadH != null && edadH <= FRESCO_SENAMHI_H;
  const nivel = nivelDe(fila);
  const nivelSemaforo = nivel ? SEMAFORO_SENAMHI[nivel] : null;
  return {
    color: fresca && nivelSemaforo ? NIVEL_HEX[nivelSemaforo] : NIVEL_HEX.sin_dato,
    fresca,
    edadH,
    nivelSemaforo,
    nivel,
    texto: textoNivel(fila, nivel),
  };
}

// Clave comparable de un río: lib/zonaRio.js claveRio (sin tildes, mayúsculas ni puntuación, con sus
// alias) sobre el nombre sin la palabra "Río" delante (lib/lenguaje.js nombreRioAna). Aplicada a una
// clave ya hecha da lo mismo.
const claveDe = (rio) => claveRio(nombreRioAna(rio));
const par = (lat, lon) =>
  lat != null && lon != null && Number.isFinite(Number(lat)) && Number.isFinite(Number(lon)) ? [Number(lat), Number(lon)] : null;
// [lat, lon] de un punto dado como [lat, lon] o { lat, lon } (o { lat, lng }); null si no sirve.
function latLon(punto) {
  if (Array.isArray(punto)) return par(punto[0], punto[1]);
  if (punto && typeof punto === "object") return par(punto.lat, punto.lon ?? punto.lng);
  return null;
}

// Estaciones de SENAMHI de un río, de la más cercana a la más lejana desde `punto`, con `km` (distancia
// en km). `rio`: la clave de lib/zonaRio.js claveRio o el nombre del río (se normalizan igual: "Mashcón",
// "mashcon" y "Río Mashcón" son el mismo). Con punto, solo las que tienen coordenadas y, con maxKm, las
// que quedan a maxKm o menos; sin punto, todas las del río con km null (en el orden en que llegaron).
export function estacionesDelRio(filasHidro = [], rio = "", punto = null, maxKm = null) {
  const clave = claveDe(rio);
  if (!clave) return [];
  const delRio = (filasHidro ?? []).filter((f) => f && claveDe(f.rio) === clave);
  const p = latLon(punto);
  if (!p) return delRio.map((f) => ({ ...f, km: null }));
  const tope = maxKm != null && Number.isFinite(Number(maxKm)) ? Number(maxKm) : Infinity;
  return delRio
    .filter((f) => par(f.lat, f.lon))
    .map((f) => ({ ...f, km: haversineKm(p[0], p[1], Number(f.lat), Number(f.lon)) }))
    .filter((f) => f.km <= tope)
    .sort((a, b) => a.km - b.km);
}

// Un trazo de río (fila de rio_cauce_mapa) sin ninguna estación de medición: ni de ANA (estaciones) ni de
// SENAMHI (estaciones_senamhi). Así se cargan los ríos de algunas ciudades (el Moche para Trujillo, el
// Reque para Chiclayo, el Huatanay para el Cusco): se nombran, y nunca se leen como tranquilos.
export function sinEstacionDeMedicion(fila) {
  if (!fila) return false;
  return !(fila.estaciones ?? []).length && !(fila.estaciones_senamhi ?? []).length;
}

// La frase con que se dice, igual en el mapa y en "Tu zona ahora".
export const NO_TIENE_ESTACION = "no tiene estación de medición";

const nombreTrazo = (fila) => fila?.nombre || cuerpoDeAgua(fila?.rio) || "Este río";

// Tooltip del trazo de un río sin estación: «Río Moche · sin estación de medición».
export const tooltipSinEstacion = (fila) => `${nombreTrazo(fila)} · sin estación de medición`;

// Popup del trazo de un río sin estación (forma de map/markers.js popupHtml): lo nombra, dice que no
// tiene estación de medición y que por eso SIFEC no puede decir cómo está (ni tranquilo ni crecido),
// adónde mirar y de dónde sale el trazo.
export function fichaSinEstacion(fila) {
  const nombre = nombreTrazo(fila);
  const lic = licenciaCorta(fila?.licencia);
  return {
    title: nombre,
    meta: ["Sin estación de medición", fila?.departamento],
    resumen: `${nombre} ${NO_TIENE_ESTACION} (ni de ANA ni de SENAMHI): SIFEC no puede decir si está tranquilo o crecido.`,
    filas: [],
    nota: [
      "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona (capa «Avisos de lluvia de SENAMHI») y lo que digan las autoridades del lugar.",
      fila?.fuente ? `SIFEC dibuja el cauce con el trazo de ${fila.fuente}${lic ? ` (${lic})` : ""}.` : null,
    ],
    enlace: fila?.fuente_url ? { href: fila.fuente_url, texto: "Ver la fuente del trazo" } : null,
  };
}

// Frase de la nota de la capa de ríos por los trazos sin estación: «2 ríos sin estación de medición, en
// gris punteado (Moche y Reque): SIFEC no puede decir cómo están.»; "" si no hay.
export function notaSinEstacion(rios = []) {
  const n = new Set((rios ?? []).filter(Boolean)).size;
  if (!n) return "";
  const uno = n === 1;
  return `${n} ${uno ? "río" : "ríos"} sin estación de medición, en gris punteado (${lista(rios, 3)}): SIFEC no puede decir cómo ${uno ? "está" : "están"}.`;
}

// "Río Pachitea", "Lago Titicaca" o el nombre tal cual si ya dice qué es ("Trasvase Río Maure-Sama-Locumba").
function cuerpoDeAgua(rio) {
  const r = nombreRioAna(rio);
  if (!r) return null;
  if (/^(lago|laguna|trasvase|canal|represa|embalse)\b/i.test(r)) return r;
  return r === "Titicaca" ? "Lago Titicaca" : `Río ${r}`;
}

// "48 % más que su normal histórica" (anomalia_pct: % frente a la normal histórica, solo en las
// estaciones de caudal).
function textoAnomalia(p) {
  const n = Number(p);
  if (!Number.isFinite(n)) return null;
  if (Math.abs(n) < 0.5) return "como su normal histórica";
  return `${cifra(Math.abs(n), 0)} % ${n > 0 ? "más" : "menos"} que su normal histórica`;
}

// Lo que dice el popup de una estación, con la forma de map/markers.js popupHtml ({ title, meta,
// resumen, filas, nota, enlace }): el estado en palabras (con una lectura vieja, de cuándo es y que ya no
// dice cómo está el río), la lectura con su unidad y su hora (o "solo nivel de alerta, hoy 10:00"), la
// tendencia, el umbral rojo, la anomalía, la fuente y el enlace al observatorio.
export function fichaHidroSenamhi(fila, ahora = new Date()) {
  const e = estadoHidroSenamhi(fila, ahora);
  const hoy = fechaPeru(new Date(ahora));
  const nombre = nombreEstacionSenamhi(fila?.estacion) || (fila?.codigo ? `Estación ${fila.codigo}` : "Estación de SENAMHI");
  const cuando = Number.isFinite(Date.parse(fila?.fecha_hora ?? "")) ? momentoPeru(fila.fecha_hora, hoy) : null;
  const u = unidadRio(fila?.unidad);
  const conUnidad = (v) => `${cifra(v, 2)}${u ? ` ${u}` : ""}`;
  const marca = Boolean(e.nivel) && e.nivel !== "normal";
  let resumen;
  if (e.edadH == null) resumen = "SIFEC no sabe de cuándo es la última lectura de esta estación.";
  else if (!e.fresca)
    resumen =
      `Sin datos recientes: la última lectura que tiene SIFEC es ${deCuando(fila.fecha_hora, hoy)} y, con más de ` +
      `${FRESCO_SENAMHI_H} horas, ya no dice cómo está el río ahora.` +
      (marca ? ` Entonces SENAMHI la marcaba en ${e.nivel}.` : e.nivel === "normal" ? " Entonces su nivel era normal." : "");
  else if (marca) resumen = `${e.texto}.`;
  else if (e.nivel === "normal") resumen = "Nivel normal según SENAMHI.";
  else resumen = "SENAMHI no da un nivel de alerta para esta estación.";
  const tendencia = TENDENCIA_SENAMHI[fila?.tendencia];
  return {
    title: nombre,
    meta: ["Estación de SENAMHI", cuerpoDeAgua(fila?.rio), fila?.departamento],
    resumen,
    filas: [
      [
        "Lectura",
        fila?.valor != null ? `${conUnidad(fila.valor)}${cuando ? `, ${cuando}` : ""}` : `solo nivel de alerta${cuando ? `, ${cuando}` : ""}`,
      ],
      ["Tendencia", tendencia ? `${tendencia} (frente al día anterior)` : null],
      ["Umbral rojo", fila?.umbral_rojo != null ? conUnidad(fila.umbral_rojo) : null],
      ["Anomalía", fila?.anomalia_pct != null ? textoAnomalia(fila.anomalia_pct) : null],
    ],
    nota: [
      // con la lectura vieja el disco va en gris: la nota no habla de "el color"
      marca
        ? e.fresca
          ? "Es el color que SENAMHI le da a la estación en su red hidrométrica: no es un aviso hidrológico ni una alerta de SIFEC."
          : "Ese nivel de SENAMHI no es un aviso hidrológico ni una alerta de SIFEC."
        : null,
      `Fuente: ${FUENTE_RED_HIDRO}.`,
    ],
    enlace: { href: ENLACE_MONITOREO_SENAMHI, texto: "Ver el monitoreo hidrológico de SENAMHI" },
  };
}

// Nombre accesible del marcador: "Puerto Inca, río Pachitea: SENAMHI la marca en amarillo" (o "nivel
// normal según SENAMHI", "sin nivel de alerta", "sin datos recientes").
export function etiquetaHidroSenamhi(fila, ahora = new Date()) {
  const e = estadoHidroSenamhi(fila, ahora);
  const nombre = nombreEstacionSenamhi(fila?.estacion) || `Estación ${fila?.codigo ?? ""}`.trim();
  const cuerpo = cuerpoDeAgua(fila?.rio);
  const estado = !e.fresca
    ? "sin datos recientes"
    : !e.nivel
      ? "sin nivel de alerta"
      : e.nivel === "normal"
        ? "nivel normal según SENAMHI"
        : `SENAMHI la marca en ${e.nivel}`;
  return `${nombre}${cuerpo ? `, ${cuerpo.charAt(0).toLowerCase()}${cuerpo.slice(1)}` : ""}: ${estado}`;
}

const rango = (n) => NIVELES_SENAMHI.indexOf(n);
// la más alta primero y, a igual nivel, por nombre (como titular.py)
const porNivel = (xs) =>
  [...xs].sort(
    (a, b) => rango(b.e.nivel) - rango(a.e.nivel) || nombreEstacionSenamhi(a.f.estacion).localeCompare(nombreEstacionSenamhi(b.f.estacion), "es")
  );
// "amarillo o naranja": los niveles de `xs`, de menor a mayor
const colores = (xs) => NIVELES_SENAMHI.filter((c) => xs.some((x) => x.e.nivel === c)).join(" o ");
const estaciones = (n) => `${n} ${n === 1 ? "estación" : "estaciones"}`;

// Nota de la capa del mapa: cuántas estaciones hay, cuántas con datos de las últimas FRESCO_SENAMHI_H
// horas, qué marca SENAMHI en las frescas (como titular.py _marca_senamhi: la más alta primero) y cuáles
// estaban marcadas en una lectura vieja (van en gris). Nunca "todo normal" sin lecturas frescas.
export function notaHidroSenamhi(filasHidro = [], ahora = new Date()) {
  const con = (filasHidro ?? []).filter((f) => f && par(f.lat, f.lon));
  if (!con.length) return "SIFEC no tiene lecturas de la red hidrométrica de SENAMHI de las últimas 48 horas.";
  const todas = con.map((f) => ({ f, e: estadoHidroSenamhi(f, ahora) }));
  const frescas = todas.filter((x) => x.e.fresca);
  const conNivel = frescas.filter((x) => x.e.nivel);
  const marcan = porNivel(conNivel.filter((x) => x.e.nivel !== "normal"));
  const viejas = porNivel(todas.filter((x) => !x.e.fresca && x.e.nivel && x.e.nivel !== "normal"));
  const partes = [`${estaciones(con.length)} en el mapa; ${frescas.length} con datos de las últimas ${FRESCO_SENAMHI_H} horas.`];
  if (marcan.length) {
    const otras = marcan.slice(1);
    partes.push(`${marcan[0].e.texto}${otras.length ? ` (y ${estaciones(otras.length)} más en ${colores(otras)})` : ""}.`);
  } else if (conNivel.length) {
    partes.push(
      conNivel.length === frescas.length
        ? "Las que tienen datos recientes están en nivel normal según SENAMHI."
        : `${conNivel.length} de ellas están en nivel normal según SENAMHI; las demás no traen nivel de alerta.`
    );
  } else if (frescas.length) {
    partes.push("Las que tienen datos recientes no traen nivel de alerta.");
  } else {
    partes.push("Ninguna tiene datos recientes: van en gris.");
  }
  if (viejas.length) {
    const nombres = lista(viejas.map((x) => nombreEstacionSenamhi(x.f.estacion)), 3);
    const una = viejas.length === 1;
    partes.push(`${nombres} ${una ? "estaba" : "estaban"} en ${colores(viejas)} en su última lectura, de hace más de ${FRESCO_SENAMHI_H} horas: ${una ? "va" : "van"} en gris.`);
  }
  partes.push("Los colores son los de SENAMHI: no son avisos ni alertas.");
  return partes.join(" ");
}
