import { useEffect, useRef, useState } from "react";
import { ChevronDown, CircleAlert } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import { EtiquetaFija } from "@/components/EstadoCarga";
import InsigniaCapa from "@/components/InsigniaCapa";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";
import { cn } from "@/lib/utils";
import { GRUPOS } from "@/map/layers";
import { conError } from "@/map/estadoCapas";
import { glifoClave } from "@/map/iconos";
import { NIVEL_HEX, PASADO_HEX, PRONOSTICO_HEX, SOBRE_HEX, TINTA_HEX } from "@/map/palette";
import { ATRIBUCION_SENAMHI } from "@/map/senamhi";

// Panel de capas sobre el mapa: las capas por grupo (el orden de GRUPOS y, dentro, el de LAYERS), cada
// una con su interruptor a la derecha y, encendida, su opción (el día), su nota y su leyenda.

// ---------- leyenda ----------
// Cada muestra dibuja el mismo símbolo que el mapa (estilos/mapa.css manda), a escala de leyenda:
//   insignia  aviso de SENAMHI: cuadrado redondeado del color del nivel con el glifo encima (blanco o
//             casi negro, SOBRE_HEX)
//   disco     pronóstico por localidad: el glifo en un disco blanco; punteado = "tendencia a"
//   rio       estación de río: disco blanco con aro del color de su estado y la ola doble en su tinta
//             (las medidas del mapa a escala región: disco de 20 px, aro de 2 y ola de 11); `lleno`, el
//             de un río en alerta o emergencia: disco del color del estado y la ola en SOBRE_HEX
//   linea     un río resaltado: línea fina; punteada = río sin estación o faja marginal
//   aura      halo a lo largo de un río (la señal de su cuenca): banda ancha y tenue
//   mancha    nowcasting: mancha azul con borde punteado de 1 px
//   rayado    zona que un río podría afectar, estimada por SIFEC con el relieve: relleno suave y borde
//             punteado de 1 px (el nombre viene del rayado de antes)
//   zona      un área (la de un aviso, una zona de estudio, un evento pasado): relleno suave y borde
//             continuo de `ancho` px (1 si no se dice; el de un aviso, 1,5)
//   circulo   zona a vigilar alrededor de una estación
//   franja    banda de atención junto a un río del país: borde punteado de 1 px
//   rombo     desborde o daño pasado: rombo hueco en grafito (PASADO_HEX, como en el mapa)
//   punto     lugar que nombra un aviso del río: punto del color del texto
// Sin forma: gota (reporte de vecinos), anillo, cuadro (una oficina de "A dónde acudir") o punto de color
// (un marcador).
// Las muestras reciben el color del relleno: el texto encima y la tinta salen de su nivel. Si el mapa
// traza el borde en otro tono (las zonas de un río, en ZONA_OSCURO), ese va en `borde`.
const NIVEL_DE_COLOR = new Map(Object.entries(NIVEL_HEX).map(([nivel, c]) => [c.toLowerCase(), nivel]));
const nivelDe = (color) => NIVEL_DE_COLOR.get(String(color ?? "").toLowerCase());
const tinte = (color, pct) => `color-mix(in srgb, ${color} ${pct}%, transparent)`;
const ARO_POSIBLE = PRONOSTICO_HEX.aro_posible; // el aro punteado de "tendencia a" (mapa.css .mk-loc.posible)
const SOMBRA_DISCO = "0 0 0 1px rgba(0, 0, 0, 0.08), 0 1px 3px rgba(0, 0, 0, 0.12)"; // mapa.css .mk-loc
const SOMBRA_PUNTO = "inset 0 0 0 1px rgba(0, 0, 0, 0.08)";
const OLA = ["M3 9c3 3 5-2 9 0s5 2 9 0", "M3 15c3 3 5-2 9 0s5 2 9 0"]; // la de map/marcadores.js
// % del color en el relleno de las áreas: el mapa las tiñe al 14 a 18 %, pero en una muestra de 16 x 12 px
// eso casi no se ve (el ámbar se pierde contra el blanco); el borde va como el trazo del mapa
const RELLENO_ZONA = 30;

