import { Circle, Minus, OctagonAlert, TriangleAlert } from "lucide-react";
import { claveDepto, mismoDepto } from "./departamento.js";
import { DIAS, deCuando, desdeCuando, diaSemana, fechaPeru } from "./tiempo.js";
import { haversineKm } from "./geo.js";
import { VENTANA_CON_DATO_H, VENTANA_MEDIDOS_H, corteLargoZona } from "./salud.js";
import { SEGUN_TELEFONOS, SEGUN_TELEFONOS_CORTO, deTelefonos } from "./lenguaje.js";
import { CITIES } from "../data/cities.js";

export { claveDepto, mismoDepto };

// Semáforo de alerta: clases de color por nivel (literales para que Tailwind las genere).
//   text   la palabra o el ícono del nivel sobre fondo claro: la tinta (contraste >= 4,5:1)
//   dot, strip, border, softbg  los rellenos del nivel (discos, franjas, bordes y fondos suaves)
export const NIVEL = {
  normal: {
    label: "Normal",
    text: "text-tinta-normal",
    border: "border-nivel-normal/50",
    softbg: "bg-nivel-normal/10",
    dot: "bg-nivel-normal",
    strip: "bg-nivel-normal",
  },
  // Aviso amarillo de SENAMHI (nivel 2) o lluvia medida sobre la referencia de SENAMHI
  // (rótulo "Atentos a la lluvia"): estar atentos.
  aviso: {
    label: "Aviso",
    text: "text-tinta-aviso",
    border: "border-nivel-aviso/70",
    softbg: "bg-nivel-aviso/15",
    dot: "bg-nivel-aviso",
    strip: "bg-nivel-aviso",
  },
  alerta: {
    label: "Alerta",
    text: "text-tinta-alerta",
    border: "border-nivel-alerta/50",
    softbg: "bg-nivel-alerta/10",
    dot: "bg-nivel-alerta",
    strip: "bg-nivel-alerta",
  },
  emergencia: {
    label: "Emergencia",
    text: "text-tinta-emergencia",
    border: "border-nivel-emergencia/50",
    softbg: "bg-nivel-emergencia/10",
    dot: "bg-nivel-emergencia",
    strip: "bg-nivel-emergencia",
  },
  // Sin datos para evaluar (cargando, error, o SIFEC no vigila nada en la zona): nunca
  // se muestra "Normal" en verde por algo que no se midió.
  sin_dato: {
    label: "Sin datos",
    text: "text-tinta-sin_dato",
    border: "border-border",
    // fondo blanco: sobre bg-muted la tinta gris quedaba en 4,43:1 (sobre blanco, 4,83)
    softbg: "bg-card",
    dot: "bg-muted-foreground",
    strip: "bg-muted-foreground/40",
  },
};

// ---------------------------------------------------------------------------------------------
// Contrato de los niveles por departamento: el contrato 5 de backend/ingesta/titular.py
// (COBERTURA_ENTERA, _llega_entero y _nivel_efectivo), el mismo del titular, del push y de la app
// Android (dominio/Alertas.kt). Una fila con punto o con área cuenta con su nivel entero en su
// departamento si llega a la ciudad de referencia (en_capital), si es un aviso de SENAMHI por lluvias
// que cubre al menos COBERTURA_ENTERA de las estaciones de lluvia del departamento (cobertura, de 0 a
// 1), o si no se sabe ninguna de las dos cosas: las filas de antes de esas columnas (o una consulta sin
// ellas) cuentan como siempre, con su nivel entero.
// ---------------------------------------------------------------------------------------------
export const COBERTURA_ENTERA = 0.25;

// Color oficial de un aviso de SENAMHI por su nivel: amarillo = aviso, naranja = alerta, rojo = emergencia.
export const COLOR_AVISO = { aviso: "amarillo", alerta: "naranja", emergencia: "rojo" };

// Orden de los niveles, de menos a más; lo que no es un nivel conocido vale como "sin_dato" (0).
const ORDEN = ["sin_dato", "normal", "aviso", "alerta", "emergencia"];
export const ordenNivel = (nivel) => Math.max(0, ORDEN.indexOf(nivel));
// el más alto de dos niveles; a igual nivel, el primero (como max() del titular)
const mayor = (a, b) => (ordenNivel(b) > ordenNivel(a) ? b : a);

// cobertura como número; null si no viene o no se entiende
const comoCobertura = (v) => (v == null || v === "" || !Number.isFinite(Number(v)) ? null : Number(v));

// Si la fila `a` (de alerta_actual o de la tabla alerta) cuenta con su nivel entero en su departamento.
export function llegaEntero(a) {
  const enCapital = a?.en_capital ?? null;
  const cobertura = comoCobertura(a?.cobertura);
  if (enCapital === true) return true;
  if (a?.tipo === "aviso" && cobertura != null && cobertura >= COBERTURA_ENTERA) return true;
  return enCapital == null && cobertura == null;
}

// Nivel con el que una fila de alerta cuenta en el semáforo de su departamento:
// - la lluvia medida (una estación que pasó la referencia de SENAMHI; no es aviso oficial) es siempre
//   "aviso", venga como venga de la BD;
// - un río muy bajo (tipo nivel_bajo, vaciante de ANA) también, aunque ANA lo publique como alerta o
//   emergencia: no es una crecida ni pide alejarse de la orilla;
// - un aviso de SENAMHI (por lluvias, 'aviso', o hidrológico, 'aviso_hidro') o un río de ANA ('caudal')
//   en alerta o emergencia que no llega entero al departamento (llegaEntero) cuenta como "aviso": un
//   aviso provincial no vuelve emergencia todo el departamento;
// - lo demás cuenta con su nivel.
// La misma regla en la página Alertas (lib/alertas.js nivelDe), en el titular y el push del worker y en
// la app Android.
export function nivelEfectivo(a) {
  if (a.tipo === "lluvia" || a.tipo === "nivel_bajo") return "aviso";
  if (
    (a.tipo === "aviso" || a.tipo === "aviso_hidro" || a.tipo === "caudal") &&
    (a.nivel === "alerta" || a.nivel === "emergencia") &&
    !llegaEntero(a)
  )
    return "aviso";
  return a.nivel;
}

// Ícono de cada nivel (la insignia de nivel y la tarjeta "Tu zona ahora"): la forma también dice el
// nivel, no solo el color.
export const ICONO = {
  normal: Circle,
  aviso: TriangleAlert,
  alerta: TriangleAlert,
  emergencia: OctagonAlert,
  sin_dato: Minus,
};

