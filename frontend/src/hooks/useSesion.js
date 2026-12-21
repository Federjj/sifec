import { createContext, createElement, useCallback, useContext, useEffect, useMemo, useState } from "react";
import { supabase } from "@/lib/supabaseClient";
import { leerPerfil } from "@/lib/sesion";

// Sesión de Supabase Auth para toda la app (onAuthStateChange) y el perfil propio.
//   usuario      el user de Supabase o null
//   perfil       { id, nombre, reputacion, ciudad } o null (se lee al entrar; recargarPerfil() lo pide de nuevo)
//   estadoPerfil "cargando" mientras se lee el perfil por primera vez, "listo" cuando llegó (perfil puede
//                seguir en null si la fila no existe), "error" si no se pudo leer, null sin sesión. Así
//                Cuenta no muestra "Reputación: 0" antes de saberla
//   cargando     true hasta que se sabe si hay sesión (INITIAL_SESSION): las páginas no dicen
//                "entra para..." antes de tiempo
//   recuperacion true si la persona llegó desde el correo de "olvidé mi contraseña"
//                (PASSWORD_RECOVERY): Cuenta muestra el formulario de contraseña nueva
//   nombre       cómo llamarla: el nombre del perfil, el del registro o la parte local del correo
const Contexto = createContext(null);

export function SesionProvider({ children }) {
  const [usuario, setUsuario] = useState(null);
  const [perfil, setPerfil] = useState(null);
  const [estadoPerfil, setEstadoPerfil] = useState(null);
  const [cargando, setCargando] = useState(true);
  const [recuperacion, setRecuperacion] = useState(false);

  // el perfil leído: "listo" se queda aunque una relectura falle (lo de antes sigue valiendo)
  const aplicarPerfil = useCallback((r) => {
    if (r?.ok) {
      setPerfil(r.perfil);
      setEstadoPerfil("listo");
    } else {
      setEstadoPerfil((e) => (e === "listo" ? e : "error"));
    }
    return r;
  }, []);
  const recargarPerfil = useCallback(async () => {
    const r = await leerPerfil().catch((e) => ({ ok: false, error: e }));
    return aplicarPerfil(r);
  }, [aplicarPerfil]);

  useEffect(() => {
    const { data } = supabase.auth.onAuthStateChange((evento, sesion) => {
      setUsuario(sesion?.user ?? null);
      if (evento === "INITIAL_SESSION") setCargando(false);
      if (evento === "PASSWORD_RECOVERY") setRecuperacion(true);
      if (evento === "SIGNED_OUT" || (evento === "INITIAL_SESSION" && !sesion?.user)) {
        setPerfil(null);
        setEstadoPerfil(null);
        setRecuperacion(false);
      }
      // el perfil se lee fuera del callback (supabase-js pide no esperar otra llamada dentro)
      if (sesion?.user && (evento === "SIGNED_IN" || evento === "INITIAL_SESSION" || evento === "USER_UPDATED")) {
        setEstadoPerfil((e) => (e === "listo" ? e : "cargando"));
        setTimeout(() => {
          leerPerfil()
            .catch((e) => ({ ok: false, error: e }))
            .then(aplicarPerfil);
        }, 0);
      }
    });
    return () => data.subscription.unsubscribe();
  }, [aplicarPerfil]);

  const valor = useMemo(() => {
    const correo = usuario?.email ?? "";
    const nombre = perfil?.nombre || usuario?.user_metadata?.nombre || (correo ? correo.split("@")[0] : null);
    return {
      usuario,
      perfil,
      estadoPerfil,
      cargando,
      recuperacion,
      nombre,
      conSesion: Boolean(usuario),
      recargarPerfil,
      terminarRecuperacion: () => setRecuperacion(false),
    };
  }, [usuario, perfil, estadoPerfil, cargando, recuperacion, recargarPerfil]);

  return createElement(Contexto.Provider, { value: valor }, children);
}

export function useSesion() {
  const v = useContext(Contexto);
  if (!v) throw new Error("useSesion necesita SesionProvider");
  return v;
}
