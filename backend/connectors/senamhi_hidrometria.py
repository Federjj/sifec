"""
Conector SENAMHI — red hidrométrica en tiempo casi real (API del Observatorio de SENAMHI).

Es el respaldo de los caudales de ANA (connectors/ana.py): desde el 02-12-2026 snirh.ana.gob.pe no le
responde al worker en Railway (us-east; el log dice "ANA caudales <fecha>: <urlopen error timed out>"
cada hora), aunque desde el Perú responde bien. Como caudal_actual solo guarda lecturas de ayer y hoy,
todas las ciudades quedaron "Sin medición". Esta API responde desde cualquier lado.

Fuente: la API que usa el observatorio (WEB, "Monitoreo hidrológico"): JSON público, CORS *, GET
simple. robots.txt: el de servicios.senamhi.gob.pe da 404 (sin reglas) y el de
observatorio.senamhi.gob.pe dice "Allow: /". Verificado en vivo el 18-12-2026:
  1. estaciones()   GET {API}/hydrology/stations?product=MONITORING (~41 KB)
       144 estaciones: code ('105136' convencional, '47E01126' automática), name, zoneCode y
       zoneName (Dirección Zonal), latitude, longitude, lastDate (hora de Perú, sin zona:
       '2026-12-18T18:00:00'), alertLevel (NORMAL | YELLOW | ORANGE | RED), alertColor y
       variableOption (LEVEL | FLOW | BOTH). waterBody y sector vienen siempre null.
  2. reporte(dia, hora)   GET {API}/hydrology/reports/daily?date=AAAA-MM-DD&time=HH:00 (~24 KB;
       los dos parámetros son obligatorios y el observatorio pide la hora en curso). Una fila por
       estación de la red del reporte (76; 75 están en la lista de arriba con el mismo código):
       stationId, station, hydrographicRegion, basin ('Cuenca Tumbes'), waterBody ('RÍO TUMBES'),
       zoneCode, sector (NORTE | CENTRO | SUR), department ('SAN MARTIN'), value, unit (m3/s | m |
       m.s.n.m), anomaly y anomalyUnit ('%' frente a la normal histórica en las de caudal; m o
       m.s.n.m en las de nivel), trend (frente al día anterior) y redThreshold (umbral rojo, en la
       unidad del valor). Tarda 6 a 8 s cuando el servidor no lo tiene en su caché (de 2 a 3 min).
  3. detalle(codigo)   GET {API}/hydrology/stations/{codigo} (<1 KB): code, name, fullName,
       waterBodyType ('RÍO'), waterBody ('RÍO HUANCABAMBA'), sector, latitude, longitude. Es la única
       fuente del río de las estaciones que no están en el reporte (69 de 144): la tarea lo guarda en
       su catálogo y no lo vuelve a pedir (backend/ingesta/hidrometria.py). Un código que no existe
       da HTTP 404 con el JSON de la API y status false ("No existe una estación hidrológica con el
       código ..."): solo eso (o un 400/422 con status false) es Rechazo; un 403, 408 o 429 (o un 404
       sin el JSON de la API, de un proxy o de una ruta que cambió) sale como HTTPError, para que la
       tarea no deje la estación 30 días sin pedir.
  4. resumen()   GET {API}/hydrology/widgets/monitoring (<1 KB): total, overThreshold, updatedAt,
       levels [{level, count}] y alerts: sirve de control barato de la lista.
  Toda respuesta es {"status": true, "message", "data", "trace", "validations"}; un pedido mal formado
  da status false con validations ([{"field": "time", "message": "El campo es obligatorio"}]).

Trampas verificadas (18-12-2026):
  - El reporte de la hora H del día D trae, por estación, la ÚLTIMA lectura de D hasta H, no la de H:
    una convencional que se lee a las 06:00 repite ese valor a las 07, 12, 18 y 19, y antes de su
    primera lectura del día viene -999 (CABO INGA a las 00:00 y a las 03:00). El reporte no dice de
    qué hora es el valor: lo dice lastDate de la lista (así los une el observatorio). Por eso unir()
    fecha cada valor con lastDate y lo toma del reporte del MISMO día que lastDate, siempre que ese
    reporte no sea de una hora anterior a lastDate; si no se puede (la estación ya tiene una lectura
    más nueva que su reporte), el valor no se usa y la lectura queda solo con su nivel de alerta.
  - Las automáticas llegan con 1 o 2 h de atraso, así que a las 00:xx (y a veces a la 01:xx o a las
    02:xx) su lastDate todavía es de las 22:00 o 23:00 del día anterior, y el reporte de la hora en
    curso no las trae (es de otro día: viene -999 hasta su primera lectura del día). Ninguna corrida
    posterior vuelve a pedir el reporte de ayer, así que esas lecturas quedarían sin valor para
    siempre: reportes_a_pedir() agrega en las primeras HORAS_DIA_ANTERIOR horas del día el reporte de
    las 23:00 del día anterior (las últimas lecturas de ayer), y unir() fecha con él las estaciones
    cuya lastDate es de ayer. A las 00:xx el reporte de la hora en curso puede venir sin ningún valor
    (nadie leyó aún): no es una falla si el de ayer trae valores.
  - La lista y el reporte se calculan y guardan en caché por separado, así que pueden no ir a la par
    (no se puede detectar: un valor igual no prueba nada, hay estaciones que repiten el valor de una
    hora a otra, y las respuestas no traen hora de cálculo ni cabeceras de caché). En los dos
    sentidos:
      * la lista va por delante: el reporte (de la caché del servidor, de hace unos minutos) aún no
        trae la lectura que lastDate ya anuncia, y el valor de la lectura anterior queda guardado con
        la hora nueva. A las 19:18 la lista decía que TICAPAMPA leyó a las 19:00 y el reporte de las
        19:00 aún traía su valor de las 18:00 (2.3104; el de las 19:00, 2.3256, salió un minuto
        después); a las 20:05 pasó lo mismo con CHOSICA (Rímac). La corrida siguiente lo corrige si
        lastDate no cambió (las convencionales); en una automática horaria lastDate ya avanzó y el
        valor equivocado queda en el historial (la vista muestra la lectura siguiente una hora
        después).
      * el reporte va por delante: trae una lectura que la lista todavía no anuncia (o SENAMHI
        corrigió el valor), y ese valor se guarda con la lastDate anterior, en lugar del que ya
        estaba: PUENTE DESAGUADERO pasó de 8.282 a 8.2831 entre las 20:05 y las 20:07 con lastDate
        19:00 en las dos. Se pide la lista antes que el reporte para achicar esta ventana a los
        segundos que el servidor tarda en calcular el reporte.
    La tarea deja que el valor no nulo más nuevo reemplace al guardado (con una sola regla no se
    puede tener todo): así acepta las correcciones de SENAMHI y arregla el primer caso en las
    convencionales, a costa del segundo.
  - -999 (o menos) es "sin dato" en value, anomaly y redThreshold: la misma regla del observatorio
    (valor == null || valor <= -999). Un reporte de un día sin lecturas (una fecha futura) trae las 76
    filas con -999: está "vacío".
  - trend: A ascenso, LA ligero ascenso, E estable, LD ligero descenso, D descenso (leyenda del
    observatorio, water.common.trends); a veces null.
  - alertLevel: el observatorio solo conoce RED, ORANGE, YELLOW y NORMAL. Un nivel desconocido en
    unas pocas estaciones las deja sin nivel (con su aviso; la tarea lo marca como falla 'nivel' para
    que se revise el conector) y las demás se guardan igual; en más de la cuarta parte de la lista es
    que cambió el vocabulario y la lista entera es ValueError. Vacío o null = sin nivel.
  - unit dice si el valor es caudal o nivel, no variableOption (ANTAPUCRO es LEVEL y reporta m3/s).
  - TAMSHIYACU (240103, río Amazonas) viene en el reporte pero no en la lista: sin lastDate su valor
    no se puede fechar (SOLO_EN_REPORTE_CONOCIDAS; la tarea solo avisa si aparecen otras).
  - Los nombres de río del reporte vienen en mayúsculas con 'RÍO ' delante y a veces con guion
    ('RÍO CHANCAY-HUARAL', 'RÍO CHANCAY LAMBAYEQUE'); nombre_rio() los lleva al estilo de la columna
    rio de ANA ('Chancay Huaral', 'Chancay Lambayeque', 'Marañón', 'Titicaca'). El nombre literal se
    guarda aparte. nombre_rio() no corrige la ortografía: la tarea aplica después el mapa 'senamhi' de
    backend/data/rios/cauces_alias.json (Biavo -> Biabo, Cajamarquino -> Cajamarca). Tres ríos se
    escriben distinto que en ANA y no están en ese mapa: Maure (ANA: Mauri), Callacame (Callaccame) y
    Quilviri (Quilvire).

Licencia: la de SENAMHI (leyenda literal ATRIBUCION de senamhi_avisos.py en todo soporte).
"""
from __future__ import annotations

