"""
Conector SENAMHI — avisos oficiales como áreas sombreadas (polígonos por nivel).

Desde el 17-12-2026 la web pública de SENAMHI es una aplicación Angular
(https://observatorio.senamhi.gob.pe) que lee sus datos de una API JSON pública
(https://servicios.senamhi.gob.pe/api/: GET simple, sin clave, responde
{"status": true, "message": null, "trace": null, "data": ...}). Las páginas viejas
(https://www.senamhi.gob.pe/?p=aviso-meteorologico y las de cada aviso) responden 302 al
observatorio: la tabla HTML y la página de avisos vigentes que se leían antes ya no existen.

Dos productos:
  1. Avisos meteorológicos (lluvia, temperatura, viento...):
     - Lista (tabla_avisos): GET /api/risks/weather-warnings, los emitidos y vigentes (~3,5 kB):
       [{id 29471, number 528, year 2026, title "LLUVIA EN LA SELVA", status "Emitido"|"Vigente",
       cancelled false, emissionDate "17/12/2026 16:53 horas", startDate "19/12/2026 00:00 horas",
       endDate "21/12/2026 23:59 horas", durationHours 72, level {code 2|3|4, name "Moderada"|
       "Fuerte"|"Extrema", colorBackground, colorText}}].
     - Detalle (detalle, textos): GET /api/risks/weather-warnings/{id} (de 9 a 73 kB):
       data.weatherWarning con description (el párrafo general "El SENAMHI informa que...", del
       que sale la intensidad, "de ligera a fuerte intensidad", y si menciona descargas
       eléctricas) y maps, uno por día: [{mapNumber 1.., description (la lluvia esperada por
       subregión: "entre 30 y 45 mm/día en la selva centro..."), date "sábado, 19 de diciembre
       de 2026", level, cancelled, finished, downloads.geojson (la URL del WFS de ese mapa),
       departments}]. Además data.legends (el peligro y el consejo de cada nivel; no se usa).
     - Polígonos: WFS de la GeoServer de IDESEP (GeoJSON, sin key), g_aviso:view_aviso con
       viewparams=qry:{nro}_{mapa}_{año}. Los mapas salen del detalle; de su downloads.geojson, si
       es el WFS de ese aviso, mapa y año, solo se toma el cql_filter, y la URL se arma con
       nuestros parámetros (url_wfs_de_api). Si el detalle no responde, un mapa por día de
       vigencia con la URL armada, como antes de la API (mapas_wfs).
  2. Aviso de lluvia acumulada en 24 h: g_prono_pp_24h:view_aviso24h (WFS), sin parámetros
     (siempre el último). Rige 24 h desde las 13:00 de Lima de su 'fecha' (Aviso N°265 del
     22-09-2026: "Fecha de inicio: ... 13:00 horas", "Duración: 24 hrs"). La web nueva no lo
     cambió; su enlace viejo (URL_AVISO_24H) redirige a
     https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/aviso-lluvias-intensas-24h.

Enlace de cada aviso (Aviso.url): https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/
avisos-meteorologicos/{id}.

Niveles: Nivel 1 = sin aviso (cubre el resto del país: se excluye con cql_filter, pesa ~2 MB),
Nivel 2 = amarillo ("Moderada"), Nivel 3 = naranja ("Fuerte"), Nivel 4 = rojo ("Extrema").

Trampas verificadas (18-12-2026: 10 avisos en la lista y 1386 en los históricos de 2024 a 2026):
  - Las fechas de la API son hora de Perú ("17/12/2026 16:53 horas"). Aviso.inicio y Aviso.fin
    son las fechas de Perú de startDate y endDate (fin inclusive), como en la tabla de antes; la
    hora exacta de cada día sale del WFS. De los 528 avisos de 2026, 412 empiezan a las 00:00 y
    89 a las 10:00; 524 terminan a las 23:59. Duran de 16 a 96 h (hasta 4 días de calendario; de
    2024 a 2026, de 10 a 96 h) y durationHours siempre cuadra con esas fechas.
  - emissionDate siempre es del año del aviso ('year'); el inicio y el fin, a lo sumo del
    siguiente: el 469 de 2025 rige del 1 al 2 de enero de 2026 y su WFS es qry:469_1_2025. Un
    aviso con una fecha de otro año (más de uno de diferencia: un "31/12/9999" de relleno) o que
    dura más de MAX_MAPAS días va a `problemas`: con esas fechas no se puede calcular su vigencia.
  - La URL de downloads.geojson filtra cod_even<>13, no el Nivel 1: tal cual, el mapa 1 del 528
    pesa 2,3 MB en vez de 88 kB y trae un polígono que no es aviso. De ella solo se usa ese
    cql_filter, si es una comparación simple (sin paréntesis, OR ni funciones), con
    "AND nivel<>'Nivel 1'"; los demás parámetros son los nuestros (WFS 1.0.0, GeoJSON), así que
    un srsName, maxFeatures, bbox o version que SENAMHI agregue a su enlace de descarga no
    cambia lo que se guarda. cod_even 13 no apareció en ningún aviso revisado.
  - 'finished' de cada mapa no dice si su día ya pasó (false en los días pasados del 516): no se
    usa. Un mapa con cancelled se salta.
  - Un aviso cancelado ya no dice "(AVISO CANCELADO)" en el título: viene con cancelled true y
    status "Cancelado" (106, 425, 430 y 455 de 2026). Se mira también el título, por si acaso.
  - Una actualización ("... (ACTUALIZACIÓN DEL AVISO 515)") sale con otro número; el original
    puede seguir vigente a la vez (32 casos en la web vieja, todos solapados) o salir cancelado
    (el 425, actualizado por el 426): Aviso.actualiza dice a cuál reemplaza. Las extensiones
    ("EXTENSIÓN DEL AVISO N") continúan al original, no lo reemplazan.
  - La lista trae solo los emitidos y vigentes; el histórico (GET /api/risks/weather-warnings/
    history?year=2026, ~180 kB, no se usa) trae los finalizados y cancelados, sin los de la
    lista: entre los dos cubren del 1 al 528 sin huecos. En 2025 y 2026 no hubo una sola hora
    sin algún aviso emitido o vigente sin cancelar (como mínimo 1, p. ej. el 11-01-2026 a las
    00:00; 2 en cada día), así que no se leen como "no hay avisos" ni una lista vacía ni una cuyos
    avisos ya terminaron todos (finalizados, o con su fin pasado: una respuesta vieja de un
    caché): van a `problemas` y la tarea no borra lo guardado. Un cancelado que no terminó sí
    cuenta: su cancelación tiene que borrar lo guardado. También va a `problemas` un aviso que no
    se entiende o con un estado desconocido (ni Emitido, Vigente, Cancelado ni Finalizado) que aún
    no termina: si SENAMHI renombra un campo, un aviso en curso no debe leerse como "ya no está".
    Un aviso repetido en la lista (mismo año y número) se lee una vez; si las copias no
    coinciden, también va a `problemas`.
  - Los textos vienen sin HTML, a veces con espacios dobles ("El domingo 20  de diciembre"): se
    normalizan los espacios y se quitan solo etiquetas bien formadas (<b>, </p>), por si
    llegaran: un "<20 mm/día" literal se conserva.
  - El WFS de un aviso puede traer registros duplicados con fechas erróneas (el 374 de 2026 traía
    su juego de septiembre y otro igual con fechas de agosto y el mismo fecha_emi): se filtra por
    fech_ini contra las fechas de inicio y fin de la lista.
  - Las fechas del WFS vienen en UTC (05:00Z = 00:00 en Lima; fech_fin 04:59:59Z = 23:59:59).
  - El año en viewparams hace falta: los números se reinician cada año.
  - La GeoServer es intermitente y a veces lenta (de 1 a 16 s por petición): con_reintentos.
  - Si la GeoServer falla, responde un XML de excepción con HTTP 200: no es JSON y se trata
    como falla (ValueError), no como "sin polígonos". Un mapa de un aviso vigente sin
    polígonos válidos también es falla: no se sabe si el aviso terminó o si el WFS aún no lo
    publica.
  - La vista de 24 h sin filtro siempre trae el Nivel 1 (el resto del país): la respuesta
    filtrada vacía se confirma con una consulta liviana (solo nivel y fecha, ~1 kB).

Peticiones a la API en una corrida de la tarea: la lista (tabla_avisos, que además olvida lo de la
corrida anterior), el detalle de cada aviso que se vuelve a bajar (mapas_wfs) y, si a alguno le
falta un texto, el de cada aviso no cancelado de la lista (textos). Cada respuesta se guarda
CACHE_API_S: un detalle se pide una vez aunque lo usen textos() y mapas_wfs(). Una petición que se
cuelga cuesta hasta ~96 s (3 intentos de 30 s, con 2 y 4 s de espera), así que tras
MAX_FALLAS_DETALLE fallas de red de los detalles en una corrida no se piden más: sus mapas se arman
y sus textos quedan para la próxima. Lo que llega al latido: si falla el detalle del aviso
enlazado, falla textos() y la tarea anota "textos oficiales: ..."; los demás detalles que fallan, la
lista que no responde para los textos y los mapas armados porque el detalle no respondió se anotan
en parciales() (la tarea los pone en el latido sin contarlos como fallas: los polígonos son los
mismos, la URL armada es la de antes de la API, y los textos que faltan se reintentan cada
REFRESCO_HORAS de backend/ingesta/avisos.py). Sin el detalle tampoco se tienen los departamentos
que SENAMHI nombra en cada mapa: la tarea se queda con los de las estaciones.

robots.txt (18-12-2026): servicios.senamhi.gob.pe no tiene (404: sin restricciones),
observatorio.senamhi.gob.pe dice "User-agent: * / Allow: /" e idesep.senamhi.gob.pe no tiene.

Licencia (https://www.senamhi.gob.pe/?p=terminos-condiciones, sigue en línea): uso libre, con o
sin fines de lucro, sin comercializar la información, y con la leyenda literal ATRIBUCION en todo
soporte. Los polígonos simplificados y los textos en lenguaje claro deben rotularse como "basado
en el aviso de SENAMHI" (con enlace al original), no como el aviso oficial.
"""
from __future__ import annotations

