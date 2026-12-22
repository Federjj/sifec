import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { EyeOff, Loader2, MessageCircle, Send } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import AvisoIncierto from "@/components/AvisoIncierto";
import { EntraPara, ErrorCarga, Mensaje, Vacio } from "@/components/EstadoCarga";
import { EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import { useSesion } from "@/hooks/useSesion";
import { useRecargaViva } from "@/hooks/useRecargaViva";
import { enviarMensaje, escucharMensajes, getMensajes } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { MAX_MENSAJE, NORMAS_CHAT, groserias, hace, mensajeErrorBD, mensajesVisibles, validarTexto, venceEn } from "@/lib/comunidad";
import { cn } from "@/lib/utils";

const SONDEO_MS = 10_000;
// sessionStorage; la clave conserva el nombre anterior del producto a propósito (no se pierden los ocultos).
const CLAVE_OCULTOS = "simpac.chat.ocultos";
const leerOcultos = () => {
  try {
    return new Set(JSON.parse(sessionStorage.getItem(CLAVE_OCULTOS) ?? "[]"));
  } catch {
    return new Set();
  }
};

// Un mensaje: los tuyos a la derecha sobre la superficie elevada; los de los vecinos a la izquierda con
// solo una línea fina, así la conversación se lee sin bloques de color (el azul queda para enviar).
const GLOBO = "max-w-[85%] rounded-xl px-3 py-2";
const GLOBO_MIO = "bg-muted";
const GLOBO_VECINO = "border border-border";

// Silueta de la conversación mientras llega (o mientras se revisa la sesión), con la caja de los globos
// reales: dos de vecinos y uno tuyo. Va fuera del role="log": su anuncio no es un mensaje.
function EsqMensajes({ etiqueta }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className="space-y-3">
      <EsqGlobo ancho="w-4/5" lineas={["100%", "55%"]} />
      <EsqGlobo mio ancho="w-3/5" lineas={["85%"]} />
      <EsqGlobo ancho="w-2/3" lineas={["90%"]} />
    </EsqTarjeta>
  );
}

function EsqGlobo({ mio = false, ancho, lineas }) {
  return (
    <div className={cn("flex", mio ? "justify-end" : "justify-start")}>
      <div className={cn(GLOBO, ancho, mio ? GLOBO_MIO : GLOBO_VECINO)}>
        {lineas.map((l, i) => (
          <EsqLinea key={i} ancho={l} className="text-sm leading-5" />
        ))}
        <EsqLinea ancho="60%" className="mt-1 text-xs" />
      </div>
    </div>
  );
}