function Forma({ color, borde, ancho = 1, zona, gota, anillo, cuadro, lleno, forma, glifo, punteado }) {
  switch (forma) {
    case "insignia":
      return (
        <span
          className="grid h-[18px] w-[18px] place-items-center rounded-[5px]"
          style={{ background: color, color: SOBRE_HEX[nivelDe(color)] ?? SOBRE_HEX.normal }}
        >
          <i className="glifo-img glifo-mono h-3 w-3" data-g={glifoClave(glifo)} />
        </span>
      );
    case "disco":
      return (
        <span
          className="grid h-5 w-5 place-items-center rounded-full bg-white"
          style={punteado ? { border: `1.5px dashed ${ARO_POSIBLE}` } : { boxShadow: SOMBRA_DISCO }}
        >
          <i className="glifo-img h-3.5 w-3.5" data-g={glifoClave(glifo)} />
        </span>
      );
    case "rio":
      return (
        <span
          className="grid h-5 w-5 place-items-center rounded-full bg-white"
          style={{ border: `2px solid ${color}`, ...(lleno ? { background: color } : {}) }}
        >
          <svg
            viewBox="0 0 24 24"
            className="h-[11px] w-[11px]"
            fill="none"
            stroke={lleno ? SOBRE_HEX[nivelDe(color)] ?? SOBRE_HEX.normal : TINTA_HEX[nivelDe(color)] ?? TINTA_HEX.sin_dato}
            strokeWidth="2.4"
            strokeLinecap="round"
          >
            {OLA.map((d) => (
              <path key={d} d={d} />
            ))}
          </svg>
        </span>
      );
    case "linea":
      return (
        <svg viewBox="0 0 20 8" className="h-2 w-5">
          {punteado ? (
            <line x1="1" y1="4" x2="19" y2="4" stroke={color} strokeWidth="2.5" strokeDasharray="4 3" />
          ) : (
            <line x1="2" y1="4" x2="18" y2="4" stroke={color} strokeWidth="2.5" strokeLinecap="round" />
          )}
        </svg>
      );
    case "aura":
      return <span className="h-2 w-5 rounded-full" style={{ background: tinte(color, 45) }} />;
    case "mancha":
      return <span className="h-3 w-4 rounded-[4px]" style={{ background: tinte(color, 55), border: `1px dashed ${color}` }} />;
    case "rayado":
      return <span className="h-3 w-4 rounded-[3px]" style={{ background: tinte(color, RELLENO_ZONA), border: `1px dashed ${borde ?? color}` }} />;
    case "circulo":
      return <span className="h-3.5 w-3.5 rounded-full" style={{ background: tinte(color, 18), border: `1px solid ${color}` }} />;
    case "franja":
      return <span className="h-2.5 w-5 rounded-[3px]" style={{ background: tinte(color, 12), border: `1px dashed ${borde ?? color}` }} />;
    case "rombo":
      return <span className="h-[11px] w-[11px] rotate-45 rounded-[2px] border-2 bg-white" style={{ borderColor: PASADO_HEX }} />;
    case "punto":
      return <span className="h-1.5 w-1.5 rounded-full bg-foreground" />;
    default:
      if (gota) return <span className="h-3 w-3 -rotate-45 rounded-[50%_50%_50%_0]" style={{ background: color }} />;
      if (anillo) return <span className="h-3 w-3 rounded-full" style={{ border: `2px solid ${color}` }} />;
      if (zona) return <span className="h-3 w-4 rounded-[3px]" style={{ background: tinte(color, RELLENO_ZONA), border: `${ancho}px solid ${borde ?? color}` }} />;
      // las oficinas de "A dónde acudir" van en un cuadrado redondeado (mapa.css .mk-acudir.ac-otro)
      if (cuadro) return <span className="h-3 w-3 rounded-[3px]" style={{ background: color, boxShadow: SOMBRA_PUNTO }} />;
      return <span className="h-3 w-3 rounded-full" style={{ background: color, boxShadow: SOMBRA_PUNTO }} />;
  }
}

