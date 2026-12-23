"""
Conector ANA (Autoridad Nacional del Agua) — caudales de ríos en tiempo real.

Fuente: reporte nacional de caudales del Observatorio (ONRH), actualizado por hora.
  POST https://snirh.ana.gob.pe/onrh/ServicioReportes.asmx/ReporteNacionalCaudal
  payload: {pTipoRPT:1, pFecha:"dd/mm/aaaa", pCodAAA:"00", pCodALA:"00", pCodUbigeo:"00"}
           ("00" = todos)

Cada estación trae su propio umbral de ALERTA y de EMERGENCIA, así que el estado
de riesgo se calcula directamente comparando VALOR contra esos umbrales.

El pedido (reporte_caudal) no usa _http.post_json: tiene dos plazos, CONECTAR_S para conectar (TCP y
TLS) y LEER_S para cada lectura de la respuesta (ANA arma el reporte del país antes de responder), y
un solo reintento, ESPERA_S después, si se cortó la red (timeout, conexión reseteada o rechazada,
descarga incompleta) o ANA respondió 5xx. Un 4xx (403 de un bloqueo, 404...) o una respuesta que no es
el reporte no se reintentan: repetirlos no los arregla.

Desde el 02-12-2026 ANA no le responde al worker en Railway (us-east) y desde el Perú sí. Un bloqueo
así (conexión reseteada o que no se abre, 403, una página HTML) sale siempre como excepción, nunca como
un reporte vacío: recolectar.py lee una lista vacía como "ANA respondió sin estaciones" (lo normal del
reporte de hoy de madrugada) y una excepción como "ANA no respondió".

Respuesta: una lista JSON de filas o la del ASMX, {"d": [...]} (también con "d" como texto JSON de una
lista). Cualquier otra cosa es un error: {"d": null}, otro objeto, una página HTML, filas que no son
objetos o sin las claves ESTACION y VALOR, más de MAX_FILAS filas o más de MAX_BYTES bytes. La lista
vacía sí vale: es lo que ANA responde para una fecha sin lecturas. Visto el 18-12-2026 desde el Perú:
{"d": [...]} con 146 filas (17-12) y 139 (18-12), unos 80 kB, las mismas 24 claves en cada fila.
"""
from __future__ import annotations

import http.client
import json
import logging
import ssl
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from datetime import date

from . import _http

log = logging.getLogger(__name__)

URL = "https://snirh.ana.gob.pe/onrh/ServicioReportes.asmx/ReporteNacionalCaudal"
SERVIDOR = "snirh.ana.gob.pe"
CONECTAR_S = 10                  # conexión TCP y TLS
LEER_S = 60                      # cada lectura de la respuesta
INTENTOS = 2                     # el pedido y un solo reintento
ESPERA_S = 5                     # antes del reintento
MAX_FILAS = 5000                 # un reporte trae ~150 filas: mucho más que eso no es el reporte
MAX_BYTES = 10 * 1024 * 1024     # el reporte pesa ~80 kB
CLAVES = ("ESTACION", "VALOR")   # las que necesita cada fila para contar las estaciones con dato
_dormir = time.sleep             # las pruebas lo reemplazan


@dataclass
class EstacionCaudal:
    estacion: str
    rio: str
    departamento: str
    provincia: str
    distrito: str
    operador: str
    valor: float | None
    unidad: str
    umbral_alerta: float | None
    umbral_emergencia: float | None
    tendencia: str
    hora: str
    lat: float | None
    lon: float | None

    @property
    def umbral_bajo(self) -> bool:
        """
        True si los umbrales son de NIVEL BAJO (vaciante). En temporada seca ANA cambia, en
        algunas estaciones amazónicas, a umbrales donde el peligro es que el río BAJE
        (navegación, agua): se reconocen porque el de emergencia queda por DEBAJO del de
        alerta. Ej. Enapu Perú (Iquitos): mar-jul 116.50 / 117.00; desde agosto 108.78 / 107.97.
        """
        return (self.umbral_alerta is not None and self.umbral_emergencia is not None
                and self.umbral_emergencia < self.umbral_alerta)

    @property
    def estado(self) -> str:
        """normal | alerta | emergencia | s.d. (sin umbral o sin dato)."""
        if self.valor is None or self.umbral_alerta is None:
            return "s.d."
        if self.umbral_bajo:   # el peligro es que baje
            if self.valor <= self.umbral_emergencia:
                return "emergencia"
            if self.valor <= self.umbral_alerta:
                return "alerta"
            return "normal"
        if self.umbral_emergencia is not None and self.valor >= self.umbral_emergencia:
            return "emergencia"
        if self.valor >= self.umbral_alerta:
            return "alerta"
        return "normal"


