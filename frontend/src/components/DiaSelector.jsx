import { cn } from "@/lib/utils";
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/components/ui/tooltip";
import { etiquetaDia, fechaDeOpcion } from "@/lib/pronostico";
import { diaCorto, fechaPeru } from "@/lib/tiempo";

const OPCIONES = ["ahora", "manana", "pasado"];

// Hoy / Mañana / (día de pasado mañana): mueve a la vez los avisos y el pronóstico del mapa
// (opción vinculada "dia" de las dos capas). Desde sm, la fecha corta debajo. Sobre el mapa flota
// con shadow-flota; dentro de la hoja (className con "shadow-none") va sin sombra: cn (lib/utils.js)
// ya sabe que shadow-flota es una sombra y deja la última.
export default function DiaSelector({ valor = "ahora", onCambiar, className }) {
  const hoy = fechaPeru();
  return (
    <TooltipProvider delayDuration={500}>
      <Tooltip>
        <TooltipTrigger asChild>
          <div
            role="group"
            aria-label="Día de los avisos y del pronóstico"
            className={cn("inline-flex gap-1 rounded-xl border border-border bg-card p-1 shadow-flota", className)}
          >
            {OPCIONES.map((o) => {
              const fecha = fechaDeOpcion(o);
              const activo = valor === o;
              return (
                <button
                  key={o}
                  type="button"
                  aria-pressed={activo}
                  onClick={() => onCambiar(o)}
                  className={cn(
                    "rounded-lg px-3 py-1.5 text-left text-sm font-semibold leading-4 transition-colors duration-rapida sm:py-1",
                    activo ? "bg-foreground text-background" : "text-muted-foreground hover:bg-accent hover:text-foreground"
                  )}
                >
                  <span className="block">{etiquetaDia(fecha, hoy)}</span>
                  <span
                    className={cn(
                      "hidden text-xs font-medium leading-4 tabular-nums sm:block",
                      activo ? "text-background/80" : "text-muted-foreground"
                    )}
                  >
                    {diaCorto(fecha)}
                  </span>
                </button>
              );
            })}
          </div>
        </TooltipTrigger>
        <TooltipContent side="bottom">Cambia el día de los avisos y del pronóstico en el mapa</TooltipContent>
      </Tooltip>
    </TooltipProvider>
  );
}
