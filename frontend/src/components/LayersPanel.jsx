import { useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronUp, CircleAlert } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import Glifo from "@/components/Glifo";
import InsigniaCapa from "@/components/InsigniaCapa";
import { cn } from "@/lib/utils";
import { GRUPOS } from "@/map/layers";
import { conError } from "@/map/estadoCapas";
import { ATRIBUCION_SENAMHI } from "@/map/senamhi";

// Grises de la escala neutra para las muestras (bordes punteados, aros): los del tema.
const GRIS_TEXTO = "hsl(var(--muted-foreground))";
const GRIS_BORDE = "hsl(var(--border))";

// Muestra de color de la leyenda: punto (marcadores), anillo (borde de un marcador),
// gota (reportes) o cuadro translúcido (áreas sombreadas). Con `forma`: insignia de un aviso
// (aro del color con su glifo), disco del pronóstico (blanco con su glifo; punteado = "tendencia
// a"), mancha del nowcasting (cuadro con borde punteado), rayado (zona estimada junto a un río),
// línea (un río resaltado; punteada = faja marginal), disco de un río (blanco con aro), rombo
// (desborde pasado), punto (lugar nombrado en un aviso), círculo (zona alrededor de una estación) o
// franja (banda punteada de atención junto a un río del país).
function Muestra({ color, zona, gota, anillo, forma, glifo, punteado }) {
  if (forma === "insignia")
    return (
      <span
        className="grid h-[18px] w-[18px] shrink-0 place-items-center rounded-full bg-white"
        style={{ border: `2.5px solid ${color}` }}
      >
        <Glifo nombre={glifo} className="h-3 w-3" />
      </span>
    );
  if (forma === "disco")
    return (
      <span
        className="grid h-[18px] w-[18px] shrink-0 place-items-center rounded-full bg-white shadow"
        style={punteado ? { border: `1.5px dashed ${GRIS_TEXTO}` } : undefined}
      >
        <Glifo nombre={glifo} className="h-3.5 w-3.5" />
      </span>
    );
  if (forma === "mancha")
    return (
      <span
        className="h-3 w-3 shrink-0 rounded-[3px]"
        style={{ background: `${color}8C`, border: `1.5px dashed ${color}` }}
      />
    );
  if (forma === "rayado")
    return (
      <span
        className="h-3 w-3 shrink-0 rounded-[3px]"
        style={{ background: `repeating-linear-gradient(45deg, ${color} 0 2px, #fff9 2px 5px)`, border: `1.5px solid ${color}` }}
      />
    );
  if (forma === "linea")
    return (
      <span
        className="h-1 w-4 shrink-0 rounded-sm"
        style={punteado ? { borderTop: `2px dashed ${color}` } : { background: color, boxShadow: `0 0 0 1.5px #fff, 0 0 0 2.5px ${GRIS_BORDE}` }}
      />
    );
  if (forma === "circulo")
    return <span className="h-3 w-3 shrink-0 rounded-full" style={{ background: `${color}2E`, border: `1.5px solid ${color}` }} />;
  // franja de atención junto a un río del país: contorno punteado y relleno muy suave
  if (forma === "franja")
    return <span className="h-3 w-4 shrink-0 rounded-[3px]" style={{ background: `${color}1F`, border: `1.5px dashed ${color}` }} />;
  if (forma === "rio")
    return <span className="h-[18px] w-[18px] shrink-0 rounded-full bg-white shadow" style={{ border: `3px solid ${color}` }} />;
  if (forma === "rombo")
    return <span className="mx-px h-2.5 w-2.5 shrink-0 rotate-45 rounded-[2px] border border-white shadow" style={{ background: color }} />;
  if (forma === "punto")
    return <span className="mx-0.5 h-2 w-2 shrink-0 rounded-full" style={{ background: color, boxShadow: `0 0 0 2px #fff, 0 0 0 3px ${GRIS_BORDE}` }} />;
  return (
    <span
      className={cn(
        "h-3 w-3 shrink-0",
        gota ? "-rotate-45 rounded-[50%_50%_50%_0]" : zona ? "rounded-[3px]" : "rounded-full",
        zona && "border"
      )}
      style={
        anillo
          ? { background: "transparent", border: `2px solid ${color}` }
          : zona
            ? { background: `${color}66`, borderColor: color }
            : { background: color }
      }
    />
  );
}