// Chat por zona: el canal es el departamento de la persona (GPS o ciudad elegida). Solo con
// sesión (la BD no entrega mensajes a quien no la tiene). Mensajes de 2 horas, en tiempo real
// (publicación supabase_realtime) y con sondeo cada 10 s, solo con la pestaña a la vista, por si el
// canal se cae o para sacar los vencidos (hooks/useRecargaViva.js). Al cambiar de zona, lo que llegue
// tarde de la zona anterior se descarta. Autocontrol: aviso local de groserías antes de enviar y
// "ocultar" en este navegador.
export default function Chat() {
  const { depto } = useApp();
  const { conSesion, cargando, usuario } = useSesion();
  const zona = depto;
  const [estado, setEstado] = useState({ mensajes: null, error: false });
  const [ocultos, setOcultos] = useState(leerOcultos);
  const [texto, setTexto] = useState("");
  const [confirmar, setConfirmar] = useState(null); // palabras ofensivas detectadas, a confirmar
  const [enviando, setEnviando] = useState(false);
  const [aviso, setAviso] = useState(null); // { tipo: "error" | "incierto" | "ok", texto }
  const [tic, setTic] = useState(0); // para refrescar "vence en" cada 30 s
  const fin = useRef(null);
  // la zona de ahora, para un envío que termina después de cambiar de zona (GPS o ciudad elegida)
  const zonaActual = useRef(zona);
  zonaActual.current = zona;

  const turno = useRef(0);
  const cargar = useCallback(async () => {
    const t = ++turno.current;
    try {
      const mensajes = await getMensajes(zona);
      if (t === turno.current) setEstado({ mensajes, error: false });
    } catch (e) {
      console.error("chat", e);
      if (t === turno.current) setEstado((s) => ({ mensajes: s.mensajes, error: true }));
    }
  }, [zona]);

  useEffect(() => {
    if (!conSesion) return undefined;
    setEstado({ mensajes: null, error: false });
    setAviso(null); // un aviso de la zona anterior ("revisa el chat...") ya no vale aquí
    cargar();
    const cerrar = escucharMensajes(zona, (m) => setEstado((s) => (s.mensajes?.some((x) => x.id === m.id) ? s : { ...s, mensajes: [...(s.mensajes ?? []), m] })));
    const reloj = setInterval(() => setTic((t) => t + 1), 30_000);
    return () => {
      turno.current += 1; // lo que llegue de esta zona ya no se aplica
      clearInterval(reloj);
      cerrar();
    };
  }, [conSesion, zona, cargar]);
  useRecargaViva(cargar, { cadaMs: SONDEO_MS, minMs: 5_000, activo: conSesion });

  const visibles = useMemo(() => mensajesVisibles(estado.mensajes ?? [], ocultos), [estado.mensajes, ocultos, tic]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    fin.current?.scrollIntoView({ block: "end" });
  }, [visibles.length]);

  const ocultar = (id) => {
    const n = new Set(ocultos);
    n.add(id);
    setOcultos(n);
    try {
      sessionStorage.setItem(CLAVE_OCULTOS, JSON.stringify([...n]));
    } catch {
      /* sin almacenamiento: solo en memoria */
    }
  };

  const enviar = async (e, forzar = false) => {
    e?.preventDefault();
    if (enviando) return;
    const v = validarTexto(texto, MAX_MENSAJE);
    if (!v.ok) return setAviso({ tipo: "error", texto: v.error });
    const malas = groserias(v.texto);
    if (malas.length && !forzar) {
      setConfirmar(malas);
      return;
    }
    setConfirmar(null);
    setEnviando(true);
    setAviso(null);
    // con la conexión cortada, enviarMensaje() revisa si el mensaje llegó igual (recuperado); si no
    // pudo revisarlo, `incierto`: no se sabe, y reenviarlo podría duplicarlo.
    // Si la zona cambió mientras se enviaba, el mensaje fue al chat de la zona anterior: no se agrega a
    // esta conversación y se dice a dónde fue.
    // `conocidos`: los mensajes que ya se veían (sin la lista cargada, null: ante uno igual, incierto).
    const zonaEnvio = zona;
    const conocidos = estado.mensajes ? estado.mensajes.map((m) => m.id) : null;
    const { mensaje, error, incierto } = await enviarMensaje(zonaEnvio, v.texto, { conocidos });
    const mismaZona = zonaEnvio === zonaActual.current;
    if (mensaje) {
      if (mismaZona) setEstado((s) => (s.mensajes?.some((x) => x.id === mensaje.id) ? s : { ...s, mensajes: [...(s.mensajes ?? []), mensaje] }));
      else setAviso({ tipo: "ok", texto: `Tu mensaje se envió al chat de ${zonaEnvio}: tu zona cambió mientras se enviaba.` });
      setTexto("");
    } else if (incierto) {
      setAviso({
        tipo: "incierto",
        texto: mismaZona
          ? "No sabemos si tu mensaje llegó: la conexión se cortó. Revisa el chat antes de enviarlo otra vez."
          : `No sabemos si tu mensaje llegó al chat de ${zonaEnvio}: la conexión se cortó y tu zona cambió mientras se enviaba.`,
      });
      if (mismaZona) cargar(); // si llegó, aparece en la conversación
    } else {
      setAviso({ tipo: "error", texto: mensajeErrorBD(error, "enviar el mensaje") });
    }
    setEnviando(false);
  };

  return (
    <PanelPagina titulo={`Chat de ${zona}`} subtitulo="Canal por zona para lo que está pasando ahora." disclaimer className="flex flex-col">
      <p className="mb-4 text-[13px] leading-5 text-muted-foreground">{NORMAS_CHAT}</p>
      {cargando && <EsqMensajes etiqueta="Revisando tu sesión…" />}
      {!cargando && !conSesion && (
        <>
          <p className="text-sm leading-5 text-muted-foreground">El canal de {zona} se ve al entrar. Los mensajes duran 2 horas.</p>
          <EntraPara que="chatear" className="mt-4" />
          <p className="mt-4 text-sm leading-5">
            Emergencias: <span className="font-semibold tabular-nums">105 (Policía) · 116 (Bomberos)</span>
          </p>
        </>
      )}
      {!cargando && conSesion && (
        <>
          {/* lo que no es un mensaje va fuera del registro (role="log"), para que el lector de
              pantalla no lo anuncie como si alguien hubiera escrito */}
          {estado.mensajes == null && !estado.error && <EsqMensajes etiqueta="Cargando los mensajes…" />}
          {estado.error && (
            <ErrorCarga
              texto={
                estado.mensajes
                  ? "No se pudo actualizar el chat: se muestran los últimos mensajes que llegaron."
                  : `No se pudieron cargar los mensajes de ${zona}. Revisa tu conexión.`
              }
              onReintentar={() => aLoSumo(cargar())}
              compacto={Boolean(estado.mensajes)}
              className="mb-3"
            />
          )}
          {estado.mensajes != null && visibles.length === 0 && (
            <Vacio
              icono={MessageCircle}
              titulo={`Nadie ha escrito en ${zona} en las últimas 2 horas`}
              texto="Si ves algo, cuéntalo aquí abajo."
              className="esq-entra"
            />
          )}
          <div
            className={cn("min-h-0 flex-1 space-y-3", estado.mensajes != null && "esq-entra")}
            role="log"
            aria-live="polite"
            aria-label={`Mensajes del chat de ${zona}`}
          >
            {visibles.map((m) => {
              const mio = m.autor === usuario?.id;
              return (
                <div key={m.id} className={cn("flex", mio ? "justify-end" : "justify-start")}>
                  <div className={cn(GLOBO, mio ? GLOBO_MIO : GLOBO_VECINO)}>
                    <p className="whitespace-pre-line break-words text-sm leading-5">{m.contenido}</p>
                    <p className="mt-1 flex flex-wrap items-center gap-x-3 text-xs text-muted-foreground">
                      <span className="tabular-nums">
                        {mio ? "Tú" : "Vecino"} · {hace(m.creado_en)} · {venceEn(m.expira_en)}
                      </span>
                      {!mio && (
                        <button
                          type="button"
                          onClick={() => ocultar(m.id)}
                          className="relative -my-1.5 -mr-1.5 ml-auto inline-flex h-7 items-center gap-1 rounded-md px-1.5 transition-colors duration-rapida before:absolute before:inset-x-0 before:-inset-y-1.5 before:content-[''] hover:bg-foreground/[0.06] hover:text-foreground"
                          aria-label="Ocultar este mensaje en este navegador"
                        >
                          <EyeOff className="h-4 w-4" aria-hidden="true" />
                          Ocultar
                        </button>
                      )}
                    </p>
                  </div>
                </div>
              );
            })}
            <div ref={fin} />
          </div>
          {/* la barra para escribir queda abajo, de borde a borde de la columna */}
          <form onSubmit={enviar} className="sticky bottom-0 -mx-5 mt-4 space-y-2 border-t border-border bg-card px-5 pb-3 pt-3">
            {confirmar && (
              <div role="alertdialog" aria-label="Palabras ofensivas" className="rounded-lg bg-muted p-3 text-sm leading-5 text-foreground">
                <p>
                  Tu mensaje tiene palabras ofensivas ({confirmar.join(", ")}). Este chat es para avisar lo que pasa, con respeto. ¿Quieres editarlo?
                </p>
                <div className="mt-3 flex gap-2">
                  <Button type="button" size="sm" variant="outline" className="h-10 sm:h-8" onClick={() => setConfirmar(null)}>
                    Editar
                  </Button>
                  <Button type="button" size="sm" variant="ghost" className="h-10 sm:h-8" onClick={(e) => enviar(e, true)}>
                    Enviar igual
                  </Button>
                </div>
              </div>
            )}
            <div className="flex items-end gap-2">
              {/* una línea de 44 px que crece con el texto hasta 128 px donde el navegador sabe
                  (field-sizing); en los demás, el texto largo corre dentro */}
              <textarea
                value={texto}
                onChange={(e) => setTexto(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.shiftKey) enviar(e);
                }}
                rows={1}
                maxLength={MAX_MENSAJE + 50}
                aria-label="Tu mensaje"
                aria-describedby="chat-teclas"
                title="Enter envía, Shift+Enter salta de línea"
                placeholder={`Escribe a ${zona}`}
                className="block max-h-32 min-h-11 min-w-0 flex-1 resize-none rounded-lg border border-input bg-card px-3 py-[11px] text-sm leading-5 text-foreground transition-colors duration-rapida placeholder:text-muted-foreground [field-sizing:content]"
              />
              <Button type="submit" size="icon" className="h-11 w-11 shrink-0" disabled={enviando} aria-label={enviando ? "Enviando el mensaje" : "Enviar mensaje"}>
                {enviando ? <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <Send aria-hidden="true" />}
              </Button>
            </div>
            {/* a la vista desde lg (con teclado físico); en el celular no hay Shift+Enter y queda para el lector */}
            <p id="chat-teclas" className="sr-only lg:not-sr-only lg:text-xs lg:text-muted-foreground">
              Enter envía, Shift+Enter salta de línea.
            </p>
            <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 text-xs text-muted-foreground">
              <span>
                <span className="tabular-nums">
                  {texto.trim().length}/{MAX_MENSAJE}
                </span>{" "}
                · máximo 30 mensajes por hora
              </span>
              <span className="tabular-nums">Emergencias: 105 · 116</span>
            </div>
            {aviso?.tipo === "incierto" ? (
              <AvisoIncierto>{aviso.texto}</AvisoIncierto>
            ) : (
              <Mensaje tipo={aviso?.tipo === "ok" ? "ok" : "error"}>{aviso?.texto}</Mensaje>
            )}
          </form>
        </>
      )}
    </PanelPagina>
  );
}
