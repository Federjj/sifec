import { Minus } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { ICONO, NIVEL } from "@/lib/nivel";
import { cn } from "@/lib/utils";

// Semáforo con color, ícono y etiqueta (nunca solo color): `nivel` de NIVEL (normal, aviso, alerta,
// emergencia, sin_dato) y una `etiqueta` opcional ("Aviso naranja", "Atentos a la lluvia"). El ícono
// es el del nivel (ICONO de lib/nivel.js: el mismo del disco de "Tu zona ahora"), así el nivel se
// distingue también sin ver los colores.
export default function NivelBadge({ nivel = "sin_dato", etiqueta, className }) {
  const nv = NIVEL[nivel] ?? NIVEL.sin_dato;
  const Icono = ICONO[nivel] ?? Minus;
  return (
    <Badge variant="outline" className={cn("gap-1 whitespace-nowrap px-2", nv.border, nv.text, nv.softbg, className)}>
      <Icono className="h-4 w-4 shrink-0" aria-hidden="true" />
      {etiqueta ?? nv.label}
    </Badge>
  );
}
