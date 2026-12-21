import { useCallback, useEffect, useRef, useState } from "react";
import { ChevronRight, Clock, History, ShieldAlert, Thermometer, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { EsqBloque, EsqTarjeta } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { Rotulo } from "@/components/Rotulo";
import { cn } from "@/lib/utils";
import { useAnchoGrafico } from "@/hooks/useAnchoGrafico";
import { cifra } from "@/lib/formato";
import { getIcenSerie } from "@/lib/queries";
import { EVENTOS_FEN, mesesCortos, valorFEN } from "@/lib/fen";
import { MESES, MESES_CORTOS } from "@/lib/tiempo";
import { ENFEN_HEX } from "@/map/palette";

// El Niño costero en gráficos: en qué paso está el Sistema de Alerta del ENFEN, cómo viene
// el mar frente a la costa norte mes a mes (ICEN) y cómo llovió en otros El Niño.
// Sobre los rellenos del ENFEN (verde, amarillo, naranja) y el gris de "sin dato" el texto va oscuro
// (#1F2937): en blanco no llegaba a 4,5:1. La serie del ICEN: consultando -> esqueleto del gráfico;
// no se pudo -> se dice, con Reintentar, y se grafica el último mes si se tiene.
const SOBRE_RELLENO = "#1F2937";
// alto del gráfico del ICEN: más bajo en el celular (el ancho es el real, useAnchoGrafico)
const altoIcen = (ancho) => (ancho < 480 ? 220 : 240);

const PASOS = [
  { id: "Sin alerta", explica: "No se espera El Niño ni La Niña" },
  { id: "Vigilancia", explica: "Podría formarse en los próximos meses" },
  { id: "Alerta", explica: "Ya está en curso o es inminente" },
];

// Categorías del ICEN (Nota Técnica ENFEN 01-2024) con palabras de todos los días.
const CLASES_ICEN = [
  { id: "fria", color: "#3B82F6", texto: "Frío" },
  { id: "neutra", color: "#9CA3AF", texto: "Normal" },
  { id: "debil", color: "#FACC15", texto: "Caliente débil" },
  { id: "moderada", color: "#F97316", texto: "Caliente moderado" },
  { id: "fuerte", color: "#DC2626", texto: "Muy caliente (fuerte)" },
  { id: "extraordinaria", color: "#7F1D1D", texto: "Extraordinario" },
];

function claseIcen(categoria) {
  const c = (categoria ?? "").toLowerCase();
  const id = /^fr[íi]/.test(c)
    ? "fria"
    : !/^c[áa]lid/.test(c)
      ? "neutra"
      : c.includes("extraordinari")
        ? "extraordinaria"
        : c.includes("fuerte")
          ? "fuerte"
          : c.includes("moderad")
            ? "moderada"
            : "debil";
  return CLASES_ICEN.find((k) => k.id === id);
}

const calida = (p) => /^c[áa]lid/i.test(p.categoria ?? "");
const signo = (v) => (v >= 0 ? "+" : "") + cifra(v, 2); // coma decimal, como lib/lenguaje.js textoMar
const mesLargo = (mes) => `${MESES[Number(mes.slice(5, 7)) - 1]} ${mes.slice(0, 4)}`;

function Pasos({ actual, quien }) {
  const i = PASOS.findIndex((p) => p.id === actual);
  return (
    <ol className="flex items-stretch gap-1" aria-label={`Sistema de alerta ENFEN: ${actual ?? "sin dato"}`}>
      {PASOS.map((p, k) => {
        const color = ENFEN_HEX[p.id];
        const activo = k === i;
        return (
          <li key={p.id} className="flex flex-1 items-center gap-1">
            <div
              className={cn(
                "flex h-full flex-1 flex-col justify-center rounded-lg border px-2 py-2 text-center",
                activo ? "font-semibold" : "border-border text-muted-foreground"
              )}
              style={activo ? { background: color, borderColor: color, color: SOBRE_RELLENO } : undefined}
              aria-current={activo ? "step" : undefined}
            >
              <span className="text-xs sm:text-sm">{p.id}</span>
              <span className="text-xs font-normal leading-tight">
                {p.id === "Sin alerta" ? p.explica : `${quien}: ${p.explica.toLowerCase()}`}
              </span>
            </div>
            {k < PASOS.length - 1 && <ChevronRight className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />}
          </li>
        );
      })}
    </ol>
  );
}

// Barras del ICEN mes a mes; el estimado del ENFEN (ICEN temporal) va punteado al final. W es el
// ancho real en píxeles (las letras miden 12 px, el texto mínimo de la app, en cualquier pantalla).
function GraficoIcen({ puntos, W }) {
  const H = altoIcen(W);
  const M = { izq: 30, der: 52, arr: 16, aba: 48 }; // abajo: mes, año y "estimado" (renglones de 14)
  const vals = puntos.map((p) => p.valor);
  const yMin = Math.floor(Math.min(-1, ...vals));
  const yMax = Math.ceil(Math.max(2, ...vals));
  const alto = H - M.arr - M.aba;
  const y = (v) => M.arr + ((yMax - v) / (yMax - yMin)) * alto;
  const paso = (W - M.izq - M.der) / puntos.length;
  const ancho = Math.max(4, paso * 0.72);
  const x = (k) => M.izq + k * paso + (paso - ancho) / 2;
  const marcas = [];
  for (let v = yMin; v <= yMax; v++) marcas.push(v);
  const ultimoReal = puntos.length - 1 - puntos.filter((p) => p.estimado).length; // los estimados van al final
  // la línea con el color de su categoría; el rótulo con un tono más oscuro (texto legible sobre blanco)
  const lineas = [
    { v: 0.5, texto: "cálido", color: "#F58E27", tinta: "#C2410C" },
    ...(yMin < -0.7 ? [{ v: -0.7, texto: "frío", color: "#3B82F6", tinta: "#1D4ED8" }] : []),
  ];

  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      className="h-auto w-full"
      role="img"
      aria-label={`ICEN de ${mesLargo(puntos[0].mes)} a ${mesLargo(puntos[puntos.length - 1].mes)}`}
    >
      {marcas.map((v) => (
        <g key={v}>
          <line x1={M.izq} x2={W - M.der} y1={y(v)} y2={y(v)} stroke="currentColor" strokeOpacity={v === 0 ? 0.45 : 0.1} />
          <text x={M.izq - 6} y={y(v) + 4} textAnchor="end" fontSize="12" fill="currentColor" fillOpacity="0.6">
            {v > 0 ? `+${v}` : v}
          </text>
        </g>
      ))}
      {lineas.map((l) => (
        <g key={l.v}>
          <line x1={M.izq} x2={W - M.der} y1={y(l.v)} y2={y(l.v)} stroke={l.color} strokeDasharray="5 4" strokeWidth="1.5" />
          <text x={W - M.der + 6} y={y(l.v) + 4} fontSize="12" fill={l.tinta} fontWeight="600">
            {l.texto}
          </text>
        </g>
      ))}
      {puntos.map((p, k) => {
        const { color, texto } = claseIcen(p.categoria);
        const m = Number(p.mes.slice(5, 7));
        // una etiqueta cada 3 meses contando desde el último; el año, en la primera de cada año
        const etiqueta = (puntos.length - 1 - k) % 3 === 0;
        const conAnio = etiqueta && !puntos.some((q, j) => j < k && (puntos.length - 1 - j) % 3 === 0 && q.mes.slice(0, 4) === p.mes.slice(0, 4));
        const arriba = y(Math.max(p.valor, 0));
        const altoBarra = Math.max(1, Math.abs(y(p.valor) - y(0)));
        const conValor = k === ultimoReal || p.estimado;
        // con un estimado al lado, los dos valores se separan: el real hacia la izquierda y el
        // estimado hacia la derecha (si no, se pisan: cada barra mide unos 16 px)
        const juntos = puntos.some((q) => q.estimado) && (k === ultimoReal || p.estimado);
        const ancla = !juntos ? "middle" : p.estimado ? "start" : "end";
        const xValor = !juntos ? x(k) + ancho / 2 : p.estimado ? x(k) : x(k) + ancho;
        return (
          <g key={p.mes}>
            <rect
              x={x(k)}
              y={arriba}
              width={ancho}
              height={altoBarra}
              rx="2"
              fill={color}
              fillOpacity={p.estimado ? 0.3 : 0.95}
              stroke={p.estimado ? color : "none"}
              strokeDasharray={p.estimado ? "4 3" : undefined}
              strokeWidth="1.5"
            >
              <title>
                {`${mesLargo(p.mes)}: ${signo(p.valor)} (${texto.toLowerCase()}${p.estimado ? ", estimado del ENFEN" : `, ${p.origen}`})`}
              </title>
            </rect>
            {conValor && (
              <text
                x={xValor}
                y={p.valor >= 0 ? arriba - 4 : arriba + altoBarra + 12}
                textAnchor={ancla}
                fontSize="12"
                fontWeight="600"
                fill="currentColor"
                className="tabular-nums"
              >
                {signo(p.valor)}
              </text>
            )}
            {etiqueta && (
              <text x={x(k) + ancho / 2} y={H - M.aba + 16} textAnchor="middle" fontSize="12" fill="currentColor" fillOpacity="0.7">
                {MESES_CORTOS[m - 1]}
                {conAnio && (
                  <tspan x={x(k) + ancho / 2} dy="14">
                    {p.mes.slice(0, 4)}
                  </tspan>
                )}
              </text>
            )}
            {p.estimado && (
              <text
                x={x(k) + ancho / 2}
                y={H - M.aba + (conAnio ? 44 : 30)}
                textAnchor="middle"
                fontSize="12"
                fill="currentColor"
                fillOpacity="0.6"
              >
                estimado
              </text>
            )}
          </g>
        );
      })}
    </svg>
  );
}

