import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { Bell, Check, Copy, Download, ExternalLink, MapPin, TriangleAlert } from "lucide-react";
import MarcaSifec from "@/components/MarcaSifec";
import PanelPagina from "@/components/PanelPagina";
import Seccion from "@/components/Seccion";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";

// El APK vive en esta misma web: `public/descargas/SIFEC.apk` (Vite lo copia tal cual al build y
// Vercel lo sirve como archivo con `Content-Disposition: attachment`, ver vercel.json). Al ser el
// mismo origen, el atributo `download` sí vale: el navegador descarga sin abrir nada. Para publicar
// una versión nueva basta con reemplazar ese archivo y desplegar. `URL_APK` es relativa; para
// compartir se arma la absoluta con `enlaceApkAbsoluto()`.
export const URL_APK = "/descargas/SIFEC.apk";
export const URL_REPO = "https://github.com/Federjj/SIMPAC";
// La versión (versionName de appmobile/android/app/build.gradle.kts) y el tamaño del APK publicado: se
// cambian junto con el archivo, si no la página promete otra app. El tamaño sale también en PASOS.
export const VERSION_APK = "2.3";
export const TAMANO_APK = "unos 19 MB";
export const ANDROID_MINIMO = "Android 8 o más nuevo";

export function enlaceApkAbsoluto() {
  if (typeof window === "undefined") return URL_APK;
  return new URL(URL_APK, window.location.origin).toString();
}

const PASOS = [
  `Toca "Descargar para Android (APK)". Si Chrome avisa que el archivo puede dañar el dispositivo, toca "Descargar de todas formas" y espera a que termine (${TAMANO_APK}).`,
  "Abre el archivo SIFEC.apk desde las notificaciones o desde la carpeta Descargas.",
  "Si el celular pregunta, permite que tu navegador instale apps de origen desconocido (solo esta vez).",
  "Toca Instalar y abre SIFEC. Elige tu zona en Cuenta o deja que use tu ubicación.",
];

// En iPhone y iPad el archivo no sirve de nada (Safari lo bajaría igual a Archivos): se avisa en vez
// de descargar.
export function esIos() {
  if (typeof navigator === "undefined") return false;
  return /iPhone|iPad|iPod/i.test(navigator.userAgent);
}

// Botón de descarga del APK (44 px, a lo ancho); lo usa esta página, donde es la acción principal, y
// Cuenta, que lo pide con variant="outline" porque ahí lo principal es entrar.
export function BotonDescargarApk({ className, variant = "default" }) {
  if (esIos()) {
    return (
      <p className={cn("rounded-lg bg-muted px-3 py-2.5 text-sm leading-5", className)}>
        La app es solo para Android. En iPhone y iPad usa esta misma web: funciona igual en el celular.
      </p>
    );
  }
  return (
    <Button asChild variant={variant} size="lg" className={cn("h-11 w-full", className)}>
      <a href={URL_APK} download="SIFEC.apk">
        <Download aria-hidden="true" />
        Descargar para Android (APK)
      </a>
    </Button>
  );
}

// "Copiar enlace": deja el enlace del APK en el portapapeles para pegarlo en WhatsApp. Si el
// navegador no deja copiar, muestra el enlace para seleccionarlo a mano (un toque lo selecciona entero).
function CopiarEnlace() {
  const [estado, setEstado] = useState("listo"); // listo | copiado | manual
  useEffect(() => {
    if (estado !== "copiado") return undefined;
    const t = setTimeout(() => setEstado("listo"), 2500);
    return () => clearTimeout(t);
  }, [estado]);
  const copiar = async () => {
    try {
      await navigator.clipboard.writeText(enlaceApkAbsoluto());
      setEstado("copiado");
    } catch {
      setEstado("manual");
    }
  };
  return (
    <div>
      <Button type="button" variant="outline" size="lg" className="w-full" onClick={copiar} aria-live="polite">
        {estado === "copiado" ? <Check aria-hidden="true" /> : <Copy aria-hidden="true" />}
        {estado === "copiado" ? "Enlace copiado" : "Copiar enlace"}
      </Button>
      {estado === "manual" && (
        <p className="mt-2 rounded-lg bg-muted px-3 py-2 text-[13px] leading-5" role="status">
          No se pudo copiar solo. Selecciona y copia este enlace: <span className="select-all break-all font-medium">{enlaceApkAbsoluto()}</span>
        </p>
      )}
    </div>
  );
}

// Lo que trae la app, en una fila: el ícono en el gris del texto secundario (no es un nivel ni una acción)
function Punto({ Icon, children }) {
  return (
    <li className="flex items-start gap-3">
      <Icon className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0">{children}</span>
    </li>
  );
}

