import { useCallback, useEffect, useRef, useState } from "react";
import { useParams } from "react-router-dom";
import { Loader2, Send } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import TarjetaReporte from "@/components/TarjetaReporte";
import AvisoIncierto from "@/components/AvisoIncierto";
import { EntraPara, ErrorCarga, EtiquetaFija, Mensaje, Vacio } from "@/components/EstadoCarga";
import { EsqBloque, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import { useSesion } from "@/hooks/useSesion";
import { comentar, getComentarios, getMisVotos, getReporte } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { MAX_MENSAJE, distanciaKm, hace, mensajeErrorBD, validarTexto, vigente } from "@/lib/comunidad";
import { cn } from "@/lib/utils";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

// Un botón fantasma del pie (un voto de Votos.jsx, "Ver en el mapa"): su caja, 40 px en el celular y 36
// desde sm, con lo que se ve de él en gris.
function EsqBotonFantasma({ className, children }) {
  return <span className={cn("inline-flex h-10 min-w-[3.5rem] items-center justify-center px-2.5 sm:h-9", className)}>{children}</span>;
}

// Mientras llega el reporte: la forma de TarjetaReporte en `detalle` (ícono de 48 px, nombre en 16/24,
// estado, descripción entera, votos y "Ver en el mapa") y el título de los comentarios, para que nada
// salte al llegar. Si cambia la tarjeta en detalle, cambiar lo mismo aquí.
function EsqDetalle() {
  return (
    <EsqTarjeta etiqueta="Cargando el reporte…">
      <div className="flex items-start gap-3">
        <EsqBloque alto={48} ancho={48} redondeo={14} className="shrink-0" />
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-baseline gap-x-2">
            <EsqLinea className="w-40 text-base leading-6" />
            <EsqLinea className="w-20 text-xs" />
          </div>
          <EsqLinea ancho="45%" className="text-xs" />
          <div className="mt-2">
            <EsqLinea className="text-sm leading-5" />
            <EsqLinea ancho="85%" className="text-sm leading-5" />
            <EsqLinea ancho="60%" className="text-sm leading-5" />
          </div>
        </div>
      </div>
      <div className="mt-3 flex flex-wrap items-center gap-x-2 gap-y-1">
        <span className="-ml-2.5 flex items-center gap-x-1">
          {[0, 1].map((i) => (
            <EsqBotonFantasma key={i}>
              <EsqBloque alto={16} ancho={28} redondeo={6} />
            </EsqBotonFantasma>
          ))}
        </span>
        <EsqBotonFantasma className="-mr-2.5 ml-auto">
          <EsqLinea className="w-28 text-[13px]" />
        </EsqBotonFantasma>
      </div>
      <div className="mt-5 border-t border-border pt-5">
        <EsqLinea className="w-28 text-sm leading-5" />
        <EsqLinea ancho="55%" className="mt-2 text-sm leading-5" />
      </div>
    </EsqTarjeta>
  );
}

// Detalle de un reporte: el reporte completo (sin tarjeta: la columna ya es la superficie), los votos y
// el hilo de comentarios (lectura pública; comentar pide sesión). Si la BD no lo entrega es que venció o
// no existe.
// Cada reporte monta su propia página (key={id}): desde lg, el popup del mapa navega a otro
// /comunidad/:id con esta abierta, y antes quedaban el reporte, el voto y el comentario a medio
// escribir del anterior mientras cargaba el nuevo.
export default function ReporteDetalle() {
  const { id } = useParams();
  return <Detalle key={id} id={id} />;
}

function Detalle({ id }) {
  const { origen, ciudad, irAlMapa } = useApp();
  const { conSesion, cargando: cargandoSesion } = useSesion();
  const [estado, setEstado] = useState({ reporte: undefined, comentarios: [], error: false });
  const [miVoto, setMiVoto] = useState(null);
  const [texto, setTexto] = useState("");
  const [enviando, setEnviando] = useState(false);
  const [aviso, setAviso] = useState(null); // { tipo: "error" | "incierto", texto }

  // solo vale la respuesta del último pedido (al entrar con sesión se pide otra vez, por el voto)
  const turno = useRef(0);
  const cargar = useCallback(async () => {
    const t = ++turno.current;
    if (!UUID.test(id ?? "")) {
      setEstado({ reporte: null, comentarios: [], error: false });
      return;
    }
    setEstado((s) => ({ ...s, error: false }));
    try {
      const [reporte, comentarios] = await Promise.all([getReporte(id), getComentarios(id)]);
      if (t !== turno.current) return;
      setEstado({ reporte, comentarios, error: false });
      if (reporte && conSesion) {
        const votos = await getMisVotos([id]).catch(() => null);
        if (votos && t === turno.current) setMiVoto(votos[id] ?? null);
      }
    } catch (e) {
      console.error("reporte", e);
      if (t === turno.current) setEstado((s) => ({ ...s, error: true }));
    }
  }, [id, conSesion]);
  useEffect(() => {
    cargar();
  }, [cargar]);
  useEffect(
    () => () => {
      turno.current += 1;
    },
    []
  );

  const enviar = async (e) => {
    e.preventDefault();
    if (enviando) return;
    const v = validarTexto(texto, MAX_MENSAJE);
    if (!v.ok) return setAviso({ tipo: "error", texto: v.error });
    setEnviando(true);
    setAviso(null);
    // con la conexión cortada, comentar() revisa si el comentario llegó igual (recuperado) antes de
    // devolver el error; si no pudo revisarlo, `incierto`: no se sabe, y reenviar podría duplicarlo.
    // `conocidos`: los comentarios que ya se veían; uno igual de otra persona no pasa por el propio.
    const { comentario, error, incierto } = await comentar(id, v.texto, { conocidos: estado.comentarios.map((c) => c.id) });
    if (comentario) {
      setEstado((s) => ({ ...s, comentarios: s.comentarios.some((c) => c.id === comentario.id) ? s.comentarios : [...s.comentarios, comentario] }));
      setTexto("");
    } else if (incierto) {
      setAviso({ tipo: "incierto", texto: "No sabemos si tu comentario llegó: la conexión se cortó. Revisa la lista antes de enviarlo otra vez." });
      cargar(); // si llegó, aparece en la lista
    } else {
      setAviso({ tipo: "error", texto: mensajeErrorBD(error, "comentar") });
    }
    setEnviando(false);
  };

  const r = estado.reporte;
  const pos = origen ? { lat: origen[0], lon: origen[1] } : { lat: ciudad.lat, lon: ciudad.lon };
  const letras = texto.trim().length;
  return (
    <PanelPagina titulo="Reporte" volver="/comunidad" disclaimer>
      {/* el esqueleto sin tarjeta y con la forma del detalle, como el reporte que llega */}
      {r === undefined && !estado.error && <EsqDetalle />}
      {estado.error && <ErrorCarga texto="No se pudo cargar el reporte." onReintentar={() => aLoSumo(cargar())} compacto={Boolean(r)} className={r ? "mb-3" : undefined} />}
      {r === null && <Vacio titulo="Este reporte ya venció o no existe" texto="Los reportes duran 12 horas. Vuelve a la lista para ver los vigentes." />}
      {r && (
        <div className="esq-entra">
          <TarjetaReporte
            r={{ ...r, distanciaKm: distanciaKm(r, pos) }}
            miVoto={miVoto}
            onCambio={(nuevo, voto) => {
              setEstado((s) => ({ ...s, reporte: { ...s.reporte, ...nuevo } }));
              setMiVoto(voto);
            }}
            onVerMapa={(x) => irAlMapa({ lat: x.lat, lon: x.lon, zoom: 16 })}
            detalle
          />
          <section className="mt-5 border-t border-border pt-5" aria-labelledby="comentarios">
            <h2 id="comentarios" className="text-sm font-semibold leading-5">
              Comentarios <span className="font-normal tabular-nums text-muted-foreground">{estado.comentarios.length}</span>
            </h2>
            {estado.comentarios.length === 0 ? (
              <p className="mt-2 text-sm leading-5 text-muted-foreground">Nadie ha comentado todavía.</p>
            ) : (
              <ul className="mt-1 divide-y divide-border">
                {estado.comentarios.map((c) => (
                  <li key={c.id} className="py-3">
                    <p className="whitespace-pre-line text-sm leading-5">{c.texto}</p>
                    <p className="mt-1 text-xs text-muted-foreground">Vecino · {hace(c.creado_en)}</p>
                  </li>
                ))}
              </ul>
            )}
            {!cargandoSesion && !conSesion && <EntraPara que="comentar" compacto className="mt-4" />}
            {conSesion && !vigente(r) && <p className="mt-4 text-sm leading-5 text-muted-foreground">Este reporte ya venció: no admite comentarios nuevos.</p>}
            {conSesion && vigente(r) && (
              <form onSubmit={enviar} className="mt-4">
                <label htmlFor="comentario" className="block text-[13px] font-medium leading-5">
                  Tu comentario <span className="font-normal text-muted-foreground">(hasta {MAX_MENSAJE} letras)</span>
                </label>
                <textarea
                  id="comentario"
                  value={texto}
                  onChange={(e) => setTexto(e.target.value)}
                  maxLength={MAX_MENSAJE + 50}
                  rows={3}
                  aria-describedby="comentario-largo"
                  className="mt-2 block w-full resize-y rounded-lg border border-input bg-card px-3 py-2 text-sm leading-5 text-foreground placeholder:text-muted-foreground"
                  placeholder="Lo que viste, con respeto. Sin datos personales."
                />
                <div className="mt-2 flex items-center justify-between gap-3">
                  <span id="comentario-largo" className={cn("text-xs tabular-nums", letras > MAX_MENSAJE ? "text-tinta-emergencia" : "text-muted-foreground")}>
                    {letras}/{MAX_MENSAJE}
                  </span>
                  <Button type="submit" className="h-10" disabled={enviando} aria-busy={enviando || undefined}>
                    {enviando ? <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <Send aria-hidden="true" />}
                    <EtiquetaFija activa={enviando} normal="Comentar" ocupada="Enviando…" />
                  </Button>
                </div>
                {aviso?.tipo === "incierto" ? (
                  <AvisoIncierto className="mt-3">{aviso.texto}</AvisoIncierto>
                ) : (
                  <Mensaje className="mt-3">{aviso?.texto}</Mensaje>
                )}
              </form>
            )}
          </section>
        </div>
      )}
    </PanelPagina>
  );
}