// Una columna de 20 x 20 para todas las muestras: los textos de la leyenda arrancan en la misma línea.
function Muestra(props) {
  return (
    <span className="flex h-5 w-5 shrink-0 items-center justify-center" aria-hidden="true">
      <Forma {...props} />
    </span>
  );
}

// ---------- una capa ----------
// Una capa encendida que no cargó (estado de MapView: error o atrasada) o cuya nota dice que una
// fuente falló ({texto, estado: "falla"} de las capas con el latido del worker, o el "error" del
// nowcasting) lo muestra siempre, sin abrir la descripción; si no cargó, con Reintentar.
const NOTA_FALLA = new Set(["falla", "error"]);

// Como ErrorCarga compacto, pero con Reintentar debajo: en la columna de la capa (unos 250 px) el botón
// al lado dejaba el texto en una tira de 100 px. "Reintentando…" mientras dure el reintento.
function FallaCapa({ texto, onReintentar }) {
  const [enCurso, reintentar] = useAccionOcupada(onReintentar);
  return (
    <div role="status" className="rounded-lg bg-muted px-3 py-2 text-[13px] leading-5 text-foreground">
      <p className="flex items-start gap-2">
        <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
        <span className="min-w-0">{texto}</span>
      </p>
      {onReintentar && (
        <Button
          variant="outline"
          size="sm"
          onClick={() => !enCurso && reintentar()}
          aria-disabled={enCurso || undefined}
          aria-busy={enCurso || undefined}
          className="ml-6 mt-2 h-10 bg-card px-3 aria-disabled:cursor-wait aria-disabled:opacity-60 sm:h-7"
        >
          <EtiquetaFija activa={enCurso} normal="Reintentar" ocupada="Reintentando…" />
        </Button>
      )}
    </div>
  );
}

