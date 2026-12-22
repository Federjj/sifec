import { Ban, Car, CircleDot, CloudRain, Droplets, Info, Mountain, TriangleAlert } from "lucide-react";
import { REPORT_TYPE, tintaSobre } from "@/lib/reportTypes";
import { cn } from "@/lib/utils";

// Ícono lucide de cada tipo de reporte (los pines del mapa usan los SVG de map/markers.js con la
// misma idea).
export const ICONO_TIPO = {
  inundacion: Droplets,
  huayco: Mountain,
  lluvia_intensa: CloudRain,
  via_bloqueada: Ban,
  atasco: Car,
  bache: CircleDot,
  accidente: TriangleAlert,
  otro: Info,
};

// El tipo de un reporte: un cuadrado de esquinas redondas en el color del tipo, como el pin del mapa
// (lib/reportTypes.js: colores fuera de los del semáforo, para que un bache no se lea como una alerta),
// con el ícono en blanco o gris oscuro, el que se lea mejor sobre ese color (tintaSobre). El radio
// sigue al tamaño, como los íconos de "A dónde acudir".
const MEDIDA = {
  sm: { caja: "h-7 w-7 rounded-md", icono: "h-4 w-4" },
  md: { caja: "h-9 w-9 rounded-lg", icono: "h-[18px] w-[18px]" },
  lg: { caja: "h-12 w-12 rounded-xl", icono: "h-6 w-6" },
};

export default function IconoReporte({ tipo, className, tamano = "md" }) {
  const t = REPORT_TYPE[tipo] ?? REPORT_TYPE.otro;
  const Icon = ICONO_TIPO[t.id] ?? Info;
  const m = MEDIDA[tamano] ?? MEDIDA.md;
  return (
    <span aria-hidden="true" className={cn("grid shrink-0 place-items-center", m.caja, className)} style={{ background: t.color, color: tintaSobre(t.color) }}>
      <Icon className={m.icono} />
    </span>
  );
}