def _num(s) -> float | None:
    if s is None:
        return None
    s = str(s).strip()
    if s == "" or s.lower() in ("s.d.", "sd", "n.d.", "nd", "null"):
        return None
    try:
        return float(s)
    except ValueError:
        return None


# ---------------------------------------------------------------------------------------
# Pedido HTTP
# ---------------------------------------------------------------------------------------
class _ConexionANA(http.client.HTTPSConnection):
    """HTTPS con dos plazos: el timeout de la conexión (CONECTAR_S) para conectar y LEER_S después. Las
    conexiones agotadas cuentan para dar a ANA por caída un rato, como las demás fuentes (_http)."""

    def connect(self):
        try:
            super().connect()
        except TimeoutError:
            _http._anotar_agotada(self.host)
            raise
        _http._anotar_conexion(self.host)
        self.sock.settimeout(LEER_S)


class _ManejadorANA(urllib.request.HTTPSHandler):
    """El HTTPSHandler de urllib con _ConexionANA y el contexto TLS de _http (el certificado se verifica)."""

    def https_open(self, req):
        return self.do_open(_ConexionANA, req, context=_http._CTX)


# urllib igual que el resto de los conectores (proxies del entorno, redirecciones, HTTPError en un 4xx o 5xx)
_ABRIDOR = urllib.request.build_opener(_ManejadorANA())


def _abrir(req: urllib.request.Request):
    """Respuesta abierta de un pedido (las pruebas lo reemplazan); ServidorCaido si ANA no dejó conectar
    hace poco: en Railway el reporte de hoy no vuelve a esperar lo que ya esperó el de ayer."""
    if _http.caido(SERVIDOR):
        raise _http.ServidorCaido(f"{SERVIDOR} no responde: no dejó conectar hace menos de {_http.CAIDO_S // 60} min")
    return _ABRIDOR.open(req, timeout=CONECTAR_S)


def _pedir(cuerpo: bytes) -> tuple[bytes, str | None]:
    """Un intento del POST: (cuerpo, Content-Type) de una respuesta 2xx; un 3xx, 4xx o 5xx sale como HTTPError."""
    req = urllib.request.Request(URL, data=cuerpo, method="POST", headers={
        "User-Agent": _http.USER_AGENT,
        "Content-Type": "application/json; charset=UTF-8",
    })
    with _abrir(req) as r:
        largo = r.headers.get("Content-Length")
        tipo = r.headers.get("Content-Type")
        datos = r.read(MAX_BYTES + 1)
    if len(datos) > MAX_BYTES:
        raise ValueError(f"ANA respondió más de {MAX_BYTES} bytes: no es el reporte de caudales")
    # read(n) no avisa si el servidor corta antes de tiempo (ConnectionError es un OSError: se reintenta)
    if largo and largo.isdigit() and len(datos) < int(largo):
        raise ConnectionError(f"descarga incompleta de ANA: {len(datos)} de {largo} bytes")
    return datos, tipo


def _transitoria(e: Exception) -> bool:
    """Una falla que puede no repetirse: red cortada o que no responde, descarga incompleta, o un 5xx."""
    if isinstance(e, urllib.error.HTTPError):   # va primero: HTTPError también es un OSError
        return 500 <= e.code < 600
    if isinstance(e, _http.ServidorCaido):
        return False   # recién se probó: esperar 5 s más no lo levanta
    if isinstance(e, ssl.SSLCertVerificationError) or isinstance(getattr(e, "reason", None),
                                                                 ssl.SSLCertVerificationError):
        return False   # un certificado que no se verifica no se arregla en 5 s
    return isinstance(e, (OSError, http.client.HTTPException))


def _con_un_reintento(cuerpo: bytes, fecha: str) -> tuple[bytes, str | None]:
    for intento in range(1, INTENTOS + 1):
        try:
            return _pedir(cuerpo)
        except Exception as e:
            if isinstance(e, urllib.error.HTTPError):
                e.close()   # su cuerpo no se usa: el código basta
            if not _transitoria(e) or intento == INTENTOS:
                raise
            log.warning("ANA caudales %s: falla de red (%s: %s), reintento en %d s",
                        fecha, type(e).__name__, e, ESPERA_S)
        _dormir(ESPERA_S)
    raise AssertionError("inalcanzable")