function Capa({ layer, on, nueva, opcion, nota, estado, destacada, onToggle, onOpcion, onReintentar }) {
  const { id, label, Icon, legend = [], opciones, fuente, insignia } = layer;
  // la nota puede ser un texto o un objeto {texto, ...} (p. ej. el nowcasting)
  const textoNota = nota && typeof nota === "object" ? nota.texto : nota;
  const noCargo = conError(estado);
  const falla = Boolean(textoNota) && (noCargo || (nota && typeof nota === "object" && NOTA_FALLA.has(nota.estado)));
  const leyenda = typeof legend === "function" ? legend(opcion ?? opciones?.defecto) : legend;
  const ref = useRef(null);
  const [anillo, setAnillo] = useState(false);
  const [abierta, setAbierta] = useState(false); // descripción (nota, leyenda y fuente) desplegada
  const hayDescripcion = Boolean(textoNota) || leyenda.length > 0 || Boolean(fuente);
  const idDescripcion = `capa-${id}-descripcion`;
  // la capa que se acaba de prender desde otro lado (p. ej. el panel El Niño) se trae a la vista
  // y se marca un momento; `destacada` es un contador (0 = no). Con movimiento reducido, sin desplazar
  // suave.
  useEffect(() => {
    if (!destacada) return;
    const quieto = typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    ref.current?.scrollIntoView({ block: "start", behavior: quieto ? "auto" : "smooth" });
    setAnillo(true);
    setAbierta(true);
    const t = setTimeout(() => setAnillo(false), 2500);
    return () => clearTimeout(t);
  }, [destacada]);
  return (
    <div ref={ref} className={cn("-mx-2 scroll-mt-2 rounded-lg transition-shadow duration-base", anillo && "ring-1 ring-primary/40")}>
      <label className="flex min-h-10 cursor-pointer items-center gap-3 rounded-lg px-2 py-2 transition-colors duration-rapida hover:bg-accent">
        <Icon className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
        <span className="min-w-0 flex-1 text-sm leading-5">
          {label}
          {insignia && <InsigniaCapa tipo={insignia} className="relative -top-px whitespace-nowrap" />}
          {nueva && (
            <span className="relative -top-px ml-1.5 inline-block whitespace-nowrap rounded-sm bg-foreground/[0.06] px-1.5 text-xs font-medium leading-[18px] text-foreground">
              Nueva
            </span>
          )}
        </span>
        <Switch className="shrink-0" checked={on} onCheckedChange={() => onToggle(id)} />
      </label>
      {on && (falla || opciones || hayDescripcion) && (
        <div className="space-y-2 pb-3 pl-9 pr-2">
          {falla && <FallaCapa texto={textoNota} onReintentar={noCargo && onReintentar ? () => onReintentar(id) : undefined} />}
          {opciones && (
            <select
              value={opcion ?? opciones.defecto}
              onChange={(e) => onOpcion(id, e.target.value)}
              className="h-10 w-full rounded-md border border-input bg-card px-2 text-[13px] text-foreground transition-colors duration-rapida hover:bg-accent sm:h-8"
              aria-label={opciones.etiqueta}
            >
              {opciones.valores.map((v) => (
                <option key={v.valor} value={v.valor}>
                  {v.etiqueta}
                </option>
              ))}
            </select>
          )}
          {hayDescripcion && (
            <>
              <button
                type="button"
                onClick={() => setAbierta((a) => !a)}
                aria-expanded={abierta}
                aria-controls={idDescripcion}
                className="relative -ml-1 inline-flex h-8 items-center gap-1 rounded-md px-1 text-xs text-muted-foreground transition-colors duration-rapida before:absolute before:inset-x-0 before:-inset-y-1 before:content-[''] hover:text-foreground"
              >
                {abierta ? "Ocultar descripción" : "Ver descripción"}
                <ChevronDown className={cn("h-4 w-4 transition-transform duration-rapida", abierta && "rotate-180")} aria-hidden="true" />
              </button>
              <div id={idDescripcion} hidden={!abierta} className="space-y-2">
                {textoNota && !falla && <p className="text-[13px] leading-5 text-foreground">{textoNota}</p>}
                {leyenda.length > 0 && (
                  <ul className="space-y-1">
                    {leyenda.map((item) => (
                      <li key={item.label} className="flex items-start gap-2 text-xs leading-5 text-muted-foreground">
                        <Muestra {...item} />
                        <span className="min-w-0">{item.label}</span>
                      </li>
                    ))}
                  </ul>
                )}
                {fuente && <p className="text-xs leading-4 text-muted-foreground">{fuente}</p>}
              </div>
            </>
          )}
        </div>
      )}
    </div>
  );
}

// ---------- el panel ----------
// Pie del panel: dónde se guardan las capas (useLayerVisibility) y "Restablecer capas" si algo
// difiere de lo de siempre; al restablecer, un aviso corto.
const DONDE = {
  navegador: "Tus capas se guardan en este navegador.",
  cuenta: "Tus capas se guardan en tu cuenta.",
};
const LISTO_MS = 3000;
// una capa con un grupo que no está en GRUPOS no se pierde: va al final, con el nombre de su grupo
const SIN_GRUPO = "Otras capas";

