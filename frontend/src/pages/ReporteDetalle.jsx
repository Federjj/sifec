import { useCallback, useEffect, useRef, useState } from "react";
import { useParams } from "react-router-dom";
import { Send } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import TarjetaReporte from "@/components/TarjetaReporte";
import AvisoIncierto from "@/components/AvisoIncierto";
import { EntraPara, ErrorCarga, Mensaje, Vacio } from "@/components/EstadoCarga";
import { EsqReporte } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import { useSesion } from "@/hooks/useSesion";
import { comentar, getComentarios, getMisVotos, getReporte } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { MAX_MENSAJE, distanciaKm, hace, mensajeErrorBD, validarTexto, vigente } from "@/lib/comunidad";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

// Detalle de un reporte: la tarjeta completa, los votos y el hilo de comentarios (lectura
// pública; comentar pide sesión). Si la BD no lo entrega es que venció o no existe.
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
  return (
    <PanelPagina titulo="Reporte" volver="/comunidad" disclaimer>
      {r === undefined && !estado.error && <EsqReporte etiqueta="Cargando el reporte…" />}
      {estado.error && <ErrorCarga texto="No se pudo cargar el reporte." onReintentar={() => aLoSumo(cargar())} compacto={Boolean(r)} className={r ? "mb-2" : undefined} />}
      {r === null && <Vacio titulo="Este reporte ya venció o no existe" texto="Los reportes duran 12 horas. Vuelve a la lista para ver los vigentes." />}
      {r && (
        <>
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
          <section className="mt-5" aria-labelledby="comentarios">
            <h2 id="comentarios" className="mb-2 text-sm font-semibold text-foreground">
              Comentarios (<span className="tabular-nums">{estado.comentarios.length}</span>)
            </h2>
            {estado.comentarios.length === 0 && <p className="mb-2 text-sm text-muted-foreground">Nadie ha comentado todavía.</p>}
            <ul className="space-y-2">
              {estado.comentarios.map((c) => (
                <li key={c.id} className="rounded-lg border border-border bg-card px-3 py-2">
                  <p className="whitespace-pre-line text-sm leading-snug">{c.texto}</p>
                  <p className="mt-1 text-xs text-muted-foreground">Vecino · {hace(c.creado_en)}</p>
                </li>
              ))}
            </ul>
            {!cargandoSesion && !conSesion && <EntraPara que="comentar" compacto className="mt-3" />}
            {conSesion && !vigente(r) && <p className="mt-3 text-sm text-muted-foreground">Este reporte ya venció: no admite comentarios nuevos.</p>}
            {conSesion && vigente(r) && (
              <form onSubmit={enviar} className="mt-3 space-y-2">
                <label className="block text-xs text-muted-foreground">
                  Tu comentario (hasta {MAX_MENSAJE} letras)
                  <textarea
                    value={texto}
                    onChange={(e) => setTexto(e.target.value)}
                    maxLength={MAX_MENSAJE + 50}
                    rows={3}
                    className="mt-1 w-full rounded-md border border-border bg-background px-3 py-2 text-sm text-foreground"
                    placeholder="Lo que viste, con respeto. Sin datos personales."
                  />
                </label>
                <div className="flex items-center gap-2">
                  <Button type="submit" size="sm" disabled={enviando}>
                    <Send aria-hidden="true" />
                    {enviando ? "Enviando…" : "Comentar"}
                  </Button>
                  <span className="text-xs tabular-nums text-muted-foreground">
                    {texto.trim().length}/{MAX_MENSAJE}
                  </span>
                </div>
                {aviso?.tipo === "incierto" ? <AvisoIncierto>{aviso.texto}</AvisoIncierto> : <Mensaje>{aviso?.texto}</Mensaje>}
              </form>
            )}
          </section>
        </>
      )}
    </PanelPagina>
  );
}
