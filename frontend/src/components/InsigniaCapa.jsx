import { cn } from "@/lib/utils";

// "Oficial" (dato de SENAMHI tal cual) o "Experimental" (producto en calibración), junto al
// nombre de una capa o en el chip del nowcasting. En la escala neutra (el color es de los niveles):
// Oficial con borde lleno y texto principal; Experimental con borde punteado y texto atenuado.
const CLASES = {
  Oficial: "border-border text-foreground",
  Experimental: "border-dashed border-muted-foreground/60 text-muted-foreground",
};

export default function InsigniaCapa({ tipo, className }) {
  if (!CLASES[tipo]) return null;
  return (
    <span
      className={cn(
        "ml-1 rounded border px-1 text-xs font-medium leading-4",
        CLASES[tipo],
        className
      )}
    >
      {tipo}
    </span>
  );
}