import html
import http.client
import json
import logging
import re
import unicodedata
import urllib.error
import urllib.parse
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta, timezone
from time import monotonic

from . import _http
from .senamhi import HORA_PERU

log = logging.getLogger(__name__)

# Leyenda literal que exigen los términos de uso de SENAMHI "en todo tipo de soporte".
ATRIBUCION = (
    "Información recopilada y trabajada por el Servicio Nacional de Meteorología e Hidrología "
    "del Perú. El uso que se le da a esta información es de mi (nuestra) entera responsabilidad"
)

WEB = "https://www.senamhi.gob.pe/"
URL_AVISO_24H = f"{WEB}?p=aviso-24H"

API = "https://servicios.senamhi.gob.pe/api"
API_AVISOS = f"{API}/risks/weather-warnings"            # lista; + "/{id}": detalle
OBSERVATORIO = "https://observatorio.senamhi.gob.pe"
PAGINA_AVISO = f"{OBSERVATORIO}/gestion-riesgo-desastres/avisos-meteorologicos/"   # + id
_HOST_OBSERVATORIO = urllib.parse.urlparse(OBSERVATORIO).netloc
_RUTA_AVISO = re.compile(r"/gestion-riesgo-desastres/avisos-meteorologicos/(\d+)/?")

GEOSERVER = "https://idesep.senamhi.gob.pe/geoserver"
WFS_AVISO = f"{GEOSERVER}/g_aviso/ows"
WFS_24H = f"{GEOSERVER}/g_prono_pp_24h/ows"
CAPA_AVISO = "g_aviso:view_aviso"
CAPA_24H = "g_prono_pp_24h:view_aviso24h"
SIN_NIVEL_1 = "nivel<>'Nivel 1'"

MAX_API_BYTES = 2 * 1024 * 1024      # la lista pesa ~3,5 kB y un detalle de 9 a 73 kB
MAX_WFS_BYTES = 30 * 1024 * 1024     # un mapa filtrado pesa de 0,1 a 1,4 MB
MAX_LIVIANO_BYTES = 1024 * 1024      # la vista de 24 h con solo nivel y fecha pesa ~1 kB
MAX_MAPAS = 5                        # un mapa por día; los avisos duran de 1 a 5 días
HORA_INICIO_24H = time(13, 0)        # el aviso de 24 h rige desde las 13:00 de Lima
MAX_GENERAL = 2000                   # caracteres del párrafo general (hoy de 220 a 700)
MAX_TEXTO_DIA = 1500                 # caracteres del párrafo de un día (hoy de 100 a 400)
CACHE_API_S = 30 * 60                # lo bajado de la API sirve para una corrida (dura minutos)
MAX_FALLAS_DETALLE = 2               # fallas de red de los detalles tras las que la corrida no pide más

