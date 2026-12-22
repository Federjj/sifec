import { useState } from "react";
import { Link } from "react-router-dom";
import { CircleAlert, ThumbsDown, ThumbsUp } from "lucide-react";
import { cn } from "@/lib/utils";
import { useSesion } from "@/hooks/useSesion";
import { getReporte, votar } from "@/lib/queries";
import { mensajeErrorBD, vigente } from "@/lib/comunidad";

// Botones "a favor" / "en contra" de un reporte con sus contadores. Con sesión votan (upsert en
// voto; tocar el mismo voto lo quita); sin sesión invitan a entrar. Los contadores los recalcula
// la BD: tras votar se vuelve a pedir el reporte y se avisa con onCambio(reporte, miVoto).
export default function Votos({ reporte, miVoto = null, onCambio, className }) {
  const { conSesion } = useSesion();
  const [enviando, setEnviando] = useState(false);
  const [aviso, setAviso] = useState(null);
  const vencido = !vigente(reporte);

  const tocar = async (valor) => {
    if (!conSesion) {
      setAviso("entrar");
      return;
    }
    if (vencido) {
      setAviso("Este reporte ya venció: no admite votos.");
      return;
    }
    setEnviando(true);
    setAviso(null);
    const nuevo = miVoto === valor ? null : valor;
    const { error } = await votar(reporte.id, nuevo);
    if (error) {
      setAviso(mensajeErrorBD(error, "votar"));
    } else {
      const fresco = await getReporte(reporte.id).catch(() => null);
      onCambio?.(fresco ?? reporte, nuevo);
    }
    setEnviando(false);
  };

  const boton = (valor, Icon, n, etiqueta) => {
    const activo = miVoto === valor;
    return (
      <button
        type="button"
        onClick={() => tocar(valor)}
        disabled={enviando}
        aria-pressed={activo}
        aria-label={`${etiqueta}: ${n}`}
        className={cn(
          // 40 px de alto en el celular (se tocan con el dedo), 36 desde sm
          "inline-flex h-10 min-w-[3.5rem] items-center justify-center gap-1.5 rounded-lg px-2.5 text-sm font-medium tabular-nums transition-[background-color,color,transform] duration-rapida active:scale-[0.98] disabled:opacity-60 sm:h-9",
          // el voto elegido en el azul de lo elegido y con el ícono relleno (no solo el color lo dice), igual
          // para los dos: verde y rojo quedan para los niveles de peligro (un "en contra" no es una emergencia)
          activo ? "bg-primary/[0.08] text-primary" : "text-muted-foreground hover:bg-foreground/[0.06] hover:text-foreground"
        )}
      >
        <Icon className={cn("h-4 w-4", activo && "fill-current")} aria-hidden="true" />
        {n}
      </button>
    );
  };

  return (
    <div className={cn("flex flex-wrap items-center gap-x-1 gap-y-1", className)}>
      {boton(1, ThumbsUp, reporte.likes ?? 0, "A favor")}
      {boton(-1, ThumbsDown, reporte.dislikes ?? 0, "En contra")}
      {aviso === "entrar" ? (
        <span className="ml-1 text-xs leading-5 text-muted-foreground">
          <Link to="/cuenta" className="enlace">
            Entra
          </Link>{" "}
          para votar.
        </span>
      ) : aviso ? (
        // un voto que no se pudo guardar no es un nivel de peligro: gris, con su ícono (como ErrorCarga)
        <span role="alert" className="ml-1 inline-flex min-w-0 items-start gap-1.5 text-xs leading-5 text-foreground">
          <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="min-w-0">{aviso}</span>
        </span>
      ) : null}
    </div>
  );
}
