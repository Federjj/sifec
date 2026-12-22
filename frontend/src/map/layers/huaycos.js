import { Mountain } from "lucide-react";
import { fechaPeru, hhmmPeru } from "@/lib/tiempo";
import { AVISO_ARO } from "../palette";
import { sldNiveles, wmsSenamhi } from "../senamhi";

// Aviso oficial de SENAMHI "de corto plazo ante posible activación de quebradas" (huaicos: agua, lodo
// y piedras que bajan de golpe por una quebrada con lluvias fuertes), del GeoServer de IDESEP. Sale
// una vez al día: rige de la 1 p. m. de su fecha a la 1 p. m. del día siguiente, y SENAMHI lo cambia
// por el nuevo entre las 11:15 a. m. y la 1:50 p. m. (hora de Lima). Antes esta capa pintaba SILVIA,
// el pronóstico automático de SENAMHI, que contradecía al aviso oficial (en diciembre de 2026 solo el
// 6 % de su área caía dentro de él). Que no haya zonas no quiere decir que no pueda bajar un huaico:
// la nota lo dice. La clave de la capa sigue siendo "huaycos": así no se pierden las capas que la
// gente guardó.
const ESPACIO = "g_acti_quebrada";
const CAPA = "g_acti_quebrada:view_av_activ_qdra";

// El campo `nivel` trae "Nivel 2", "Nivel 3" o "Nivel 4": los colores de los avisos, con relleno de 14 a
// 18 % y borde de 1,5 px, como las áreas de los avisos (MapView PANES, layers/avisos.js): con las dos
// capas encendidas, un huaico no se ve más fuerte que un aviso del mismo nivel.
const TRAZO = 1.5;
const NIVELES = [
  { valor: "Nivel 2", color: AVISO_ARO[2], relleno: 0.14, label: "Amarillo (nivel 2 de 4)" },
  { valor: "Nivel 3", color: AVISO_ARO[3], relleno: 0.16, label: "Naranja (nivel 3 de 4)" },
  { valor: "Nivel 4", color: AVISO_ARO[4], relleno: 0.18, label: "Rojo (nivel 4 de 4, el más grave)" },
];
export const SLD_HUAYCOS = sldNiveles(CAPA, "nivel", NIVELES, { trazo: TRAZO });

// Entre las 11:15 a. m. y la 1:50 p. m. SENAMHI cambia el aviso (minutos desde la medianoche en Lima).
const RENUEVA = [11 * 60 + 15, 13 * 60 + 50];

// En qué parte del día del aviso estamos: "manana" (rige el de ayer, hasta hoy a la 1 p. m.),
// "renueva" (puede estar el de ayer o ya el nuevo) o "tarde" (rige el de hoy, hasta mañana a la
// 1 p. m.). `clave` cambia al pasar de una a otra y cada 15 min mientras se renueva: con ella
// cambian la huella de MapView (vuelve a dibujar la capa y su nota) y la dirección de las imágenes
// (el navegador no reusa las del aviso anterior).
export function turnoHuaycos(ahora = Date.now()) {
  const [h, m] = hhmmPeru(ahora).split(":").map(Number);
  const minuto = h * 60 + m;
  const fecha = fechaPeru(ahora);
  if (minuto < RENUEVA[0]) return { fase: "manana", clave: `${fecha}|manana` };
  if (minuto < RENUEVA[1]) return { fase: "renueva", clave: `${fecha}|${Math.floor(minuto / 15)}` };
  return { fase: "tarde", clave: `${fecha}|tarde` };
}

// La nota bajo el interruptor: hasta cuándo rige lo que se ve y que el huaico puede bajar también fuera.
const AVISO = "Aviso de SENAMHI de posibles huaicos (activación de quebradas)";
const DONDE = "puede bajar un huaico en estas zonas o alrededor de ellas, y también fuera.";
export function notaHuaycos(fase) {
  if (fase === "manana") return `${AVISO}, hasta hoy a la 1 p. m.: ${DONDE}`;
  if (fase === "renueva") {
    const renueva = "SENAMHI lo renueva cerca del mediodía: puede que todavía veas el de ayer";
    return `${AVISO}. ${renueva}. ${DONDE[0].toUpperCase()}${DONDE.slice(1)}`;
  }
  return `${AVISO}, hasta mañana a la 1 p. m.: ${DONDE}`;
}

export default {
  id: "huaycos",
  grupo: "Alertas y avisos",
  label: "Aviso de posibles huaicos",
  Icon: Mountain,
  insignia: "Oficial",
  defaultVisible: false,
  refreshMs: 15 * 60_000, // la clave del turno decide si hay que volver a pedir las imágenes
  legend: NIVELES.map(({ color, label }) => ({ color, label, zona: true, ancho: TRAZO })),
  fuente:
    "Aviso de corto plazo de SENAMHI ante posible activación de quebradas. Cada aviso rige de la 1 p. m. a la " +
    "1 p. m. del día siguiente; SENAMHI lo renueva cerca del mediodía. Si no ves zonas, no quiere decir que no " +
    "pueda bajar un huaico.",
  load: async () => turnoHuaycos(),
  render(group, turno, { avisar }) {
    const { fase, clave } = turno ?? turnoHuaycos();
    const nota = notaHuaycos(fase);
    // `v` no es un parámetro de WMS: GeoServer lo ignora y solo cambia la dirección de cada imagen
    wmsSenamhi(ESPACIO, CAPA, { sld_body: SLD_HUAYCOS, v: clave }, { avisar, nota }).addTo(group);
    return nota;
  },
};
