"""
Helpers HTTP mínimos para los conectores de SIFEC.

Usa solo la librería estándar (urllib) para que los prototipos corran sin
instalar nada. En producción se recomienda migrar a `httpx`/`requests` con
reintentos y caché (ver docs/README-tecnico.md).
"""
from __future__ import annotations

import http.client
import json
import logging
import ssl
import threading
import time
import urllib.error
import urllib.request
import urllib.parse
import zlib
from typing import Any

log = logging.getLogger(__name__)

USER_AGENT = "SIFEC/0.1 (proyecto academico UPN; contacto: equipo-sifec)"
CONECTAR_S = 10   # para abrir la conexión (TCP y TLS): un servidor que responde tarda menos de 1 s
TIMEOUT = 30      # para cada lectura de la respuesta, con la conexión ya abierta
INTENTOS = 3      # intentos totales ante fallas transitorias de red

# Servidores que no dejan ni conectar. Desde Railway (EE. UU.) no responden servicios.senamhi.gob.pe,
# www.senamhi.gob.pe ni ANA (comprobado el 21-12-2026; tampoco desde São Paulo): cada pedido esperaba
# 30 s por intento y una sola pasada de la ingesta perdía 4 minutos en los 24 inventarios de SENAMHI.
# Tras FALLAS_CAIDO conexiones seguidas que se agotan, ese servidor se da por caído CAIDO_S segundos y
# sus pedidos fallan en el acto con ServidorCaido; pasado ese plazo se vuelve a probar. Solo cuentan
# las conexiones que agotan el plazo: un rechazo o un DNS que falla responden solos y no cuestan
# tiempo. La cuenta es de cada proceso del worker (no se comparte).
FALLAS_CAIDO = 2
CAIDO_S = 600
_fallas: dict[str, int] = {}          # servidor -> conexiones agotadas seguidas
_caidos: dict[str, float] = {}        # servidor -> hasta cuándo (_reloj) no se le pide nada
_candado = threading.Lock()           # el inventario de SENAMHI se pide con varios hilos
_reloj = time.monotonic               # las pruebas lo reemplazan

# El certificado TLS SIEMPRE se verifica: si un portal lo tiene mal, la petición
# falla (mejor un error visible que aceptar datos de un servidor no verificado).
# Comprobado el 22-09-2026: SENAMHI, IDESEP, ANA y NOAA verifican bien; IGP usa HTTP.
_CTX = ssl.create_default_context()


class ServidorCaido(ConnectionError):
    """El servidor no dejó conectar hace poco: no se le vuelve a pedir nada hasta que pase CAIDO_S."""