// El nivel efectivo más alto de las alertas vigentes; "normal" sin ninguna.
export function nivelDeAlertas(alertas) {
  if (alertas.some((a) => nivelEfectivo(a) === "emergencia")) return "emergencia";
  if (alertas.some((a) => nivelEfectivo(a) === "alerta")) return "alerta";
  if (alertas.some((a) => nivelEfectivo(a) === "aviso")) return "aviso";
  return "normal";
}

const n = (k, uno, varios) => `${k} ${k === 1 ? uno : varios}`;
// "A", "A y B", "A, B y C"
const listaY = (xs) => (xs.length > 1 ? `${xs.slice(0, -1).join(", ")} y ${xs[xs.length - 1]}` : xs[0] ?? "");
const TIPOS_CONOCIDOS = ["aviso", "aviso_hidro", "caudal", "nivel_bajo", "lluvia"];

// Cuántas alertas y avisos oficiales hay (alertas_oficiales del titular): una por río, pero un aviso de
// SENAMHI (por lluvias o hidrológico) llega en varias filas (una por departamento y, desde el modelo
// por zona, una por nivel de sus áreas), así que cada aviso se cuenta una sola vez. La lluvia medida
// sobre la referencia no cuenta: no es un aviso oficial (y en temporada serían decenas).
const contar = (lista) =>
  lista.filter((a) => a.tipo !== "aviso" && a.tipo !== "aviso_hidro" && a.tipo !== "lluvia").length +
  new Set(lista.filter((a) => a.tipo === "aviso").map((a) => a.referencia)).size +
  new Set(lista.filter((a) => a.tipo === "aviso_hidro").map((a) => a.referencia)).size;

// --- Avisos hidrológicos (tipo 'aviso_hidro', backend/ingesta/rios.py) ---------------------------
// Su color oficial es el de su detalle ("SENAMHI emitió un aviso hidrológico rojo ..."): rios.py escribe
// con nivel "aviso" los que no dicen si el río crece o baja, de cualquier color (el amarillo desde el
// 22-12-2026), así que su nivel no es su color. Sin color en el detalle, el del nivel (titular.py _color_hidro).
const COLOR_DETALLE = /aviso hidrol[oó]gico (amarillo|naranja|rojo)\b/i;
export const SIN_SENTIDO = "no indica si es crecida o descenso";
export function colorHidro(a) {
  const m = COLOR_DETALLE.exec(a?.detalle ?? "");
  return m ? m[1].toLowerCase() : COLOR_AVISO[a?.nivel] ?? a?.nivel ?? null;
}
// el aviso no dice si el río crece o baja (rios.py lo deja en "aviso", sea del color que sea)
export const sinSentido = (a) => String(a?.detalle ?? "").toLowerCase().includes(SIN_SENTIDO);

// El río que nombra un aviso hidrológico, de su detalle o su referencia, como nombre propio
// (titular.py _RIO y _nombre_rio): "... por crecida del río PACHITEA (estación ..." -> "Pachitea",
// "SANTA EULALIA DE LA SIERRA" -> "Santa Eulalia de la Sierra". El nombre empieza con una letra: "de
// un río (estación Mashcón)" no nombra ningún río. null si no nombra ninguno.
const RIO = /\bR[IÍ]O\s+(\p{L}.*?)(?:\s+[-–—]|\s*[,;:()]|\s+EN\s|\s+ESTACI|\s+HASTA\s|\.\s|\.$|$)/iu;
const MENORES = new Set(["de", "del", "la", "las", "los", "el", "y"]);
const nombrePropio = (t) =>
  t
    .toLowerCase()
    .split(/\s+/)
    .filter(Boolean)
    .map((p, k) => (k && MENORES.has(p) ? p : p.charAt(0).toUpperCase() + p.slice(1)))
    .join(" ");
export function rioDeHidro(a) {
  for (const texto of [a?.detalle, a?.referencia]) {
    const nombre = RIO.exec(texto ?? "")?.[1]?.trim();
    if (nombre && nombre.length > 1 && nombre.length <= 40) return nombrePropio(nombre);
  }
  return null;
}

// "Chilete (Jequetepeque)" -> ["Chilete", "Jequetepeque"]; sin paréntesis, [referencia, null].
function estacionRio(referencia) {
  const m = /^\s*(.+?)\s*\(([^()]+)\)\s*$/.exec(referencia ?? "");
  return m ? [m[1], m[2].trim()] : [String(referencia ?? "").trim(), null];
}

// { km, ciudad } de una fila con punto (lat, lon) a la ciudad de referencia de `depto` (data/cities.js:
// las mismas de CIUDAD_REFERENCIA del worker), para decir "a 120 km de Pucallpa"; {} sin punto.
export function distanciaCiudad(depto, fila) {
  const k = claveDepto(depto);
  const c = k ? CITIES.find((x) => claveDepto(x.depto) === k) : null;
  if (!c || fila?.lat == null || fila?.lon == null) return {};
  const lat = Number(fila.lat);
  const lon = Number(fila.lon);
  if (!Number.isFinite(lat) || !Number.isFinite(lon)) return {};
  return { km: Math.round(haversineKm(lat, lon, c.lat, c.lon)), ciudad: c.name };
}

// "a 120 km de Pucallpa" o, sin distancia, "en otra parte de Ucayali"
const lejos = (x, d) => (x.km != null && x.ciudad ? `a ${x.km} km de ${x.ciudad}` : `en otra parte de ${d}`);