export default function LayersPanel({
  layers,
  visible,
  opciones = {},
  notas = {},
  destacar,
  nuevas = [],
  cambios = false,
  dondeGuarda = "navegador",
  estados = {}, // estado de carga por capa (MapView onEstado; map/estadoCapas.js)
  notaRios = null, // de dónde llegan los caudales de ANA con el relevo comunitario (usePanorama notaComunidad); null: nada
  onToggle,
  onOpcion,
  onRestablecer,
  onReintentar, // (id) => vuelve a pedir una capa encendida que no cargó
  className, // opcional: para que Mapa.jsx cambie dónde se abre sin tocar este archivo
}) {
  const [listo, setListo] = useState(false);
  useEffect(() => {
    if (!listo) return undefined;
    const t = setTimeout(() => setListo(false), LISTO_MS);
    return () => clearTimeout(t);
  }, [listo]);
  const grupoDe = (l) => l.grupo ?? SIN_GRUPO;
  const grupos = [...GRUPOS, ...new Set(layers.map(grupoDe).filter((g) => !GRUPOS.includes(g)))];
  return (
    // Celular y tablet: a la izquierda de la columna de íconos de Mapa.jsx (16 + 46 + 10 de aire) y sin
    // bajar hasta lo que tapa la hoja de abajo (--hoja-alto, hooks/useAltoHoja.js; con la hoja alta,
    // al menos 12rem). Escritorio: debajo de la fila de botones (16 + 36 + 12), alineado con "Capas",
    // que así queda a la vista para cerrarlo.
    <div
      id="panel-capas"
      data-tapa-mapa
      className={cn(
        "con-scroll absolute z-[601] w-80 overflow-y-auto overscroll-contain rounded-xl border border-border bg-card shadow-panel",
        "right-[72px] top-4 max-h-[max(12rem,calc(100%_-_2rem_-_var(--hoja-alto,0px)))] max-w-[calc(100%-88px)]",
        "lg:right-4 lg:top-16 lg:max-h-[calc(100%-5rem)] lg:max-w-[calc(100%-2rem)]",
        "duration-rapida animate-in fade-in-0 slide-in-from-top-1",
        className
      )}
    >
      <h2 className="px-5 pb-3 pt-4 text-base font-semibold leading-6">Capas del mapa</h2>
      {grupos.map((grupo) => {
        const deGrupo = layers.filter((l) => grupoDe(l) === grupo);
        if (!deGrupo.length) return null;
        return (
          <div key={grupo} className="border-t border-border px-5 pb-2 pt-4">
            <h3 className="text-sm font-semibold leading-5">{grupo}</h3>
            <div className="mt-1">
              {deGrupo.map((layer) => (
                <Capa
                  key={layer.id}
                  layer={layer}
                  on={Boolean(visible[layer.id])}
                  nueva={nuevas.includes(layer.id)}
                  opcion={opciones[layer.id]}
                  nota={notas[layer.id]}
                  estado={estados[layer.id]}
                  destacada={destacar?.id === layer.id ? destacar.vez : 0}
                  onToggle={onToggle}
                  onOpcion={onOpcion}
                  onReintentar={onReintentar}
                />
              ))}
            </div>
          </div>
        );
      })}
      <div className="border-t border-border px-5 pb-4 pt-3 text-xs leading-4 text-muted-foreground">
        <div className="flex min-h-8 items-center gap-3">
          <span role="status" className="min-w-0 flex-1">
            {listo
              ? "Listo: volviste a las capas de siempre."
              : DONDE[dondeGuarda] ?? "Este navegador no deja guardar tus capas: al recargar vuelven las de siempre."}
          </span>
          {cambios && onRestablecer && (
            <Button
              variant="outline"
              size="sm"
              className="h-10 shrink-0 sm:h-8"
              onClick={() => {
                onRestablecer();
                setListo(true);
              }}
            >
              Restablecer capas
            </Button>
          )}
        </div>
        <p className="mt-3">
          Ríos: ANA y red hidrométrica de SENAMHI. {notaRios ? `${notaRios} ` : null}
          Lluvia, avisos y mapas: SENAMHI. Pronóstico y nowcasting: SENAMHI.{" "}
          {ATRIBUCION_SENAMHI} Lluvia por satélite: NASA. El Niño: ENFEN, IGP y NOAA. Zonas de ríos: estimación SIFEC
          (Copernicus DEM), INDECI-PNUD 2005 y ANA. Trazo de ríos: © OpenStreetMap.
        </p>
      </div>
    </div>
  );
}