def _anotar_agotada(servidor: str) -> None:
    """Una conexión que agotó su plazo: a la FALLAS_CAIDO seguida, el servidor queda caído CAIDO_S."""
    with _candado:
        n = _fallas[servidor] = _fallas.get(servidor, 0) + 1
        if n >= FALLAS_CAIDO:
            nuevo = servidor not in _caidos
            _caidos[servidor] = _reloj() + CAIDO_S
    if n >= FALLAS_CAIDO and nuevo:
        log.warning("%s no deja conectar (%d intentos de %d s): no se le pide nada por %d min",
                    servidor, n, CONECTAR_S, CAIDO_S // 60)


def _anotar_conexion(servidor: str) -> None:
    """Conectó: se olvida lo anterior."""
    with _candado:
        _fallas.pop(servidor, None)
        _caidos.pop(servidor, None)


def caido(servidor: str) -> bool:
    """¿Este servidor (el host, sin puerto) está dado por caído ahora?"""
    with _candado:
        hasta = _caidos.get(servidor)
        if hasta is None:
            return False
        if _reloj() < hasta:
            return True
        # pasó el plazo: un solo intento agotado lo vuelve a dar por caído
        del _caidos[servidor]
        _fallas[servidor] = FALLAS_CAIDO - 1
        return False


def olvidar_caidos() -> None:
    """Vuelve a empezar la cuenta de todos los servidores (para las pruebas)."""
    with _candado:
        _fallas.clear()
        _caidos.clear()


def _con_plazos(base):
    """`base` (HTTPConnection o HTTPSConnection) con el plazo de conectar aparte del de leer."""

    class Conexion(base):
        leer_s = TIMEOUT

        def connect(self):
            try:
                super().connect()
            except TimeoutError:
                _anotar_agotada(self.host)
                raise
            _anotar_conexion(self.host)
            self.sock.settimeout(self.leer_s)

    return Conexion


class _ManejadorHTTPS(urllib.request.HTTPSHandler):
    def https_open(self, req):
        return self.do_open(_con_plazos(http.client.HTTPSConnection), req, context=_CTX)


class _ManejadorHTTP(urllib.request.HTTPHandler):
    def http_open(self, req):
        return self.do_open(_con_plazos(http.client.HTTPConnection), req)


# urllib como siempre (proxies del entorno, redirecciones, HTTPError en un 4xx o 5xx) con los dos plazos
_ABRIDOR = urllib.request.build_opener(_ManejadorHTTPS(), _ManejadorHTTP())


def abrir(req: urllib.request.Request):
    """
    La respuesta abierta de un pedido: CONECTAR_S para conectar y TIMEOUT para cada lectura. Si el
    servidor está dado por caído lanza ServidorCaido sin tocar la red.
    """
    servidor = urllib.parse.urlsplit(req.full_url).hostname or ""
    if caido(servidor):
        raise ServidorCaido(f"{servidor} no responde: no dejó conectar hace menos de {CAIDO_S // 60} min")
    return _ABRIDOR.open(req, timeout=CONECTAR_S)


def _cuerpo(r, max_bytes: int | None = None) -> bytes:
    if max_bytes is None:
        return r.read()  # si el cuerpo llega cortado, lanza IncompleteRead
    datos = r.read(max_bytes + 1)
    if len(datos) > max_bytes:
        raise ValueError(f"La descarga supera el limite de {max_bytes} bytes")
    # read(n) no avisa si el servidor corta antes de tiempo: se compara con
    # Content-Length. ConnectionError es un OSError, así que se puede reintentar.
    esperado = r.headers.get("Content-Length")
    if esperado and esperado.isdigit() and len(datos) < int(esperado):
        raise ConnectionError(f"Descarga incompleta: {len(datos)} de {esperado} bytes")
    return datos


def _leer(req: urllib.request.Request, max_bytes: int | None = None) -> bytes:
    with abrir(req) as r:
        return _cuerpo(r, max_bytes)


def _servidor_de(args) -> str | None:
    """El servidor del pedido, si el primer argumento de la función es su URL (get, get_bytes)."""
    primero = args[0] if args else None
    if isinstance(primero, str) and primero.startswith(("http://", "https://")):
        return urllib.parse.urlsplit(primero).hostname
    return None


def con_reintentos(fn, *args, intentos: int = INTENTOS):
    """
    Llama fn(*args) reintentando las fallas transitorias de red (timeouts, 5xx,
    descargas cortadas) con espera de 2 s y 4 s. Los errores 4xx (404, 403...) y
    los de datos (ValueError) no se reintentan: repetirlos no los arregla. Un servidor
    que no deja conectar tampoco (ServidorCaido): cuesta dos intentos de CONECTAR_S, no tres.
    """
    for intento in range(1, intentos + 1):
        try:
            return fn(*args)
        except urllib.error.HTTPError as e:
            if 400 <= e.code < 500:
                raise
            error = e
        except ServidorCaido:
            raise
        except (OSError, http.client.IncompleteRead) as e:
            error = e
        if intento == intentos:
            raise error
        servidor = _servidor_de(args)
        if servidor and caido(servidor):
            raise error          # la conexión que acaba de agotarse lo dejó caído: esperar no cambia nada
        espera = 2 ** intento
        log.warning("Falla de red (%s), reintento %d/%d en %ds",
                    type(error).__name__, intento, intentos - 1, espera)
        time.sleep(espera)


def _open(req: urllib.request.Request) -> str:
    return _leer(req).decode("utf-8", "ignore")


def get(url: str, params: dict[str, Any] | None = None) -> str:
    """GET → texto de la respuesta."""
    if params:
        url = url + ("&" if "?" in url else "?") + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    return _open(req)


def get_bytes(url: str, max_bytes: int | None = None) -> bytes:
    """GET -> bytes crudos (p. ej. un .zip). Falla si supera max_bytes."""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    return _leer(req, max_bytes)


def _descomprimir(datos: bytes, max_bytes: int) -> bytes:
    """Un gzip de un solo miembro -> su contenido, sin pasar de max_bytes aunque el gzip diga más."""
    d = zlib.decompressobj(16 + zlib.MAX_WBITS)   # 16 +: con la cabecera y la cola de gzip
    try:
        salida = d.decompress(datos, max_bytes + 1)
    except zlib.error as e:
        raise ValueError(f"gzip dañado: {e}") from e
    if len(salida) > max_bytes:
        raise ValueError(f"La descarga descomprimida supera el limite de {max_bytes} bytes")
    if not d.eof:   # faltan bytes del final: como un Content-Length incumplido, se puede reintentar
        raise ConnectionError(f"Descarga incompleta: el gzip se corta a los {len(datos)} bytes")
    if d.unused_data:
        raise ValueError(f"gzip con {len(d.unused_data)} bytes de más al final")
    return salida


def get_bytes_gzip(url: str, max_bytes: int) -> bytes:
    """
    GET pidiendo la respuesta comprimida (Accept-Encoding: gzip) -> bytes ya descomprimidos. max_bytes
    vale para lo que llega y para lo descomprimido. Si el servidor no comprime, el cuerpo vale tal cual;
    con otra codificación, ValueError. Un gzip cortado es ConnectionError (se reintenta) y uno roto,
    ValueError. get_bytes y get no piden compresión: urllib no la deshace sola.
    """
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip"})
    with abrir(req) as r:
        datos = _cuerpo(r, max_bytes)
        codificacion = (r.headers.get("Content-Encoding") or "identity").strip().lower()
    if codificacion == "identity":
        return datos
    if codificacion not in ("gzip", "x-gzip"):
        raise ValueError(f"Codificación no pedida: {codificacion!r}")
    return _descomprimir(datos, max_bytes)


def post_json(url: str, body: str) -> Any:
    """
    POST de un cuerpo JSON (string) a un web service ASMX/ScriptService.
    Devuelve el contenido de la clave "d" ya deserializado.
    """
    req = urllib.request.Request(
        url,
        data=body.encode("utf-8"),
        headers={
            "User-Agent": USER_AGENT,
            "Content-Type": "application/json; charset=UTF-8",
        },
        method="POST",
    )
    raw = _open(req)
    data = json.loads(raw)
    d = data.get("d", data)
    # ASMX a veces devuelve "d" como string JSON anidado.
    if isinstance(d, str):
        try:
            d = json.loads(d)
        except json.JSONDecodeError:
            pass
    return d
