import { NavLink } from "react-router-dom";
import { CircleUser, Map, MessageCircle, TriangleAlert, Users } from "lucide-react";
import { cn } from "@/lib/utils";
import { useSesion } from "@/hooks/useSesion";

const PESTANAS = [
  { to: "/", label: "Mapa", Icon: Map, end: true },
  { to: "/alertas", label: "Alertas", Icon: TriangleAlert, contador: true },
  { to: "/comunidad", label: "Comunidad", Icon: Users },
  { to: "/chat", label: "Chat", Icon: MessageCircle },
  { to: "/cuenta", label: "Cuenta", Icon: CircleUser },
];

// Barra de navegación de 5 pestañas para pantallas más angostas que md (donde no hay barra lateral): 56
// px más el margen seguro del teléfono, debajo del mapa. La pestaña activa se dice con la tinta y una
// superficie suave detrás del ícono. El contador de alertas del país va en el azul de la marca (el rojo
// y el naranja son de los niveles), con un aro del color del fondo que lo separa del ícono.
export default function BarraInferior({ alertCount = 0 }) {
  const { conSesion, nombre } = useSesion();
  return (
    <nav
      aria-label="Secciones"
      className="flex h-[calc(3.5rem+env(safe-area-inset-bottom))] flex-none items-stretch border-t border-border bg-card pb-[env(safe-area-inset-bottom)] md:hidden"
    >
      {PESTANAS.map(({ to, label, Icon, end, contador }) => (
        <NavLink
          key={to}
          to={to}
          end={end}
          className={({ isActive }) =>
            cn(
              "relative flex flex-1 flex-col items-center justify-center gap-0.5 text-xs font-medium leading-4 transition-colors duration-rapida",
              isActive ? "text-foreground" : "text-muted-foreground"
            )
          }
        >
          {({ isActive }) => (
            <>
              <span className={cn("relative grid h-7 w-12 place-items-center rounded-full transition-colors duration-rapida", isActive && "bg-foreground/[0.07]")}>
                <Icon className="h-5 w-5" aria-hidden="true" />
                {contador && alertCount > 0 && (
                  <span className="absolute left-7 top-0 h-4 min-w-4 rounded-full bg-primary px-1 text-center text-[11px] font-medium leading-4 tabular-nums text-primary-foreground ring-2 ring-card">
                    {alertCount}
                  </span>
                )}
              </span>
              <span className="max-w-[4.5rem] truncate">{to === "/cuenta" && conSesion && nombre ? nombre : label}</span>
            </>
          )}
        </NavLink>
      ))}
    </nav>
  );
}