import json
import math
import re
import time
import unicodedata
import urllib.error
import urllib.parse
from dataclasses import dataclass
from datetime import date, datetime, timedelta

from . import _http
from .senamhi import HORA_PERU
from .senamhi_avisos import NIVEL_COLOR

API = "https://servicios.senamhi.gob.pe/api"
URL_ESTACIONES = f"{API}/hydrology/stations"
URL_REPORTE = f"{API}/hydrology/reports/daily"
URL_DETALLE = f"{API}/hydrology/stations/{{codigo}}"
URL_RESUMEN = f"{API}/hydrology/widgets/monitoring"
WEB = "https://observatorio.senamhi.gob.pe/investigadores/agua/monitoreo-hidrologico"

MAX_LISTA_BYTES = 2 * 1024 * 1024    # la lista pesa ~41 KB y el reporte ~24 KB
MAX_CHICO_BYTES = 256 * 1024         # el detalle y el resumen pesan menos de 1 KB
MIN_ESTACIONES = 100                 # la lista trae 144: con menos vino cortada o cambió
MIN_FILAS_REPORTE = 40               # el reporte trae 76 filas a toda hora (con -999 las que aún no leen)
PAUSA_S = 1.0                        # entre pedidos de detalle (uno a la vez)
SIN_DATO = -999.0                    # value, anomaly y redThreshold <= esto: sin dato
HORAS_DIA_ANTERIOR = 3               # de 00:00 a 02:59 también se pide el reporte de las 23:00 de ayer
MAX_NIVELES_DESCONOCIDOS = 0.25      # más de esta fracción de la lista con un alertLevel desconocido: ValueError
# Están en el reporte y no en la lista (sin lastDate no se pueden fechar); la tarea avisa de las demás.
SOLO_EN_REPORTE_CONOCIDAS = frozenset({"240103"})   # TAMSHIYACU, río Amazonas (18-12-2026)
# HTTP de un detalle que, con el JSON de la API y status false, quiere decir "esa estación no existe"
# (o el pedido no vale): se marca en el catálogo. Cualquier otro error se vuelve a pedir.
_RECHAZOS_HTTP = (400, 404, 410, 422)
_TOLERANCIA_FUTURO = timedelta(hours=1)