// Página /app: qué es la app Android, el botón de descarga del APK (archivo de esta misma web, la única
// acción principal), qué trae, los pasos de instalación, el aviso de que no está en Play Store, la nota
// de privacidad y cómo compartirla. No consulta nada en vivo: no tiene estados de carga ni de error.
export default function DescargarApp() {
  return (
    <PanelPagina titulo="SIFEC en tu celular" subtitulo="App Android nativa, gratis">
      <div className="flex items-center gap-3">
        {/* la marca de la app (su mismo ícono), no un celular genérico */}
        <MarcaSifec tamano={40} className="shrink-0" />
        <div className="min-w-0">
          <h2 className="text-base font-semibold leading-6">SIFEC para Android</h2>
          <p className="text-[13px] leading-5 text-muted-foreground">
            Versión <span className="tabular-nums">{VERSION_APK}</span> · {ANDROID_MINIMO}
          </p>
        </div>
      </div>
      <p className="mt-4 text-sm leading-5">
        SIFEC para Android es una app nativa con el mapa, las alertas de tu zona y a dónde acudir en una emergencia. Lo que
        agrega frente a la web: te avisa con una notificación cuando tu departamento entra en alerta o emergencia oficial,
        aunque tengas la app cerrada.
      </p>
      <BotonDescargarApk className="mt-5" />
      <p className="mt-2 text-xs text-muted-foreground">Archivo SIFEC.apk, {TAMANO_APK} · descarga directa desde esta web</p>

      <Seccion titulo="Qué trae" className="mt-6">
        <ul className="space-y-2.5 text-sm leading-5">
          <Punto Icon={MapPin}>El mapa con los ríos, los avisos de SENAMHI, las estaciones y los lugares a dónde acudir.</Punto>
          <Punto Icon={TriangleAlert}>Las alertas vigentes de tu zona, con el semáforo y el titular en lenguaje claro.</Punto>
          <Punto Icon={Bell}>Notificaciones opcionales solo por alerta o emergencia oficial; nunca por un aviso amarillo.</Punto>
        </ul>
      </Seccion>

      <Seccion titulo="Cómo instalarla">
        <ol className="list-decimal space-y-2 pl-5 text-sm leading-5 marker:text-muted-foreground">
          {PASOS.map((paso) => (
            <li key={paso} className="pl-1">
              {paso}
            </li>
          ))}
        </ol>
      </Seccion>

      <Seccion titulo="Todavía no está en Play Store">
        <p className="text-sm leading-5 text-muted-foreground">
          Por eso se instala desde este archivo y Android avisa que viene de "origen desconocido": es normal. La versión que
          descargas la publica el equipo del proyecto en esta misma web y es siempre la más reciente. Si ya tenías una versión
          anterior y la nueva no se instala encima, desinstala la anterior y vuelve a instalar (tendrás que elegir tu zona de
          nuevo).
        </p>
      </Seccion>

      <Seccion titulo="Tu privacidad">
        <p className="text-sm leading-5 text-muted-foreground">
          La app solo pide tu ubicación para mostrar tu zona y los lugares cercanos a dónde acudir; puedes negarla y elegir tu
          ciudad a mano. Las notificaciones son opcionales: se prenden y se apagan en la pestaña Cuenta de la app. La app pide
          internet, ubicación (para tu zona y los lugares cercanos), notificaciones (opcionales) y la cámara solo si decides
          adjuntar una foto a un reporte.
        </p>
        <p className="mt-2 text-sm leading-5 text-muted-foreground">
          Mientras la tienes abierta, la app lee el reporte público de caudales de ANA y se lo manda a SIFEC para que todos
          sepan cómo están los ríos. Solo van esos caudales, nunca tu ubicación ni datos tuyos, y puedes apagarlo en Cuenta.
        </p>
      </Seccion>

      <Seccion titulo="Compartir la app" detalle="Pégalo en WhatsApp para compartirlo con tu familia o tus vecinos.">
        <CopiarEnlace />
      </Seccion>

      <div className="space-y-2 border-t border-border pt-5 text-xs leading-5 text-muted-foreground">
        <p>
          Requisitos: {ANDROID_MINIMO} y conexión a internet. La web sigue funcionando igual en el celular:{" "}
          <Link to="/" className="enlace">
            volver al mapa
          </Link>
          .
        </p>
        <p>
          <a href={URL_REPO} target="_blank" rel="noopener noreferrer" className="enlace inline-flex items-center gap-1.5">
            Ver el código en GitHub
            <ExternalLink className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          </a>
        </p>
      </div>
    </PanelPagina>
  );
}