// Los avisos de SENAMHI de `tipo` ('aviso' por lluvias o 'aviso_hidro') entre `alertas`, uno por
// referencia (titular.py _agrupar): con las filas de un departamento, lo que el aviso es en él.
//   nivel          el nivel oficial más alto (con su detalle, su cobertura y su en_capital)
//   nivelEfectivo  el más alto con el que cuenta (nivelEfectivo)
//   color          el color oficial ("rojo"); en un hidrológico, el de su detalle (colorHidro)
//   parcial        el nivel oficial es mayor que el que cuenta: llega solo a una parte del departamento
//   zonas          los departamentos de sus filas; zonasPico, los de las filas de su nivel oficial más alto
//   cobertura, enCapital  los de la fila del nivel oficial más alto (null si no se saben)
//   rio, sinSentido, km, ciudad  solo los hidrológicos: el río que nombra, si no dice si crece o baja
//                  y, si llega solo a una parte, a cuántos km de la ciudad de referencia está su estación
// En orden de referencia, como el titular.
export function agruparAvisos(alertas = [], tipo = "aviso") {
  const grupos = new Map();
  for (const a of alertas) {
    if (a?.tipo !== tipo) continue;
    const ref = a.referencia ?? "";
    const efectivo = nivelEfectivo(a);
    const g = grupos.get(ref);
    if (!g) {
      grupos.set(ref, { tipo, referencia: ref, nivel: a.nivel, nivelEfectivo: efectivo, detalle: a.detalle ?? null, fila: a, filas: [a] });
      continue;
    }
    g.filas.push(a);
    if (ordenNivel(a.nivel) > ordenNivel(g.nivel)) Object.assign(g, { nivel: a.nivel, detalle: a.detalle ?? null, fila: a });
    g.nivelEfectivo = mayor(g.nivelEfectivo, efectivo);
  }
  const zonasDe = (filas) => [...new Set(filas.map((f) => f.zona).filter(Boolean))];
  return [...grupos.keys()]
    .sort((x, y) => (x < y ? -1 : x > y ? 1 : 0))
    .map((ref) => {
      const { fila, filas, ...g } = grupos.get(ref);
      const salida = {
        ...g,
        color: COLOR_AVISO[g.nivel] ?? g.nivel,
        parcial: ordenNivel(g.nivel) > ordenNivel(g.nivelEfectivo),
        zonas: zonasDe(filas),
        zonasPico: zonasDe(filas.filter((f) => f.nivel === g.nivel)),
        cobertura: comoCobertura(fila.cobertura),
        enCapital: fila.en_capital ?? null,
      };
      if (tipo === "aviso_hidro") {
        salida.color = colorHidro(fila);
        salida.rio = rioDeHidro(fila);
        if (sinSentido(fila)) salida.sinSentido = true;
        if (salida.parcial) Object.assign(salida, distanciaCiudad(fila.zona, fila));
      }
      return salida;
    });
}

// Ríos de ANA que pasaron su nivel de alerta o emergencia (tipo caudal), como rios_crecida del titular:
// { referencia, nivel (el de ANA), nivelEfectivo, parcial, detalle, valor, umbral, zona, lat, lon, enCapital }
// y, si su estación queda lejos de la ciudad de referencia (parcial), estacion, rio, km y ciudad.
export function riosEnCrecida(alertas = []) {
  return alertas
    .filter((a) => a?.tipo === "caudal")
    .map((a) => {
      const efectivo = nivelEfectivo(a);
      const r = {
        referencia: a.referencia,
        nivel: a.nivel,
        nivelEfectivo: efectivo,
        parcial: efectivo !== a.nivel,
        detalle: a.detalle ?? null,
        valor: a.valor ?? null,
        umbral: a.umbral ?? null,
        zona: a.zona ?? null,
        lat: a.lat ?? null,
        lon: a.lon ?? null,
        enCapital: a.en_capital ?? null,
        // la mandaron teléfonos con la app SIFEC (lib/lenguaje.js deTelefonos): solo entonces
        ...(deTelefonos(a) ? { telefonos: true } : {}),
      };
      if (r.parcial) {
        const [estacion, rio] = estacionRio(a.referencia);
        Object.assign(r, { estacion, rio }, distanciaCiudad(a.zona, a));
      }
      return r;
    });
}

// `d` de los textos: el nombre del departamento o, para el resto del país, una función que lo arma con
// los departamentos de lo que se describe
const enDonde = (d, zonas) => (typeof d === "function" ? d(zonas) : d);
const unir = (listas) => [...new Set(listas.flat())];

// Los avisos de SENAMHI por lluvias agrupados (agruparAvisos) en palabras (titular.py _texto_avisos):
// "aviso naranja de SENAMHI por lluvias", "aviso rojo de SENAMHI por lluvias en parte de Arequipa",
// "aviso naranja de SENAMHI por lluvias (rojo en parte de Cajamarca)" o "3 avisos de SENAMHI por
// lluvias (el más alto, rojo)" (", en parte de Cajamarca)" si todos los del color más alto son parciales).
export function textoAvisos(avisos, d) {
  if (!avisos.length) return "";
  if (avisos.length === 1) {
    const [a] = avisos;
    const donde = enDonde(d, a.zonasPico ?? a.zonas ?? []);
    if (!a.parcial) return `aviso ${a.color} de SENAMHI por lluvias`;
    if (a.nivelEfectivo === "aviso") return `aviso ${a.color} de SENAMHI por lluvias en parte de ${donde}`;
    return `aviso ${COLOR_AVISO[a.nivelEfectivo]} de SENAMHI por lluvias (${a.color} en parte de ${donde})`;
  }
  const peor = avisos.reduce((m, a) => mayor(m, a.nivel), avisos[0].nivel);
  const pico = avisos.filter((a) => a.nivel === peor);
  const enParte = pico.every((a) => a.parcial);
  const donde = enParte ? enDonde(d, unir(pico.map((a) => a.zonasPico ?? a.zonas ?? []))) : "";
  return `${avisos.length} avisos de SENAMHI por lluvias (el más alto, ${COLOR_AVISO[peor] ?? peor}${enParte ? `, en parte de ${donde})` : ")"}`;
}

// Los avisos hidrológicos agrupados en palabras (titular.py _texto_hidro): "aviso hidrológico naranja
// de SENAMHI por el río Pachitea", más ", que no dice si el río crece o baja" (corto: " (no dice si
// crece o baja)") y ", a 120 km de Pucallpa" si llega solo a una parte; varios: "2 avisos hidrológicos
// de SENAMHI (el más alto, rojo)", con la nota que compartan los del color más alto.
const COLORES = ["amarillo", "naranja", "rojo"];
export function textoHidro(hidro, d, { corto = false } = {}) {
  if (!hidro.length) return "";
  if (hidro.length === 1) {
    const [h] = hidro;
    let t = `aviso hidrológico ${h.color} de SENAMHI${h.rio ? ` por el río ${h.rio}` : ""}`;
    if (h.sinSentido) t += corto ? " (no dice si crece o baja)" : ", que no dice si el río crece o baja";
    return t + (h.parcial ? `, ${lejos(h, enDonde(d, h.zonas ?? []))}` : "");
  }
  const peor = hidro.reduce((m, h) => (COLORES.indexOf(h.color) > COLORES.indexOf(m) ? h.color : m), hidro[0].color);
  const deEse = hidro.filter((h) => h.color === peor);
  let nota = "";
  if (deEse.every((h) => h.parcial)) nota = `, en parte de ${enDonde(d, unir(deEse.map((h) => h.zonas ?? [])))}`;
  else if (deEse.every((h) => h.sinSentido)) nota = ", sin decir si el río crece o baja";
  return `${hidro.length} avisos hidrológicos de SENAMHI (el más alto, ${peor}${nota})`;
}