# alertLevel -> nivel de los avisos de SENAMHI (2 amarillo, 3 naranja, 4 rojo, como aviso_senamhi y
# aviso_hidrologico); NORMAL no es un nivel de aviso. El texto sale de senamhi_avisos.NIVEL_COLOR.
NIVEL_ALERTA = {"NORMAL": None, "YELLOW": 2, "ORANGE": 3, "RED": 4}
NIVELES = ("normal", NIVEL_COLOR[2], NIVEL_COLOR[3], NIVEL_COLOR[4])   # columna nivel_alerta de la BD
TENDENCIA = {"A": "ascenso", "LA": "ligero_ascenso", "E": "estable", "LD": "ligero_descenso", "D": "descenso"}
VARIABLES = ("LEVEL", "FLOW", "BOTH")
UNIDADES = ("m3/s", "m", "m.s.n.m")

_CODIGO = re.compile(r"[0-9A-Z]{4,12}")
_FECHA_HORA = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?")
# Perú con margen (el mismo recuadro que exige report.geom en la BD).
_LON = (-81.5, -68.5)
_LAT = (-18.5, 0.1)


class Rechazo(ValueError):
    """La API respondió status false: pedido inválido o recurso que no existe (no es un cambio de forma)."""


@dataclass(frozen=True)
class Estacion:
    """Una estación de la lista de monitoreo."""
    codigo: str
    nombre: str
    zona: str | None             # zoneCode: Dirección Zonal de SENAMHI ('01' a '13')
    lat: float
    lon: float
    ultima: datetime | None      # lastDate en hora de Perú: su última lectura (None: no se sabe)
    nivel_alerta: str | None     # 'normal' | 'amarillo' | 'naranja' | 'rojo'; None si no viene o no se conoce
    variable: str | None         # 'LEVEL' | 'FLOW' | 'BOTH'
    nivel_desconocido: str | None = None   # alertLevel tal como vino, si no es uno de los conocidos


@dataclass(frozen=True)
class FilaReporte:
    """Una fila del reporte diario: la última lectura del día de la estación hasta la hora pedida."""
    codigo: str
    estacion: str
    cuenca: str | None           # basin, literal: 'Cuenca Tumbes'
    rio_crudo: str | None        # waterBody, literal: 'RÍO TUMBES'
    zona: str | None
    sector: str | None           # 'NORTE' | 'CENTRO' | 'SUR'
    departamento: str | None     # como viene: 'SAN MARTIN'
    valor: float | None          # None: sin lectura en el día hasta esa hora (-999)
    unidad: str | None           # 'm3/s' | 'm' | 'm.s.n.m'
    anomalia_pct: float | None   # % frente a la normal histórica (solo cuando anomalyUnit es '%')
    tendencia: str | None        # frente al día anterior (valores de TENDENCIA)
    umbral_rojo: float | None    # en la unidad del valor

    @property
    def rio(self) -> str | None:
        return nombre_rio(self.rio_crudo)


@dataclass(frozen=True)
class Reporte:
    dia: date                    # fecha de Perú pedida
    hora: int                    # hora pedida (0 a 23)
    filas: tuple[FilaReporte, ...]

    @property
    def momento(self) -> datetime:
        """dia hora:00 en hora de Perú: el reporte trae lecturas de ese día hasta este instante."""
        return datetime(self.dia.year, self.dia.month, self.dia.day, self.hora, tzinfo=HORA_PERU)

    @property
    def etiqueta(self) -> str:
        return f"{self.dia.isoformat()} {self.hora:02d}:00"

    @property
    def con_valor(self) -> int:
        return sum(f.valor is not None for f in self.filas)