NIVEL_COLOR = {2: "amarillo", 3: "naranja", 4: "rojo"}
# status de la API (con plano()) -> estado de Aviso. Cancelado y Finalizado se tratan aparte.
_ESTADO = {"EMITIDO": "emitido", "VIGENTE": "vigente"}
_CANCELADO, _FINALIZADO = "CANCELADO", "FINALIZADO"
_ACTUALIZACION = re.compile(r"\(ACTUALIZACION DEL AVISO\D*0*(\d+)\)")   # sobre plano(titulo)
# '17/12/2026 16:53 horas' (también sin la hora, con segundos o sin 'horas')
_FECHA_HORA = re.compile(r"\s*(\d{1,2})/(\d{1,2})/(\d{4})(?:\s+(\d{1,2}):(\d{2})(?::\d{2})?)?(?:\s*horas?)?\s*", re.I)
_ETIQUETA = re.compile(r"</?[A-Za-z][^<>]*>")   # <b>, </p>, <br/>; no "<20 mm/día ... >40"
# Un cql_filter que se acepta de la API: comparaciones de un campo con un número o un texto sin
# comillas dentro ("cod_even<>13"), unidas con AND. Solo puede achicar la consulta.
_COMPARACION_CQL = re.compile(r"\s*[A-Za-z_]\w*\s*(?:<>|<=|>=|=|<|>)\s*(?:-?\d+(?:\.\d+)?|'[^']*')\s*", re.A)

# Respuestas de la API de esta corrida (URL -> (momento, bytes)), momentos de las fallas de red
# de los detalles y fallas parciales para el latido: ver nueva_corrida, _bajar_json, detalle y
# parciales.
_reloj = monotonic
_cache_api: dict[str, tuple[float, bytes]] = {}
_fallas_detalle: list[float] = []
_parciales: list[str] = []


@dataclass
class Aviso:
    """Un aviso meteorológico emitido o vigente de la lista de la API."""
    numero: int
    anio: int
    titulo: str
    estado: str          # 'emitido' | 'vigente' (un cancelado: 'vigente' si ya empezó)
    emision: date        # fecha de Perú
    inicio: date         # fecha de Perú
    fin: date            # fecha de Perú (inclusive: el aviso termina a las 23:59 de ese día)
    nivel: int | None    # nivel máximo del aviso según la lista (2, 3 o 4)
    url: str | None = None          # página pública del aviso en el observatorio
    id_api: int | None = None       # id del aviso en la API (su detalle)
    cancelado_api: bool = False     # la API lo da por cancelado (cancelled o status "Cancelado")

    @property
    def tema(self) -> str:
        return tema_de_titulo(self.titulo)

    @property
    def cancelado(self) -> bool:
        """Cancelado según la API o según el título (la web vieja agregaba "(AVISO CANCELADO)")."""
        return self.cancelado_api or "CANCELAD" in plano(self.titulo)

    @property
    def actualiza(self) -> tuple[int, int] | None:
        """
        (año, número) del aviso que esta actualización reemplaza: '(ACTUALIZACIÓN DEL AVISO
        373)' -> (2026, 373). Los números se reinician cada año y una actualización siempre
        lleva un número mayor que su original: si no es así, el original es del año anterior.
        """
        m = _ACTUALIZACION.search(plano(self.titulo))
        n = int(m.group(1)) if m else None
        if n is None or n == self.numero:
            return None
        return (self.anio if n < self.numero else self.anio - 1, n)

    @property
    def inicio_utc(self) -> datetime:
        return datetime.combine(self.inicio, time(0, 0), HORA_PERU).astimezone(timezone.utc)

    @property
    def fin_utc(self) -> datetime:
        return datetime.combine(self.fin + timedelta(days=1), time(0, 0), HORA_PERU).astimezone(timezone.utc)

    @property
    def mapas(self) -> int:
        """
        Un mapa por día de vigencia (el 528, del 19 al 21 de diciembre, tiene los mapas 1 a 3).
        Es la cuenta de respaldo: con el detalle de la API mandan sus mapas (mapas_wfs).
        """
        return max(1, min(MAX_MAPAS, (self.fin - self.inicio).days + 1))


@dataclass
class TablaAvisos:
    avisos: list[Aviso]            # emitidos y vigentes (y los cancelados que la lista aún traiga)
    filas: int                     # avisos que trajo la lista
    problemas: list[str] = field(default_factory=list)   # avisos que no se entendieron, lista vacía


@dataclass
class Area:
    """Polígonos de un mismo nivel en un mismo mapa (día) de un aviso."""
    tipo: str                  # 'meteorologico' | 'lluvia24h'
    anio: int
    numero: int | None         # None en lluvia24h
    mapa: int
    nivel: int                 # 2, 3 o 4
    inicio: datetime           # UTC
    fin: datetime              # UTC
    geometrias: list[dict] = field(default_factory=list)   # geometrías GeoJSON (EPSG:4326)
    # Departamentos que el detalle de la API nombra en el mapa de esta área (MapaAviso.departamentos;
    # son del mapa, no del nivel). None sin el detalle (mapas armados) y en lluvia24h.
    departamentos_api: tuple[str, ...] | None = None


@dataclass
class TextoAviso:
    """Textos oficiales de un aviso (su detalle en la API), literales, en texto plano."""
    general: str | None                                    # 'El SENAMHI informa que...'
    dias: dict[int, str] = field(default_factory=dict)     # número de mapa -> párrafo de ese día


@dataclass
class MapaAviso:
    """Un mapa (un día) de un aviso, según su detalle en la API."""
    mapa: int                        # mapNumber: 1 = primer día
    cancelado: bool = False
    url_wfs: str | None = None       # downloads.geojson tal como vino (no se pide: ver url_wfs_de_api)
    # departments[].name tal como vienen ('HUANUCO', 'MADRE DE DIOS', 'CALLAO'): los departamentos que
    # toca el mapa, en cualquier nivel. None si el mapa no trae la lista.
    departamentos: tuple[str, ...] | None = None


