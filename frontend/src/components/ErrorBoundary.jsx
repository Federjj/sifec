import { Component } from "react";
import { CircleAlert, RotateCw } from "lucide-react";
import { Button } from "@/components/ui/button";
import { ErrorCarga } from "@/components/EstadoCarga";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";
import { esErrorDeModulo } from "@/lib/estadoCarga";
import { cn } from "@/lib/utils";

// Límite de error: si lo que envuelve falla al dibujarse, muestra un reemplazo en vez de dejar toda
// la app en blanco. Se pone uno por zona que pueda fallar sola (las páginas, la hoja de estado, cada
// tarjeta de la hoja, la Sidebar), así un error en una tarjeta no se lleva el mapa.
//   fallback  un nodo, o una función ({ error, reintentar, recargar, deModulo }) => nodo.
//             fallback={null}: no mostrar nada (una tarjeta que puede faltar sin que se note).
//             Sin fallback: un aviso con "Reintentar"; si lo que faltó es el código de la sección
//             (sin red al abrirla por primera vez, o una versión nueva de SIFEC publicada con la
//             pestaña abierta), dice eso y ofrece "Recargar".
//   resetKey  cuando cambia (p. ej. location.pathname), el límite se reinicia y vuelve a dibujar:
//             un fallo en /comunidad no sigue en pantalla al ir a /alertas.
//   nombre    qué parte es, en palabras ("el estado de tu zona"): va en el aviso por defecto
//             ("No se pudo mostrar el estado de tu zona.") y en la consola.
export default class ErrorBoundary extends Component {
  state = { error: null };

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, info) {
    console.error(`No se pudo mostrar ${this.props.nombre ?? "una parte de la app"}:`, error, info?.componentStack ?? "");
  }

  componentDidUpdate(prevProps, prevState) {
    // solo si el error ya estaba antes de cambiar la llave: si la página nueva falla al dibujarse
    // por primera vez, el aviso se queda (no se reintenta en bucle)
    if (prevState.error && this.state.error && !Object.is(prevProps.resetKey, this.props.resetKey)) {
      this.setState({ error: null });
    }
  }

  reintentar = () => this.setState({ error: null });

  recargar = () => window.location.reload();

  render() {
    const { error } = this.state;
    if (!error) return this.props.children;
    const { fallback, nombre } = this.props;
    const deModulo = esErrorDeModulo(error);
    if (typeof fallback === "function") return fallback({ error, reintentar: this.reintentar, recargar: this.recargar, deModulo });
    if (fallback !== undefined) return fallback;
    return <AvisoFallo deModulo={deModulo} nombre={nombre} reintentar={this.reintentar} recargar={this.recargar} />;
  }
}

const TEXTO_MODULO = "No se pudo abrir esta sección. Revisa tu conexión o recarga para usar la versión nueva de SIFEC.";

// El aviso por defecto, también para armar un fallback propio con otro marco:
// fallback={(f) => <PanelPagina titulo="No se pudo abrir"><AvisoFallo {...f} nombre="esta página" /></PanelPagina>}
// Con la cara de ErrorCarga (gris, sin colores de nivel: que algo no se dibuje no es un peligro): qué
// parte falló y qué hacer. `compacto` (dentro de una tarjeta o una barra): solo qué falló, con el botón
// al lado. `riel` (la barra lateral, que entre md y xl mide 64 px): ahí no caben el texto ni
// "Reintentar", así que va el ícono del aviso y un botón de solo ícono con lo que pasó en su nombre;
// desde xl, el aviso compacto.
export function AvisoFallo({ deModulo = false, nombre, reintentar, recargar, compacto = false, riel = false, className }) {
  if (riel) {
    const que = `No se pudo mostrar ${nombre ?? "esta parte de SIFEC"}.`;
    return (
      <>
        <FalloEnRiel
          texto={deModulo ? TEXTO_MODULO : que}
          accion={deModulo ? "Recargar" : "Reintentar"}
          onAccion={deModulo ? recargar ?? (() => window.location.reload()) : reintentar}
          className="xl:hidden"
        />
        <AvisoFallo
          deModulo={deModulo}
          nombre={nombre}
          reintentar={reintentar}
          recargar={recargar}
          compacto
          className={cn("hidden xl:flex", className)}
        />
      </>
    );
  }
  if (deModulo) {
    return (
      <ErrorCarga
        texto={TEXTO_MODULO}
        accion="Recargar"
        onReintentar={recargar ?? (() => window.location.reload())}
        compacto={compacto}
        className={className}
      />
    );
  }
  const que = `No se pudo mostrar ${nombre ?? "esta parte de SIFEC"}.`;
  return (
    <ErrorCarga
      texto={compacto ? que : `${que} Si al reintentar vuelve a fallar, recarga la página.`}
      onReintentar={reintentar}
      compacto={compacto}
      className={className}
    />
  );
}

// El texto va para los lectores de pantalla (y en el title al pasar el puntero); el botón, de 40 px
// como los íconos del riel, se ve ocupado mientras la acción trabaja, igual que en ErrorCarga.
function FalloEnRiel({ texto, accion, onAccion, className }) {
  const [enCurso, hacer] = useAccionOcupada(onAccion);
  return (
    <div role="status" className={cn("flex flex-col items-center gap-2 pt-1", className)}>
      <CircleAlert className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
      <span className="sr-only">{texto}</span>
      <Button
        variant="outline"
        size="icon"
        title={`${texto} ${accion}`}
        aria-label={accion}
        aria-disabled={enCurso || undefined}
        aria-busy={enCurso || undefined}
        onClick={() => !enCurso && hacer()}
        className="h-10 w-10 aria-disabled:cursor-wait aria-disabled:opacity-60"
      >
        <RotateCw className="h-4 w-4" aria-hidden="true" />
      </Button>
    </div>
  );
}
