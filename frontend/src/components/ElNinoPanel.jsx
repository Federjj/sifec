import { useCallback, useEffect, useRef, useState } from "react";
import { Clock, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { EsqBloque, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import Seccion from "@/components/Seccion";
import { cn } from "@/lib/utils";
import { useAnchoGrafico } from "@/hooks/useAnchoGrafico";
import { cifra } from "@/lib/formato";
import { getIcenSerie } from "@/lib/queries";
import { EVENTOS_FEN, mesesCortos, valorFEN } from "@/lib/fen";
import { MESES, MESES_CORTOS } from "@/lib/tiempo";
import { AGUA_HEX, ENFEN_HEX, NIVEL_HEX, SIN_DATO_HEX, TINTA_HEX } from "@/map/palette";

// El Niño costero en gráficos: en qué paso está el Sistema de Alerta del ENFEN, cómo viene
// el mar frente a la costa norte mes a mes (ICEN) y cómo llovió en otros El Niño.
// En el celular es una hoja que sube desde abajo; desde md, un diálogo al centro. Los colores salen
// de map/palette.js: el paso del ENFEN con los de ENFEN_HEX (los mismos de los niveles) y las
// categorías del ICEN con los de los niveles y el agua. La serie del ICEN: consultando -> esqueletos
// de la frase y del gráfico; no se pudo -> se dice, con Reintentar, y se grafica el último mes si se
// tiene. Las cifras clave (el último mes y el estimado del ENFEN) salen del panorama y se ven desde
// el primer momento.
// alto del gráfico del ICEN: más bajo en el celular (el ancho es el real, useAnchoGrafico)
const altoIcen = (ancho) => (ancho < 480 ? 220 : 240);

const PASOS = [
  { id: "Sin alerta", explica: "No se espera El Niño ni La Niña" },
  { id: "Vigilancia", explica: "Podría formarse en los próximos meses" },
  { id: "Alerta", explica: "Ya está en curso o es inminente" },
];
// el nivel de la paleta que tiene el color de cada paso (ENFEN_HEX usa los de NIVEL_HEX): así el
// tramo, su tinta y el texto encima salen de los tonos .tz-* (estilos/zona.css)
const nivelPaso = (paso) => Object.keys(NIVEL_HEX).find((k) => NIVEL_HEX[k] === ENFEN_HEX[paso]) ?? "sin_dato";

// Categorías del ICEN (Nota Técnica ENFEN 01-2024) con palabras de todos los días. Lo caliente sube
// por los colores de los niveles; lo frío, en el azul del agua; lo normal, en gris.
const CLASES_ICEN = [
  { id: "fria", color: AGUA_HEX.base, texto: "Frío" },
  { id: "neutra", color: SIN_DATO_HEX, texto: "Normal" },
  { id: "debil", color: NIVEL_HEX.aviso, texto: "Caliente débil" },
  { id: "moderada", color: NIVEL_HEX.alerta, texto: "Caliente moderado" },
  { id: "fuerte", color: NIVEL_HEX.emergencia, texto: "Muy caliente (fuerte)" },
  { id: "extraordinaria", color: TINTA_HEX.emergencia, texto: "Extraordinario" },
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
// la muestra de una categoría; la del estimado, como su barra: borde punteado y relleno tenue
const muestra = (color, estimado) =>
  estimado ? { background: `color-mix(in srgb, ${color} 30%, transparent)`, border: `1.5px dashed ${color}` } : { background: color };

// Los tres pasos como una regla acostada (la misma de la escala del nivel de "Tu zona", EscalaNivel):
// se llena hasta el paso de ahora, en su color; debajo, qué quiere decir cada uno.
function Pasos({ actual, quien }) {
  const i = PASOS.findIndex((p) => p.id === actual);
  return (
    <ol
      className={cn("grid grid-cols-3 gap-[3px]", `tz-${i < 0 ? "sin_dato" : nivelPaso(actual)}`)}
      aria-label={`Sistema de alerta ENFEN: ${actual ?? "sin dato"}`}
    >
      {PASOS.map((p, k) => {
        const activo = k === i;
        return (
          <li key={p.id} className="min-w-0" aria-current={activo ? "step" : undefined}>
            <span className={cn("escala-tramo block", k <= i && "lleno")} aria-hidden="true" />
            <span className={cn("mt-2 block text-[13px] leading-5", activo ? "tz-tinta font-semibold" : "text-muted-foreground")}>{p.id}</span>
            <span className={cn("block pr-3 text-xs leading-4", activo ? "text-foreground" : "text-muted-foreground")}>
              {p.id === "Sin alerta" ? p.explica : `${quien}: ${p.explica.toLowerCase()}`}
            </span>
          </li>
        );
      })}
    </ol>
  );
}

// Una cifra clave del ICEN: de qué mes es, el valor y su categoría con la muestra de su color.
function Cifra({ etiqueta, punto, estimado = false }) {
  const clase = claseIcen(punto.categoria);
  return (
    <div className="min-w-0">
      <dt className="text-[13px] leading-5 text-muted-foreground">{etiqueta}</dt>
      <dd className="mt-1 text-[28px] font-medium leading-8 tracking-[-0.01em] tabular-nums">{signo(punto.valor)}</dd>
      <dd className="mt-1 flex items-center gap-2 text-[13px] leading-5">
        <span className="h-2.5 w-2.5 shrink-0 rounded-[3px]" style={muestra(clase.color, estimado)} aria-hidden="true" />
        <span className="min-w-0">{estimado ? `${clase.texto}, estimado del ENFEN` : clase.texto}</span>
      </dd>
    </div>
  );
}

// El lugar de las dos cifras mientras llegan (solo si el panorama aún no trae el ICEN).
function EsqCifras() {
  return (
    <div className="grid grid-cols-2 gap-4">
      {["70%", "80%"].map((ancho) => (
        <div key={ancho}>
          <EsqLinea ancho={ancho} className="text-[13px] leading-5" />
          <EsqLinea ancho="45%" className="mt-1 text-[28px] leading-8" />
          <EsqLinea ancho="60%" className="mt-1 text-[13px] leading-5" />
        </div>
      ))}
    </div>
  );
}

// Barras del ICEN mes a mes; el estimado del ENFEN (ICEN temporal) va punteado al final. W es el
// ancho real en píxeles (las letras miden 12 px, el texto mínimo de la app, en cualquier pantalla).
// Rejilla de 1 px en el gris de las líneas; el cero, más marcado; las rayas de "cálido" y "frío" de
// 1,5 px con su rótulo en la tinta de su color.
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
    { v: 0.5, texto: "cálido", color: NIVEL_HEX.alerta, tinta: TINTA_HEX.alerta },
    ...(yMin < -0.7 ? [{ v: -0.7, texto: "frío", color: AGUA_HEX.base, tinta: AGUA_HEX.tinta }] : []),
  ];

  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      className="h-auto w-full tabular-nums"
      role="img"
      aria-label={`ICEN de ${mesLargo(puntos[0].mes)} a ${mesLargo(puntos[puntos.length - 1].mes)}`}
    >
      {marcas.map((v) => (
        <g key={v}>
          <line
            x1={M.izq}
            x2={W - M.der}
            y1={y(v)}
            y2={y(v)}
            className={v === 0 ? "stroke-foreground/40" : "stroke-border"}
            shapeRendering="crispEdges"
          />
          <text x={M.izq - 6} y={y(v) + 4} textAnchor="end" fontSize="12" className="fill-muted-foreground">
            {v > 0 ? `+${v}` : v}
          </text>
        </g>
      ))}
      {lineas.map((l) => (
        <g key={l.v}>
          <line x1={M.izq} x2={W - M.der} y1={y(l.v)} y2={y(l.v)} stroke={l.color} strokeDasharray="5 4" strokeWidth="1.5" />
          <text x={W - M.der + 6} y={y(l.v) + 4} fontSize="12" fill={l.tinta} fontWeight="500">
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
              fillOpacity={p.estimado ? 0.3 : 1}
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
                fontWeight="500"
                className="fill-foreground"
              >
                {signo(p.valor)}
              </text>
            )}
            {etiqueta && (
              <text x={x(k) + ancho / 2} y={H - M.aba + 16} textAnchor="middle" fontSize="12" className="fill-muted-foreground">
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
                className="fill-muted-foreground"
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
// el evento tiene más trimestres, botones chicos con los otros. Lista y valores en lib/fen.js.
const EVENTOS = EVENTOS_FEN.map((e) => ({
  periodo: e.periodo,
  texto: e.nombre.replace(/^El Niño /, "").replace(/^costero (\S+)$/, "$1 (costero)"),
  trimestres: e.trimestres,
}));

// un dato que puede estar atrasado: con el reloj y en el color del texto (no es un nivel de peligro)
function Atraso({ children, className }) {
  return (
    <p className={cn("flex items-start gap-1.5 text-xs font-medium leading-4", className)}>
      <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0">{children}</span>
    </p>
  );
}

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
  // lo que reemplaza a un esqueleto entra con un fundido (.esq-entra); lo que ya estaba, sin más
  const vioEsqueleto = useRef(false);
  if (consultando) vioEsqueleto.current = true;
  const entra = vioEsqueleto.current && "esq-entra";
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
  // las cifras clave: el último mes con dato (el de la serie si ya llegó; si no, el del panorama) y el
  // estimado del ENFEN si es de un mes posterior
  const ultimoIcen = reales.length
    ? reales[reales.length - 1]
    : icen
      ? { mes: icen.periodo, valor: icen.valor, categoria: icen.categoria }
      : null;
  const icenEstimado =
    ultimoIcen && icenTmp && icenTmp.periodo > ultimoIcen.mes
      ? { mes: icenTmp.periodo, valor: icenTmp.valor, categoria: icenTmp.categoria }
      : null;
  const titulo = enfen ? enfen.titulo.charAt(0).toUpperCase() + enfen.titulo.slice(1) : "El Niño costero";

  return (
    <div className="absolute inset-0 z-[1100] flex items-end justify-center bg-black/40 duration-base animate-in fade-in-0 md:items-center md:p-6">
      <section
        ref={dialogo}
        role="dialog"
        aria-modal="true"
        aria-labelledby="elnino-titulo"
        className={cn(
          // alto según el mapa que cubre (no la ventana): en el celular deja ver un poco del mapa arriba,
          // así se lee como hoja y su cabecera nunca queda cortada
          "flex max-h-[calc(100%-1.5rem)] w-full flex-col overflow-hidden rounded-t-2xl bg-card shadow-panel",
          "md:max-h-[min(100%,44rem)] md:max-w-2xl md:rounded-xl",
          "duration-base animate-in slide-in-from-bottom-2"
        )}
      >
        <header className="flex shrink-0 items-start gap-2 border-b border-border px-5 pb-3 pt-4">
          <div className="min-w-0 flex-1 pt-1">
            <h2 id="elnino-titulo" className="text-xl font-semibold leading-7 tracking-[-0.01em]">
              {titulo}
            </h2>
            <p className="mt-0.5 text-[13px] leading-5 text-muted-foreground">{enfen?.fuente ?? "Sistema de alerta ENFEN"}</p>
          </div>
          <Button
            ref={cerrar}
            variant="ghost"
            size="icon"
            className="-mr-2 h-10 w-10 shrink-0 text-muted-foreground hover:text-foreground"
            onClick={onCerrar}
            aria-label="Cerrar"
          >
            <X className="!size-[18px]" aria-hidden="true" />
          </Button>
        </header>

        <div className="con-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain px-5 pb-6">
          <Seccion titulo="Sistema de alerta del ENFEN" className="border-t-0 pt-4">
            <Pasos actual={enfen?.corto} quien={enfen?.quien ?? "El Niño costero"} />
            {enfen && (
              <p className="mt-4 text-sm leading-5">
                {enfen.explica} {enfen.accion}
              </p>
            )}
            {enfen?.atrasado && <Atraso className="mt-2">Este comunicado tiene más de dos semanas: puede haber uno más nuevo.</Atraso>}
          </Seccion>

          <Seccion titulo="Temperatura del mar frente a la costa norte">
            {consultando ? (
              <div className="mb-4">
                <EsqLinea className="text-sm leading-5" />
                <EsqLinea ancho="55%" className="text-sm leading-5 sm:hidden" />
              </div>
            ) : (
              resumen && <p className={cn("mb-4 text-sm font-medium leading-5", entra)}>{resumen}</p>
            )}
            {ultimoIcen ? (
              <dl className="grid grid-cols-2 gap-4">
                <Cifra etiqueta={`ICEN de ${mesLargo(ultimoIcen.mes)}`} punto={ultimoIcen} />
                {icenEstimado && <Cifra etiqueta={`Estimado de ${mesLargo(icenEstimado.mes)}`} punto={icenEstimado} estimado />}
              </dl>
            ) : (
              consultando && <EsqCifras />
            )}
            {mar?.atrasado && <Atraso className="mt-3">{mar.atrasado}</Atraso>}
            {errorSerie && (
              <ErrorCarga
                compacto
                onReintentar={pedirSerie}
                texto={
                  icen
                    ? "No se pudo cargar la serie del ICEN; se muestra el último mes."
                    : "No se pudo consultar la temperatura del mar (ICEN). Revisa tu conexión."
                }
                className="mt-4"
              />
            )}
            <div ref={refGrafico} className="mt-4 w-full">
              {consultando ? (
                <EsqTarjeta etiqueta="Consultando la temperatura del mar…">
                  <EsqBloque className="block w-full" alto={altoIcen(anchoGrafico)} redondeo={8} />
                </EsqTarjeta>
              ) : puntos.length ? (
                <div className={entra || undefined}>
                  <GraficoIcen puntos={puntos} W={anchoGrafico} />
                </div>
              ) : (
                !errorSerie && <p className="text-sm leading-5 text-muted-foreground">SIFEC aún no tiene datos del ICEN.</p>
              )}
            </div>
            <ul className="mt-3 flex flex-wrap gap-x-4 gap-y-1" aria-label="Categorías del ICEN">
              {CLASES_ICEN.map((k) => (
                <li key={k.id} className="flex items-center gap-1.5 text-xs leading-4 text-muted-foreground">
                  <span className="h-2.5 w-2.5 shrink-0 rounded-[3px]" style={muestra(k.color)} aria-hidden="true" />
                  {k.texto}
                </li>
              ))}
            </ul>
            <p className="mt-4 text-[13px] leading-5 text-muted-foreground">
              Cada barra es un mes: mientras más alta y roja, más caliente está el mar. Sobre la línea naranja el mar
              está cálido, y si sigue así 3 meses seguidos el ENFEN lo cuenta como El Niño costero. Un mar caliente
              suele traer lluvias fuertes a la costa norte (Tumbes, Piura, Lambayeque, La Libertad) y a las partes altas
              que miran al mar, como el oeste de Cajamarca (Contumazá, San Miguel, Santa Cruz), sobre todo de diciembre
              a abril; en el resto de la sierra de Cajamarca el efecto es menor y cambia de un año a otro. Índice
              Costero El Niño (ICEN): ENFEN e IGP; la categoría es la oficial del ENFEN y, en los meses que solo
              publica el IGP, la calcula SIFEC con los mismos cortes.
              {mar?.detalle ? ` ${mar.detalle}` : ""}
            </p>
          </Seccion>

          <Seccion titulo="Así llovió en otros El Niño" className="pb-0">
            <p className="text-sm leading-5">
              Mira en el mapa dónde llovió mucho más de lo normal en otros El Niño. Cada evento fue distinto: sirve
              para ver qué zonas se afectaron antes, no para predecir este.
            </p>
            <ul className="mt-3 space-y-2">
              {EVENTOS.map((e) => (
                <li key={e.periodo} className="flex flex-wrap items-center gap-2">
                  <Button variant="outline" size="sm" className="h-10 sm:h-8" onClick={() => onVerEvento(valorFEN(e.periodo, e.trimestres[0]))}>
                    {e.texto}
                    <span className="font-normal text-muted-foreground">{mesesCortos(e.trimestres[0])}</span>
                  </Button>
                  {e.trimestres.slice(1).map((t) => (
                    <Button
                      key={t}
                      variant="outline"
                      size="sm"
                      className="h-10 font-normal text-muted-foreground hover:text-foreground sm:h-8"
                      onClick={() => onVerEvento(valorFEN(e.periodo, t))}
                      aria-label={`${e.texto}, ${mesesCortos(t)}`}
                    >
                      {mesesCortos(t)}
                    </Button>
                  ))}
                </li>
              ))}
            </ul>
            <p className="mt-3 text-[13px] leading-5 text-muted-foreground">
              SENAMHI publica cada evento por trimestres (dic a feb, ene a mar, feb a abr): son meses distintos del
              mismo El Niño, no eventos distintos. El botón abre el primero; los otros van al lado. En 2017 el de feb a
              abr incluye marzo, cuando se desbordó el río Piura.
            </p>
          </Seccion>
        </div>
      </section>
    </div>
  );
}