// "según ANA" o, si alguno de los ríos (o filas de alerta) llegó desde teléfonos con la app SIFEC, quién leyó
// la lectura (titular.py _segun): en la duda, no se dice que SIFEC los leyó de ANA.
const segun = (rios, corto = false) => (rios.some(deTelefonos) ? (corto ? SEGUN_TELEFONOS_CORTO : SEGUN_TELEFONOS) : "según ANA");

// Los ríos de ANA en crecida (riosEnCrecida) en palabras (titular.py _textos_rios): por nivel, "2 ríos
// en emergencia según ANA" si llegan enteros, y los lejanos aparte (cuentan como aviso): "río Ucayali en
// alerta según ANA en Requena, a 412 km de Pucallpa" (corto: sin la estación) o "3 ríos en alerta según
// ANA en otras partes de Ucayali". Los que mandaron teléfonos con la app SIFEC: "1 río en alerta según lo
// que teléfonos con la app SIFEC leyeron de ANA"; los lejanos, con la fuente al final ("río Ucayali en
// alerta en Requena, a 412 km de Pucallpa, según lo que..."): delante de la estación se leería que los
// teléfonos estaban ahí.
function textosRios(rios, d, { corto = false } = {}) {
  const partes = [];
  for (const nivel of ["emergencia", "alerta"]) {
    const enteros = rios.filter((r) => r.nivel === nivel && !r.parcial);
    if (enteros.length) partes.push(`${n(enteros.length, "río", "ríos")} en ${nivel} ${segun(enteros, corto)}`);
    const lejanos = rios.filter((r) => r.nivel === nivel && r.parcial);
    const donde = enDonde(d, unir(lejanos.map((r) => (r.zona ? [r.zona] : []))));
    const fuente = segun(lejanos, corto);
    const deAna = fuente === "según ANA";
    if (lejanos.length === 1) {
      const [r] = lejanos;
      const rio = r.rio ? `río ${r.rio}` : "un río";
      const enEstacion = corto ? "" : ` en ${r.estacion || r.referencia}`;
      partes.push(deAna ? `${rio} en ${r.nivel} según ANA${enEstacion}, ${lejos(r, donde)}` : `${rio} en ${r.nivel}${enEstacion}, ${lejos(r, donde)}, ${fuente}`);
    } else if (lejanos.length) {
      partes.push(deAna ? `${lejanos.length} ríos en ${nivel} según ANA en otras partes de ${donde}` : `${lejanos.length} ríos en ${nivel} en otras partes de ${donde}, ${fuente}`);
    }
  }
  return partes;
}

// "Cajamarca", "Cajamarca y Piura" o "3 departamentos" (los textos del resto del país)
const deptosTexto = (zonas) => (zonas.length && zonas.length <= 2 ? listaY(zonas) : zonas.length ? `${zonas.length} departamentos` : "su departamento");

// Las alertas de un departamento en palabras, con las frases del titular (titular.py _describir): "aviso
// amarillo de SENAMHI por lluvias, aviso hidrológico rojo de SENAMHI por el río Pachitea, 1 río en
// emergencia según ANA, 2 ríos muy bajos según ANA y lluvia por encima de la referencia de SENAMHI en 3
// estaciones". Sin `depto` (el resto del país), "en parte de" nombra los departamentos de cada caso (o
// los nombra la función que se pase en su lugar: zonas -> texto).
export function describir(alertas, depto = null) {
  const d = typeof depto === "function" ? depto : depto || deptosTexto;
  const partes = [];
  const avisos = agruparAvisos(alertas, "aviso");
  if (avisos.length) partes.push(textoAvisos(avisos, d));
  const hidro = agruparAvisos(alertas, "aviso_hidro");
  if (hidro.length) partes.push(textoHidro(hidro, d));
  partes.push(...textosRios(riosEnCrecida(alertas), d));
  const bajos = alertas.filter((a) => a.tipo === "nivel_bajo");
  if (bajos.length) partes.push(`${n(bajos.length, "río muy bajo", "ríos muy bajos")} ${segun(bajos)}`);
  // una fila por estación que pasó la referencia de SENAMHI (en 1 h o en 6 h)
  const lluvia = new Set(alertas.filter((a) => a.tipo === "lluvia").map((a) => a.referencia)).size;
  if (lluvia) partes.push(`lluvia por encima de la referencia de SENAMHI en ${n(lluvia, "estación", "estaciones")}`);
  const otras = alertas.filter((a) => !TIPOS_CONOCIDOS.includes(a.tipo)).length;
  if (otras) partes.push(n(otras, "alerta de otro tipo", "alertas de otro tipo"));
  return listaY(partes);
}

// Rótulo del nivel de una zona (titular.py etiqueta), de las filas cuyo nivel efectivo es `nivel`:
// "Aviso naranja" si sale solo de avisos de SENAMHI por lluvias (con o sin lluvia medida), "Aviso rojo
// en parte" si el color oficial más alto de esos avisos es mayor que el nivel (llega solo a una parte del
// departamento), "Atentos a la lluvia" si sale solo de estaciones que pasaron la referencia de SENAMHI
// (que no es un aviso oficial), "Río muy bajo" si sale solo de ríos en vaciante (ANA), y si no, el del
// semáforo (también con un aviso hidrológico o un río de ANA).
export function etiqueta(nivel, alertas = []) {
  const nombre = NIVEL[nivel]?.label ?? NIVEL.sin_dato.label;
  const deEse = alertas.filter((a) => nivelEfectivo(a) === nivel);
  if (!deEse.length) return nombre;
  if (deEse.every((a) => a.tipo === "nivel_bajo")) return deEse.length === 1 ? "Río muy bajo" : "Ríos muy bajos";
  if (deEse.some((a) => a.tipo !== "aviso" && a.tipo !== "lluvia")) return nombre;
  const oficiales = deEse.filter((a) => a.tipo === "aviso").map((a) => a.nivel);
  if (oficiales.length) {
    const peor = oficiales.reduce((m, x) => mayor(m, x), oficiales[0]);
    return `Aviso ${COLOR_AVISO[peor] ?? peor}${ordenNivel(peor) > ordenNivel(nivel) ? " en parte" : ""}`;
  }
  return "Atentos a la lluvia";
}

// Rótulo de UN aviso agrupado (agruparAvisos o la tarjeta de lib/alertas.js) en su departamento:
// "Aviso rojo"; "Aviso rojo en parte" si llega solo a una parte y ahí cuenta como aviso; "Aviso naranja"
// si el rojo llega a una parte y el naranja a todo el departamento (lo que cuenta). Un hidrológico:
// "Aviso hidrológico rojo" (su color oficial), con " en parte" si su estación queda lejos de la ciudad.
export function etiquetaAviso(g) {
  if (g.tipo === "aviso_hidro") return `Aviso hidrológico ${g.color ?? colorHidro(g)}${g.parcial ? " en parte" : ""}`;
  const color = COLOR_AVISO[g.nivel] ?? g.nivel;
  if (!g.parcial) return `Aviso ${color}`;
  return g.nivelEfectivo === "aviso" ? `Aviso ${color} en parte` : `Aviso ${COLOR_AVISO[g.nivelEfectivo] ?? g.nivelEfectivo}`;
}

