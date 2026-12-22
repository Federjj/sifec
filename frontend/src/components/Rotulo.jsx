import { isValidElement } from "react";
import { cn } from "@/lib/utils";

// Rótulo de sección ("A dónde acudir", "Pronóstico de SENAMHI"): 12/16 px, peso medio, gris, en
// minúscula de oración y sin espaciado de letras. Reemplaza las etiquetas chicas en mayúsculas
// espaciadas (MAYÚSCULAS + tracking-wider). El texto se escribe como se lee: "Lluvia cerca de ti".
//   as      etiqueta HTML (h3 por defecto; "p" o "span" si no es un encabezado)
//   icono   opcional: un componente de lucide (se dibuja a 16 px, del color del texto) o un
//           elemento ya armado (<Droplets className="h-4 w-4" />). Nunca con un color propio: el
//           color es de los niveles y del agua.
export function Rotulo({ as: Etiqueta = "h3", icono: Icono, className, children, ...props }) {
  if (!Icono) {
    return (
      <Etiqueta className={cn("text-xs font-medium text-muted-foreground", className)} {...props}>
        {children}
      </Etiqueta>
    );
  }
  return (
    <Etiqueta className={cn("flex items-center gap-2 text-xs font-medium text-muted-foreground", className)} {...props}>
      {isValidElement(Icono) ? Icono : <Icono className="h-4 w-4 shrink-0" aria-hidden="true" />}
      <span className="min-w-0">{children}</span>
    </Etiqueta>
  );
}

export default Rotulo;
