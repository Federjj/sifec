import { CloudRain, ExternalLink, Megaphone, Waves } from "lucide-react";
import NivelBadge from "@/components/NivelBadge";
import { etiquetaAlerta, fuenteAlerta, nivelDe, notaAlcance, textoZonas, tituloAlerta } from "@/lib/alertas";
import { horaPeru, momentoPeru } from "@/lib/tiempo";
import { cifra } from "@/lib/formato";
import { cn } from "@/lib/utils";

// El ícono del tipo junto al título: la forma dice qué es (el nivel ya va en la insignia, con su color,
// su ícono y su rótulo). Aviso de SENAMHI por lluvias, aviso hidrológico o río de ANA, lluvia medida.
const ICONO_TIPO = { aviso: Megaphone, aviso_hidro: Waves, caudal: Waves, nivel_bajo: Waves, lluvia: CloudRain };

// Una alerta de la vista alerta_actual (o de la tabla alerta), ya agrupada por lib/alertas.js
// agruparAlertas: nivel con color y rótulo (el que cuenta en el departamento: "Aviso rojo en parte"),
// referencia, zonas, por qué cuenta menos que su color oficial (notaAlcance), detalle en lenguaje claro,
// hora (o cuándo empieza, si todavía no rige), fuente y enlace. La lluvia medida se marca siempre como no
// oficial. `depto`: con "Mi zona", el departamento (la nota dice solo lo de ese departamento).
export default function TarjetaAlerta({ a, depto = null, className }) {
  const nivel = nivelDe(a);
  const fuente = fuenteAlerta(a);
  const zonas = textoZonas(a.zonas ?? (a.zona ? [a.zona] : []), depto);
  const nota = notaAlcance(a, { depto });
  const empieza = a.desde && Date.parse(a.desde) > Date.now() ? a.desde : null;
  const Icono = ICONO_TIPO[a.tipo];
  return (
    <article className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex flex-wrap items-center gap-2">
        <NivelBadge nivel={nivel} etiqueta={etiquetaAlerta(a)} />
        {!fuente.oficial && (
          <span className="rounded border border-dashed border-muted-foreground/60 px-1.5 text-xs font-medium text-muted-foreground">No oficial</span>
        )}
        {a.vigente === false && <span className="text-xs text-muted-foreground">ya no está vigente</span>}
        <span className="ml-auto text-xs tabular-nums text-muted-foreground">
          {empieza ? `empieza ${momentoPeru(empieza)}` : a.ts ? horaPeru(a.ts) : ""}
        </span>
      </div>
      <h3 className="mt-2 flex items-start gap-1.5 text-sm font-semibold leading-snug">
        {Icono && <Icono className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />}
        <span className="min-w-0">{tituloAlerta(a)}</span>
      </h3>
      {zonas && <p className="text-xs text-muted-foreground">{zonas}</p>}
      {nota && <p className="mt-1 text-xs text-foreground">{nota}</p>}
      {a.detalle && <p className="mt-2 text-sm leading-snug">{a.detalle}</p>}
      {a.tipo === "lluvia" && a.valor != null && a.umbral != null && (
        <p className="mt-1 text-xs text-muted-foreground">
          Midió <span className="tabular-nums">{cifra(a.valor, 1)}</span> mm en {a.ventana_h === 6 ? "6 horas" : "1 hora"}; la referencia de SENAMHI para esa
          estación es <span className="tabular-nums">{cifra(a.umbral, 1)}</span> mm.
          Es la lectura de una sola estación, no un aviso oficial.
        </p>
      )}
      <p className="mt-2 flex flex-wrap items-center gap-x-2 text-xs text-muted-foreground">
        <span>Fuente: {fuente.nombre}</span>
        {fuente.url && (
          <a href={fuente.url} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 underline hover:text-foreground">
            {fuente.oficial ? "Ver la fuente oficial" : "Ver en SENAMHI"}
            <ExternalLink className="h-4 w-4" aria-hidden="true" />
          </a>
        )}
      </p>
    </article>
  );
}
