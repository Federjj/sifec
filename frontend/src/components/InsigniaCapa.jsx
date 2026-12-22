import { cn } from "@/lib/utils";

// "Oficial" (dato de SENAMHI tal cual) o "Experimental" (producto en calibración), junto al
// nombre de una capa o en el chip del nowcasting. En la escala neutra (el color es de los niveles).
const CLASES = {
  Oficial: "bg-foreground/[0.06] text-foreground",
  Experimental: "bg-foreground/[0.06] text-muted-foreground",
};

export default function InsigniaCapa({ tipo, className }) {
  if (!CLASES[tipo]) return null;
  return (
    <span
      className={cn(
        // 12 px, el mínimo de la web; el mismo chip que "Nueva" en el panel de capas
        "ml-1.5 inline-block rounded-sm px-1.5 text-xs font-medium leading-[18px]",
        CLASES[tipo],
        className
      )}
    >
      {tipo}
    </span>
  );
}