@dataclass(frozen=True)
class Detalle:
    """Ficha de una estación (la única fuente del río de las que no están en el reporte)."""
    codigo: str
    nombre: str
    tipo_cuerpo: str | None      # waterBodyType: 'RÍO'
    rio_crudo: str | None        # waterBody: 'RÍO HUANCABAMBA'
    sector: str | None
    lat: float | None
    lon: float | None

    @property
    def rio(self) -> str | None:
        return nombre_rio(self.rio_crudo)


@dataclass(frozen=True)
class Resumen:
    """Widget del observatorio: control de la lista."""
    total: int
    sobre_umbral: int            # overThreshold
    actualizado: datetime | None
    niveles: dict                # {'normal': 142, 'amarillo': 2, 'naranja': 0, 'rojo': 0}


@dataclass(frozen=True)
class Lectura:
    """Una fila de hidro_senamhi_lectura: el estado de la estación en su lastDate."""
    codigo: str
    fecha_hora: datetime
    valor: float | None
    unidad: str | None
    umbral_rojo: float | None
    tendencia: str | None
    anomalia_pct: float | None
    nivel_alerta: str | None


# ---------------------------------------------------------------------------------------
# Piezas sueltas (puras)
# ---------------------------------------------------------------------------------------
def nivel_alerta(valor) -> str | None:
    """
    alertLevel -> 'normal' | 'amarillo' | 'naranja' | 'rojo'; None si no viene (null o vacío). Un nivel
    desconocido es ValueError: un nivel nuevo mal leído podría esconder un rojo.
    """
    if valor is None:
        return None
    clave = str(valor).strip().upper()
    if not clave:
        return None
    if clave not in NIVEL_ALERTA:
        raise ValueError(f"alertLevel desconocido: {valor!r} (se conocen {', '.join(NIVEL_ALERTA)})")
    n = NIVEL_ALERTA[clave]
    return "normal" if n is None else NIVEL_COLOR[n]


def _nivel_raro(valor) -> bool:
    """Si alertLevel trae algo que no es un nivel conocido (null y vacío no cuentan: son 'sin nivel')."""
    if valor is None:
        return False
    clave = str(valor).strip().upper()
    return bool(clave) and clave not in NIVEL_ALERTA


def tendencia(valor) -> str | None:
    """'A' -> 'ascenso', 'LD' -> 'ligero_descenso'...; None si falta o no se conoce."""
    if not isinstance(valor, str):
        return None
    return TENDENCIA.get(valor.strip().upper())


_MINUSCULAS = frozenset({"de", "del", "la", "las", "los", "y", "e"})
# El tipo de cuerpo de agua delante, como lo quita ANA (connectors/ana_rios.py) más el lago.
_PREFIJO_RIO = re.compile(r"^(R[IÍ]O|LAGO|QUEBRADA|QDA\.?|Q\.)\s+", re.I)


def _mayuscula_inicial(palabra: str) -> str:
    """'maure-sama' -> 'Maure-Sama' (cada parte unida por guion o apóstrofo, como str.title)."""
    return palabra.title()


def nombre_rio(crudo: str | None) -> str | None:
    """
    waterBody de SENAMHI -> el estilo de la columna rio de ANA (lectura_caudal): sin 'RÍO ' (ni
    'LAGO ' o 'QUEBRADA ') delante, mayúscula inicial y las tildes como vienen. 'RÍO TUMBES' -> 'Tumbes';
    'RÍO MARAÑÓN' -> 'Marañón'; 'RÍO CHANCAY LAMBAYEQUE' -> 'Chancay Lambayeque'; 'RÍO CHANCAY-HUARAL'
    -> 'Chancay Huaral' (ANA no usa guiones en sus ríos); 'RÍO MADRE DE DIOS' -> 'Madre de Dios';
    'LAGO TITICACA' -> 'Titicaca' (así lo llama ANA, y la web lo reconoce como lago). Lo demás se deja
    entero: 'TRASVASE RIO MAURE-SAMA-LOCUMBA' -> 'Trasvase Río Maure-Sama-Locumba'. Las diferencias de
    ortografía con ANA no se corrigen ('RÍO MAURE' -> 'Maure'; ANA escribe 'Mauri'). None si viene vacío.
    """
    if not isinstance(crudo, str):
        return None
    s = " ".join(unicodedata.normalize("NFC", crudo).split())
    if _PREFIJO_RIO.match(s):
        s = re.sub(r"\s*-\s*", " ", _PREFIJO_RIO.sub("", s))
    palabras = s.lower().split()
    if not palabras:
        return None
    s = " ".join(p if i and p in _MINUSCULAS else _mayuscula_inicial(p) for i, p in enumerate(palabras))
    return re.sub(r"\bRio\b", "Río", s)


