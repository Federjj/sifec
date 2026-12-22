import { useMemo } from "react";
import { useAnchoGrafico } from "@/hooks/useAnchoGrafico";
import { cifra } from "@/lib/formato";
import { escalaY, horaCorta, ticksTiempo } from "@/lib/historico";
import { AGUA_HEX, NIVEL_HEX } from "@/map/palette";

// Gráfico SVG propio (sin librerías) para el histórico de una estación.
//   tipo "rio":    línea del caudal o nivel con las líneas de umbral de alerta y de emergencia.
//   tipo "lluvia": barras de mm por hora y, si hay, la temperatura como línea (eje derecho).
// Las horas van en hora de Perú. La tabla de la página es la alternativa de texto.
// El ancho del viewBox es el ancho real del gráfico (ResizeObserver): una unidad es un píxel, así las
// etiquetas miden 12 px (el texto mínimo de la app) en el celular y en la PC (con un viewBox fijo de
// 640 bajaban a 6 px en un celular). Colores: la serie en el azul del agua (map/palette.js AGUA_HEX),
// línea de 2 px y apenas un velo debajo (el agua, no un relleno de color); las líneas de umbral con el
// relleno de su nivel y sus etiquetas con la tinta del nivel (text-tinta-*: texto legible sobre
// blanco); ejes y rejilla con los tokens del tema (muted-foreground y border, la rejilla de 1 px nítida);
// la temperatura en el gris de la tinta al 70 % (el naranja es del semáforo). Los colores del tema van
// como clases (fill-*, stroke-*): una clase le gana al atributo de presentación. Cifras tabulares (en
// el <svg>, las heredan todos los textos).
const W_INICIAL = 640;
const W_MIN = 300;
const H = 260;
const MT = 16;
const MB = 28;
const ML = 44;
const LETRA = 12;
const MUTED = "fill-muted-foreground";
const REJILLA = "stroke-border";
const AGUA = AGUA_HEX.base;
const VELO = 0.08; // el área bajo la línea del río
const TEMP_TEXTO = "fill-foreground/70";
const TEMP_LINEA = "stroke-foreground/70";
const TINTA = { alerta: "fill-tinta-alerta", emergencia: "fill-tinta-emergencia" };

const num = (v) => cifra(v, 2);

export default function GraficoSerie(props) {
  const [ref, ancho] = useAnchoGrafico({ inicial: W_INICIAL, minimo: W_MIN });
  return (
    <div ref={ref} className="w-full">
      <Grafico {...props} W={ancho} />
    </div>
  );
}