def _leer_json(datos: bytes, tipo: str | None, fecha: str):
    try:
        return json.loads(datos.decode("utf-8-sig"))
    except ValueError as e:   # una página HTML (un bloqueo, un error del servidor) o una respuesta cortada
        # el comienzo va solo al log: es texto de afuera y no tiene por qué llegar a la BD
        log.warning("ANA caudales %s: la respuesta no es JSON (%s): %r", fecha, tipo, datos[:120])
        raise ValueError(f"ANA respondió algo que no es JSON ({tipo or 'sin Content-Type'})") from e


def filas_del_reporte(datos) -> list[dict]:
    """
    Las filas de una respuesta ya leída como JSON: una lista o {"d": [...]} (con "d" como lista o como
    texto JSON de una lista). Cualquier otra forma lanza ValueError: nunca devuelve un reporte vacío que
    ANA no mandó.
    """
    if isinstance(datos, dict):
        if "d" not in datos:
            claves = ", ".join(sorted(str(k) for k in datos)[:5])
            raise ValueError(f"ANA respondió un objeto sin 'd' (claves: {claves or 'ninguna'})")
        datos = datos["d"]
        if isinstance(datos, str):   # el ASMX a veces manda "d" como texto JSON
            datos = json.loads(datos)
    if not isinstance(datos, list):
        raise ValueError(f"ANA respondió {type(datos).__name__} en lugar de la lista de estaciones")
    if len(datos) > MAX_FILAS:
        raise ValueError(f"ANA respondió {len(datos)} filas (más de {MAX_FILAS}): no es el reporte de caudales")
    raras = sum(1 for r in datos if not isinstance(r, dict) or any(c not in r for c in CLAVES))
    if raras:
        raise ValueError(f"ANA respondió {raras} de {len(datos)} filas que no son objetos con "
                         f"{' y '.join(CLAVES)}: ¿cambió el formato del reporte?")
    return datos


def estaciones_de(filas: list[dict]) -> list[EstacionCaudal]:
    """
    Las filas de un reporte de caudales como EstacionCaudal, en el mismo orden: la única regla de
    conversión, la del pedido a ANA (reporte_caudal, con las filas de filas_del_reporte) y la del relevo
    comunitario (backend/ingesta/relevo_comunidad.py, con las lecturas que confirmaron los teléfonos).
    Los textos van sin espacios al borde (una clave que falta es ''); los números, con _num (sin dato o
    ilegible: None).
    """
    return [EstacionCaudal(
        estacion=str(r.get("ESTACION", "")).strip(),
        rio=str(r.get("RIO", "")).strip(),
        departamento=str(r.get("DEPARTAMENTO", "")).strip(),
        provincia=str(r.get("PROVINCIA", "")).strip(),
        distrito=str(r.get("DISTRITO", "")).strip(),
        operador=str(r.get("OPERADOR", "")).strip(),
        valor=_num(r.get("VALOR")),
        unidad=str(r.get("UNIDADMEDIDA", "")).strip(),
        umbral_alerta=_num(r.get("UALERTA")),
        umbral_emergencia=_num(r.get("UEMERGENCIA")),
        tendencia=str(r.get("TENDENCIA", "")).strip(),
        hora=str(r.get("HORA", "")).strip(),
        lat=_num(r.get("LATITUD")),
        lon=_num(r.get("LONGITUD")),
    ) for r in filas]


def reporte_caudal(fecha: date | None = None) -> list[EstacionCaudal]:
    """
    Reporte nacional de caudales (todas las estaciones) para una fecha. Lanza excepción si ANA no
    responde o responde algo que no es el reporte (ver el docstring del módulo); [] solo si ANA
    respondió una lista vacía.
    """
    f = (fecha or date.today()).strftime("%d/%m/%Y")
    body = f'{{pTipoRPT:1, pFecha:"{f}",pCodAAA:"00",pCodALA:"00",pCodUbigeo:"00"}}'
    datos, tipo = _con_un_reintento(body.encode("utf-8"), f)
    out = estaciones_de(filas_del_reporte(_leer_json(datos, tipo, f)))
    log.info("ANA caudales %s: %d filas, %d con dato", f, len(out), sum(1 for c in out if c.valor is not None))
    return out


def caudal_cajamarca(fecha: date | None = None) -> list[EstacionCaudal]:
    return [e for e in reporte_caudal(fecha) if e.departamento.upper() == "CAJAMARCA"]


def en_alerta(fecha: date | None = None) -> list[EstacionCaudal]:
    """Estaciones cuyo caudal ya superó su umbral de alerta o emergencia."""
    return [e for e in reporte_caudal(fecha) if e.estado in ("alerta", "emergencia")]
