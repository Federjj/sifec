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
          "inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1.5 text-sm font-semibold tabular-nums transition-colors disabled:opacity-60",
          // el voto elegido en gris oscuro para los dos: el ícono dice cuál es. Verde y rojo quedan para
          // los niveles de peligro (un "en contra" no es una emergencia)
          activo ? "border-foreground bg-foreground text-background" : "border-border bg-card hover:bg-accent"
        )}
      >
        <Icon className="h-4 w-4" aria-hidden="true" />
        {n}
      </button>
    );
  };

  return (
    <div className={cn("flex flex-wrap items-center gap-2", className)}>
      {boton(1, ThumbsUp, reporte.likes ?? 0, "A favor")}
      {boton(-1, ThumbsDown, reporte.dislikes ?? 0, "En contra")}
      {aviso === "entrar" ? (
        <span className="text-xs text-muted-foreground">
          <Link to="/cuenta" className="font-medium underline">
            Entra
          </Link>{" "}
          para votar.
        </span>
      ) : aviso ? (
        // un voto que no se pudo guardar no es un nivel de peligro: gris, con su ícono (como ErrorCarga)
        <span role="alert" className="inline-flex min-w-0 items-start gap-1.5 text-xs text-foreground">
          <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="min-w-0">{aviso}</span>
        </span>
      ) : null}
    </div>
  );
}
