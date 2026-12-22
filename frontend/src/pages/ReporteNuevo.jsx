import { useEffect, useRef, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { Camera, CircleAlert, Loader2, LocateFixed, MapPin, Send, X } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import IconoReporte from "@/components/IconoReporte";
import AvisoIncierto from "@/components/AvisoIncierto";
import { EntraPara, Mensaje } from "@/components/EstadoCarga";
import { EsqBloque, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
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
import { cifra } from "@/lib/formato";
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

// Título de un campo que no es un solo control (ubicación, tipo, foto): el mismo tamaño que las etiquetas
const TITULO_CAMPO = "text-[13px] font-medium leading-5";
// Caja de texto: la de los campos de Cuenta, más alta (varias líneas)
const CAJA =
  "mt-2 block w-full resize-y rounded-lg border border-input bg-card px-3 py-2 text-sm leading-5 text-foreground transition-colors duration-rapida placeholder:text-muted-foreground";

// El error de un campo, debajo de él: en la tinta de emergencia y con su ícono (no solo el color).
function ErrorCampo({ id, children }) {
  if (!children) return null;
  return (
    <p id={id} role="alert" className="mt-2 flex items-start gap-1.5 text-[13px] leading-5 text-tinta-emergencia">
      <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
      <span className="min-w-0">{children}</span>
    </p>
  );
}

// Mientras se revisa la sesión: la forma del formulario (ubicación, ocho tipos, descripción y el botón),
// que es lo que casi siempre llega.
function EsqFormulario() {
  return (
    <EsqTarjeta etiqueta="Revisando tu sesión…" className="space-y-6">
      <div>
        <EsqLinea ancho="28%" className={TITULO_CAMPO} />
        <EsqLinea ancho="90%" className="mt-2 text-sm leading-5" />
        <EsqLinea ancho="45%" className="text-[13px] leading-5" />
      </div>
      <div>
        <EsqLinea ancho="36%" className={TITULO_CAMPO} />
        <div className="mt-2 grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-2">
          {Array.from({ length: 8 }, (_, i) => (
            <EsqBloque key={i} alto={44} redondeo={10} />
          ))}
        </div>
      </div>
      <div>
        <EsqLinea ancho="50%" className={TITULO_CAMPO} />
        <EsqBloque alto={86} redondeo={10} className="mt-2 block w-full" />
      </div>
      <EsqBloque alto={44} redondeo={10} className="block w-full" />
    </EsqTarjeta>
  );
}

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
  // los ids de lo que describe a cada control (el contador y, si lo hay, el error)
  const describe = (...ids) => ids.filter(Boolean).join(" ") || undefined;

  return (
    <PanelPagina titulo="Reportar incidente" volver="/comunidad" disclaimer>
      {cargando && <EsqFormulario />}
      {!cargando && !conSesion && (
        <>
          <EntraPara que="reportar" />
          <p className="mt-3 text-[13px] leading-5 text-muted-foreground">
            Los reportes se hacen desde donde estás (ubicación GPS), con el tipo de incidente, una descripción corta y una foto si quieres. Duran 12 horas y la comunidad los vota.
          </p>
        </>
      )}
      {!cargando && conSesion && (
        <form onSubmit={enviar} className="space-y-6">
          {recuperado && (
            <p className="flex flex-wrap items-baseline gap-x-3 gap-y-1 rounded-lg bg-muted px-3 py-2.5 text-[13px] leading-5 text-muted-foreground">
              <span>Recuperamos lo que habías escrito en esta pestaña.</span>
              <button type="button" onClick={empezarDeNuevo} className="enlace">
                Empezar de nuevo
              </button>
            </p>
          )}

          <section aria-labelledby="campo-ubicacion">
            <h2 id="campo-ubicacion" className={TITULO_CAMPO}>
              Tu ubicación
            </h2>
            <div className="mt-2 flex items-start gap-2.5 text-sm leading-5">
              <MapPin className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              {status === "granted" && pos ? (
                <div className="min-w-0 flex-1">
                  <p>
                    Ubicación lista (<span className="tabular-nums">{pos[0].toFixed(4)}, {pos[1].toFixed(4)}</span>). El reporte se marcará ahí.
                  </p>
                  <p className="mt-0.5 text-[13px] text-muted-foreground" aria-live="polite">
                    {textoPrecision(precision)}
                    {afinando && " · afinando con el GPS…"}
                  </p>
                  {avisoPrecision(precision) && <p className="mt-1 text-[13px]">{avisoPrecision(precision)}</p>}
                  {calidadPrecision(precision) !== "buena" && (
                    <Button type="button" variant="outline" className="mt-3 h-10 sm:h-9" onClick={afinar} disabled={afinando}>
                      {afinando ? <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <LocateFixed aria-hidden="true" />}
                      {afinando ? "Mejorando la precisión…" : "Mejorar precisión"}
                    </Button>
                  )}
                </div>
              ) : (
                <div className="min-w-0 flex-1">
                  <p aria-live="polite">{TEXTO_GPS[status] ?? TEXTO_GPS.idle}</p>
                  {status !== "pending" && status !== "insecure" && (
                    <Button type="button" variant="outline" className="mt-3 h-10 sm:h-9" onClick={locate}>
                      <LocateFixed aria-hidden="true" />
                      Volver a buscar mi ubicación
                    </Button>
                  )}
                </div>
              )}
            </div>
            <ErrorCampo>{errores.pos}</ErrorCampo>
          </section>

          <section aria-labelledby="campo-tipo">
            <h2 id="campo-tipo" className={TITULO_CAMPO}>
              ¿Qué estás viendo?
            </h2>
            {/* 2 columnas en el celular y en la columna de lg, 4 en la tablet; la palabra se corta con
                guion donde corresponde en español (hyphens-auto con lang="es"), no a mano. La elegida,
                con el borde doble del acento (no solo un cambio de tono) */}
            <div
              role="radiogroup"
              aria-label="Tipo de incidente"
              aria-describedby={describe(errores.tipo && "tipo-error")}
              className="mt-2 grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-2"
            >
              {REPORT_TYPES.map((x) => {
                const elegido = tipo === x.id;
                return (
                  <button
                    key={x.id}
                    type="button"
                    role="radio"
                    aria-checked={elegido}
                    onClick={() => elegirTipo(x.id)}
                    className={cn(
                      "flex min-h-11 min-w-0 items-center gap-2.5 rounded-lg border px-2 py-2 text-left text-[13px] font-medium leading-4 transition-colors duration-rapida",
                      elegido ? "border-primary bg-primary/[0.06] ring-1 ring-inset ring-primary" : "border-border bg-card hover:bg-foreground/[0.03]"
                    )}
                  >
                    <IconoReporte tipo={x.id} tamano="sm" />
                    <span className="min-w-0 break-words hyphens-auto">{x.label}</span>
                  </button>
                );
              })}
            </div>
            <ErrorCampo id="tipo-error">{errores.tipo}</ErrorCampo>
            {t?.subtipos && (
              <div className="mt-4">
                <h3 id="campo-subtipo" className={TITULO_CAMPO}>
                  ¿Qué tan fuerte es el atasco?
                </h3>
                {/* control segmentado (el de DiaSelector), como radios: una sola respuesta */}
                <div
                  role="radiogroup"
                  aria-label="Intensidad del atasco"
                  aria-describedby={describe(errores.subtipo && "subtipo-error")}
                  className="mt-2 flex h-10 items-stretch gap-0.5 rounded-lg bg-foreground/[0.06] p-0.5"
                >
                  {t.subtipos.map((s) => (
                    <button
                      key={s.id}
                      type="button"
                      role="radio"
                      aria-checked={subtipo === s.id}
                      onClick={() => setSubtipo(s.id)}
                      className={cn(
                        "min-w-0 flex-1 truncate rounded-md px-3 text-[13px] font-medium transition-colors duration-rapida",
                        subtipo === s.id ? "bg-card text-foreground shadow-chica" : "text-muted-foreground hover:text-foreground"
                      )}
                    >
                      {s.label}
                    </button>
                  ))}
                </div>
                <ErrorCampo id="subtipo-error">{errores.subtipo}</ErrorCampo>
              </div>
            )}
          </section>

          <div>
            <label className={cn("block", TITULO_CAMPO)} htmlFor="descripcion">
              Cuéntalo en pocas palabras <span className="font-normal text-muted-foreground">(opcional)</span>
            </label>
            <textarea
              id="descripcion"
              value={descripcion}
              onChange={(e) => setDescripcion(e.target.value)}
              rows={3}
              maxLength={MAX_DESCRIPCION + 50}
              placeholder="Ej.: la pista está anegada frente al mercado, pasan solo camionetas."
              aria-invalid={Boolean(errores.descripcion) || undefined}
              aria-describedby={describe("descripcion-letras", errores.descripcion && "descripcion-error")}
              className={cn(CAJA, errores.descripcion && "border-tinta-emergencia")}
            />
            <p id="descripcion-letras" className={cn("mt-1.5 text-xs tabular-nums", letras > MAX_DESCRIPCION ? "text-tinta-emergencia" : "text-muted-foreground")}>
              {letras}/{MAX_DESCRIPCION}
            </p>
            <ErrorCampo id="descripcion-error">{errores.descripcion}</ErrorCampo>
          </div>

          <section aria-labelledby="campo-foto">
            <h2 id="campo-foto" className={TITULO_CAMPO}>
              Foto <span className="font-normal text-muted-foreground">(opcional, cámara o galería)</span>
            </h2>
            <input
              ref={inputFoto}
              type="file"
              accept="image/jpeg,image/png,image/webp"
              className="sr-only"
              tabIndex={-1}
              aria-hidden="true"
              onChange={(e) => {
                setFoto(e.target.files?.[0] ?? null);
                setErrores((er) => ({ ...er, foto: undefined }));
              }}
            />
            {/* una fila con borde (como un campo), no una caja punteada: se toca y abre la cámara o la galería */}
            {vistaFoto ? (
              <div className="mt-2 flex items-center gap-3 rounded-lg border border-border bg-card p-2">
                <img src={vistaFoto} alt="Vista previa de tu foto" className="h-14 w-14 shrink-0 rounded-md bg-muted object-cover" />
                <div className="min-w-0 flex-1">
                  <p className="truncate text-sm leading-5">{foto?.name || "Foto elegida"}</p>
                  {foto?.size != null && <p className="text-xs tabular-nums text-muted-foreground">{cifra(foto.size / (1024 * 1024), 1)} MB</p>}
                </div>
                <Button
                  type="button"
                  variant="ghost"
                  className="h-10 shrink-0 px-2.5 text-muted-foreground hover:text-foreground sm:h-9"
                  onClick={() => setFoto(null)}
                  disabled={Boolean(enviando)}
                >
                  <X aria-hidden="true" />
                  Quitar
                </Button>
              </div>
            ) : (
              <button
                type="button"
                onClick={() => inputFoto.current?.click()}
                aria-describedby={describe("foto-ayuda", errores.foto && "foto-error")}
                className="mt-2 flex h-11 w-full items-center gap-2.5 rounded-lg border border-input bg-card px-3 text-left text-sm font-medium transition-colors duration-rapida hover:bg-foreground/[0.03]"
              >
                <Camera className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                Tomar o elegir una foto
              </button>
            )}
            {/* lo mismo que revisa validarReporte (lib/comunidad.js) antes de enviar */}
            <p id="foto-ayuda" className="mt-1.5 text-xs text-muted-foreground">
              JPG, PNG o WebP, hasta 3 MB.
            </p>
            <ErrorCampo id="foto-error">{errores.foto}</ErrorCampo>
          </section>

          <div className="space-y-3">
            <p className="rounded-lg bg-muted px-3 py-2.5 text-[13px] leading-5 text-muted-foreground">{AVISO_REPORTE}</p>
            {avisoVisible?.tipo === "incierto" ? (
              <AvisoIncierto
                accion={
                  <Link to="/cuenta" className="enlace text-sm">
                    Ver Mis reportes
                  </Link>
                }
              >
                {avisoVisible.texto}
              </AvisoIncierto>
            ) : (
              <Mensaje>{avisoVisible?.texto}</Mensaje>
            )}
            <Button type="submit" className="h-11 w-full" disabled={Boolean(enviando) || status === "pending"} aria-busy={Boolean(enviando) || undefined}>
              {enviando ? <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <Send aria-hidden="true" />}
              {etiquetaBoton}
            </Button>
            <p className="text-xs text-muted-foreground">
              Máximo 5 reportes por hora. Se publica tu reporte, no tu nombre ni tu correo; la ubicación es la del reporte, no la tuya en el tiempo.
            </p>
          </div>
        </form>
      )}
    </PanelPagina>
  );
}
