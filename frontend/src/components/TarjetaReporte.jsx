import { useState } from "react";
import { Link } from "react-router-dom";
import { ChevronRight, MapPin } from "lucide-react";
import IconoReporte from "@/components/IconoReporte";
import Votos from "@/components/Votos";
import { Button } from "@/components/ui/button";
import { ESTADO_REPORTE, hace, nombreReporte, textoDistancia, venceEn } from "@/lib/comunidad";
import { cn } from "@/lib/utils";

// acciones del pie (ver en el mapa, detalle): quietas, en gris; 40 px de alto en el celular, como los votos
const ACCION = "h-10 px-2.5 text-muted-foreground hover:text-foreground sm:h-9";

// Un reporte ciudadano: tipo con su ícono, hace cuánto y a qué distancia (si se conoce), estado según la
// comunidad, descripción, foto, votos, "Ver en el mapa" y el enlace al detalle. En la lista va en una
// tarjeta de línea fina; `detalle` = la página del reporte: sin tarjeta (la columna ya es la superficie),
// el ícono y el nombre más grandes, la descripción entera y sin el enlace al detalle. La foto reserva su
// alto (4:3) antes de llegar, así la lista no salta; si no se puede cargar, se quita. Si cambian el
// relleno o el alto de sus líneas, cambiar lo mismo en EsqReporte (components/Esqueleto.jsx).
export default function TarjetaReporte({ r, miVoto, onCambio, onVerMapa, detalle = false, className }) {
  const descartado = r.estado === "descartado";
  const [fotoRota, setFotoRota] = useState(false);
  const distancia = r.distanciaKm != null ? textoDistancia(r.distanciaKm) : null;
  return (
    <article className={cn(!detalle && "rounded-xl border border-border bg-card p-4", descartado && "opacity-75", className)}>
      <div className="flex items-start gap-3">
        <IconoReporte tipo={r.tipo} tamano={detalle ? "lg" : "md"} />
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-baseline gap-x-2">
            <h2 className={cn("font-semibold", detalle ? "text-base leading-6" : "text-sm leading-5")}>{nombreReporte(r)}</h2>
            <span className="text-xs text-muted-foreground">
              {hace(r.creado_en)}
              {distancia && ` · ${distancia}`}
            </span>
          </div>
          <p className="text-xs text-muted-foreground">
            {ESTADO_REPORTE[r.estado] ?? "Sin confirmar"} · {venceEn(r.expira_en)}
          </p>
          {r.descripcion && (
            <p className={cn("mt-2 whitespace-pre-line text-sm leading-5", !detalle && "line-clamp-3")}>{r.descripcion}</p>
          )}
        </div>
      </div>
      {r.foto_url && !fotoRota && (
        <a href={r.foto_url} target="_blank" rel="noopener noreferrer" className="mt-3 block rounded-md">
          <img
            src={r.foto_url}
            alt={`Foto del reporte: ${nombreReporte(r)}`}
            loading="lazy"
            width={1280}
            height={960}
            onError={() => setFotoRota(true)}
            className="aspect-[4/3] h-auto w-full rounded-md bg-muted object-cover"
          />
        </a>
      )}
      {/* los botones fantasma corren su relleno hacia afuera: el ícono del primer voto queda en la línea
          del contenido y el último enlace, en el borde derecho */}
      <div className="mt-3 flex flex-wrap items-center gap-x-2 gap-y-1">
        <Votos reporte={r} miVoto={miVoto} onCambio={onCambio} className="-ml-2.5" />
        <span className="-mr-2.5 ml-auto flex items-center">
          {onVerMapa && r.lat != null && (
            <Button type="button" variant="ghost" size="sm" className={ACCION} onClick={() => onVerMapa(r)}>
              <MapPin aria-hidden="true" />
              Ver en el mapa
            </Button>
          )}
          {!detalle && (
            <Button asChild variant="ghost" size="sm" className={cn(ACCION, "gap-1")}>
              <Link to={`/comunidad/${r.id}`}>
                Detalle y comentarios
                <ChevronRight aria-hidden="true" />
              </Link>
            </Button>
          )}
        </span>
      </div>
    </article>
  );
}
