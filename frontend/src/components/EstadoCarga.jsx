import { Link } from "react-router-dom";
import { Check, CircleAlert, Inbox, Loader2, LogIn } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { POR_QUE_CUENTA } from "@/lib/comunidad";
import { sinPuntoFinal } from "@/lib/estadoCarga";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";

// Estados comunes de las páginas: cargando, vacío, error (con reintento), "entra para..." y el
// mensaje de un formulario. Para una tarjeta o una lista que carga, mejor los esqueletos de
// components/Esqueleto.jsx: reservan el alto final y la página no salta. Cargando queda para lo que
// no tiene una forma conocida.
// Sin colores del semáforo: rojo, naranja, amarillo y verde quieren decir nivel de peligro, y un
// error de carga no lo es. Los títulos van sin punto final.

export function Cargando({ texto = "Cargando…", className, ...props }) {
  return (
    <p role="status" className={cn("flex items-center gap-2 py-6 text-sm text-muted-foreground", className)} {...props}>
      <Loader2 className="h-4 w-4 shrink-0 animate-spin motion-reduce:animate-none" aria-hidden="true" />
      {texto}
    </p>
  );
}

// "Se consultó y no hay": título corto, explicación y, si hace falta, una acción (children).
export function Vacio({ titulo, texto, icono: Icono = Inbox, children, className }) {
  return (
    <div className={cn("px-4 py-10 text-center", className)}>
      <span className="mx-auto mb-3 grid h-10 w-10 place-items-center rounded-lg bg-muted text-muted-foreground" aria-hidden="true">
        <Icono className="h-5 w-5" />
      </span>
      <p className="text-sm font-semibold">{sinPuntoFinal(titulo)}</p>
      {texto && <p className="mx-auto mt-1 max-w-[42ch] text-sm text-muted-foreground">{texto}</p>}
      {children}
    </div>
  );
}

// Una consulta que falló, con el botón para volver a intentarlo.
//   texto         qué falló, en palabras ("No se pudo consultar las alertas. Revisa tu conexión.")
//   onReintentar  la acción; si devuelve una promesa (p. ej. p.refresh), el botón dice
//                 "Reintentando…" hasta que termine y los toques de mientras no lanzan otra consulta
//   ocupado       lo mismo, controlado desde afuera (true mientras se reintenta)
//   compacto      versión baja, para dentro de una tarjeta de la hoja: role="status" (se anuncia sin
//                 interrumpir; una falla parcial dentro de la hoja no corta lo que se está leyendo);
//                 la de página entera sigue en role="alert"
//   accion        el texto del botón ("Recargar" cuando lo que falta es el código de la página)
export function ErrorCarga({
  texto = "No se pudo cargar. Revisa tu conexión.",
  onReintentar,
  ocupado = false,
  compacto = false,
  accion = "Reintentar",
  className,
}) {
  const [enCurso, reintentar] = useAccionOcupada(onReintentar);
  const trabajando = Boolean(ocupado || enCurso);
  return (
    <div
      role={compacto ? "status" : "alert"}
      className={cn(
        "flex flex-wrap items-center rounded-lg bg-muted text-sm text-foreground",
        compacto ? "gap-2 px-3 py-2" : "gap-3 px-4 py-3",
        className
      )}
    >
      <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0 flex-1">{texto}</span>
      {onReintentar && (
        <Button
          variant="outline"
          size="sm"
          onClick={() => !trabajando && reintentar()}
          aria-disabled={trabajando || undefined}
          aria-busy={trabajando || undefined}
          className={cn("aria-disabled:cursor-wait aria-disabled:opacity-60", compacto && "h-7 px-3")}
        >
          <EtiquetaFija activa={trabajando} normal={accion} ocupada={accion === "Reintentar" ? "Reintentando…" : `${accion}…`} />
        </Button>
      )}
    </div>
  );
}

// Las dos etiquetas del botón en la misma celda: el botón mide lo que la más larga y no cambia de
// ancho al pasar a "Reintentando…". La que no se ve tampoco se lee (visibility: hidden).
export function EtiquetaFija({ activa, normal, ocupada }) {
  return (
    <span className="grid">
      <span className={cn("col-start-1 row-start-1", activa && "invisible")}>{normal}</span>
      <span className={cn("col-start-1 row-start-1", !activa && "invisible")}>{ocupada}</span>
    </span>
  );
}

// Bloque "Entra para ..." de las rutas protegidas: el contenido público se ve igual; esto solo
// invita a entrar. `que`: "reportar", "votar", "comentar", "chatear".
export function EntraPara({ que, className, compacto = false }) {
  return (
    <div className={cn("rounded-xl bg-muted p-4 text-sm", className)}>
      <p className="font-semibold">Entra para {que}</p>
      {!compacto && <p className="mt-0.5 text-muted-foreground">{POR_QUE_CUENTA}</p>}
      <Button asChild className="mt-3">
        <Link to="/cuenta">
          <LogIn className="h-4 w-4" />
          Iniciar sesión o crear cuenta
        </Link>
      </Button>
    </div>
  );
}

// Mensaje corto de resultado bajo un formulario (ok o error), con su ícono: nunca solo el color.
// El error va en la tinta roja de los formularios; el ok, en gris con un visto.
export function Mensaje({ tipo = "error", children, className }) {
  if (!children) return null;
  const error = tipo === "error";
  const Icono = error ? CircleAlert : Check;
  return (
    <p
      role={error ? "alert" : "status"}
      className={cn("flex items-start gap-2 rounded-lg bg-muted px-3 py-2 text-sm", error ? "text-tinta-emergencia" : "text-foreground", className)}
    >
      <Icono className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
      <span className="min-w-0">{children}</span>
    </p>
  );
}