// Una capa encendida que no cargó (estado de MapView: error o atrasada) o cuya nota dice que una
// fuente falló ({texto, estado: "falla"} de las capas con el latido del worker, o el "error" del
// nowcasting) lo muestra siempre, sin abrir la descripción; si no cargó, con Reintentar.
const NOTA_FALLA = new Set(["falla", "error"]);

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
  // la capa que se acaba de prender desde otro lado (p. ej. el panel El Niño) se trae a la vista
  // y se marca un momento; `destacada` es un contador (0 = no)
  useEffect(() => {
    if (!destacada) return;
    ref.current?.scrollIntoView({ block: "start", behavior: "smooth" });
    setAnillo(true);
    setAbierta(true);
    const t = setTimeout(() => setAnillo(false), 2500);
    return () => clearTimeout(t);
  }, [destacada]);
  return (
    <div ref={ref} className={cn("rounded-md transition-shadow", anillo && "ring-1 ring-primary/40")}>
      <label className="flex cursor-pointer items-center gap-3 rounded-md px-1.5 py-1.5 text-sm hover:bg-accent">
        <Icon className="h-4 w-4 shrink-0 text-muted-foreground" />
        <span className="leading-tight">
          {label}
          {insignia && <InsigniaCapa tipo={insignia} className="relative -top-px whitespace-nowrap" />}
          {nueva && (
            <span className="relative -top-px ml-1 whitespace-nowrap rounded bg-muted px-1.5 text-xs font-medium leading-4 text-foreground">
              Nueva
            </span>
          )}
        </span>
        <Switch className="ml-auto shrink-0" checked={on} onCheckedChange={() => onToggle(id)} />
      </label>
      {on && falla && (
        <div className="mb-1 ml-9 mt-1 flex items-start gap-2 rounded-lg bg-muted px-3 py-2 text-xs text-foreground">
          <CircleAlert className="mt-px h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <div className="min-w-0">
            <p>{textoNota}</p>
            {noCargo && onReintentar && (
              <Button variant="outline" size="sm" className="mt-2 h-7 bg-card px-2.5 text-xs" onClick={() => onReintentar(id)}>
                Reintentar
              </Button>
            )}
          </div>
        </div>
      )}
      {on && hayDescripcion && (
        <button
          type="button"
          onClick={() => setAbierta((a) => !a)}
          aria-expanded={abierta}
          className="ml-9 mt-0.5 inline-flex items-center gap-1 text-xs text-muted-foreground hover:text-foreground"
        >
          {abierta ? <ChevronUp className="h-4 w-4" /> : <ChevronDown className="h-4 w-4" />}
          {abierta ? "Ocultar descripción" : "Ver descripción"}
        </button>
      )}
      {on && (
        <div className="mb-2 ml-9 mt-1 flex flex-col gap-2">
          {opciones && (
            <select
              value={opcion ?? opciones.defecto}
              onChange={(e) => onOpcion(id, e.target.value)}
              className="w-full rounded-md border border-border bg-background px-2 py-1 text-xs"
              aria-label={opciones.etiqueta}
            >
              {opciones.valores.map((v) => (
                <option key={v.valor} value={v.valor}>
                  {v.etiqueta}
                </option>
              ))}
            </select>
          )}
          {abierta && textoNota && !falla && <div className="text-xs text-foreground">{textoNota}</div>}
          {abierta &&
            leyenda.map((item) => (
              <div key={item.label} className="flex items-center gap-2 text-xs text-muted-foreground">
                <Muestra {...item} />
                {item.label}
              </div>
            ))}
          {abierta && fuente && <div className="text-xs text-muted-foreground">{fuente}</div>}
        </div>
      )}
    </div>
  );
}

// Pie del panel: dónde se guardan las capas (useLayerVisibility) y "Restablecer capas" si algo
// difiere de lo de siempre; al restablecer, un aviso corto.
const DONDE = {
  navegador: "Tus capas se guardan en este navegador.",
  cuenta: "Tus capas se guardan en tu cuenta.",
};
const LISTO_MS = 3000;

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
  onToggle,
  onOpcion,
  onRestablecer,
  onReintentar, // (id) => vuelve a pedir una capa encendida que no cargó
}) {
  const [listo, setListo] = useState(false);
  useEffect(() => {
    if (!listo) return undefined;
    const t = setTimeout(() => setListo(false), LISTO_MS);
    return () => clearTimeout(t);
  }, [listo]);
  return (
    // a 72 px del borde derecho: 16 + 36 (columna de herramientas de Mapa.jsx) + 20 de aire
    <div
      id="panel-capas"
      data-tapa-mapa
      className="absolute right-[72px] top-4 z-[601] max-h-[calc(100%-2rem)] w-72 overflow-y-auto rounded-xl border border-border bg-popover p-4 shadow-panel"
    >
      <h2 className="mb-2 text-sm font-semibold">Capas del mapa</h2>
      {GRUPOS.map((grupo) => {
        const deGrupo = layers.filter((l) => l.grupo === grupo);
        if (!deGrupo.length) return null;
        return (
          <div key={grupo} className="mb-2">
            <h3 className="mb-1 mt-3 text-xs font-medium text-muted-foreground">{grupo}</h3>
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
        );
      })}
      <div className="mt-3 flex items-center gap-2 border-t border-border pt-2 text-xs text-muted-foreground">
        <span role="status" className="min-w-0 flex-1">
          {listo
            ? "Listo: volviste a las capas de siempre."
            : DONDE[dondeGuarda] ?? "Este navegador no deja guardar tus capas: al recargar vuelven las de siempre."}
        </span>
        {cambios && onRestablecer && (
          <button
            type="button"
            onClick={() => {
              onRestablecer();
              setListo(true);
            }}
            className="shrink-0 rounded-md border border-border px-2 py-1 font-medium text-foreground hover:bg-accent"
          >
            Restablecer capas
          </button>
        )}
      </div>
      <p className="mt-2 text-xs text-muted-foreground">
        Ríos: ANA y red hidrométrica de SENAMHI. Lluvia, avisos y mapas: SENAMHI. Pronóstico y nowcasting: SENAMHI.{" "}
        {ATRIBUCION_SENAMHI} Lluvia por satélite: NASA. El Niño: ENFEN, IGP y NOAA. Zonas de ríos: estimación SIFEC
        (Copernicus DEM), INDECI-PNUD 2005 y ANA. Trazo de ríos: © OpenStreetMap.
      </p>
    </div>
  );
}