@dataclass
class DetalleAviso:
    """Lo que se usa del detalle de un aviso en la API: sus textos y sus mapas."""
    id_api: int
    numero: int
    anio: int
    texto: TextoAviso
    mapas: list[MapaAviso] = field(default_factory=list)   # ordenados por número de mapa


# ---------------------------------------------------------------------------------------
# Utilidades
# ---------------------------------------------------------------------------------------
def plano(texto: str) -> str:
    """Mayúsculas sin tildes: 'Nevada, precipitación' -> 'NEVADA, PRECIPITACION'."""
    sin_tildes = unicodedata.normalize("NFKD", texto).encode("ascii", "ignore").decode()
    return sin_tildes.upper()


def tema_de_titulo(titulo: str) -> str:
    """'lluvia' | 'temperatura' | 'viento' | 'otro', según el título del aviso."""
    t = plano(titulo)
    if re.search(r"PRECIPITAC|LLUVIA|LLOVIZNA|NIEVE|NEVADA|GRANIZ", t):
        return "lluvia"
    if re.search(r"TEMPERATURA|FRIAJE|HELADA|CALOR", t):
        return "temperatura"
    if "VIENTO" in t:
        return "viento"
    return "otro"


def _texto(fragmento) -> str:
    """
    Texto plano de un campo de la API: sin etiquetas HTML bien formadas ni entidades y sin
    espacios dobles. Un '<' o '>' suelto es texto ("<20 mm/día") y se conserva; las entidades
    se resuelven después de quitar las etiquetas, así que un "&lt;b&gt;" queda como "<b>".
    """
    if not isinstance(fragmento, str):
        return ""
    return re.sub(r"\s+", " ", html.unescape(_ETIQUETA.sub(" ", fragmento))).strip()


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _entero(valor) -> int | None:
    """528 o '528' -> 528; None si no es un entero positivo (un bool tampoco cuenta)."""
    if isinstance(valor, bool):
        return None
    if isinstance(valor, str) and re.fullmatch(r"\s*[0-9]+\s*", valor):
        valor = int(valor)
    return valor if isinstance(valor, int) and valor > 0 else None


def fecha_hora_api(valor) -> datetime | None:
    """'17/12/2026 16:53 horas' (hora de Perú) -> datetime con zona horaria; None si no se entiende."""
    m = _FECHA_HORA.fullmatch(valor) if isinstance(valor, str) else None
    if not m:
        return None
    dia, mes, anio, hora, minuto = m.groups()
    try:
        return datetime(int(anio), int(mes), int(dia), int(hora or 0), int(minuto or 0), tzinfo=HORA_PERU)
    except ValueError:   # 31/02/2026, 25:00
        return None


def _fecha_utc(valor) -> datetime | None:
    """'2026-09-23T05:00:00Z' -> datetime en UTC; None si no se entiende."""
    if not isinstance(valor, str) or not valor.strip():
        return None
    try:
        dt = datetime.fromisoformat(valor.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    return (dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)).astimezone(timezone.utc)


def _fecha(valor) -> date | None:
    """'2026-09-22Z' (fecha de GeoServer) -> date; None si no se entiende."""
    if not isinstance(valor, str):
        return None
    try:
        return date.fromisoformat(valor.strip()[:10])
    except ValueError:
        return None


def _nivel(valor) -> int | None:
    """'Nivel 3' -> 3; None si no es 2, 3 o 4."""
    m = re.search(r"(\d)", str(valor or ""))
    n = int(m.group(1)) if m else None
    return n if n in NIVEL_COLOR else None


def nueva_corrida() -> None:
    """
    Olvida las respuestas de la API, las fallas de los detalles y las fallas parciales guardadas.
    tabla_avisos lo llama: la tarea empieza cada corrida por la lista, así que nada pasa de una
    corrida a otra.
    """
    _cache_api.clear()
    _fallas_detalle.clear()
    _parciales.clear()


def parciales() -> list[str]:
    """
    Lo que falló en esta corrida sin frenar nada (detalles de otros avisos para los textos, la lista
    para los textos, mapas armados porque el detalle no respondió), en una línea cada cosa, para el
    latido de la tarea. Se vacía con nueva_corrida.
    """
    return list(_parciales)


def _guardada(url: str) -> bytes | None:
    """La respuesta de la API a `url` en esta corrida (de hace menos de CACHE_API_S), o None."""
    guardada = _cache_api.get(url)
    return guardada[1] if guardada and _reloj() - guardada[0] < CACHE_API_S else None


def _bajar_json(url: str):
    """
    GET a la API de SENAMHI (con reintentos y tope de tamaño) -> JSON decodificado. La respuesta
    se guarda CACHE_API_S: en una corrida, la lista y cada detalle se piden una vez aunque los
    lean tabla_avisos, textos y mapas_wfs. Las fallas no se guardan (ver detalle).
    """
    datos = _guardada(url)
    if datos is None:
        datos = _http.con_reintentos(_http.get_bytes, url, MAX_API_BYTES)
        ahora = _reloj()
        for vieja in [u for u, (t, _) in _cache_api.items() if ahora - t >= CACHE_API_S]:
            del _cache_api[vieja]
        _cache_api[url] = (ahora, datos)
    try:
        return json.loads(datos)
    except ValueError as e:   # una página HTML (mantenimiento, redirección) o un JSON cortado
        raise ValueError(f"La API de SENAMHI no devolvió JSON ({url}): {datos[:200]!r}") from e


def _falla_de_red(e: Exception) -> bool:
    """Una falla que con_reintentos reintenta (timeout, 5xx, conexión cortada): pudo costar ~96 s."""
    if isinstance(e, urllib.error.HTTPError):
        return not 400 <= e.code < 500
    return isinstance(e, (OSError, http.client.IncompleteRead))


