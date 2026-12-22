import { useEffect, useState } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { LogOut, MailCheck, Pencil } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import { SUBTITULO_SIFEC } from "@/components/Sidebar"; // el nombre completo, uno solo para toda la web
import { BotonDescargarApk } from "@/pages/DescargarApp";
import CitySelector from "@/components/CitySelector";
import { ErrorCarga, Mensaje, Vacio } from "@/components/EstadoCarga";
import { ContenidoConEstado, EsqBloque, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import Seccion from "@/components/Seccion";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import { useSesion } from "@/hooks/useSesion";
import { cambiarContrasena, entrar, guardarNombre, guardarZona, guardarZonaLocal, misReportes, pedirNuevaContrasena, registrar, salir } from "@/lib/sesion";
import { aLoSumo } from "@/lib/redTope";
import { ESTADO_REPORTE, POR_QUE_CUENTA, hace, nombreReporte, validarCuenta, vigente } from "@/lib/comunidad";
import { cn } from "@/lib/utils";

// Campo de texto: 40 px de alto para el dedo, radio de control y la línea de los controles (la misma del
// selector de ciudad). El error lo dicen el texto de abajo y el borde, nunca solo el color.
const CAMPO =
  "block h-10 w-full rounded-lg border border-input bg-card px-3 text-sm font-normal text-foreground transition-colors duration-rapida placeholder:text-muted-foreground";

function Campo({ id, label, error, ...props }) {
  return (
    <label htmlFor={id} className="block text-sm font-medium leading-5">
      {label}
      <input id={id} className={cn(CAMPO, "mt-1.5", error && "border-tinta-emergencia")} aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-err` : undefined} {...props} />
      {error && (
        <span id={`${id}-err`} className="mt-1.5 block text-xs font-normal text-tinta-emergencia">
          {error}
        </span>
      )}
    </label>
  );
}

// Entrar / Crear cuenta: un control segmentado (el elegido va sobre la tarjeta, con su sombra corta)
const segmento = (activo) =>
  cn(
    "flex items-center justify-center rounded-md text-[13px] font-medium transition-colors duration-rapida",
    activo ? "bg-card text-foreground shadow-chica" : "text-muted-foreground hover:text-foreground"
  );

// Mientras se sabe si hay sesión: la forma del acceso (el texto, el control, dos campos y el botón),
// que es lo que ve la mayoría.
function EsqCuenta() {
  return (
    <EsqTarjeta etiqueta="Revisando tu sesión…">
      <EsqLinea ancho="90%" className="text-[13px] leading-5" />
      <EsqBloque alto={40} redondeo={10} className="mt-4 block w-full" />
      {["20%", "30%"].map((ancho) => (
        <div key={ancho} className="mt-5">
          <EsqLinea ancho={ancho} className="text-sm leading-5" />
          <EsqBloque alto={40} redondeo={10} className="mt-1.5 block w-full" />
        </div>
      ))}
      <EsqBloque alto={40} redondeo={10} className="mt-5 block w-full" />
    </EsqTarjeta>
  );
}

// Cuenta: sin sesión, Entrar / Crear cuenta / Olvidé mi contraseña (/cuenta, /cuenta/entrar,
// /cuenta/registro); con sesión, el perfil (nombre, correo, reputación), "Mi zona", "Mis reportes"
// y cerrar sesión. Solo se piden correo, contraseña y un nombre para mostrar.
export default function Cuenta() {
  const { conSesion, cargando, recuperacion } = useSesion();
  return (
    <PanelPagina titulo="Cuenta" subtitulo={SUBTITULO_SIFEC}>
      <ContenidoConEstado cargando={cargando} hayDatos={!cargando} esqueleto={<EsqCuenta />}>
        {recuperacion ? (
          <NuevaContrasena />
        ) : (
          <>
            {conSesion ? <Perfil /> : <Acceso />}
            {/* con sesión sigue a "Mis reportes", que ya cierra con su propio aire */}
            <SeccionApp className={conSesion ? undefined : "mt-6"} />
            {conSesion && <CerrarSesion />}
          </>
        )}
      </ContenidoConEstado>
    </PanelPagina>
  );
}

// "Lleva SIFEC en tu celular": el mismo botón de descarga del APK que la página /app, en contorno (la
// acción principal de esta página es entrar).
function SeccionApp({ className }) {
  return (
    <Seccion
      titulo="Lleva SIFEC en tu celular"
      detalle="La app Android te avisa con una notificación cuando tu departamento entra en alerta o emergencia oficial, aunque esté cerrada. Android 8 o más nuevo; todavía no está en Play Store."
      className={className}
    >
      <BotonDescargarApk variant="outline" />
      <p className="mt-3 text-[13px] leading-5">
        <Link to="/app" className="enlace">
          Cómo instalarla y qué permisos pide
        </Link>
      </p>
    </Seccion>
  );
}

function Acceso() {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const registro = pathname.endsWith("/registro");
  const [modo, setModo] = useState("formulario"); // formulario | recuperar | confirmar
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [nombre, setNombre] = useState("");
  const [errores, setErrores] = useState({});
  const [aviso, setAviso] = useState(null);
  const [enviando, setEnviando] = useState(false);
  const [resultado, setResultado] = useState(null);
  useEffect(() => {
    setErrores({});
    setAviso(null);
  }, [registro, modo]);

  const enviar = async (e) => {
    e.preventDefault();
    setAviso(null);
    if (modo === "recuperar") {
      const v = validarCuenta({ email, password: "xxxxxx" });
      setErrores(v.errores);
      if (!v.ok) return;
      setEnviando(true);
      const r = await pedirNuevaContrasena(email);
      setEnviando(false);
      if (!r.ok) return setAviso({ tipo: "error", texto: r.error });
      setResultado({ titulo: "Revisa tu correo", texto: `Si ${email.trim()} tiene una cuenta, le enviamos un enlace para elegir una contraseña nueva. Revisa también la carpeta de spam.` });
      setModo("confirmar");
      return;
    }
    const v = validarCuenta({ email, password, nombre, conNombre: registro });
    setErrores(v.errores);
    if (!v.ok) return;
    setEnviando(true);
    const r = registro ? await registrar({ email, password, nombre }) : await entrar({ email, password });
    setEnviando(false);
    if (!r.ok) return setAviso({ tipo: "error", texto: r.error });
    if (registro) {
      setResultado({
        titulo: "Revisa tu correo",
        texto: r.yaExistia
          ? `Si ${email.trim()} ya tenía una cuenta, no se crea otra: entra con tu contraseña o pide una nueva. Si no la tenía, te enviamos un enlace para confirmarla.`
          : `Te enviamos un enlace a ${email.trim()} para confirmar tu cuenta. Hasta que lo abras no podrás entrar. Revisa también la carpeta de spam.`,
      });
      setModo("confirmar");
    } else {
      navigate("/cuenta", { replace: true });
    }
  };

  if (modo === "confirmar" && resultado) {
    return (
      <div>
        <h2 className="flex items-center gap-2 text-base font-semibold leading-6">
          <MailCheck className="h-5 w-5 shrink-0 text-muted-foreground" aria-hidden="true" />
          {resultado.titulo}
        </h2>
        <p className="mt-1 text-sm leading-5 text-muted-foreground">{resultado.texto}</p>
        <Button variant="outline" size="lg" className="mt-4" onClick={() => setModo("formulario")}>
          Volver a entrar
        </Button>
      </div>
    );
  }

  return (
    <div>
      <p className="mb-4 text-[13px] leading-5 text-muted-foreground">{POR_QUE_CUENTA}</p>
      {modo === "recuperar" ? (
        <form onSubmit={enviar} className="space-y-4" aria-label="Recuperar contraseña">
          <div>
            <h2 className="text-base font-semibold leading-6">Olvidé mi contraseña</h2>
            <p className="text-sm leading-5 text-muted-foreground">Te enviamos un enlace por correo para elegir una nueva.</p>
          </div>
          <Campo id="email-rec" label="Correo" type="email" autoComplete="email" value={email} onChange={(e) => setEmail(e.target.value)} error={errores.email} />
          <Mensaje tipo={aviso?.tipo}>{aviso?.texto}</Mensaje>
          <div className="flex gap-2">
            <Button type="submit" size="lg" disabled={enviando}>
              {enviando ? "Enviando…" : "Enviar enlace"}
            </Button>
            <Button type="button" size="lg" variant="ghost" onClick={() => setModo("formulario")}>
              Cancelar
            </Button>
          </div>
        </form>
      ) : (
        <>
          <div role="tablist" aria-label="Entrar o crear cuenta" className="grid h-10 grid-cols-2 gap-0.5 rounded-lg bg-foreground/[0.06] p-0.5">
            <Link to="/cuenta/entrar" role="tab" aria-selected={!registro} className={segmento(!registro)}>
              Entrar
            </Link>
            <Link to="/cuenta/registro" role="tab" aria-selected={registro} className={segmento(registro)}>
              Crear cuenta
            </Link>
          </div>
          <form onSubmit={enviar} className="mt-5 space-y-4" aria-label={registro ? "Crear cuenta" : "Entrar"}>
            {registro && (
              <Campo id="nombre" label="Nombre para mostrar" type="text" autoComplete="nickname" maxLength={80} value={nombre} onChange={(e) => setNombre(e.target.value)} error={errores.nombre} placeholder="Ej.: Rosa de Baños del Inca" />
            )}
            <Campo id="email" label="Correo" type="email" autoComplete="email" value={email} onChange={(e) => setEmail(e.target.value)} error={errores.email} />
            <Campo id="password" label="Contraseña" type="password" autoComplete={registro ? "new-password" : "current-password"} value={password} onChange={(e) => setPassword(e.target.value)} error={errores.password} placeholder={registro ? "Al menos 6 caracteres" : undefined} />
            <Mensaje tipo={aviso?.tipo}>{aviso?.texto}</Mensaje>
            <Button type="submit" size="lg" className="w-full" disabled={enviando}>
              {enviando ? "Un momento…" : registro ? "Crear cuenta" : "Entrar"}
            </Button>
          </form>
          {!registro && (
            <button
              type="button"
              onClick={() => setModo("recuperar")}
              className="mt-1 inline-flex h-10 items-center text-[13px] text-muted-foreground underline decoration-foreground/25 underline-offset-2 transition-colors duration-rapida hover:text-foreground hover:decoration-foreground"
            >
              Olvidé mi contraseña
            </button>
          )}
          {registro && <p className="mt-3 text-xs leading-5 text-muted-foreground">Después de crear la cuenta te llegará un correo para confirmarla. No guardamos más datos que tu correo y ese nombre.</p>}
        </>
      )}
    </div>
  );
}

function NuevaContrasena() {
  const { terminarRecuperacion } = useSesion();
  const [password, setPassword] = useState("");
  const [aviso, setAviso] = useState(null);
  const [enviando, setEnviando] = useState(false);
  const enviar = async (e) => {
    e.preventDefault();
    if (password.length < 6) return setAviso({ tipo: "error", texto: "La contraseña tiene que tener al menos 6 caracteres." });
    setEnviando(true);
    const r = await cambiarContrasena(password);
    setEnviando(false);
    if (!r.ok) return setAviso({ tipo: "error", texto: r.error });
    setAviso({ tipo: "ok", texto: "Listo: tu contraseña cambió y ya estás dentro." });
    setTimeout(terminarRecuperacion, 1500);
  };
  return (
    <form onSubmit={enviar} className="space-y-4" aria-label="Contraseña nueva">
      <h2 className="text-base font-semibold leading-6">Elige una contraseña nueva</h2>
      <Campo id="password-nueva" label="Contraseña nueva" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder="Al menos 6 caracteres" />
      <Mensaje tipo={aviso?.tipo}>{aviso?.texto}</Mensaje>
      <Button type="submit" size="lg" disabled={enviando}>
        {enviando ? "Guardando…" : "Guardar contraseña"}
      </Button>
    </form>
  );
}

// Un reporte propio, en una fila de la lista (sin tarjeta: la línea fina separa uno de otro).
function FilaReporte({ r }) {
  const vive = vigente(r);
  return (
    <li className="py-3 text-sm leading-5">
      <div className="flex items-baseline gap-3">
        <span className="min-w-0 flex-1 truncate font-medium">{nombreReporte(r)}</span>
        <span className="shrink-0 text-xs text-muted-foreground">
          {hace(r.creado_en)} · <span className={cn(vive && "font-medium text-foreground")}>{vive ? "vigente" : "vencido"}</span>
        </span>
      </div>
      {r.descripcion && <p className="mt-0.5 line-clamp-2 text-[13px] leading-5 text-muted-foreground">{r.descripcion}</p>}
      <p className="mt-1 text-xs tabular-nums text-muted-foreground">
        {ESTADO_REPORTE[r.estado]} · {r.likes} a favor · {r.dislikes} en contra
        {vive && (
          <>
            {" · "}
            <Link to={`/comunidad/${r.id}`} className="enlace">
              Ver<span className="sr-only"> el reporte</span>
            </Link>
          </>
        )}
      </p>
    </li>
  );
}

// Las filas de "Mis reportes" mientras llegan: nombre y hora, la descripción y los votos.
function EsqReportes() {
  return (
    <EsqTarjeta etiqueta="Cargando tus reportes…" className="-my-3 divide-y divide-border">
      {["55%", "40%"].map((ancho) => (
        <div key={ancho} className="py-3">
          <div className="flex items-center gap-3">
            <EsqLinea ancho={ancho} className="flex-1 text-sm leading-5" />
            <EsqLinea className="w-24 text-xs" />
          </div>
          <EsqLinea ancho="90%" className="mt-0.5 text-[13px] leading-5" />
          <EsqLinea ancho="60%" className="mt-1 text-xs" />
        </div>
      ))}
    </EsqTarjeta>
  );
}

function Perfil() {
  const { usuario, perfil, estadoPerfil, nombre, recargarPerfil } = useSesion();
  const { city, pickCity } = useApp();
  const [editando, setEditando] = useState(false);
  const [nuevoNombre, setNuevoNombre] = useState("");
  // { donde: "nombre" | "zona", tipo, texto }: el resultado va junto al control que lo produjo
  const [aviso, setAviso] = useState(null);
  const [reportes, setReportes] = useState({ lista: null, error: null });

  const cargarReportes = () => misReportes().then((r) => setReportes(r.ok ? { lista: r.reportes, error: null } : { lista: null, error: r.error }));
  useEffect(() => {
    cargarReportes();
  }, []);

  const elegirZona = async (nombreCiudad) => {
    pickCity(nombreCiudad);
    guardarZonaLocal(nombreCiudad);
    const r = await guardarZona(nombreCiudad);
    setAviso(r.ok ? { donde: "zona", tipo: "ok", texto: `Tu zona ahora es ${nombreCiudad}: el mapa y las alertas arrancan ahí.` } : { donde: "zona", tipo: "error", texto: r.error });
    if (r.ok) recargarPerfil();
  };
  const guardar = async (e) => {
    e.preventDefault();
    const r = await guardarNombre(nuevoNombre);
    setAviso(r.ok ? { donde: "nombre", tipo: "ok", texto: "Nombre guardado." } : { donde: "nombre", tipo: "error", texto: r.error });
    if (r.ok) {
      setEditando(false);
      recargarPerfil();
    }
  };

  return (
    <div>
      {/* quién eres: el nombre (se cambia aquí mismo), el correo y la reputación */}
      <div className="flex items-start gap-2">
        <div className="min-w-0 flex-1">
          {editando ? (
            <form onSubmit={guardar} className="mb-1 flex items-center gap-2">
              {/* el lápiz desaparece al tocarlo: el foco pasa al campo */}
              <input
                value={nuevoNombre}
                onChange={(e) => setNuevoNombre(e.target.value)}
                maxLength={80}
                aria-label="Nombre para mostrar"
                autoFocus
                className={cn(CAMPO, "h-10 min-w-0 flex-1 sm:h-9")}
              />
              <Button type="submit" className="h-10 sm:h-9">
                Guardar
              </Button>
              <Button type="button" variant="ghost" className="h-10 sm:h-9" onClick={() => setEditando(false)}>
                Cancelar
              </Button>
            </form>
          ) : (
            <h2 className="truncate text-base font-semibold leading-6">{nombre ?? "Sin nombre"}</h2>
          )}
          <p className="truncate text-[13px] leading-5 text-muted-foreground">{usuario?.email}</p>
        </div>
        {!editando && (
          <Button
            variant="ghost"
            size="icon"
            className="-mr-2 h-10 w-10 shrink-0 text-muted-foreground hover:text-foreground sm:h-9 sm:w-9"
            onClick={() => {
              setNuevoNombre(perfil?.nombre ?? nombre ?? "");
              setEditando(true);
            }}
            aria-label="Cambiar el nombre"
          >
            <Pencil aria-hidden="true" />
          </Button>
        )}
      </div>
      {aviso?.donde === "nombre" && (
        <Mensaje tipo={aviso.tipo} className="mt-3">
          {aviso.texto}
        </Mensaje>
      )}

      {/* la reputación solo cuando el perfil llegó: antes decía "Reputación: 0" mientras cargaba */}
      <div className="mt-4" aria-busy={estadoPerfil === "cargando" || undefined}>
        <dl className="m-0 flex items-baseline justify-between gap-4 text-sm leading-5">
          <dt className="text-muted-foreground">Reputación</dt>
          <dd className="m-0 text-right">
            {estadoPerfil === "cargando" ? (
              <>
                <EsqLinea className="w-8" />
                <span className="sr-only">consultando…</span>
              </>
            ) : estadoPerfil === "error" ? (
              <>
                <span className="text-muted-foreground">No se pudo leer</span>{" "}
                <button type="button" onClick={recargarPerfil} className="enlace">
                  Reintentar
                </button>
              </>
            ) : (
              <span className="font-medium tabular-nums">{perfil?.reputacion ?? 0}</span>
            )}
          </dd>
        </dl>
        <p className="mt-1 text-xs text-muted-foreground">Suma de los votos que recibieron tus reportes (a favor menos en contra).</p>
      </div>
      <p className="mt-3 text-xs text-muted-foreground">{POR_QUE_CUENTA}</p>

      <Seccion
        titulo="Mi zona"
        detalle="La ciudad con la que arrancan el mapa, las alertas y el chat cuando no usas el GPS. Se guarda en tu cuenta."
        className="mt-6"
      >
        <CitySelector value={city} onChange={elegirZona} />
        {aviso?.donde === "zona" && (
          <Mensaje tipo={aviso.tipo} className="mt-3">
            {aviso.texto}
          </Mensaje>
        )}
      </Seccion>

      <Seccion titulo="Mis reportes">
        {reportes.lista == null && !reportes.error && <EsqReportes />}
        {reportes.error && <ErrorCarga texto={reportes.error} onReintentar={() => aLoSumo(cargarReportes())} />}
        {reportes.lista?.length === 0 && (
          <Vacio titulo="Todavía no has hecho reportes" texto="Lo que reportes en Comunidad aparecerá aquí, con sus votos y si sigue vigente." className="esq-entra py-6">
            <Button asChild variant="outline" className="mt-4">
              <Link to="/comunidad/nuevo">Reportar incidente</Link>
            </Button>
          </Vacio>
        )}
        {reportes.lista?.length > 0 && (
          <ul className="esq-entra -my-3 divide-y divide-border">
            {reportes.lista.map((r) => (
              <FilaReporte key={r.id} r={r} />
            ))}
          </ul>
        )}
      </Seccion>
    </div>
  );
}

// Cerrar sesión, al final de la página, con el contorno gris de los demás botones: salir se deshace
// volviendo a entrar, y el rojo queda para el peligro.
function CerrarSesion() {
  const navigate = useNavigate();
  const [saliendo, setSaliendo] = useState(false);
  const cerrar = async () => {
    setSaliendo(true);
    await salir();
    setSaliendo(false);
    navigate("/");
  };
  return (
    <div className="border-t border-border pt-5">
      <Button
        variant="outline"
        size="lg"
        onClick={cerrar}
        disabled={saliendo}
        className="w-full"
      >
        <LogOut aria-hidden="true" />
        {saliendo ? "Cerrando…" : "Cerrar sesión"}
      </Button>
    </div>
  );
}
