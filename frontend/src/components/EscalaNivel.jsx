import { cn } from "@/lib/utils";
import { ETIQUETA_NIVEL } from "@/lib/zonaAhora";

const PASOS = ["normal", "aviso", "alerta", "emergencia"];

// Dónde está el nivel de la zona entre los cuatro que hay: una regla acostada (las marcas de la mira del
// río) que se llena hasta el suyo. Así "Aviso" se lee como el segundo escalón de cuatro y no como una
// palabra suelta. Sin datos, los cuatro tramos quedan vacíos.
export default function EscalaNivel({ nivel, className }) {
  const i = PASOS.indexOf(nivel);
  return (
    <div
      role="img"
      aria-label={i < 0 ? "Sin nivel: faltan datos" : `Nivel ${i + 1} de 4: ${ETIQUETA_NIVEL[nivel]}`}
      className={cn(`tz-${i < 0 ? "sin_dato" : nivel}`, className)}
    >
      <div className="escala-marcas" />
      <div className="mt-1 grid grid-cols-4 gap-[3px]">
        {PASOS.map((p, k) => (
          <span key={p} className={cn("escala-tramo", k <= i && "lleno")} />
        ))}
      </div>
      <div className="mt-1.5 grid grid-cols-4 gap-[3px] text-xs">
        {PASOS.map((p, k) => (
          <span key={p} className={k === i ? "tz-tinta font-semibold" : "text-muted-foreground"}>
            {ETIQUETA_NIVEL[p]}
          </span>
        ))}
      </div>
    </div>
  );
}