// "Van 6 meses seguidos con el mar más caliente..." a partir de la serie.
function resumenSerie(reales) {
  if (!reales.length) return null;
  let racha = 0;
  for (let k = reales.length - 1; k >= 0 && calida(reales[k]); k--) racha++;
  const ultimo = reales[reales.length - 1];
  const previo = reales[reales.length - 2];
  const rumbo =
    previo && racha > 0
      ? ultimo.valor > previo.valor + 0.1
        ? " y sigue calentándose"
        : ultimo.valor < previo.valor - 0.1
          ? ", aunque empieza a enfriarse"
          : ""
      : "";
  if (racha >= 2) return `Van ${racha} meses seguidos con el mar más caliente de lo normal frente a la costa norte${rumbo}.`;
  if (racha === 1) return `En ${mesLargo(ultimo.mes)} el mar frente a la costa norte pasó a estar más caliente de lo normal.`;
  return `En ${mesLargo(ultimo.mes)} el mar frente a la costa norte no estaba más caliente de lo normal.`;
}

// Botones "Así llovió en otros El Niño": uno por evento (abre su primer trimestre, el verano) y, si
// el evento tiene más trimestres, chips chicos con los otros. Lista y valores en lib/fen.js.
const EVENTOS = EVENTOS_FEN.map((e) => ({
  periodo: e.periodo,
  texto: e.nombre.replace(/^El Niño /, "").replace(/^costero (\S+)$/, "$1 (costero)"),
  trimestres: e.trimestres,
}));