def parse_fecha_hora(valor) -> datetime | None:
    """
    '2026-12-18T18:00:00' (hora de Perú, sin zona) -> 2026-12-18 18:00-05:00. Si trae zona ('Z',
    '+00:00') se respeta y se pasa a hora de Perú. None si falta o no se entiende.
    """
    if not isinstance(valor, str) or not _FECHA_HORA.fullmatch(valor.strip()):
        return None
    try:
        dt = datetime.fromisoformat(valor.strip().replace("Z", "+00:00"))
    except ValueError:   # 2026-02-30T25:00
        return None
    return dt.replace(tzinfo=HORA_PERU) if dt.tzinfo is None else dt.astimezone(HORA_PERU)


def hora_en_curso(ahora: datetime) -> tuple[date, int]:
    """(fecha, hora) de Perú de un instante con zona horaria."""
    if ahora.tzinfo is None:
        raise ValueError("ahora tiene que tener zona horaria (UTC)")
    local = ahora.astimezone(HORA_PERU)
    return local.date(), local.hour


def hora_anterior(dia: date, hora: int) -> tuple[date, int]:
    """La hora de antes: (18-12, 0) -> (17-12, 23)."""
    previa = datetime(dia.year, dia.month, dia.day, hora) - timedelta(hours=1)
    return previa.date(), previa.hour


def _texto(valor) -> str | None:
    if not isinstance(valor, str):
        return None
    t = " ".join(valor.split())
    return t or None


def _es_numero(valor) -> bool:
    return isinstance(valor, (int, float)) and not isinstance(valor, bool)


def _numero(valor) -> float | None:
    """float finito; None si falta, no es número o es el -999 de 'sin dato'."""
    if not _es_numero(valor):
        return None
    v = float(valor)
    if not math.isfinite(v) or v <= SIN_DATO:
        return None
    return v


def _coordenadas(lat, lon) -> tuple[float, float] | None:
    la, lo = _numero(lat), _numero(lon)
    if la is None or lo is None or not (_LAT[0] <= la <= _LAT[1] and _LON[0] <= lo <= _LON[1]):
        return None
    return la, lo


def _datos(cuerpo: bytes | str, recurso: str):
    """
    El 'data' de una respuesta de la API. ValueError si no es JSON o no tiene la forma {status, data}
    (la API cambió); Rechazo si dice status false (con su mensaje y sus validations).
    """
    try:
        sobre = json.loads(cuerpo.decode("utf-8") if isinstance(cuerpo, bytes) else cuerpo)
    except (ValueError, UnicodeDecodeError) as e:
        muestra = cuerpo[:120] if isinstance(cuerpo, str) else cuerpo[:120].decode("utf-8", "replace")
        raise ValueError(f"SENAMHI {recurso}: la respuesta no es JSON ({muestra!r})") from e
    if not isinstance(sobre, dict) or "status" not in sobre or "data" not in sobre:
        raise ValueError(f"SENAMHI {recurso}: la respuesta no tiene la forma {{status, data}}; ¿cambió la API?")
    if sobre["status"] is not True:
        motivos = "; ".join(f"{v.get('field')}: {v.get('message')}"
                            for v in sobre.get("validations") or [] if isinstance(v, dict))
        raise Rechazo(f"SENAMHI {recurso}: status {sobre['status']!r}, {sobre.get('message')!r}"
                      + (f" ({motivos})" if motivos else ""))
    return sobre["data"]


