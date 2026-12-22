import { CloudOff, WifiOff } from "lucide-react";
import { cn } from "@/lib/utils";
import { textoConexion } from "@/lib/estadoCarga";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";
import { EtiquetaFija } from "@/components/EstadoCarga";

// Franja fina de conexión, visible en todos los anchos (la de la Sidebar no existe en el celular).
// Dice la verdad sobre lo que se ve, en gris: no es un nivel de peligro, no lleva colores del
// semáforo.
//   sin red        "Sin conexión. Se muestra lo último que se recibió, de las 19:11."
//   falló el ciclo "No se pudo actualizar. Datos de las 19:11."
//   todo bien      nada: la región role=status queda montada y vacía, así el lector de pantalla
//                  anuncia el aviso cuando aparece
// Props: enLinea (useConexion), ultimoOk y fallando (usePanorama; si faltan, no se inventa una
// hora), onReintentar opcional (p.refresh: si devuelve una promesa, el botón dice "Reintentando…"
// hasta que termine) y className: solo dónde va (posición, márgenes, z-index, ancho), porque la caja
// queda montada aunque no haya aviso; el fondo, el borde y el relleno los pone la franja, y solo
// cuando hay algo que decir (un bg o una sombra en className se verían como una caja vacía).
// "Reintentar" es un enlace de texto; su área de toque crece hacia arriba y abajo (::before) sin
// engordar la franja.
export default function AvisoConexion({ enLinea, ultimoOk, fallando, onReintentar, className }) {
  const aviso = textoConexion({ enLinea, ultimoOk, fallando });
  const [ocupado, reintentar] = useAccionOcupada(onReintentar);
  const Icono = aviso?.tipo === "sin_red" ? WifiOff : CloudOff;

  return (
    <div
      className={cn(
        aviso && "flex flex-wrap items-center gap-x-4 gap-y-1 border-b border-border bg-muted px-4 py-1.5 text-[13px] leading-5 text-foreground",
        className
      )}
    >
      <p role="status" className={cn(aviso && "flex min-w-0 flex-1 items-start gap-2")}>
        {aviso && (
          <>
            <Icono className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
            <span className="min-w-0">{aviso.texto}</span>
          </>
        )}
      </p>
      {aviso && onReintentar && (
        <button
          type="button"
          onClick={() => !ocupado && reintentar()}
          aria-disabled={ocupado || undefined}
          aria-busy={ocupado || undefined}
          className="relative shrink-0 rounded-sm font-medium underline decoration-foreground/30 underline-offset-2 transition-colors duration-rapida before:absolute before:-inset-x-2 before:-inset-y-2.5 before:content-[''] hover:decoration-foreground aria-disabled:cursor-wait aria-disabled:text-muted-foreground aria-disabled:no-underline"
        >
          <EtiquetaFija activa={ocupado} normal="Reintentar" ocupada="Reintentando…" />
        </button>
      )}
    </div>
  );
}
