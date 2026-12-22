import { NIVEL } from "@/lib/nivel";
import { cn } from "@/lib/utils";

// literales para que Tailwind genere las clases (los rellenos de map/palette.js, vía tailwind.config.js)
const CUADRITO = {
  normal: "bg-nivel-normal",
  aviso: "bg-nivel-aviso",
  alerta: "bg-nivel-alerta",
  emergencia: "bg-nivel-emergencia",
  sin_dato: "bg-nivel-sin_dato",
};

// El nivel de una alerta: un cuadrito del color del nivel (el cuadrado de esquinas redondas que marca un
// aviso de SENAMHI en el mapa) y la palabra en la tinta del nivel, que se lee también sin ver los
// colores. Sin píldora ni fondo: el nivel se lee primero y la tarjeta queda tranquila.
//   nivel     de NIVEL (normal, aviso, alerta, emergencia, sin_dato)
//   etiqueta  opcional ("Aviso naranja", "Atentos a la lluvia"); sin ella, el nombre del nivel
export default function NivelBadge({ nivel = "sin_dato", etiqueta, className }) {
  const clave = NIVEL[nivel] ? nivel : "sin_dato";
  return (
    <span className={cn("inline-flex min-w-0 items-start gap-2 text-[13px] font-medium leading-5", NIVEL[clave].text, className)}>
      {/* 10 px centrado en la primera línea de 20: si la etiqueta baja a otra línea, el cuadrito no se mueve */}
      <span className={cn("mt-[5px] h-2.5 w-2.5 shrink-0 rounded-[3px]", CUADRITO[clave])} aria-hidden="true" />
      <span className="min-w-0">{etiqueta ?? NIVEL[clave].label}</span>
    </span>
  );
}
