import { MapPin } from "lucide-react";
import { CITIES } from "../data/cities";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { cn } from "@/lib/utils";

// Selector de ciudad. Tres formas del mismo control:
//   titulo  el encabezado de la columna "Tu zona": el nombre en grande, sin caja
//   mapa    sobre el mapa, en el celular
//   campo   dentro de una página (Cuenta, la bienvenida del GPS)
const FORMA = {
  titulo:
    "h-9 w-auto max-w-full gap-1.5 border-0 bg-transparent px-2 text-xl font-semibold tracking-[-0.01em] hover:bg-foreground/[0.05]",
  mapa: "h-10 w-auto max-w-full gap-2 rounded-xl border-border bg-card px-3 font-medium shadow-flota",
  campo: "w-52 font-medium",
};

export default function CitySelector({ value, onChange, forma = "campo", className }) {
  return (
    <Select value={value} onValueChange={onChange}>
      <SelectTrigger aria-label="Elegir ciudad" className={cn(FORMA[forma], className)}>
        {forma !== "titulo" && <MapPin className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />}
        <SelectValue />
      </SelectTrigger>
      <SelectContent align="start">
        {CITIES.map((c) => (
          <SelectItem key={c.name} value={c.name}>
            {c.name}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}
