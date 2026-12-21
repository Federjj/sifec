import { MapPin } from "lucide-react";
import { CITIES } from "../data/cities";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";

// Selector de ciudad sobre el mapa (y en Cuenta): 192 px (w-48) de ancho; Mapa.jsx cuenta con ese
// ancho para dejar libre la columna izquierda (el chip del nowcasting desde lg).
export default function CitySelector({ value, onChange }) {
  return (
    <Select value={value} onValueChange={onChange}>
      <SelectTrigger
        aria-label="Elegir ciudad"
        className="h-9 w-48 gap-2 rounded-xl border-border bg-card pl-3 font-medium shadow-flota focus:ring-primary"
      >
        <MapPin className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
        <SelectValue />
      </SelectTrigger>
      <SelectContent className="max-h-72">
        {CITIES.map((c) => (
          <SelectItem key={c.name} value={c.name}>
            {c.name}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}