# ---------------------------------------------------------------------------------------
# Lista de monitoreo
# ---------------------------------------------------------------------------------------
def parse_estaciones(cuerpo: bytes | str, ahora: datetime | None = None,
                     minimo: int = MIN_ESTACIONES) -> tuple[list[Estacion], list[str]]:
    """
    Lista de monitoreo -> (estaciones válidas, avisos). Una estación mal formada (código raro, sin
    nombre o sin coordenadas en el Perú) se descarta con su aviso; una lastDate ilegible o más de 1 h
    en el futuro deja la estación sin lectura; un alertLevel desconocido la deja sin nivel, con su
    aviso y el valor crudo en nivel_desconocido. ValueError si la respuesta cambió de forma: data no
    es una lista, más de la cuarta parte trae un alertLevel desconocido (cambió el vocabulario) o
    quedan menos de `minimo` estaciones válidas.
    """
    datos = _datos(cuerpo, "lista de monitoreo")
    if not isinstance(datos, list):
        raise ValueError(f"SENAMHI lista de monitoreo: data no es una lista ({type(datos).__name__})")
    raros = [e.get("alertLevel") for e in datos if isinstance(e, dict) and _nivel_raro(e.get("alertLevel"))]
    if len(raros) > MAX_NIVELES_DESCONOCIDOS * len(datos):
        muestra = ", ".join(sorted({repr(n) for n in raros})[:5])
        raise ValueError(f"SENAMHI lista de monitoreo: alertLevel desconocido en {len(raros)} de {len(datos)} "
                         f"estaciones ({muestra}; se conocen {', '.join(NIVEL_ALERTA)}): cambió el vocabulario, "
                         "hay que revisar el conector")
    limite = ahora + _TOLERANCIA_FUTURO if ahora else None
    por_codigo: dict[str, Estacion] = {}
    avisos: list[str] = []
    for i, e in enumerate(datos):
        if not isinstance(e, dict):
            avisos.append(f"elemento {i}: no es un objeto")
            continue
        codigo = _texto(e.get("code"))
        if not codigo or not _CODIGO.fullmatch(codigo):
            avisos.append(f"elemento {i}: código inesperado ({e.get('code')!r})")
            continue
        nombre = _texto(e.get("name"))
        if not nombre:
            avisos.append(f"{codigo}: sin nombre")
            continue
        punto = _coordenadas(e.get("latitude"), e.get("longitude"))
        if punto is None:
            avisos.append(f"{codigo} ({nombre}): sin coordenadas en el Perú "
                          f"({e.get('latitude')!r}, {e.get('longitude')!r})")
            continue
        ultima = parse_fecha_hora(e.get("lastDate"))
        if ultima is None and e.get("lastDate") is not None:
            avisos.append(f"{codigo} ({nombre}): lastDate ilegible ({e.get('lastDate')!r}); queda sin lectura")
        elif ultima is not None and limite is not None and ultima > limite:
            avisos.append(f"{codigo} ({nombre}): lastDate en el futuro ({ultima.isoformat()}); queda sin lectura")
            ultima = None
        variable = _texto(e.get("variableOption"))
        variable = variable.upper() if variable else None
        if variable is not None and variable not in VARIABLES:
            avisos.append(f"{codigo} ({nombre}): variableOption desconocida ({variable!r})")
            variable = None
        crudo = e.get("alertLevel")
        desconocido = str(crudo).strip() if _nivel_raro(crudo) else None
        if desconocido is not None:
            avisos.append(f"{codigo} ({nombre}): alertLevel desconocido ({crudo!r}); queda sin nivel")
        est = Estacion(codigo=codigo, nombre=nombre, zona=_texto(e.get("zoneCode")), lat=punto[0], lon=punto[1],
                       ultima=ultima, nivel_alerta=None if desconocido is not None else nivel_alerta(crudo),
                       variable=variable, nivel_desconocido=desconocido)
        previa = por_codigo.get(codigo)
        if previa is not None:
            avisos.append(f"{codigo}: repetida en la lista; queda la de lastDate más reciente")
            if previa.ultima is not None and (est.ultima is None or est.ultima <= previa.ultima):
                continue
        por_codigo[codigo] = est
    if len(por_codigo) < minimo:
        raise ValueError(f"SENAMHI lista de monitoreo: solo {len(por_codigo)} estaciones válidas de {len(datos)} "
                         f"(se esperan ~144, mínimo {minimo}): vino cortada o cambió")
    return list(por_codigo.values()), avisos


# ---------------------------------------------------------------------------------------
# Reporte diario
# ---------------------------------------------------------------------------------------
def parse_reporte(cuerpo: bytes | str, dia: date, hora: int) -> tuple[Reporte, list[str]]:
    """
    Reporte diario de (dia, hora) -> (Reporte, avisos). Una fila mal formada se descarta con su aviso;
    un valor con unidad desconocida o un caudal negativo no se usa. ValueError si data no es una lista
    o si ninguna fila trae value numérico o null (la API cambió el tipo del campo).
    """
    recurso = f"reporte diario {dia.isoformat()} {hora:02d}:00"
    datos = _datos(cuerpo, recurso)
    if not isinstance(datos, list):
        raise ValueError(f"SENAMHI {recurso}: data no es una lista ({type(datos).__name__})")
    filas: dict[str, FilaReporte] = {}
    avisos: list[str] = []
    raros = 0
    for i, r in enumerate(datos):
        if not isinstance(r, dict):
            avisos.append(f"fila {i}: no es un objeto")
            continue
        codigo = _texto(r.get("stationId"))
        if not codigo or not _CODIGO.fullmatch(codigo):
            avisos.append(f"fila {i}: código inesperado ({r.get('stationId')!r})")
            continue
        estacion = _texto(r.get("station")) or codigo
        crudo = r.get("value")
        if crudo is not None and not _es_numero(crudo):
            raros += 1
            avisos.append(f"{codigo} ({estacion}): value no numérico ({crudo!r})")
        valor = _numero(crudo)
        unidad = _texto(r.get("unit"))
        if unidad not in UNIDADES:
            if valor is not None:
                avisos.append(f"{codigo} ({estacion}): unidad desconocida ({unidad!r}); no se usa el valor")
            valor, unidad = None, None
        if valor is not None and unidad == "m3/s" and valor < 0:
            avisos.append(f"{codigo} ({estacion}): caudal negativo ({valor:g} m3/s); no se usa")
            valor = None
        trend = r.get("trend")
        tend = tendencia(trend)
        if trend is not None and tend is None:
            avisos.append(f"{codigo} ({estacion}): tendencia desconocida ({trend!r})")
        if codigo in filas:
            avisos.append(f"{codigo}: repetida en el reporte; queda la primera")
            continue
        filas[codigo] = FilaReporte(
            codigo=codigo, estacion=estacion, cuenca=_texto(r.get("basin")), rio_crudo=_texto(r.get("waterBody")),
            zona=_texto(r.get("zoneCode")), sector=_texto(r.get("sector")),
            departamento=_texto(r.get("department")), valor=valor, unidad=unidad,
            anomalia_pct=_numero(r.get("anomaly")) if _texto(r.get("anomalyUnit")) == "%" else None,
            tendencia=tend, umbral_rojo=_numero(r.get("redThreshold")))
    if datos and raros == len(datos):
        raise ValueError(f"SENAMHI {recurso}: ninguna fila trae value numérico; ¿cambió la API?")
    if len(filas) < MIN_FILAS_REPORTE:
        avisos.append(f"el reporte de {dia.isoformat()} {hora:02d}:00 trae solo {len(filas)} filas válidas "
                      "(suele traer 76)")
    return Reporte(dia=dia, hora=hora, filas=tuple(filas.values())), avisos


