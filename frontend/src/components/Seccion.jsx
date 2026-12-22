import { forwardRef } from "react";
import { cn } from "@/lib/utils";

// Una sección del panel "Tu zona" (el río, la lluvia, los próximos días...): separada de la anterior por
// una línea fina, con su título, un detalle opcional (de dónde sale el dato) y una acción a la derecha.
// Sin cajas: la columna ya es una superficie, y una tarjeta por sección partía la lectura en bloques.
//   titulo   "Lluvia cerca de ti"
//   detalle  línea gris debajo ("Estaciones automáticas de SENAMHI")
//   accion   un nodo a la derecha del título (un enlace, un botón chico)
//   como     el nivel del título: h3 (bajo el título de un panel) o h2 (una sección de primer nivel de una
//            página, debajo de su h1, como las de Alertas)
const Seccion = forwardRef(function Seccion({ titulo, detalle, accion, como: Titulo = "h3", className, children, ...props }, ref) {
  return (
    <section ref={ref} className={cn("scroll-mt-2 border-t border-border py-5", className)} aria-label={typeof titulo === "string" ? titulo : undefined} {...props}>
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          <Titulo className="text-sm font-semibold leading-5">{titulo}</Titulo>
          {detalle && <p className="text-[13px] leading-5 text-muted-foreground">{detalle}</p>}
        </div>
        {accion}
      </div>
      <div className="mt-3">{children}</div>
    </section>
  );
});

export default Seccion;