// "texto largo…" en `maximo` caracteres, cortado en un espacio (titular.py _acortar)
function acortar(texto, maximo) {
  if (texto.length <= maximo) return texto;
  const corte = texto.slice(0, maximo - 1);
  const k = corte.lastIndexOf(" ");
  return `${(k >= 0 ? corte.slice(0, k) : corte).replace(/[ ,;:]+$/, "")}…`;
}

// Lo que SENAMHI prevé para los días que vienen en `depto` (titular.py _prevision, la misma frase del
// titular y del push): entre las filas de avisos por lluvias que todavía no empiezan (lib/queries.js
// getAlertasProximas), se junta un grupo por aviso y día de Perú (el nivel oficial más alto y el efectivo
// más alto) y se elige el día de un aviso cuyo nivel efectivo es mayor que `nivelActual`: el más alto y,
// a igual nivel, el más cercano. Un aviso hidrológico que viene no se anuncia (tampoco en el titular).
//   -> null si ninguno sube el nivel, o { clave, referencia, dia (AAAA-MM-DD), diaTexto ("domingo 20"),
//      nivel (el efectivo), nivelOficial, color, colorMax, parcial, texto, detalle }, con texto
//      "SENAMHI prevé lluvias de nivel rojo el domingo 20", "... de nivel rojo el domingo 20 en parte de
//      Cajamarca" o "... de nivel naranja el domingo 20 (rojo en parte de Cajamarca)"
export function previsionDe(filas, depto, nivelActual, ahora = Date.now()) {
  const k = claveDepto(depto);
  if (!k || !Array.isArray(filas)) return null;
  const grupos = new Map();
  for (const a of filas) {
    if (claveDepto(a?.zona) !== k || a.tipo !== "aviso" || !(a.nivel in COLOR_AVISO)) continue;
    const desde = Date.parse(a.desde ?? "");
    if (!Number.isFinite(desde) || desde <= ahora) continue;
    const ref = a.referencia ?? "";
    const dia = fechaPeru(desde);
    const efectivo = nivelEfectivo(a);
    const clave = `${ref}|${dia}`;
    const g = grupos.get(clave);
    if (!g) {
      grupos.set(clave, { referencia: ref, dia, desde, oficial: a.nivel, efectivo, detalle: a.detalle ?? null });
      continue;
    }
    g.desde = Math.min(g.desde, desde);
    if (ordenNivel(a.nivel) > ordenNivel(g.oficial)) Object.assign(g, { oficial: a.nivel, detalle: a.detalle ?? null });
    g.efectivo = mayor(g.efectivo, efectivo);
  }
  const candidatos = [...grupos.values()].filter((g) => ordenNivel(g.efectivo) > ordenNivel(nivelActual));
  if (!candidatos.length) return null;
  // el nivel efectivo más alto; después el más cercano, el de color oficial más alto y la referencia mayor
  const g = candidatos.reduce((m, x) => {
    const dif =
      ordenNivel(x.efectivo) - ordenNivel(m.efectivo) ||
      m.desde - x.desde ||
      ordenNivel(x.oficial) - ordenNivel(m.oficial) ||
      (x.referencia > m.referencia ? 1 : x.referencia < m.referencia ? -1 : 0);
    return dif > 0 ? x : m;
  });
  const detalle = (g.detalle ?? "").trim();
  return {
    clave: `${g.referencia}|${g.dia}|${g.efectivo}`,
    referencia: g.referencia,
    dia: g.dia,
    diaTexto: textoDia(g.dia),
    nivel: g.efectivo,
    nivelOficial: g.oficial,
    color: COLOR_AVISO[g.efectivo],
    colorMax: COLOR_AVISO[g.oficial],
    parcial: ordenNivel(g.oficial) > ordenNivel(g.efectivo),
    texto: frasePrevision(g, depto),
    detalle: detalle ? acortar(detalle, 200) : null,
  };
}

// "domingo 20" de una fecha AAAA-MM-DD de Perú (dia_texto del titular)
export const textoDia = (dia) => `${DIAS[diaSemana(dia)]} ${Number(String(dia).slice(8))}`;

// La frase de un día que viene de un aviso por lluvias (la de previsionDe y del titular): `efectivo` es
// el nivel con el que cuenta en `depto` ese día y `oficial` su color oficial más alto. "SENAMHI prevé
// lluvias de nivel rojo el domingo 20", "... de nivel rojo el domingo 20 en parte de Cajamarca" o "... de
// nivel naranja el domingo 20 (rojo en parte de Cajamarca)". `depto` puede ser "Piura y Tumbes".
export function frasePrevision({ efectivo, oficial, dia }, depto) {
  const color = COLOR_AVISO[efectivo] ?? efectivo;
  const colorMax = COLOR_AVISO[oficial] ?? oficial;
  const elDia = textoDia(dia);
  if (ordenNivel(oficial) <= ordenNivel(efectivo)) return `SENAMHI prevé lluvias de nivel ${color} el ${elDia}`;
  if (efectivo === "aviso") return `SENAMHI prevé lluvias de nivel ${colorMax} el ${elDia} en parte de ${depto}`;
  return `SENAMHI prevé lluvias de nivel ${color} el ${elDia} (${colorMax} en parte de ${depto})`;
}