export default function ElNinoPanel({ enfen, mar, icen, icenTmp, onVerEvento, onCerrar }) {
  // serie: null mientras se consulta; error: no se pudo (se grafica al menos el último mes, si se tiene)
  const [serie, setSerie] = useState(null);
  const [errorSerie, setErrorSerie] = useState(false);
  const vivo = useRef(true);
  useEffect(() => {
    vivo.current = true;
    return () => {
      vivo.current = false;
    };
  }, []);
  // devuelve la promesa: "Reintentar" dice "Reintentando…" mientras tanto
  const pedirSerie = useCallback(
    () =>
      getIcenSerie(24).then(
        (s) => {
          if (!vivo.current) return;
          setSerie(Array.isArray(s) ? s : []);
          setErrorSerie(false);
        },
        (e) => {
          console.error("serie del ICEN", e);
          if (!vivo.current) return;
          setErrorSerie(true);
        }
      ),
    []
  );
  useEffect(() => {
    pedirSerie();
  }, [pedirSerie]);
  const [refGrafico, anchoGrafico] = useAnchoGrafico({ inicial: 640, minimo: 280 });

  // Diálogo modal: Escape cierra, el foco entra al abrir (botón Cerrar), Tab no sale del
  // diálogo y al cerrar vuelve a donde estaba (el chip o el botón de la barra lateral).
  const dialogo = useRef(null);
  const cerrar = useRef(null);
  useEffect(() => {
    const antes = document.activeElement;
    cerrar.current?.focus();
    return () => antes?.focus?.();
  }, []);
  useEffect(() => {
    const alTeclado = (e) => {
      if (e.key === "Escape") onCerrar();
      if (e.key !== "Tab" || !dialogo.current) return;
      const focos = dialogo.current.querySelectorAll("button, [href], select, [tabindex]:not([tabindex='-1'])");
      const primero = focos[0];
      const ultimo = focos[focos.length - 1];
      if (e.shiftKey && document.activeElement === primero) {
        e.preventDefault();
        ultimo.focus();
      } else if (!e.shiftKey && document.activeElement === ultimo) {
        e.preventDefault();
        primero.focus();
      }
    };
    window.addEventListener("keydown", alTeclado);
    return () => window.removeEventListener("keydown", alTeclado);
  }, [onCerrar]);

  const consultando = serie === null && !errorSerie;
  const reales = serie?.length
    ? serie
    : icen && !consultando
      ? [{ mes: icen.periodo, valor: icen.valor, categoria: icen.categoria, origen: icen.origen }]
      : [];
  const ultimoMes = reales[reales.length - 1]?.mes;
  const estimado =
    icenTmp && ultimoMes && icenTmp.periodo > ultimoMes
      ? [{ mes: icenTmp.periodo, valor: icenTmp.valor, categoria: icenTmp.categoria, estimado: true }]
      : [];
  const puntos = [...reales, ...estimado];
  // la racha solo se cuenta con la serie completa (con un solo mes diría "pasó a estar")
  const resumen = serie?.length ? resumenSerie(reales) : null;

  return (
    <div className="absolute inset-0 z-[1100] flex items-start justify-center overflow-y-auto bg-black/40 p-3 md:items-center md:p-6">
      <section
        ref={dialogo}
        role="dialog"
        aria-modal="true"
        aria-labelledby="elnino-titulo"
        className="flex max-h-[min(85vh,44rem)] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-border bg-card shadow-panel"
      >
        <header className="flex shrink-0 items-start gap-3 border-b border-border px-4 py-3">
          <div
            className="grid h-9 w-9 shrink-0 place-items-center rounded-lg"
            style={{ background: ENFEN_HEX[enfen?.corto] ?? "#9CA3AF", color: SOBRE_RELLENO }}
            aria-hidden="true"
          >
            <ShieldAlert className="h-4 w-4" />
          </div>
          <div className="min-w-0 leading-tight">
            <h2 id="elnino-titulo" className="text-base font-semibold md:text-lg">
              {enfen ? enfen.titulo.charAt(0).toUpperCase() + enfen.titulo.slice(1) : "El Niño costero"}
            </h2>
            <p className="text-xs text-muted-foreground">{enfen?.fuente ?? "Sistema de alerta ENFEN"}</p>
          </div>
          <Button ref={cerrar} variant="ghost" size="icon" className="ml-auto shrink-0" onClick={onCerrar} aria-label="Cerrar">
            <X className="h-4 w-4" />
          </Button>
        </header>

        <div className="min-h-0 flex-1 space-y-5 overflow-y-auto overscroll-contain px-4 py-4">
          <div className="space-y-2">
            <Rotulo icono={ShieldAlert}>Sistema de alerta del ENFEN</Rotulo>
            <Pasos actual={enfen?.corto} quien={enfen?.quien ?? "El Niño costero"} />
            {enfen && (
              <p className="text-sm leading-snug">
                {enfen.explica} {enfen.accion}
              </p>
            )}
            {enfen?.atrasado && (
              <p className="flex items-start gap-1 text-xs font-medium text-foreground">
                <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                <span>Este comunicado tiene más de dos semanas: puede haber uno más nuevo.</span>
              </p>
            )}
          </div>

          <div className="space-y-2">
            <Rotulo icono={Thermometer}>Temperatura del mar frente a la costa norte</Rotulo>
            {resumen && <p className="text-sm font-medium leading-snug">{resumen}</p>}
            {errorSerie && (
              <ErrorCarga
                compacto
                onReintentar={pedirSerie}
                texto={
                  icen
                    ? "No se pudo cargar la serie del ICEN; se muestra el último mes."
                    : "No se pudo consultar la temperatura del mar (ICEN). Revisa tu conexión."
                }
              />
            )}
            <div ref={refGrafico} className="w-full">
              {consultando ? (
                <EsqTarjeta etiqueta="Consultando la temperatura del mar…">
                  <EsqBloque className="block w-full" alto={altoIcen(anchoGrafico)} redondeo={8} />
                </EsqTarjeta>
              ) : puntos.length ? (
                <GraficoIcen puntos={puntos} W={anchoGrafico} />
              ) : (
                !errorSerie && <p className="text-sm text-muted-foreground">SIFEC aún no tiene datos del ICEN.</p>
              )}
            </div>
            <div className="flex flex-wrap gap-x-3 gap-y-1">
              {CLASES_ICEN.map((k) => (
                <span key={k.id} className="flex items-center gap-2 text-xs text-muted-foreground">
                  <span className="h-3 w-3 rounded-sm" style={{ background: k.color }} aria-hidden="true" />
                  {k.texto}
                </span>
              ))}
            </div>
            <p className="text-xs leading-snug text-muted-foreground">
              Cada barra es un mes: mientras más alta y roja, más caliente está el mar. Sobre la línea naranja el mar
              está cálido, y si sigue así 3 meses seguidos el ENFEN lo cuenta como El Niño costero. Un mar caliente
              suele traer lluvias fuertes a la costa norte (Tumbes, Piura, Lambayeque, La Libertad) y a las partes altas
              que miran al mar, como el oeste de Cajamarca (Contumazá, San Miguel, Santa Cruz), sobre todo de diciembre
              a abril; en el resto de la sierra de Cajamarca el efecto es menor y cambia de un año a otro. Índice
              Costero El Niño (ICEN): ENFEN e IGP; la categoría es la oficial del ENFEN y, en los meses que solo
              publica el IGP, la calcula SIFEC con los mismos cortes.
              {mar?.detalle ? ` ${mar.detalle}` : ""}
            </p>
          </div>

          <div className="space-y-2">
            <Rotulo icono={History}>Así llovió en otros El Niño</Rotulo>
            <p className="text-sm leading-snug">
              Mira en el mapa dónde llovió mucho más de lo normal en otros El Niño. Cada evento fue distinto: sirve
              para ver qué zonas se afectaron antes, no para predecir este.
            </p>
            <div className="flex flex-col gap-2">
              {EVENTOS.map((e) => (
                <div key={e.periodo} className="flex flex-wrap items-center gap-2">
                  <Button variant="secondary" size="sm" onClick={() => onVerEvento(valorFEN(e.periodo, e.trimestres[0]))}>
                    {e.texto}
                    <span className="ml-1 font-normal text-muted-foreground">{mesesCortos(e.trimestres[0])}</span>
                  </Button>
                  {e.trimestres.slice(1).map((t) => (
                    <button
                      key={t}
                      type="button"
                      onClick={() => onVerEvento(valorFEN(e.periodo, t))}
                      className="rounded-full border border-border px-2 py-1 text-xs text-muted-foreground transition-colors hover:bg-accent hover:text-foreground"
                      aria-label={`${e.texto}, ${mesesCortos(t)}`}
                    >
                      {mesesCortos(t)}
                    </button>
                  ))}
                </div>
              ))}
            </div>
            <p className="text-xs leading-snug text-muted-foreground">
              SENAMHI publica cada evento por trimestres (dic a feb, ene a mar, feb a abr): son meses distintos del
              mismo El Niño, no eventos distintos. El botón abre el primero; los otros van al lado. En 2017 el de feb a
              abr incluye marzo, cuando se desbordó el río Piura.
            </p>
          </div>
        </div>
      </section>
    </div>
  );
}