function Grafico({ tipo, puntos = [], umbralAlerta = null, umbralEmergencia = null, unidad = "", desdeMs, hastaMs, rango, resumen, W }) {
  const mr = tipo === "lluvia" && puntos.some((p) => p.temp != null) ? 40 : 12;
  const ancho = W - ML - mr;
  const alto = H - MT - MB;
  const x = (t) => ML + ((t - desdeMs) / Math.max(1, hastaMs - desdeMs)) * ancho;
  const ticksX = useMemo(() => ticksTiempo(desdeMs, hastaMs, rango), [desdeMs, hastaMs, rango]);
  // horaCorta da "fecha hora" ("14/10 06:00" hoy; "14 oct 06:00" si lib/historico.js pasa al formato
  // del resto de la web): la hora es lo que va tras el último espacio y la fecha lo de antes, así el
  // eje no depende del largo de la fecha
  const etiquetaX = (t) => {
    const h = horaCorta(t);
    const corte = h.lastIndexOf(" ");
    if (corte < 0) return h;
    return rango === "24h" ? h.slice(corte + 1) : h.slice(0, corte);
  };

  if (tipo === "rio") {
    const e = escalaY([...puntos.map((p) => p.v), umbralAlerta, umbralEmergencia]);
    const y = (v) => MT + (1 - (v - e.min) / (e.max - e.min)) * alto;
    // segmentos: la línea se corta si pasan más de 12 h sin dato
    const segmentos = [];
    let actual = [];
    for (const p of puntos) {
      if (actual.length && p.t - actual[actual.length - 1].t > 12 * 3_600_000) {
        segmentos.push(actual);
        actual = [];
      }
      actual.push(p);
    }
    if (actual.length) segmentos.push(actual);
    const d = (seg) => seg.map((p, i) => `${i ? "L" : "M"}${x(p.t).toFixed(1)},${y(p.v).toFixed(1)}`).join(" ");
    return (
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={resumen} className="h-auto w-full tabular-nums">
        {e.ticks.map((t) => (
          <g key={t}>
            <line x1={ML} x2={W - mr} y1={y(t)} y2={y(t)} className={REJILLA} shapeRendering="crispEdges" />
            <text x={ML - 6} y={y(t) + 4} fontSize={LETRA} textAnchor="end" className={MUTED}>
              {num(t)}
            </text>
          </g>
        ))}
        {ticksX.map((t) => (
          <text key={t} x={x(t)} y={H - 10} fontSize={LETRA} textAnchor="middle" className={MUTED}>
            {etiquetaX(t)}
          </text>
        ))}
        {umbralAlerta != null && (
          <g>
            <line x1={ML} x2={W - mr} y1={y(umbralAlerta)} y2={y(umbralAlerta)} stroke={NIVEL_HEX.alerta} strokeDasharray="6 4" strokeWidth="1.5" />
            <text x={W - mr - 2} y={y(umbralAlerta) - 4} fontSize={LETRA} fontWeight="500" textAnchor="end" className={TINTA.alerta}>
              alerta {num(umbralAlerta)}
            </text>
          </g>
        )}
        {umbralEmergencia != null && (
          <g>
            <line x1={ML} x2={W - mr} y1={y(umbralEmergencia)} y2={y(umbralEmergencia)} stroke={NIVEL_HEX.emergencia} strokeDasharray="6 4" strokeWidth="1.5" />
            <text x={W - mr - 2} y={y(umbralEmergencia) - 4} fontSize={LETRA} fontWeight="500" textAnchor="end" className={TINTA.emergencia}>
              emergencia {num(umbralEmergencia)}
            </text>
          </g>
        )}
        {segmentos.map((seg, i) => (
          <g key={i}>
            {seg.length > 1 && (
              <path
                d={`${d(seg)} L${x(seg[seg.length - 1].t).toFixed(1)},${y(e.min)} L${x(seg[0].t).toFixed(1)},${y(e.min)} Z`}
                fill={AGUA}
                fillOpacity={VELO}
              />
            )}
            <path d={d(seg)} fill="none" stroke={AGUA} strokeWidth="2" strokeLinejoin="round" strokeLinecap="round" />
            {seg.length === 1 && <circle cx={x(seg[0].t)} cy={y(seg[0].v)} r="3" fill={AGUA} />}
          </g>
        ))}
        {/* la última lectura: un aro sobre la línea */}
        {puntos.length > 0 && (
          <circle
            cx={x(puntos[puntos.length - 1].t)}
            cy={y(puntos[puntos.length - 1].v)}
            r="4"
            className="fill-card"
            stroke={AGUA}
            strokeWidth="2"
          />
        )}
        <text x={ML} y={11} fontSize={LETRA} className={MUTED}>
          {unidad}
        </text>
      </svg>
    );
  }

  // lluvia
  const mm = puntos.filter((p) => p.mm != null);
  const temps = puntos.filter((p) => p.temp != null);
  const e = escalaY(mm.map((p) => p.mm));
  const y = (v) => MT + (1 - (v - e.min) / (e.max - e.min)) * alto;
  const et = escalaY(temps.map((p) => p.temp), { desdeCero: false });
  const yt = (v) => MT + (1 - (v - et.min) / (et.max - et.min)) * alto;
  const horas = Math.max(1, (hastaMs - desdeMs) / 3_600_000);
  const wBarra = Math.max(1.5, ancho / horas - 1);
  const dTemp = temps.map((p, i) => `${i ? "L" : "M"}${x(p.t).toFixed(1)},${yt(p.temp).toFixed(1)}`).join(" ");
  return (
    <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={resumen} className="h-auto w-full tabular-nums">
      {e.ticks.map((t) => (
        <g key={t}>
          <line x1={ML} x2={W - mr} y1={y(t)} y2={y(t)} className={REJILLA} shapeRendering="crispEdges" />
          <text x={ML - 6} y={y(t) + 4} fontSize={LETRA} textAnchor="end" className={MUTED}>
            {num(t)}
          </text>
        </g>
      ))}
      {temps.length > 0 &&
        et.ticks.map((t) => (
          <text key={`t${t}`} x={W - mr + 6} y={yt(t) + 4} fontSize={LETRA} className={TEMP_TEXTO}>
            {num(t)}°
          </text>
        ))}
      {ticksX.map((t) => (
        <text key={t} x={x(t)} y={H - 10} fontSize={LETRA} textAnchor="middle" className={MUTED}>
          {etiquetaX(t)}
        </text>
      ))}
      {mm.map((p) => (
        <rect key={p.t} x={x(p.t) - wBarra} y={y(p.mm)} width={wBarra} height={Math.max(0, y(e.min) - y(p.mm))} fill={AGUA} opacity={p.mm > 0 ? 0.9 : 0.25}>
          <title>{`${horaCorta(p.t)}: ${num(p.mm)} mm`}</title>
        </rect>
      ))}
      {temps.length > 1 && <path d={dTemp} fill="none" className={TEMP_LINEA} strokeWidth="1.5" strokeLinejoin="round" strokeLinecap="round" />}
      <text x={ML} y={11} fontSize={LETRA} className={MUTED}>
        mm por hora
      </text>
      {temps.length > 0 && (
        <text x={W - mr + 6} y={11} fontSize={LETRA} className={TEMP_TEXTO}>
          °C
        </text>
      )}
    </svg>
  );
}
