import { useEffect, useRef } from "react";
import { Link, useNavigate } from "react-router-dom";
import { ArrowLeft, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { DISCLAIMER } from "@/lib/comunidad";

// Marco de una página que se dibuja sobre el mapa: cabecera con el título (h1, recibe el foco al
// entrar, para los lectores de pantalla y el teclado), botón para volver, cuerpo con scroll y, si
// `disclaimer`, el texto legal al pie (Alertas, Comunidad y Chat). `volver` es la ruta del botón
// de atrás (por defecto, el mapa); `acciones` va a la derecha del título.
export default function PanelPagina({ titulo, subtitulo, volver = "/", acciones, disclaimer = false, pie, className, children }) {
  const h1 = useRef(null);
  const navigate = useNavigate();
  useEffect(() => {
    document.title = `${titulo} · SIFEC`;
    h1.current?.focus({ preventScroll: true });
    return () => {
      document.title = "SIFEC";
    };
  }, [titulo]);
  return (
    <div className="flex min-h-0 flex-1 flex-col bg-card">
      <header className="flex items-start gap-2 px-5 pb-3 pt-4">
        {volver && (
          <Button variant="ghost" size="icon" className="-ml-2 shrink-0 lg:hidden" onClick={() => navigate(volver)} aria-label="Volver al mapa">
            <ArrowLeft className="!size-5" aria-hidden="true" />
          </Button>
        )}
        <div className="min-w-0 flex-1 pt-1">
          <h1 ref={h1} tabIndex={-1} className="text-xl font-semibold leading-7 tracking-[-0.01em] outline-none">
            {titulo}
          </h1>
          {subtitulo && <p className="mt-0.5 text-[13px] leading-5 text-muted-foreground">{subtitulo}</p>}
        </div>
        {acciones}
        {volver && (
          <Button asChild variant="ghost" size="icon" className="-mr-2 hidden shrink-0 text-muted-foreground hover:text-foreground lg:inline-flex" aria-label="Cerrar y volver al mapa">
            <Link to={volver}>
              <X className="!size-[18px]" aria-hidden="true" />
            </Link>
          </Button>
        )}
      </header>
      <div className={cn("con-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain px-5 pb-6 pt-1", className)}>{children}</div>
      {(disclaimer || pie) && (
        <footer className="border-t border-border px-5 py-2.5 text-xs text-muted-foreground">
          {pie}
          {disclaimer && <p>{DISCLAIMER}</p>}
        </footer>
      )}
    </div>
  );
}
