import { cn } from "@/lib/utils";
import { etiquetaDia, fechaDeOpcion } from "@/lib/pronostico";
import { diaCorto, fechaPeru } from "@/lib/tiempo";

const OPCIONES = ["ahora", "manana", "pasado"];
const mayuscula = (s) => s.replace(/^./, (c) => c.toUpperCase());

// Hoy / Mañana / Mié 23: mueve a la vez los avisos y el pronóstico del mapa (opción vinculada "dia" de
// las dos capas). Un control de una sola línea, 36 px como los demás botones del mapa; el día elegido va
// sobre una superficie más oscura. Dentro del panel va a lo ancho y sin sombra (`plano`).
export default function DiaSelector({ valor = "ahora", onCambiar, plano = false, className }) {
  const hoy = fechaPeru();
  return (
    <div
      role="group"
      aria-label="Día de los avisos y del pronóstico en el mapa"
      className={cn("inline-flex h-9 items-stretch gap-0.5 rounded-lg p-0.5", plano ? "w-full bg-foreground/[0.06]" : "border border-border bg-card shadow-flota", className)}
    >
      {OPCIONES.map((o, i) => {
        const fecha = fechaDeOpcion(o);
        const activo = valor === o;
        return (
          <button
            key={o}
            type="button"
            aria-pressed={activo}
            title={diaCorto(fecha)}
            onClick={() => onCambiar(o)}
            className={cn(
              "whitespace-nowrap rounded-md px-3 text-[13px] font-medium transition-colors duration-rapida",
              plano && "flex-1",
              activo ? (plano ? "bg-card text-foreground shadow-chica" : "bg-foreground/[0.07] text-foreground") : "text-muted-foreground hover:text-foreground"
            )}
          >
            {i === 2 ? mayuscula(diaCorto(fecha)) : etiquetaDia(fecha, hoy)}
          </button>
        );
      })}
    </div>
  );
}