// Primero la zona del usuario, después el resto del país. Solo afirma lo que SIFEC revisa en esa
// zona y nunca pinta "Normal" en verde por algo que no se midió. `alertas` null = aún no hay dato.
// `cobertura` (todo opcional; sin los campos nuevos se comporta como antes):
//   rios            ríos de ANA con nivel de alerta y valor (el conteo de siempre)
//   riosConocidos   estaciones de ANA con nivel de alerta en el departamento, con o sin lectura
//   riosConDato     las que tienen una lectura que el semáforo puede usar (lib/salud.js coberturaRios)
//   riosBajas       estaciones de nivel bajo (vaciante) medidas en esa ventana: si solo midieron ellas,
//                   no hay "normal" (motivoSinDato "solo_bajas")
//   riosBajasConocidas, riosBajasUltima  las de nivel bajo con o sin lectura y su lectura más nueva: sin
//                   ninguna medida en la ventana, tampoco (motivoSinDato "rios_sin_medicion")
//   riosCargando    los ríos aún no llegaron; errorRios: no se pudieron consultar
//   anaUltima       ISO de la lectura de ANA más nueva de la zona
//   anaAtrasada     ANA no está enviando datos (lib/salud.js anaAtrasada)
//   anaLarga        corte largo de ANA (lib/salud.js anaEnCorteLargo): las frases no lo repiten (lo dice una
//                   sola vez la tarjeta de la zona o la nota de la página Alertas, con la fecha del país). El
//                   de un solo departamento (ANA llega al resto del país y sus estaciones no publican hace más
//                   de 30 h: lib/salud.js corteLargoZona), tampoco: lo dicen ellas con la fecha del departamento
//   avisosCaidos    SIFEC no pudo leer los avisos de SENAMHI (no se afirma "no hay avisos" y la zona no
//                   queda en "normal": "sin_dato", motivo "avisos_sin_leer")
//   avisosSinConfirmar  no se sabe si SIFEC los pudo leer (sin latido de la tarea de avisos: aún no
//                   llegó o no se pudo consultar; lib/salud.js lectorSinConfirmar): tampoco se afirma
//                   "no hay avisos", pero sin decir que fallaron
//   lluvia, lluviaFuera, lluviaRevisada, lluviaCargando  estaciones de SENAMHI con lluvia de la última
//                   hora y referencia, de la zona y del resto, y si esas lecturas ya pasaron por la regla
// `opciones`: { hoy, ahora } para las fechas de los textos (pruebas).
// Además de los textos y niveles, devuelve motivoSinDato (por qué la zona quedó "Sin datos": null |
// "cargando" | "error" | "sin_zona" | "avisos_sin_leer" (lo medido diría "normal", pero los avisos de
// SENAMHI no se pudieron leer: avisosCaidos) | "rios_cargando" | "rios_error" | "rios_sin_medicion" |
// "solo_bajas" (ANA solo midió estaciones de nivel bajo; la lluvia, en lluviaZona) | "sin_cobertura" |
// "lluvia_sin_revisar"), anaDesde (ISO de la última medición de ANA de la zona
// cuando sus ríos no tienen medición reciente; null si no aplica) y nivelSinAvisos: el nivel de la
// zona sin ninguna fila de alerta, solo por lo medido ("normal" con ríos medidos o lluvia revisada;
// "sin_dato" si no, o si aún carga). lib/zonaAhora.js lo usa de base cuando el aviso del departamento
// no cubre el punto y no queda otra fila que cuente; no suma las filas de ríos porque zonaAhora ya
// quitó las de estaciones lejanas (valen a lo más "aviso").
export function frasesEstado(
  alertas,
  depto,
  cobertura = { rios: 0, lluvia: 0, lluviaFuera: 0, lluviaRevisada: false },
  error = false,
  { hoy = fechaPeru(), ahora = Date.now() } = {}
) {
  if (alertas == null) {
    return {
      nivelLocal: "sin_dato",
      nivelOficialAqui: "sin_dato",
      etiquetaLocal: NIVEL.sin_dato.label,
      cuantasAqui: 0,
      cuantasFuera: 0,
      cuantasTotal: 0,
      avisosAqui: [],
      hidroAqui: [],
      riosAqui: [],
      bajosAqui: 0,
      bajosTelefonos: false,
      lluviaAqui: [],
      local: error ? "No se pudo consultar las alertas. Revisa tu conexión." : "Consultando las alertas…",
      pais: "",
      motivoSinDato: error ? "error" : "cargando",
      anaDesde: null,
      anaLargaZona: false,
      nivelSinAvisos: "sin_dato",
    };
  }
  const k = claveDepto(depto);
  const aqui = depto ? alertas.filter((a) => claveDepto(a.zona) === k) : [];
  const fuera = depto ? alertas.filter((a) => claveDepto(a.zona) !== k) : alertas;
  const zonas = [...new Set(fuera.map((a) => a.zona).filter(Boolean))];
  // el resto del país en palabras; "(Piura)" al final salvo que la frase ya lo nombre ("en parte de Piura")
  const nombradas = new Set();
  const textoFuera = fuera.length
    ? describir(fuera, (zs) => {
        for (const z of zs) nombradas.add(z);
        return deptosTexto(zs);
      })
    : "";
  const donde =
    zonas.length === 1 ? (nombradas.has(zonas[0]) ? "" : ` (${zonas[0]})`) : zonas.length > 1 ? ` (${zonas.length} departamentos)` : "";
  const { lluvia = 0, lluviaFuera = 0, lluviaRevisada = false, lluviaCargando = false } = cobertura ?? {};
  const conDato = cobertura?.riosConDato ?? cobertura?.rios ?? 0;
  const conocidos = Math.max(cobertura?.riosConocidos ?? 0, conDato);
  const riosCargando = Boolean(cobertura?.riosCargando);
  const errorRios = Boolean(cobertura?.errorRios) && !riosCargando;
  const anaUltima = cobertura?.anaUltima ?? null;
  // ANA solo midió estaciones de nivel bajo (vaciante: riosBajas, lib/salud.js coberturaRios): no dicen
  // nada de una crecida (lib/zonaAhora.js riosZona "solo_bajas"; la app: SOLO_BAJAS)
  const soloBajas = !riosCargando && !errorRios && conDato === 0 && (cobertura?.riosBajas ?? 0) > 0;
  // hay ríos de ANA en la zona, pero ninguna lectura que sirva (o no se pudieron consultar). También con
  // solo estaciones de nivel bajo sin medir en la ventana (riosBajasConocidas): no es una zona sin ríos de
  // ANA (lib/zonaAhora.js riosZona "ana_sin_datos"; titular.py cuenta su lectura en ana_deptos)
  const bajasConocidas = cobertura?.riosBajasConocidas ?? 0;
  const sinMedicion = !riosCargando && (errorRios || ((conocidos > 0 || bajasConocidas > 0) && conDato === 0 && !soloBajas));
  // desde cuándo no llegan: la más nueva de la zona, también de las de nivel bajo (titular.py ana_deptos)
  const bajasUltima = cobertura?.riosBajasUltima ?? null;
  const ultimaSinMedicion = bajasUltima && (!anaUltima || Date.parse(bajasUltima) > Date.parse(anaUltima)) ? bajasUltima : anaUltima;
  // sin revisar no se afirma "ninguna pasa": puede que la regla aún no haya corrido
  const hayLluvia = lluviaRevisada && lluvia > 0;
  const sinCobertura = !conDato && !hayLluvia;

  // la frase de la lluvia de la zona cuando no hay estaciones que revisar
  const sinLluvia = lluviaCargando
    ? ""
    : lluviaRevisada
      ? " Aquí no hay estaciones de SENAMHI con lluvia de las últimas 3 horas que SIFEC pueda revisar."
      : " No se pudo revisar la lluvia de las estaciones de SENAMHI.";
  const fraseLluvia = hayLluvia
    ? lluvia === 1
      ? " Su estación de lluvia con dato reciente no pasa la referencia de SENAMHI."
      : ` Ninguna de sus ${lluvia} estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.`
    : sinLluvia;
  const fraseSinMedicion = errorRios
    ? "no se pudo consultar los ríos de ANA. Revisa tu conexión."
    : ultimaSinMedicion
      ? `no llegan mediciones de ANA de sus ríos ${desdeCuando(ultimaSinMedicion, hoy)}.`
      : "no llegan mediciones recientes de ANA de sus ríos.";
  // En un corte largo de ANA (lib/salud.js anaEnCorteLargo, usePanorama anaLarga) esta frase no lo dice:
  // lo dice una sola vez, con la fecha del país, la tarjeta de la zona o la nota de la página Alertas
  // ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."). Tampoco en el corte largo de la zona sola
  // (corteLargoZona): ahí lo dicen ellas con la fecha de la zona ("No sabemos cómo están los ríos de
  // Cajamarca: los caudales de ANA no llegan a SIFEC desde el 18 dic.", titular.py _falta_larga), no "no
  // llegan mediciones de ANA de sus ríos desde..." además. Una consulta fallida sí se dice.
  const corteZona = sinMedicion && !errorRios && corteLargoZona(ultimaSinMedicion, { atrasada: Boolean(cobertura?.anaAtrasada), ahora });
  const corteLargo = (Boolean(cobertura?.anaLarga) && sinMedicion && !errorRios) || corteZona;

  let local = null;
  if (depto && aqui.length) {
    local = `En ${depto}: ${describir(aqui, depto)}.`;
    if (sinMedicion && !corteLargo) local += ` Además, ${fraseSinMedicion}`;
  } else if (depto && riosCargando) {
    local = `En ${depto}: consultando los ríos de ANA…`;
  } else if (depto && corteLargo) {
    // solo la lluvia de sus estaciones (las mismas frases de abajo)
    local = hayLluvia
      ? lluvia === 1
        ? `En ${depto}: su estación de lluvia con dato reciente no pasa la referencia de SENAMHI.`
        : `En ${depto}: ninguna de sus ${lluvia} estaciones de lluvia con dato reciente pasa la referencia de SENAMHI.`
      : lluviaCargando
        ? `En ${depto}: consultando la lluvia de las estaciones de SENAMHI…`
        : lluviaRevisada
          ? `En ${depto}: no hay estaciones de SENAMHI con lluvia de las últimas 3 horas que SIFEC pueda revisar.`
          : `En ${depto}: no se pudo revisar la lluvia de las estaciones de SENAMHI.`;
  } else if (depto && sinMedicion) {
    local = `En ${depto}: ${fraseSinMedicion}${fraseLluvia}`;
  } else if (depto && soloBajas) {
    // el texto de lib/zonaAhora.js fraseRios (la app: Semaforo.fraseRios); "con ellas": la hidrometría de
    // SENAMHI toda en normal sí puede decirlo (titular.py senamhi_sin_marca), y frasesEstado no la ve
    const horas = cobertura?.anaAtrasada ? VENTANA_MEDIDOS_H : VENTANA_CON_DATO_H;
    local = `En ${depto}, las estaciones de ANA medidas en las últimas ${horas} horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales.`;
  } else if (depto && sinCobertura) {
    local = lluviaCargando
      ? `En ${depto}: consultando la lluvia de las estaciones de SENAMHI…`
      : lluviaRevisada
        ? `En ${depto}: SIFEC no tiene aquí ríos con nivel de alerta ni estaciones de SENAMHI con lluvia de las últimas 3 horas que pueda revisar.`
        : `En ${depto}: no se pudo revisar la lluvia de las estaciones de SENAMHI. No hay ríos con nivel de alerta de ANA aquí.`;
  } else if (depto) {
    let r = null;
    if (conDato) {
      // la hora del dato si no es de las últimas 6 h (estaciones que ANA publica una vez al día)
      const vieja = anaUltima && ahora - Date.parse(anaUltima) > 6 * 3_600_000 ? ` (medición de ANA ${deCuando(anaUltima, hoy)})` : "";
      r =
        conDato === conocidos
          ? conDato === 1
            ? `su río vigilado no pasa su nivel de alerta${vieja}`
            : `ninguno de sus ${conDato} ríos vigilados pasa su nivel de alerta${vieja}`
          : conDato === 1
            ? `el único de sus ríos con medición reciente no pasa su nivel de alerta${vieja}`
            : `ninguno de sus ${conDato} ríos con medición reciente pasa su nivel de alerta${vieja}`;
    }
    const l = hayLluvia
      ? lluvia === 1
        ? "su estación de lluvia con dato reciente no pasa la referencia de SENAMHI"
        : `ninguna de sus ${lluvia} estaciones de lluvia con dato reciente pasa la referencia de SENAMHI`
      : null;
    local = `En ${depto}: ${[r, l].filter(Boolean).join(", y ")}.`;
    if (!hayLluvia) local += sinLluvia;
    if (!conocidos) local += " No hay ríos con nivel de alerta de ANA aquí.";
  }

  // sin filas de alerta, lo que dicen las mediciones: verde solo con algo medido
  const nivelBase = riosCargando || sinMedicion || sinCobertura || soloBajas ? "sin_dato" : "normal";
  const nivelMedido = aqui.length ? nivelDeAlertas(aqui) : nivelBase;
  // Con el lector de avisos de SENAMHI parado (lib/salud.js lectorFalla), lo medido no alcanza para decir
  // "normal": puede haber un aviso que SIFEC no leyó. La zona queda "sin_dato" (motivo "avisos_sin_leer"),
  // como la tarjeta (lib/zonaAhora.js, origen "fuente_caida") y el titular del servidor
  // (backend/ingesta/titular.py: una falta que afecta el nivel). Un aviso o más no cambia, ni nivelSinAvisos.
  const avisosCaidos = Boolean(cobertura?.avisosCaidos);
  const sinAvisosLeidos = nivelMedido === "normal" && avisosCaidos;
  const nivelLocal = sinAvisosLeidos ? "sin_dato" : nivelMedido;
  let motivoSinDato = null;
  if (nivelLocal === "sin_dato") {
    if (!depto) motivoSinDato = "sin_zona";
    else if (sinAvisosLeidos) motivoSinDato = "avisos_sin_leer";
    else if (riosCargando) motivoSinDato = "rios_cargando";
    else if (errorRios) motivoSinDato = "rios_error";
    else if (sinMedicion) motivoSinDato = "rios_sin_medicion";
    else if (soloBajas) motivoSinDato = "solo_bajas";
    else if (lluviaCargando) motivoSinDato = "cargando";
    else motivoSinDato = lluviaRevisada ? "sin_cobertura" : "lluvia_sin_revisar";
  }

  // "no hay" solo de lo que se pudo revisar: sin la tabla de avisos de SENAMHI o sin datos de ANA no
  // se afirma que no haya avisos o alertas de ríos
  const resto = depto ? "En el resto del país" : "En el país";
  const avisosSinConfirmar = avisosCaidos || Boolean(cobertura?.avisosSinConfirmar);
  const anaAtrasada = Boolean(cobertura?.anaAtrasada);
  let pais;
  if (fuera.length) {
    pais = `${resto}: ${textoFuera}${donde}.${avisosCaidos ? " Puede haber avisos de SENAMHI que SIFEC no pudo leer." : ""}`;
  } else {
    // "ninguna pasa" solo si hubo estaciones que revisar fuera de la zona
    const lluviaOk = lluviaRevisada && lluviaFuera > 0;
    // "no hay alertas de ríos" solo con los caudales de ANA leídos y al día: mientras se consultan o si su
    // consulta falló, anaAtrasada queda en false (usePanorama no lo decide sin ellos) y no dice que estén al día
    const riosSabidos = !riosCargando && !cobertura?.errorRios;
    const nada = [!avisosSinConfirmar && "avisos de SENAMHI", !anaAtrasada && riosSabidos && "alertas de ríos"].filter(Boolean);
    const frases = [];
    if (nada.length) frases.push(`no hay ${nada.join(" ni ")}${lluviaOk ? ", y ninguna estación de lluvia pasa la referencia de SENAMHI" : ""}`);
    else if (lluviaOk) frases.push("ninguna estación de lluvia pasa la referencia de SENAMHI");
    if (avisosCaidos) frases.push("SIFEC no pudo leer los avisos de SENAMHI");
    // (en un corte largo, lo dice la nota de la vista)
    if (anaAtrasada && !cobertura?.anaLarga) frases.push("no llegan mediciones recientes de ANA");
    pais = frases.length ? `${resto}: ${frases.map((f, i) => (i ? f[0].toUpperCase() + f.slice(1) : f)).join(". ")}.` : "";
  }

  return {
    nivelLocal,
    nivelSinAvisos: nivelBase,
    // el de lo oficial (ríos de ANA y avisos de SENAMHI), sin la lluvia medida: el color de
    // la métrica "alertas y avisos", que tampoco la cuenta
    nivelOficialAqui: nivelLocal === "sin_dato" ? "sin_dato" : nivelDeAlertas(aqui.filter((a) => a.tipo !== "lluvia")),
    etiquetaLocal: etiqueta(nivelLocal, aqui),
    nivelPais: nivelDeAlertas(fuera),
    cuantasAqui: contar(aqui),
    cuantasFuera: contar(fuera),
    cuantasTotal: contar(alertas), // un aviso que cubre tu zona y otras cuenta una vez
    // los avisos de SENAMHI por lluvias que cubren la zona, UNO por aviso (agruparAvisos: el modelo por
    // zona escribe una fila por nivel de sus áreas): { referencia, nivel (el color oficial más alto),
    // nivelEfectivo (el que cuenta en el departamento), color, parcial, detalle (el del nivel más alto,
    // ya en lenguaje claro desde el worker), cobertura, enCapital, etiqueta ("Aviso rojo en parte"),
    // texto (la frase del titular: "aviso rojo de SENAMHI por lluvias en parte de Cajamarca") }
    avisosAqui: agruparAvisos(aqui, "aviso").map((g) => ({
      referencia: g.referencia,
      nivel: g.nivel,
      nivelEfectivo: g.nivelEfectivo,
      color: g.color,
      parcial: g.parcial,
      detalle: g.detalle,
      cobertura: g.cobertura,
      enCapital: g.enCapital,
      etiqueta: etiquetaAviso(g),
      texto: textoAvisos([g], depto),
    })),
    // los avisos hidrológicos de SENAMHI de la zona, uno por aviso: { referencia, nivel, nivelEfectivo,
    // color (el oficial, del detalle), parcial, rio, sinSentido, km, ciudad (si queda lejos), detalle,
    // etiqueta ("Aviso hidrológico rojo"), texto ("aviso hidrológico rojo de SENAMHI por el río X") }
    hidroAqui: agruparAvisos(aqui, "aviso_hidro").map((g) => ({
      referencia: g.referencia,
      nivel: g.nivel,
      nivelEfectivo: g.nivelEfectivo,
      color: g.color,
      parcial: g.parcial,
      rio: g.rio,
      sinSentido: Boolean(g.sinSentido),
      km: g.km ?? null,
      ciudad: g.ciudad ?? null,
      detalle: g.detalle,
      etiqueta: etiquetaAviso(g),
      texto: textoHidro([g], depto),
    })),
    // ríos de ANA de la zona que pasaron su nivel de alerta o emergencia (tipo caudal; riosEnCrecida:
    // nivel es el de ANA, nivelEfectivo el que cuenta y parcial si su estación queda lejos de la ciudad
    // de referencia), y cuántos están muy bajos (vaciante; bajosTelefonos: alguno llegó desde teléfonos
    // con la app SIFEC): la tarjeta de inicio dice la causa del nivel con esto, no la adivina
    riosAqui: riosEnCrecida(aqui),
    bajosAqui: aqui.filter((a) => a.tipo === "nivel_bajo").length,
    bajosTelefonos: aqui.some((a) => a.tipo === "nivel_bajo" && deTelefonos(a)),
    // estaciones de la zona que pasaron la referencia de SENAMHI, la que más la pasó primero
    // (el detalle ya viene del worker listo para mostrar)
    lluviaAqui: aqui
      .filter((a) => a.tipo === "lluvia")
      .sort((a, b) => b.valor / b.umbral - a.valor / a.umbral)
      .map(({ referencia, detalle, ts }) => ({ referencia, detalle, ts })),
    local,
    pais,
    motivoSinDato,
    anaDesde: sinMedicion && !errorRios ? ultimaSinMedicion : null,
    // el corte largo de la zona sola (lib/salud.js corteLargoZona, con anaDesde): lib/vacioAlertas.js lo dice
    anaLargaZona: corteZona,
  };
}