def _datos(respuesta, que: str):
    """El 'data' de una respuesta de la API ({"status": true, "data": ...}); ValueError si no."""
    if not isinstance(respuesta, dict) or "status" not in respuesta or "data" not in respuesta:
        claves = sorted(respuesta)[:10] if isinstance(respuesta, dict) else type(respuesta).__name__
        raise ValueError(f"La API de SENAMHI cambió de forma ({que}): se esperaba {{status, data}} y vino {claves}")
    if respuesta["status"] is not True:
        raise ValueError(f"La API de SENAMHI respondió status {respuesta['status']!r} ({que}): "
                         f"{str(respuesta.get('message'))[:200]}")
    return respuesta["data"]


# ---------------------------------------------------------------------------------------
# 1) Qué avisos están emitidos o vigentes (lista de la API)
# ---------------------------------------------------------------------------------------
def _aviso_de_item(item, hoy: date) -> Aviso | None:
    """
    Aviso de un elemento de la lista; None si ya terminó (Finalizado, o un estado desconocido
    con la fecha de fin pasada). ValueError si un aviso que puede seguir en curso no se entiende
    o si sus fechas no pueden ser las de un aviso: de otro año (más de uno de diferencia con
    'year') o más de MAX_MAPAS días de vigencia (en 2024-2026, hasta 96 h).
    """
    if not isinstance(item, dict):
        raise ValueError(f"no es un objeto: {str(item)[:80]}")
    id_api, numero, anio = _entero(item.get("id")), _entero(item.get("number")), _entero(item.get("year"))
    titulo = _texto(item.get("title"))
    estado = plano(item["status"]).strip() if isinstance(item.get("status"), str) else None
    cancelado = item.get("cancelled")
    emision, inicio, fin = (fecha_hora_api(item.get(k)) for k in ("emissionDate", "startDate", "endDate"))
    if estado == _FINALIZADO:
        return None
    faltan = [nombre for nombre, valor in (("id", id_api), ("number", numero), ("year", anio), ("title", titulo),
                                          ("status", estado), ("cancelled", isinstance(cancelado, bool) or None),
                                          ("emissionDate", emision), ("startDate", inicio), ("endDate", fin))
              if not valor]
    if faltan:
        if fin is not None and fin.date() < hoy and abs(fin.year - (anio or hoy.year)) <= 1:
            return None   # ya terminó: da igual lo que le falte (un "01/01/0001" no es un fin)
        raise ValueError(f"sin {', '.join(faltan)} legible")
    if any(abs(f.year - anio) > 1 for f in (emision, inicio, fin)):
        # un "31/12/9999" de relleno: la tarea no podría ni calcular su fin en UTC
        raise ValueError(f"fechas que no son de un aviso de {anio}: emitido el {item['emissionDate']}, "
                         f"del {item['startDate']} al {item['endDate']}")
    if fin.date() < inicio.date():
        raise ValueError(f"termina ({item['endDate']}) antes de empezar ({item['startDate']})")
    if fin - inicio > timedelta(days=MAX_MAPAS):
        raise ValueError(f"dura más de {MAX_MAPAS} días: del {item['startDate']} al {item['endDate']}")
    if cancelado or estado == _CANCELADO:
        cancelado, estado = True, "vigente" if inicio.date() <= hoy else "emitido"
    elif estado in _ESTADO:
        estado = _ESTADO[estado]
    elif fin.date() < hoy:
        return None
    else:
        raise ValueError(f"estado desconocido {item['status']!r} y termina el {fin.date()}")
    nivel = _entero(item["level"].get("code")) if isinstance(item.get("level"), dict) else None
    return Aviso(numero=numero, anio=anio, titulo=titulo, estado=estado, emision=emision.date(),
                 inicio=inicio.date(), fin=fin.date(), nivel=nivel if nivel in NIVEL_COLOR else None,
                 url=f"{PAGINA_AVISO}{id_api}", id_api=id_api, cancelado_api=cancelado)


