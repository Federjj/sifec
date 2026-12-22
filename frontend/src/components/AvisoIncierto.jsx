import { CircleHelp } from "lucide-react";
import { cn } from "@/lib/utils";

// Un envío cuya respuesta no volvió (la conexión se cortó a medio camino) y que tampoco se pudo
// comprobar después: no se sabe si llegó (lib/queries.js devuelve `incierto`). En gris, como ErrorCarga y
// Mensaje (no es un error del formulario ni un nivel de peligro), y dice qué revisar antes de enviarlo
// otra vez para no duplicarlo. `children`: el texto; `accion`: un enlace o botón opcional debajo.
export default function AvisoIncierto({ children, accion, className }) {
  if (!children) return null;
  return (
    <div role="alert" className={cn("flex items-start gap-2.5 rounded-lg bg-muted px-3 py-2.5 text-sm leading-5 text-foreground", className)}>
      <CircleHelp className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <div className="min-w-0">
        <p>{children}</p>
        {accion && <div className="mt-1.5">{accion}</div>}
      </div>
    </div>
  );
}
