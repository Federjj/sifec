import { ErrorCarga } from "@/components/EstadoCarga";
import { cn } from "@/lib/utils";

// El mapa mientras llega: papel de carta con su cuadrícula y la luz de los demás esqueletos
// (estilos/mapa.css .esq-mapa) hasta que el mapa base dibuja sus primeras imágenes; entonces se funde.
// Tapa las imágenes a medio llegar y las áreas (z 450: encima de las teselas y de los polígonos, debajo
// de los marcadores). Si el mapa base no carga (sin conexión, el servidor de teselas caído), lo dice con
// "Reintentar": sin el mapa debajo, los avisos y los ríos no dicen dónde están.
//   estado  "cargando" | "listo" | "error"  (MapView onBase)
export default function EsqMapa({ estado = "cargando", onReintentar }) {
  return (
    <>
      <div aria-hidden="true" className={cn("esq-mapa pointer-events-none absolute inset-0 z-[450]", estado !== "cargando" && "listo")} />
      {estado === "cargando" && (
        <span role="status" className="sr-only">
          Cargando el mapa…
        </span>
      )}
      {estado === "error" && (
        <div className="pointer-events-none absolute inset-x-0 top-1/2 z-[460] flex -translate-y-1/2 justify-center px-4">
          <ErrorCarga
            className="pointer-events-auto w-full max-w-sm bg-card shadow-flota"
            texto="No se pudo cargar el mapa base. Revisa tu conexión."
            onReintentar={onReintentar}
          />
        </div>
      )}
    </>
  );
}
