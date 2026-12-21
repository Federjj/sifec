import { Component } from "react";
import { ErrorCarga } from "@/components/EstadoCarga";
import { esErrorDeModulo } from "@/lib/estadoCarga";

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

// El aviso por defecto, también para armar un fallback propio con otro marco:
// fallback={(f) => <PanelPagina titulo="No se pudo abrir"><AvisoFallo {...f} nombre="esta página" /></PanelPagina>}
export function AvisoFallo({ deModulo = false, nombre, reintentar, recargar, compacto = false, className }) {
  if (deModulo) {
    return (
      <ErrorCarga
        texto="No se pudo abrir esta sección. Revisa tu conexión o recarga para usar la versión nueva de SIFEC."
        accion="Recargar"
        onReintentar={recargar ?? (() => window.location.reload())}
        compacto={compacto}
        className={className}
      />
    );
  }
  return (
    <ErrorCarga
      texto={`No se pudo mostrar ${nombre ?? "esta parte de SIFEC"}.`}
      onReintentar={reintentar}
      compacto={compacto}
      className={className}
    />
  );
}