# ---------------------------------------------------------------------------------------
# Detalle y resumen
# ---------------------------------------------------------------------------------------
def parse_detalle(cuerpo: bytes | str, codigo: str) -> Detalle:
    """Ficha de la estación. ValueError si no es un objeto o es de otra estación; Rechazo si no existe."""
    d = _datos(cuerpo, f"estación {codigo}")
    if not isinstance(d, dict):
        raise ValueError(f"SENAMHI estación {codigo}: data no es un objeto ({type(d).__name__})")
    if _texto(d.get("code")) != codigo:
        raise ValueError(f"SENAMHI estación {codigo}: la respuesta es de la estación {d.get('code')!r}")
    punto = _coordenadas(d.get("latitude"), d.get("longitude"))
    return Detalle(codigo=codigo, nombre=_texto(d.get("name")) or codigo, tipo_cuerpo=_texto(d.get("waterBodyType")),
                   rio_crudo=_texto(d.get("waterBody")), sector=_texto(d.get("sector")),
                   lat=punto[0] if punto else None, lon=punto[1] if punto else None)


def parse_resumen(cuerpo: bytes | str) -> Resumen:
    """Widget de monitoreo. ValueError si cambió de forma o trae un nivel desconocido."""
    d = _datos(cuerpo, "resumen de monitoreo")
    if not isinstance(d, dict) or not _es_numero(d.get("total")) or not isinstance(d.get("levels"), list):
        raise ValueError("SENAMHI resumen de monitoreo: faltan total o levels; ¿cambió la API?")
    niveles = dict.fromkeys(NIVELES, 0)
    for x in d["levels"]:
        if not isinstance(x, dict) or not _es_numero(x.get("count")):
            raise ValueError(f"SENAMHI resumen de monitoreo: nivel mal formado ({x!r})")
        nivel = nivel_alerta(x.get("level"))
        if nivel is not None:
            niveles[nivel] += int(x["count"])
    sobre = d.get("overThreshold")
    return Resumen(total=int(d["total"]), sobre_umbral=int(sobre) if _es_numero(sobre) else 0,
                   actualizado=parse_fecha_hora(d.get("updatedAt")), niveles=niveles)


# ---------------------------------------------------------------------------------------
# Unión de la lista y el reporte (como el observatorio: por código)
# ---------------------------------------------------------------------------------------
def unir(estaciones: list[Estacion], reportes) -> tuple[list[Lectura], dict]:
    """
    Una Lectura por estación de la lista con lastDate: su nivel de alerta y, si se puede fechar, el
    valor del reporte del mismo día que su lastDate (de los dados, el de la hora más tardía de ese
    día), siempre que ese reporte no sea de una hora anterior a lastDate (ver las trampas del
    docstring del módulo). Si no se puede, la lectura va sin valor: nunca se fecha un valor a ciegas.
    `reportes`: los reportes de la corrida (los None se ignoran), p. ej. [el de la hora en curso, el
    de las 23:00 de ayer].
    -> (lecturas, conteo) con conteo = {'con_valor', 'sin_hora' (valores del reporte de su día que no
    se pudieron fechar porque lastDate es más nueva), 'sin_reporte' (estaciones de la lista que ningún
    reporte trae), 'sin_lectura' (estaciones sin lastDate), 'solo_en_reporte' (códigos de los
    reportes que no están en la lista)}.
    """
    por_dia: dict[date, Reporte] = {}
    for r in reportes:
        if r is not None and (r.dia not in por_dia or r.hora > por_dia[r.dia].hora):
            por_dia[r.dia] = r
    filas = {dia: {f.codigo: f for f in r.filas} for dia, r in por_dia.items()}
    en_reportes = {c for por_codigo in filas.values() for c in por_codigo}
    lecturas: list[Lectura] = []
    sin_hora = sin_lectura = 0
    for e in estaciones:
        if e.ultima is None:
            sin_lectura += 1
            continue
        dia = e.ultima.date()
        r = por_dia.get(dia)
        f = filas[dia].get(e.codigo) if r else None
        hay_valor = f is not None and f.valor is not None
        fechable = hay_valor and e.ultima <= r.momento
        if hay_valor and not fechable:
            sin_hora += 1
        g = f if fechable else None
        lecturas.append(Lectura(
            codigo=e.codigo, fecha_hora=e.ultima, valor=g.valor if g else None, unidad=g.unidad if g else None,
            umbral_rojo=g.umbral_rojo if g else None, tendencia=g.tendencia if g else None,
            anomalia_pct=g.anomalia_pct if g else None, nivel_alerta=e.nivel_alerta))
    codigos = {e.codigo for e in estaciones}
    conteo = {
        "con_valor": sum(lec.valor is not None for lec in lecturas),
        "sin_hora": sin_hora,
        "sin_reporte": sum(1 for e in estaciones if e.codigo not in en_reportes),
        "sin_lectura": sin_lectura,
        "solo_en_reporte": sorted(c for c in en_reportes if c not in codigos),
    }
    return lecturas, conteo


