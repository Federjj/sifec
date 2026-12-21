import { useEffect, useRef, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { Camera, CircleAlert, LocateFixed, Send, X } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import IconoReporte from "@/components/IconoReporte";
import AvisoIncierto from "@/components/AvisoIncierto";
import { Cargando, EntraPara, Mensaje } from "@/components/EstadoCarga";
import { Button } from "@/components/ui/button";
import { useSesion } from "@/hooks/useSesion";
import { useGeolocation } from "@/hooks/useGeolocation";
import { REPORT_TYPES } from "@/lib/reportTypes";
import { crearReporte, subirFotoReporte } from "@/lib/queries";
import { misReportes } from "@/lib/sesion";
import { buscarEnviado } from "@/lib/red";
import {
  AVISO_REPORTE,
  CLAVE_BORRADOR,
  CLAVE_PENDIENTE,
  MAX_DESCRIPCION,
  borradorATexto,
  ewkt,
  leerBorrador,
  leerPendiente,
  mensajeErrorBD,
  pendienteATexto,
  reducirFoto,
  validarReporte,
} from "@/lib/comunidad";
import { TEXTO_ESTADO, avisoPrecision, calidadPrecision, textoPrecision } from "@/lib/geolocalizacion";
import { cn } from "@/lib/utils";

// Qué pasó con la ubicación, por estado (lib/geolocalizacion.js), más la razón de que aquí sea
// obligatoria: solo se reporta desde donde uno está, así se evitan reportes falsos.
const TEXTO_GPS = {
  ...TEXTO_ESTADO,
  denied: `Sin ubicación no se puede reportar: es la decisión del equipo para evitar reportes falsos (solo se reporta desde donde uno está). ${TEXTO_ESTADO.denied}`,
};

// sessionStorage de esta pestaña, sin romper si está bloqueado (modo privado de algunos navegadores)
function leerSesion(clave) {
  try {
    return sessionStorage.getItem(clave);
  } catch {
    return null;
  }
}
function escribirSesion(clave, valor) {
  try {
    if (valor) sessionStorage.setItem(clave, valor);
    else sessionStorage.removeItem(clave);
  } catch {
    /* sin almacenamiento: el borrador vive solo en pantalla */
  }
}

const TEXTO_INCIERTO =
  "No sabemos si tu reporte llegó: la conexión se cortó. Revisa Mis reportes antes de enviarlo otra vez; si vuelves a tocar Enviar, primero revisamos si ya llegó.";

// Crear un reporte: solo con sesión y solo con la posición GPS real (sin pin manual). Tipo,
// subtipo si es un atasco, descripción corta y foto opcional (se reduce a 1280 px antes de
// subir). La BD pone autor, confianza, estado y vencimiento, y aplica los límites. La ubicación
// llega con su precisión ("Precisión: unos 25 m") y, si es regular o baja, "Mejorar precisión"
// sigue afinando con el GPS hasta 22 s más.
// Con mala conexión: las subidas y escrituras tienen tope de tiempo (lib/supabaseClient.js), así que el
// botón nunca se queda en "Enviando…"; el formulario no se borra si algo falla (y se guarda en la
// pestaña: tipo, subtipo y descripción vuelven tras recargar); la foto ya subida no se sube otra vez; y
// si no se sabe si el reporte llegó, el siguiente "Enviar" primero lo busca en Mis reportes, para no
// duplicarlo.
export default function ReporteNuevo() {
  const navigate = useNavigate();
  const { conSesion, cargando, usuario } = useSesion();
  const { pos, precision, status, afinando, locate, afinar } = useGeolocation();
  const [inicial] = useState(() => leerBorrador(leerSesion(CLAVE_BORRADOR)));
  const [tipo, setTipo] = useState(inicial?.tipo ?? null);
  const [subtipo, setSubtipo] = useState(inicial?.subtipo ?? null);
  const [descripcion, setDescripcion] = useState(inicial?.descripcion ?? "");
  const [recuperado, setRecuperado] = useState(Boolean(inicial));
  const [foto, setFoto] = useState(null);
  const [vistaFoto, setVistaFoto] = useState(null);
  const [errores, setErrores] = useState({});
  const [enviando, setEnviando] = useState(null); // null | "revisando" | "foto" | "reporte"
  const [aviso, setAviso] = useState(null);
  // envío anterior sin confirmar (lib/comunidad.js leerPendiente): se busca antes de reenviar
  const [pendiente, setPendiente] = useState(() => leerPendiente(leerSesion(CLAVE_PENDIENTE)));
  const subida = useRef({ archivo: null, url: null }); // la foto ya subida de este archivo
  const inputFoto = useRef(null);

  useEffect(() => {
    if (conSesion) locate();
  }, [conSesion, locate]);
  useEffect(() => {
    if (!foto) return setVistaFoto(null);
    const url = URL.createObjectURL(foto);
    setVistaFoto(url);
    return () => URL.revokeObjectURL(url);
  }, [foto]);
  // el borrador sigue a lo escrito (y se borra solo si no queda nada)
  useEffect(() => {
    escribirSesion(CLAVE_BORRADOR, borradorATexto({ tipo, subtipo, descripcion }));
  }, [tipo, subtipo, descripcion]);

  const anotarPendiente = (p) => {
    setPendiente(p);
    escribirSesion(CLAVE_PENDIENTE, p ? pendienteATexto(p) : null);
  };

  const elegirTipo = (id) => {
    setTipo(id);
    setSubtipo(null);
    setErrores((e) => ({ ...e, tipo: undefined, subtipo: undefined }));
  };

  const empezarDeNuevo = () => {
    setTipo(null);
    setSubtipo(null);
    setDescripcion("");
    setRecuperado(false);
    setErrores({});
  };

  // listo: se borran el borrador y el envío pendiente, y se abre el reporte
  const terminar = (id) => {
    escribirSesion(CLAVE_BORRADOR, null);
    anotarPendiente(null);
    navigate(`/comunidad/${id}`, { replace: true });
  };

  const enviar = async (e) => {
    e.preventDefault();
    if (enviando) return;
    const v = validarReporte({ tipo, subtipo, descripcion, pos, foto });
    setErrores(v.errores);
    setAviso(null);
    if (!v.ok) return;
    try {
      // 1. el envío anterior quedó sin confirmar: si ya está en Mis reportes, no se manda otro
      if (pendiente) {
        setEnviando("revisando");
        const mios = await misReportes();
        if (!mios.ok) {
          setAviso({ tipo: "incierto", texto: "Todavía no podemos comprobar si tu reporte anterior llegó. Revisa tu conexión e inténtalo en un momento." });
          setEnviando(null);
          return;
        }
        const ya = buscarEnviado(mios.reportes, pendiente.campos, { desdeMs: pendiente.desdeMs, punto: pendiente.punto });
        if (ya) return terminar(ya.id);
        anotarPendiente(null); // no llegó: se puede enviar sin duplicar
      }

      // 2. la foto, una sola vez por archivo (si lo que falló fue el reporte, se reusa)
      let foto_url = null;
      if (foto) {
        if (subida.current.archivo === foto && subida.current.url) {
          foto_url = subida.current.url;
        } else {
          setEnviando("foto");
          const chica = await reducirFoto(foto);
          const r = await subirFotoReporte(chica, usuario.id);
          if (r.error) {
            setAviso({ tipo: "error", texto: `${mensajeErrorBD(r.error, "subir la foto")} También puedes quitar la foto y enviar el reporte sin ella.` });
            setEnviando(null);
            return;
          }
          subida.current = { archivo: foto, url: r.url };
          foto_url = r.url;
        }
      }

      // 3. el reporte (crearReporte revisa si llegó cuando la respuesta no vuelve: recuperado)
      setEnviando("reporte");
      const desc = descripcion.trim() || null;
      const intento = {
        campos: { tipo, subtipo: subtipo || null, descripcion: desc, foto_url: foto_url || null },
        desdeMs: Date.now(),
        punto: { lat: pos[0], lon: pos[1] },
      };
      const { id, error, incierto } = await crearReporte({ tipo, subtipo, descripcion: desc, foto_url, geom: ewkt(pos[0], pos[1]) });
      if (id) return terminar(id);
      if (incierto) {
        anotarPendiente(intento);
        setAviso({ tipo: "incierto", texto: TEXTO_INCIERTO });
      } else {
        setAviso({ tipo: "error", texto: mensajeErrorBD(error, "enviar el reporte") });
      }
      setEnviando(null);
    } catch (err) {
      console.error("reporte nuevo", err);
      setAviso({
        tipo: "error",
        texto: err?.message === "No se pudo procesar la foto." ? "No se pudo procesar la foto. Prueba con otra o envía el reporte sin foto." : mensajeErrorBD(err, "enviar el reporte"),
      });
      setEnviando(null);
    }
  };

  const t = REPORT_TYPES.find((x) => x.id === tipo);
  const letras = descripcion.trim().length;
  // el aviso del envío sin confirmar se ve desde que se abre la página (pudo quedar de antes)
  const avisoVisible = aviso ?? (pendiente ? { tipo: "incierto", texto: TEXTO_INCIERTO } : null);
  const etiquetaBoton =
    enviando === "revisando"
      ? "Revisando si llegó…"
      : enviando === "foto"
        ? "Subiendo la foto…"
        : enviando === "reporte"
          ? "Enviando…"
          : pendiente
            ? "Revisar y enviar"
            : "Enviar reporte";

  return (
    <PanelPagina titulo="Reportar incidente" volver="/comunidad" disclaimer>
      {cargando && <Cargando texto="Revisando tu sesión…" />}
      {!cargando && !conSesion && (
        <>
          <EntraPara que="reportar" />
          <p className="mt-3 text-sm text-muted-foreground">
            Los reportes se hacen desde donde estás (ubicación GPS), con el tipo de incidente, una descripción corta y una foto si quieres. Duran 12 horas y la comunidad los vota.
          </p>
        </>
      )}
      {!cargando && conSesion && (
        <form onSubmit={enviar} className="space-y-5">
          {recuperado && (
            <p className="flex flex-wrap items-center gap-x-2 gap-y-1 rounded-lg bg-muted px-3 py-2 text-xs text-muted-foreground">
              <span>Recuperamos lo que habías escrito en esta pestaña.</span>
              <button type="button" onClick={empezarDeNuevo} className="font-medium text-foreground underline underline-offset-2 hover:no-underline">
                Empezar de nuevo
              </button>
            </p>
          )}
          <section>
            <h2 className="text-sm font-semibold">Tu ubicación</h2>
            {status === "granted" && pos ? (
              <div className="mt-1 text-sm">
                <p className="flex items-center gap-2 text-foreground">
                  <LocateFixed className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                  <span>
                    Ubicación lista (<span className="tabular-nums">{pos[0].toFixed(4)}, {pos[1].toFixed(4)}</span>). El reporte se marcará ahí.
                  </span>
                </p>
                <p className="mt-1 text-muted-foreground" aria-live="polite">
                  {textoPrecision(precision)}
                  {afinando && " · afinando con el GPS…"}
                </p>
                {avisoPrecision(precision) && (
                  <p className="mt-1 flex items-start gap-2 text-foreground">
                    <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                    {avisoPrecision(precision)}
                  </p>
                )}
                {calidadPrecision(precision) !== "buena" && (
                  <Button type="button" variant="outline" size="sm" className="mt-2" onClick={afinar} disabled={afinando}>
                    <LocateFixed aria-hidden="true" />
                    {afinando ? "Mejorando la precisión…" : "Mejorar precisión"}
                  </Button>
                )}
              </div>
            ) : (
              <div className="mt-1 text-sm text-muted-foreground">
                <p aria-live="polite">{TEXTO_GPS[status] ?? TEXTO_GPS.idle}</p>
                {status !== "pending" && status !== "insecure" && (
                  <Button type="button" variant="outline" size="sm" className="mt-2" onClick={locate}>
                    <LocateFixed aria-hidden="true" />
                    Volver a buscar mi ubicación
                  </Button>
                )}
              </div>
            )}
            {errores.pos && <Mensaje className="mt-2">{errores.pos}</Mensaje>}
          </section>

          <section>
            <h2 className="text-sm font-semibold">¿Qué estás viendo?</h2>
            {/* 2 columnas en el celular y en la columna de lg, 4 en la tablet; la palabra se corta con
                guion donde corresponde en español (hyphens-auto con lang="es"), no a mano */}
            <div role="radiogroup" aria-label="Tipo de incidente" className="mt-2 grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-2">
              {REPORT_TYPES.map((x) => (
                <button
                  key={x.id}
                  type="button"
                  role="radio"
                  aria-checked={tipo === x.id}
                  onClick={() => elegirTipo(x.id)}
                  className={cn(
                    "flex min-w-0 items-center gap-2 rounded-xl border px-2.5 py-2 text-left text-xs font-medium transition-colors",
                    tipo === x.id ? "border-foreground bg-foreground text-background" : "border-border bg-card hover:bg-accent"
                  )}
                >
                  <IconoReporte tipo={x.id} tamano="sm" />
                  <span className="min-w-0 break-words leading-tight hyphens-auto">{x.label}</span>
                </button>
              ))}
            </div>
            {errores.tipo && <Mensaje className="mt-2">{errores.tipo}</Mensaje>}
            {t?.subtipos && (
              <div className="mt-3">
                <h3 className="text-xs font-semibold text-muted-foreground">¿Qué tan fuerte es el atasco?</h3>
                <div role="radiogroup" aria-label="Intensidad del atasco" className="mt-1.5 flex flex-wrap gap-1.5">
                  {t.subtipos.map((s) => (
                    <button
                      key={s.id}
                      type="button"
                      role="radio"
                      aria-checked={subtipo === s.id}
                      onClick={() => setSubtipo(s.id)}
                      className={cn(
                        "rounded-full border px-3 py-1 text-xs font-medium",
                        subtipo === s.id ? "border-foreground bg-foreground text-background" : "border-border bg-card hover:bg-accent"
                      )}
                    >
                      {s.label}
                    </button>
                  ))}
                </div>
                {errores.subtipo && <Mensaje className="mt-2">{errores.subtipo}</Mensaje>}
              </div>
            )}
          </section>

          <section>
            <label className="block text-sm font-semibold" htmlFor="descripcion">
              Cuéntalo en pocas palabras <span className="font-normal text-muted-foreground">(opcional)</span>
            </label>
            <textarea
              id="descripcion"
              value={descripcion}
              onChange={(e) => setDescripcion(e.target.value)}
              rows={3}
              maxLength={MAX_DESCRIPCION + 50}
              placeholder="Ej.: la pista está anegada frente al mercado, pasan solo camionetas."
              className="mt-1.5 w-full rounded-md border border-border bg-background px-3 py-2 text-sm text-foreground"
            />
            <p className={cn("text-xs tabular-nums", letras > MAX_DESCRIPCION ? "text-tinta-emergencia" : "text-muted-foreground")}>
              {letras}/{MAX_DESCRIPCION}
            </p>
            {errores.descripcion && <Mensaje className="mt-1">{errores.descripcion}</Mensaje>}
          </section>

          <section>
            <h2 className="text-sm font-semibold">
              Foto <span className="font-normal text-muted-foreground">(opcional, cámara o galería)</span>
            </h2>
            <input
              ref={inputFoto}
              type="file"
              accept="image/jpeg,image/png,image/webp"
              className="sr-only"
              onChange={(e) => {
                setFoto(e.target.files?.[0] ?? null);
                setErrores((er) => ({ ...er, foto: undefined }));
              }}
            />
            {vistaFoto ? (
              <div className="mt-2 flex items-start gap-3">
                <img src={vistaFoto} alt="Vista previa de tu foto" className="h-24 w-24 rounded-lg object-cover" />
                <Button type="button" variant="outline" size="sm" onClick={() => setFoto(null)} disabled={Boolean(enviando)}>
                  <X aria-hidden="true" />
                  Quitar
                </Button>
              </div>
            ) : (
              <Button type="button" variant="outline" size="sm" className="mt-2" onClick={() => inputFoto.current?.click()}>
                <Camera aria-hidden="true" />
                Tomar o elegir una foto
              </Button>
            )}
            {errores.foto && <Mensaje className="mt-2">{errores.foto}</Mensaje>}
          </section>

          <p className="rounded-lg bg-muted px-3 py-2 text-xs text-muted-foreground">{AVISO_REPORTE}</p>
          {avisoVisible?.tipo === "incierto" ? (
            <AvisoIncierto
              accion={
                <Link to="/cuenta" className="text-sm font-medium underline underline-offset-2 hover:no-underline">
                  Ver Mis reportes
                </Link>
              }
            >
              {avisoVisible.texto}
            </AvisoIncierto>
          ) : (
            <Mensaje>{avisoVisible?.texto}</Mensaje>
          )}
          <Button type="submit" className="w-full" disabled={Boolean(enviando) || status === "pending"} aria-busy={Boolean(enviando) || undefined}>
            <Send aria-hidden="true" />
            {etiquetaBoton}
          </Button>
          <p className="text-xs text-muted-foreground">
            Máximo 5 reportes por hora. Se publica tu reporte, no tu nombre ni tu correo; la ubicación es la del reporte, no la tuya en el tiempo.
          </p>
        </form>
      )}
    </PanelPagina>
  );
}
