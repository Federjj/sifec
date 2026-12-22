import NivelBadge from "@/components/NivelBadge";
import { etiquetaAlerta, fuenteAlerta, nivelDe, notaAlcance, textoZonas, tituloAlerta } from "@/lib/alertas";
import { horaPeru, momentoPeru } from "@/lib/tiempo";
import { cifra } from "@/lib/formato";
import { cn } from "@/lib/utils";

// Una alerta de la vista alerta_actual (o de la tabla alerta), ya agrupada por lib/alertas.js
// agruparAlertas: el nivel con su cuadrito y su rótulo (el que cuenta en el departamento: "Aviso rojo en
// parte"), referencia, zonas, por qué cuenta menos que su color oficial (notaAlcance), detalle en lenguaje
// claro, hora (o cuándo empieza, si todavía no rige), fuente y enlace. La lluvia medida se marca siempre
// como no oficial. `depto`: con "Mi zona", el departamento (la nota dice solo lo de ese departamento).
// Si cambian el relleno o el alto de sus líneas, cambiar lo mismo en EsqAlerta (components/Esqueleto.jsx).
export default function TarjetaAlerta({ a, depto = null, className }) {
  const nivel = nivelDe(a);
  const fuente = fuenteAlerta(a);
  const zonas = textoZonas(a.zonas ?? (a.zona ? [a.zona] : []), depto);
  const nota = notaAlcance(a, { depto });
  const empieza = a.desde && Date.parse(a.desde) > Date.now() ? a.desde : null;
  const hora = empieza ? `empieza ${momentoPeru(empieza)}` : a.ts ? horaPeru(a.ts) : "";
  return (
    <article className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex items-start gap-x-3">
        <div className="flex min-w-0 flex-1 flex-wrap items-center gap-x-2 gap-y-1">
          <NivelBadge nivel={nivel} etiqueta={etiquetaAlerta(a)} />
          {/* la lluvia medida no es un aviso oficial: lo dice junto al nivel, en gris */}
          {!fuente.oficial && <span className="rounded-sm bg-foreground/[0.06] px-1.5 text-xs font-medium leading-5 text-muted-foreground">No oficial</span>}
          {a.vigente === false && <span className="text-xs leading-5 text-muted-foreground">ya no está vigente</span>}
        </div>
        {hora && <span className="shrink-0 text-xs leading-5 tabular-nums text-muted-foreground">{hora}</span>}
      </div>
      <h3 className="mt-2 text-sm font-semibold leading-5">{tituloAlerta(a)}</h3>
      {zonas && <p className="text-xs text-muted-foreground">{zonas}</p>}
      {nota && <p className="mt-1 text-[13px] leading-5 text-foreground">{nota}</p>}
      {a.detalle && <p className="mt-2 text-sm leading-5">{a.detalle}</p>}
      {a.tipo === "lluvia" && a.valor != null && a.umbral != null && (
        <p className="mt-1 text-xs text-muted-foreground">
          Midió <span className="tabular-nums">{cifra(a.valor, 1)}</span> mm en {a.ventana_h === 6 ? "6 horas" : "1 hora"}; la referencia de SENAMHI para esa
          estación es <span className="tabular-nums">{cifra(a.umbral, 1)}</span> mm. Es la lectura de una sola estación, no un aviso oficial.
        </p>
      )}
      <p className="mt-2 text-xs text-muted-foreground">
        Fuente: {fuente.nombre}
        {fuente.url && (
          <>
            {" · "}
            <a href={fuente.url} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
              {fuente.oficial ? "Ver la fuente oficial" : "Ver en SENAMHI"}
            </a>
          </>
        )}
      </p>
    </article>
  );
}