# ---------------------------------------------------------------------------------------
# Descargas
# ---------------------------------------------------------------------------------------
def pausa() -> None:
    """Espera entre pedidos de detalle (las pruebas la reemplazan)."""
    time.sleep(PAUSA_S)


def _bajar(url: str, max_bytes: int) -> bytes:
    return _http.con_reintentos(_http.get_bytes, url, max_bytes)


def url_estaciones() -> str:
    return URL_ESTACIONES + "?" + urllib.parse.urlencode({"product": "MONITORING"})


def url_reporte(dia: date, hora: int) -> str:
    """Con 'HH:00' literal, como lo pide el observatorio."""
    consulta = urllib.parse.urlencode({"date": dia.isoformat(), "time": f"{hora:02d}:00"}, safe=":")
    return f"{URL_REPORTE}?{consulta}"


def estaciones(ahora: datetime | None = None) -> tuple[list[Estacion], list[str]]:
    """Lista de monitoreo (una petición de ~41 KB)."""
    return parse_estaciones(_bajar(url_estaciones(), MAX_LISTA_BYTES), ahora)


def reporte(dia: date, hora: int) -> tuple[Reporte, list[str]]:
    """Reporte diario de (dia, hora de Perú) (una petición de ~24 KB; 6 a 8 s si no está en caché)."""
    return parse_reporte(_bajar(url_reporte(dia, hora), MAX_LISTA_BYTES), dia, hora)


def reportes_a_pedir(ahora: datetime) -> list[tuple[date, int]]:
    """
    (dia, hora) de Perú de los reportes que hacen falta para fechar los valores de la lista: el de la
    hora en curso y, en las primeras HORAS_DIA_ANTERIOR horas del día, también el de las 23:00 del día
    anterior (las automáticas que llegan con atraso todavía tienen su lastDate en ayer, y el reporte de
    hoy no las trae; ver las trampas del docstring del módulo). Un pedido más por hora en esas tres
    horas; el resto del día, uno.
    """
    dia, hora = hora_en_curso(ahora)
    pedidos = [(dia, hora)]
    if hora < HORAS_DIA_ANTERIOR:
        pedidos.append(hora_anterior(dia, 0))
    return pedidos


def _error_de_la_api(e: urllib.error.HTTPError) -> dict | None:
    """El sobre JSON de la API ({status, message...}) que trae un error HTTP, o None; cierra la respuesta."""
    try:
        sobre = json.loads(e.read(4096).decode("utf-8"))
        return sobre if isinstance(sobre, dict) and "status" in sobre else None
    except Exception:   # sin cuerpo o no es JSON (un proxy, una página de error): no es de la API
        return None
    finally:
        try:
            e.close()
        except Exception:
            pass


def detalle(codigo: str) -> Detalle:
    """
    Ficha de una estación. Rechazo si la API dice que la estación no existe o que el pedido no vale:
    HTTP 400, 404, 410 o 422 con su JSON y status false (o status false en un 200). Cualquier otro
    error HTTP (403, 408, 429, un 404 que no viene de la API, 5xx ya reintentados) sale como
    HTTPError, y las fallas de red como OSError: la tarea los vuelve a pedir en la próxima corrida.
    """
    if not _CODIGO.fullmatch(codigo or ""):
        raise ValueError(f"Código de estación inesperado: {codigo!r}")
    try:
        cuerpo = _bajar(URL_DETALLE.format(codigo=codigo), MAX_CHICO_BYTES)
    except urllib.error.HTTPError as e:
        if e.code not in _RECHAZOS_HTTP:
            raise
        sobre = _error_de_la_api(e)
        if not sobre or sobre.get("status") is not False:
            raise
        motivo = f" ({sobre['message']})" if sobre.get("message") else ""
        raise Rechazo(f"SENAMHI estación {codigo}: HTTP {e.code}{motivo}") from e
    return parse_detalle(cuerpo, codigo)


def resumen() -> Resumen:
    """Widget de monitoreo del observatorio (control barato de la lista)."""
    return parse_resumen(_bajar(URL_RESUMEN, MAX_CHICO_BYTES))