def parse_lista(respuesta, hoy: date | None = None) -> TablaAvisos:
    """
    Avisos de la lista de la API (GET /api/risks/weather-warnings, ya decodificada). `hoy` es la
    fecha de Perú (por defecto, la actual). Falla (ValueError) si la respuesta no tiene la forma
    de la API o si 'data' no es una lista: una respuesta cambiada no se confunde con "no hay
    avisos". Van a `problemas` los avisos que no se entienden, los de fechas imposibles, los de
    estado desconocido que aún no terminan, las copias distintas de un mismo aviso, la lista
    vacía y la que no trae ningún aviso sin terminar (ver las trampas del módulo); la tarea
    entonces no borra lo guardado. Los finalizados se saltan; los cancelados vienen con
    cancelado=True y cuentan como avisos sin terminar.
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    datos = _datos(respuesta, "lista de avisos")
    if not isinstance(datos, list):
        raise ValueError(f"La lista de avisos de SENAMHI no es una lista: {type(datos).__name__}")
    avisos: dict[tuple[int, int], Aviso] = {}
    problemas: list[str] = []
    for i, item in enumerate(datos):
        try:
            aviso = _aviso_de_item(item, hoy)
        except ValueError as e:
            nro = _entero(item.get("number")) if isinstance(item, dict) else None
            problemas.append(f"aviso {nro or f'#{i + 1} de la lista'}: {e}")
            continue
        if aviso is None:
            continue
        previo = avisos.setdefault((aviso.anio, aviso.numero), aviso)
        if previo != aviso:   # el mismo aviso dos veces, con otros datos: no se sabe cuál vale
            problemas.append(f"aviso {aviso.numero}: repetido en la lista con otros datos (ids {previo.id_api} "
                             f"y {aviso.id_api}); se usa el primero")
    if not datos:
        problemas.append("la lista de avisos vino vacía: en 2025 y 2026 nunca faltó un aviso emitido o "
                         "vigente, así que no se lee como 'no hay avisos'")
    elif not problemas and not any(a.fin >= hoy for a in avisos.values()):
        problemas.append(f"la lista trae {len(datos)} avisos y todos ya terminaron (finalizados o con fin "
                         f"antes del {hoy}): no se lee como 'no hay avisos'")
    return TablaAvisos(avisos=list(avisos.values()), filas=len(datos), problemas=problemas)


def tabla_avisos(hoy: date | None = None) -> TablaAvisos:
    """
    Avisos meteorológicos emitidos y vigentes (la lista de la API: ~3,5 kB). Es lo primero que
    pide la tarea en cada corrida: olvida lo guardado de la anterior (nueva_corrida).
    """
    nueva_corrida()
    return parse_lista(_bajar_json(API_AVISOS), hoy)


# ---------------------------------------------------------------------------------------
# 2) Detalle de cada aviso: textos oficiales y mapas
# ---------------------------------------------------------------------------------------
def _departamentos(valor) -> tuple[str, ...] | None:
    """
    Nombres de departments de un mapa ([{"id": "10", "name": "HUANUCO", ...}]), sin repetir y en su
    orden; None si no es una lista o no trae ningún nombre legible (no se sabe cuáles toca).
    """
    if not isinstance(valor, list):
        return None
    nombres = [" ".join(d["name"].split()) for d in valor if isinstance(d, dict) and isinstance(d.get("name"), str)]
    return tuple(dict.fromkeys(n for n in nombres if n)) or None


def parse_detalle(respuesta) -> DetalleAviso:
    """
    Textos y mapas de un aviso (GET /api/risks/weather-warnings/{id}, ya decodificado). Falla
    (ValueError) si la respuesta no tiene la forma de la API o si le faltan el id, el número, el
    año o la lista de mapas. Los mapas sin mapNumber se saltan; si dos traen el mismo, gana el
    primero. Los textos se recortan a MAX_GENERAL y MAX_TEXTO_DIA. De cada mapa se guardan además
    los departamentos que nombra (departments: los del mapa entero, no los de cada nivel).
    """
    datos = _datos(respuesta, "detalle de aviso")
    aviso = datos.get("weatherWarning") if isinstance(datos, dict) else None
    if not isinstance(aviso, dict):
        raise ValueError("El detalle de aviso de SENAMHI no trae 'weatherWarning'")
    id_api, numero, anio = _entero(aviso.get("id")), _entero(aviso.get("number")), _entero(aviso.get("year"))
    if not (id_api and numero and anio):
        raise ValueError(f"El detalle de aviso de SENAMHI no trae id, number y year legibles: "
                         f"{aviso.get('id')!r}, {aviso.get('number')!r}, {aviso.get('year')!r}")
    if not isinstance(aviso.get("maps"), list):
        raise ValueError(f"El detalle del aviso {numero} de SENAMHI no trae la lista de mapas ('maps')")
    texto = TextoAviso(general=_texto(aviso.get("description"))[:MAX_GENERAL] or None)
    mapas: dict[int, MapaAviso] = {}
    for m in aviso["maps"]:
        mapa = _entero(m.get("mapNumber")) if isinstance(m, dict) else None
        if mapa is None or mapa in mapas:
            continue
        dia = _texto(m.get("description"))[:MAX_TEXTO_DIA]
        if dia:
            texto.dias[mapa] = dia
        geojson = m["downloads"].get("geojson") if isinstance(m.get("downloads"), dict) else None
        mapas[mapa] = MapaAviso(mapa=mapa, cancelado=m.get("cancelled") is True,
                                url_wfs=geojson.strip() if isinstance(geojson, str) and geojson.strip() else None,
                                departamentos=_departamentos(m.get("departments")))
    return DetalleAviso(id_api=id_api, numero=numero, anio=anio, texto=texto,
                        mapas=[mapas[k] for k in sorted(mapas)])


def detalle(id_api: int) -> DetalleAviso:
    """
    Detalle de un aviso en la API (de 9 a 73 kB; una vez por corrida, ver _bajar_json). Si en
    esta corrida ya hubo MAX_FALLAS_DETALLE fallas de red de los detalles, uno que no esté
    guardado no se pide (ConnectionError en el acto): con los reintentos, cada detalle de una API
    colgada costaría hasta ~96 s. Un 404 o un JSON cambiado no cuentan: fallan rápido.
    """
    url = f"{API_AVISOS}/{int(id_api)}"
    ahora = _reloj()
    _fallas_detalle[:] = [t for t in _fallas_detalle if ahora - t < CACHE_API_S]
    if len(_fallas_detalle) >= MAX_FALLAS_DETALLE and _guardada(url) is None:
        raise ConnectionError(f"no se pide el detalle del aviso con id {id_api}: la API ya tuvo "
                              f"{len(_fallas_detalle)} fallas de red en esta corrida")
    try:
        respuesta = _bajar_json(url)
    except Exception as e:
        if _falla_de_red(e):
            _fallas_detalle.append(_reloj())
        raise
    return parse_detalle(respuesta)


def id_de_url(url: str) -> int:
    """
    Id de la API en el enlace de un aviso (Aviso.url): 29471 de
    https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos/29471.
    ValueError si el enlace no es el de un aviso del observatorio.
    """
    p = urllib.parse.urlparse(url or "")
    m = _RUTA_AVISO.fullmatch(p.path)
    if p.scheme != "https" or p.netloc != _HOST_OBSERVATORIO or not m:
        raise ValueError(f"Enlace de aviso fuera de {_HOST_OBSERVATORIO}: {url}")
    return int(m.group(1))


def textos(url: str) -> dict[tuple[int, int], TextoAviso]:
    """
    {(año, número): TextoAviso} de los avisos de la lista. La tarea lo llama una vez, con el
    enlace (Aviso.url) del primer aviso al que le falta un texto, y espera los de todos (como la
    página de vigentes de la web vieja): se baja el detalle de ese aviso y el de cada aviso no
    cancelado de la lista (la de esta corrida, ya guardada; una petición por aviso). Si falla el
    del aviso enlazado, falla textos() con esa excepción (la tarea lo anota en el latido); los
    demás detalles que fallan se saltan: quedan en el log y, en una sola línea, en parciales().
    """
    id_enlace = id_de_url(url)
    enlazado = detalle(id_enlace)
    out = {(enlazado.anio, enlazado.numero): enlazado.texto}
    try:
        otros = [a.id_api for a in parse_lista(_bajar_json(API_AVISOS)).avisos
                 if a.id_api and a.id_api != id_enlace and not a.cancelado]
    except Exception as e:
        log.warning("Avisos SENAMHI: sin la lista para los textos (%s); solo el aviso %s",
                    _error(e), enlazado.numero)
        _parciales.append(f"textos oficiales: sin la lista de avisos ({_error(e)}); solo los del aviso "
                          f"{enlazado.numero}")
        otros = []
    fallidos: list[tuple[int, Exception]] = []
    for id_api in otros:
        try:
            d = detalle(id_api)
        except Exception as e:
            log.warning("Avisos SENAMHI: detalle del aviso con id %s: %s", id_api, _error(e))
            fallidos.append((id_api, e))
            continue
        out[(d.anio, d.numero)] = d.texto
    if fallidos:
        ids = ", ".join(str(i) for i, _ in fallidos)
        _parciales.append(f"textos oficiales: {len(fallidos)} de {len(otros)} detalles de otros avisos no se leyeron "
                          f"(ids {ids}; el primero: {_error(fallidos[0][1])}); sus textos quedan para otra corrida")
    return out


# ---------------------------------------------------------------------------------------
# 3) Polígonos por WFS
# ---------------------------------------------------------------------------------------
def _url_wfs(base: str, capa: str, **extra) -> str:
    """URL GetFeature en GeoJSON; sin Nivel 1 salvo que se pase cql_filter=None."""
    params = {"service": "WFS", "version": "1.0.0", "request": "GetFeature", "typeName": capa,
              "cql_filter": SIN_NIVEL_1, **extra, "outputFormat": "application/json"}
    return base + "?" + urllib.parse.urlencode({k: v for k, v in params.items() if v is not None})


def url_wfs_armada(aviso: Aviso, mapa: int) -> str:
    """La URL del WFS de un mapa, armada con el número y el año (la de antes de la API)."""
    return _url_wfs(WFS_AVISO, CAPA_AVISO, viewparams=f"qry:{aviso.numero}_{mapa}_{aviso.anio}")


def _filtro_simple(filtro: str) -> bool:
    """'cod_even<>13', o comparaciones así unidas con AND: sin paréntesis, OR ni funciones."""
    return all(_COMPARACION_CQL.fullmatch(parte) for parte in re.split(r"\s+AND\s+", filtro, flags=re.I))


def url_wfs_de_api(aviso: Aviso, mapa: int, url: str | None) -> str | None:
    """
    La URL del WFS de un mapa a partir de su downloads.geojson: None si no vino o si no es el WFS
    de IDESEP de ese aviso, mapa y año (el detalle es un dato externo). De ella solo se toma el
    cql_filter (hoy cod_even<>13), si es una comparación simple; lo demás es lo de
    url_wfs_armada (WFS 1.0.0, GeoJSON, sin el Nivel 1: la de la API trae el resto del país,
    ~2 MB por mapa). Así un srsName, maxFeatures, bbox, propertyName o version que SENAMHI
    agregue a su enlace de descarga no cambia los polígonos que se guardan. Un cql_filter que no
    es simple, o un parámetro de los que se leen repetido, también da None: se arma la URL.
    """
    if not url:
        return None
    p, base = urllib.parse.urlparse(url), urllib.parse.urlparse(WFS_AVISO)
    viewparams = f"qry:{aviso.numero}_{mapa}_{aviso.anio}"
    valores: dict[str, list[str]] = {}
    for nombre, v in urllib.parse.parse_qsl(p.query, keep_blank_values=True):
        valores.setdefault(nombre.lower(), []).append(v)   # GeoServer no distingue mayúsculas
    if any(len(valores.get(k, [])) > 1 for k in ("service", "request", "typename", "viewparams", "cql_filter")):
        return None   # repetido: no se sabe cuál de los dos usaría GeoServer
    uno = {k: v[0] for k, v in valores.items()}
    filtro = uno.get("cql_filter", "").strip()
    if ((p.scheme, p.netloc, p.path) != (base.scheme, base.netloc, base.path)
            or uno.get("service", "WFS").upper() != "WFS" or uno.get("request", "").lower() != "getfeature"
            or uno.get("typename") != CAPA_AVISO or uno.get("viewparams") != viewparams
            or (filtro and not _filtro_simple(filtro))):
        return None
    return _url_wfs(WFS_AVISO, CAPA_AVISO, viewparams=viewparams,
                    cql_filter=f"({filtro}) AND {SIN_NIVEL_1}" if filtro else SIN_NIVEL_1)


def _mapas(aviso: Aviso) -> tuple[list[tuple[int, str]], dict[int, tuple[str, ...] | None]]:
    """mapas_wfs y, de cada mapa del detalle, los departamentos que nombra ({} sin el detalle)."""
    armados = [(m, url_wfs_armada(aviso, m)) for m in range(1, aviso.mapas + 1)]
    if aviso.id_api is None:
        return armados, {}
    try:
        d = detalle(aviso.id_api)
        if (d.anio, d.numero) != (aviso.anio, aviso.numero):
            raise ValueError(f"es del aviso {d.numero} de {d.anio}")
        if not d.mapas:
            raise ValueError("no trae mapas")
    except Exception as e:
        log.warning("Avisos SENAMHI: detalle del aviso %s (id %s): %s; se pide un mapa por día de vigencia",
                    aviso.numero, aviso.id_api, _error(e))
        _parciales.append(f"aviso {aviso.numero}: sin el detalle de la API ({_error(e)}); se pidió un mapa por día "
                          "de vigencia y sus departamentos salen de las estaciones")
        return armados, {}
    usables = [m for m in d.mapas if not m.cancelado and m.mapa <= MAX_MAPAS]
    if not usables:
        raise ValueError(f"el detalle no deja ningún mapa: {len(d.mapas)} cancelados o con número mayor "
                         f"que {MAX_MAPAS}")
    return ([(m.mapa, url_wfs_de_api(aviso, m.mapa, m.url_wfs) or url_wfs_armada(aviso, m.mapa)) for m in usables],
            {m.mapa: m.departamentos for m in usables})


def mapas_wfs(aviso: Aviso) -> list[tuple[int, str]]:
    """
    [(mapa, URL del WFS)] de un aviso. Con su detalle en la API: los mapas no cancelados (hasta
    MAX_MAPAS), cada uno con el filtro de su downloads.geojson (url_wfs_de_api) o, si no sirve,
    con la URL armada. Sin id, o si el detalle no responde (o ya no se pide: ver detalle), es de
    otro aviso o no trae mapas: un mapa por día de vigencia con la URL armada, como antes de la
    API (queda en el log y en parciales()). Falla (ValueError) si el detalle no deja ningún mapa
    (todos cancelados).
    """
    return _mapas(aviso)[0]


def _features(url: str, max_bytes: int = MAX_WFS_BYTES) -> list[dict]:
    datos = _http.con_reintentos(_http.get_bytes, url, max_bytes)
    try:
        fc = json.loads(datos.decode("utf-8", "replace"))
    except ValueError as e:   # excepción XML de GeoServer (llega con HTTP 200)
        raise ValueError(f"El WFS de IDESEP no devolvió GeoJSON: {datos[:200]!r}") from e
    if not isinstance(fc, dict) or fc.get("type") != "FeatureCollection" \
            or not isinstance(fc.get("features"), list):
        raise ValueError("El WFS de IDESEP no devolvió una FeatureCollection")
    return fc["features"]


def _geometria(feature: dict) -> dict | None:
    g = feature.get("geometry")
    if isinstance(g, dict) and g.get("type") in ("Polygon", "MultiPolygon") and g.get("coordinates"):
        return g
    return None


def _agrupar(areas: dict, clave: tuple, base: Area, geometria: dict) -> None:
    area = areas.get(clave)
    if area is None:
        areas[clave] = area = base
    else:
        area.inicio, area.fin = min(area.inicio, base.inicio), max(area.fin, base.fin)
    area.geometrias.append(geometria)


def areas_de_features(aviso: Aviso, mapa: int, features: list[dict]) -> tuple[list[Area], int]:
    """
    Áreas (una por nivel) de un mapa de un aviso y cuántos polígonos se descartaron. Se
    descartan los que no empiezan dentro de las fechas de la lista (registros erróneos del
    WFS), los de otro número de aviso y los que no traen nivel, fechas o geometría válidas.
    """
    areas: dict[int, Area] = {}
    descartados = 0
    for f in features:
        p = f.get("properties") or {}
        nivel, geometria = _nivel(p.get("nivel")), _geometria(f)
        inicio, fin = _fecha_utc(p.get("fech_ini")), _fecha_utc(p.get("fech_fin"))
        nro = p.get("nro_aviso")
        if (nivel is None or geometria is None or inicio is None or fin is None or fin <= inicio
                or (nro is not None and str(nro).lstrip("0") != str(aviso.numero))
                or not aviso.inicio <= inicio.astimezone(HORA_PERU).date() <= aviso.fin):
            descartados += 1
            continue
        base = Area(tipo="meteorologico", anio=aviso.anio, numero=aviso.numero,
                    mapa=mapa, nivel=nivel, inicio=inicio, fin=fin)
        _agrupar(areas, nivel, base, geometria)
    return list(areas.values()), descartados


def areas_aviso(aviso: Aviso) -> tuple[list[Area], int]:
    """
    Todas las áreas de un aviso (un WFS por mapa, ver mapas_wfs) y los polígonos descartados.
    Si un mapa falla, falla el aviso entero: no se guarda un aviso a medias. Un mapa sin
    polígonos válidos también es falla (ValueError): el aviso sigue en la lista, así que el WFS
    aún no lo publica o trae datos rotos, y no hay que borrar lo que ya se tenía. Cada área lleva
    los departamentos que el detalle nombra en su mapa (Area.departamentos_api).
    """
    areas: list[Area] = []
    descartados = 0
    mapas, departamentos = _mapas(aviso)
    for mapa, url in mapas:
        a, d = areas_de_features(aviso, mapa, _features(url))
        if not a:
            raise ValueError(f"el WFS no trae polígonos válidos del mapa {mapa} de {len(mapas)} "
                             f"({d} descartados)")
        for x in a:
            x.departamentos_api = departamentos.get(mapa)
        areas += a
        descartados += d
    return areas, descartados


def areas_de_features_24h(features: list[dict]) -> list[Area]:
    """
    Áreas (una por nivel) del aviso de lluvia de 24 h. Rige de las 13:00 de Lima de su
    'fecha' a las 13:00 del día siguiente. Si llegaran varias fechas se queda la más nueva.
    """
    validos = []
    for f in features:
        p = f.get("properties") or {}
        fecha, nivel, geometria = _fecha(p.get("fecha")), _nivel(p.get("nivel")), _geometria(f)
        if fecha and nivel and geometria:
            validos.append((fecha, nivel, geometria))
    if not validos:
        return []
    ultima = max(fecha for fecha, _, _ in validos)
    inicio = datetime.combine(ultima, HORA_INICIO_24H, HORA_PERU).astimezone(timezone.utc)
    areas: dict[int, Area] = {}
    for fecha, nivel, geometria in validos:
        if fecha == ultima:
            base = Area(tipo="lluvia24h", anio=ultima.year, numero=None, mapa=1, nivel=nivel,
                        inicio=inicio, fin=inicio + timedelta(hours=24))
            _agrupar(areas, nivel, base, geometria)
    return list(areas.values())


def _fechas_24h() -> list[date]:
    """Fechas de toda la vista de 24 h (con el Nivel 1) sin geometrías: ~1 kB."""
    url = _url_wfs(WFS_24H, CAPA_24H, cql_filter=None, propertyName="nivel,fecha")
    fechas = (_fecha((f.get("properties") or {}).get("fecha")) for f in _features(url, MAX_LIVIANO_BYTES))
    return [f for f in fechas if f]


def aviso_24h(hoy: date | None = None) -> list[Area]:
    """
    Áreas del último aviso de lluvia de 24 h (lista vacía si hoy no hay zonas con aviso).
    `hoy` es la fecha de Perú (por defecto, la actual). Como la vista siempre trae el Nivel 1,
    una respuesta filtrada vacía se confirma con _fechas_24h. Falla (ValueError) si la vista
    vino vacía o si su último aviso es de antes de ayer (la vista dejó de actualizarse): eso
    no es "sin zonas con aviso".
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    areas = areas_de_features_24h(_features(_url_wfs(WFS_24H, CAPA_24H)))
    if areas:
        ultima = areas[0].inicio.astimezone(HORA_PERU).date()
    else:
        fechas = _fechas_24h()
        if not fechas:
            raise ValueError("La vista del aviso de lluvia de 24 h vino vacía (sin el Nivel 1)")
        ultima = max(fechas)
    if ultima < hoy - timedelta(days=1):
        raise ValueError(f"El aviso de lluvia de 24 h no se actualiza desde el {ultima}")
    return areas
