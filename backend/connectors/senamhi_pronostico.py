"""
Conector SENAMHI — pronóstico oficial del tiempo por localidad (API del Observatorio Nacional).

Hacia el 17-12-2026 la página vieja (https://www.senamhi.gob.pe/?p=pronostico-meteorologico) pasó
a responder 302 al Observatorio Nacional del Tiempo, Agua y Clima (URL_PAGINA, un sitio Angular),
que arma su tabla con una API JSON pública: GET sin clave ni cookies. Se hacen dos por corrida:

  GET https://servicios.senamhi.gob.pe/api/citizens/summary/forecasts/national    (~233 KB)
  {"status": true, "message": null, "trace": null, "data": [zona, ...]}
  zona: {"zoneCode": "0011", "zoneName": "CAJAMARCA", "latitude": -7.1621, "longitude": -78.5109,
         "departmentCode": "06", "provinceCode": "01", "days": [día, ...]}
  día:  {"date": "2026-12-18", "label": "Dic 18", "iconCode": "006", "description": "Cielo con
         nubes dispersas variando a cielo nublado parcial durante el día con tendencia a lluvia
         ligera.", "minTemperature": "11", "maxTemperature": "25", "temperatureUnit": "°C"}

  GET https://servicios.senamhi.gob.pe/api/citizens/summary?latitude=-7.1621&longitude=-78.5109  (~1 KB)
  {"status": true, "data": {"todayWeatherForecast": {"id": "037|SENA|2026-12-17|N|1|0011",
   "date": "Dic 18", ...}, "nextDaysWeatherForecast": [{"id": "037|SENA|2026-12-17|N|2|0011", ...}]}}
  El testigo: los días de la zona de ese punto (0011 CAJAMARCA) con la emisión en el id.

Verificado el 18-12-2026 (19:09 y 20:03, hora de Perú): 277 zonas (17 en Cajamarca), las mismas
localidades de la página vieja, cada una con un zoneCode distinto. departmentCode + '-' + zoneCode
es el código de siempre ('06-0011'): las 277 están en backend/data/localidades_senamhi.json (236
con punto y 41 en 'sin_ubicar'), y zoneName + ' - ' + el departamento (DEPARTAMENTOS, escrito como
en la página vieja) da el mismo nombre_senamhi en las 277 ('CAJAMARCA - CAJAMARCA'). Texto, ícono
(los mismos iconNNN.png) y temperaturas son los de la página de detalle vieja
(?p=pronostico-detalle&dp=06&localidad=0011, que todavía responde y es la que enlaza la vista
pronostico_vigente; no hay una página por localidad en el sitio nuevo). Las fechas vienen en ISO,
ya en hora de Perú. La API no devuelve los días pasados (hoy sí): las 17 zonas de Loreto traían
solo el 18 y el 19, de una emisión que cubría también el 17. Las variantes /department/{dp} y
/province/{dp}/{prov} traen lo mismo, en partes.

Emisión: la API del país no la trae, ni la muestra el observatorio (revisados sus chunks JS el
18-12-2026). Solo está en el id interno de /citizens/summary (un punto por llamada):
'037|SENA|2026-12-17|N|1|0011' = oficina, fecha de emisión, día 1 a H después de ella y zona.
Cada emisión cubre los H días siguientes y la API descarta los pasados, nunca los últimos: la
emisión de una localidad es su último día menos H. H se lee del testigo (su número de día más
alto; una llamada de ~1 KB a URL_TESTIGO por corrida), no se supone: fue 3 en todo lo observado
(la página vieja el 22-09 y el 20-10, la API el 17 y el 18-12), pero la documentación del
proyecto hablaba de "3 a 5 días". El testigo se cree solo si cada id dice la fecha de su
etiqueta ('Dic 18' = emisión + día), si todos son de una emisión y una zona, si H va de 1 a
MAX_HORIZONTE y si la emisión no es posterior a hoy. Si su zona no termina en la API del país el
día emisión + H (el cambio de emisión de la noche llegó a una antes que a la otra) se anota en
`problemas` y se usa igual su H. Si el testigo no responde o no se entiende, H = HORIZONTE (3) y
se anota: un horizonte más largo se ve entonces solo el día de la emisión (días después de
hoy + 3: la corrida falla); los días siguientes la emisión saldría 1 o 2 días tarde.
El 18-12-2026 eso dio el 17-12 en 260 zonas y el 16-12 en las 17 de Loreto, lo mismo que los ids
(Cajamarca '037|SENA|2026-12-17|N|1|0011', Iquitos '042|SENA|2026-12-16|N|2|0021').
Pronostico.emision, la que va a la BD y a la web ("Emitido el ..."), es la más repetida entre las
localidades (si empatan, la más reciente): solo una fecha, sin hora, como el "Emisión: martes, 22
de septiembre del 2026" de la página vieja, que también se aplicaba a las localidades atrasadas.
SENAMHI emite una vez por día hábil, de noche.

Coordenadas: latitude/longitude son el punto de SENAMHI para la zona; van en Localidad.lat/lon si
caen en el recuadro del Perú (si no, None). Frente al catálogo revisado: mediana 0,6 km, 233 de
236 a menos de 10 km y 3 a más de 20 (Bagua Grande y Encañada mal puestas en la API; La Joya, en
el pueblo y no en la estación). La tarea no los usa: solo muestra puntos revisados (catálogo).

Íconos: los mismos códigos de la leyenda vieja (backend/ingesta/lectura_pronostico.py) más el 021,
que acompaña "incremento de temperatura diurna" (57 de 63 días el 18-12-2026) y no suma ni quita
lluvia. Lo que el ícono agrega al texto ese día: "puede llover" en 10 días cuyo texto no habla de
lluvia (006 y 008) y "puede haber tormenta" en 14 con texto de solo lluvia (010 y 011).

Una respuesta cambiada no se lee como "sin pronóstico": falla (ValueError) si no es JSON, si
status no es true o data no es una lista; si trae menos de MIN_LOCALIDADES o más de
MAX_LOCALIDADES zonas; si más del MAX_PROBLEMAS de las zonas no se entendió; si más del
MAX_PROBLEMAS de los días leídos vienen sin texto, sin ícono, sin máxima o sin mínima (un cambio
de forma, no un hueco), o si ninguna zona trae días desde hoy (la pista "¿SENAMHI no publicó?":
pasa cuando no emite en más días de los que cubre su emisión, como el lunes de un fin de semana
largo; no hay nada que escribir y la corrida falla a propósito hasta la emisión siguiente). Las
zonas sin días se anotan pero no cuentan como problema ni contra el mínimo: son oficinas atrasadas
y las demás se guardan igual.

Lo que no se entiende va a `problemas` y se descarta solo eso, para que en la BD quede lo que ya
había: una zona ilegible (departamento, código o nombre) o repetida (queda la primera); un día
con la fecha ilegible, repetida o fuera de hoy - DIAS_ANTES a hoy + H (ninguna emisión de hasta
hoy llega más lejos); un día sin alguna de las claves de CLAVES_DIA, con otra unidad que °C, o
con un valor ilegible: ícono que no es de 3 cifras, temperatura con cifras que no es un número
('25°C'), texto que no es texto. Vacío (null, '' o, en una temperatura, un texto sin cifras como
'--') es "sin dato" y se acepta. Temperaturas fuera de TEMP_MIN a TEMP_MAX, o una mínima mayor
que la máxima, van como None. Si falta temperatureUnit se supone °C (SENAMHI no usa otra).

Licencia: la de SENAMHI (ATRIBUCION en backend/connectors/senamhi_avisos.py). El texto se guarda
literal; el ícono y el resumen de SIFEC se rotulan "basados en SENAMHI". robots.txt (18-12-2026):
servicios.senamhi.gob.pe no tiene (404, sin restricciones) y el del observatorio dice
"Allow: /"; el observatorio ofrece sus "APIs REST" para conectarlas desde Python o una web.
"""
from __future__ import annotations

import html
import http.client
import json
import math
import re
from collections import Counter
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta

from . import _http
from .senamhi import HORA_PERU

URL_API = "https://servicios.senamhi.gob.pe/api/citizens/summary/forecasts/national"
# El testigo: el resumen del punto de la zona 0011 (CAJAMARCA) según la misma API.
URL_TESTIGO = "https://servicios.senamhi.gob.pe/api/citizens/summary?latitude=-7.1621&longitude=-78.5109"
# La página pública del sitio nuevo (todo el país; no hay una por localidad): el enlace para cuando
# la de detalle vieja deje de responder.
URL_PAGINA = "https://observatorio.senamhi.gob.pe/investigadores/tiempo/pronosticos"
MAX_JSON_BYTES = 5 * 1024 * 1024   # hoy 233 KB
MAX_TESTIGO_BYTES = 256 * 1024     # hoy 1 KB
INTENTOS_TESTIGO = 2
MIN_LOCALIDADES, MAX_LOCALIDADES, MAX_PROBLEMAS, MAX_TEXTO = 200, 400, 0.10, 600
TEMP_MIN, TEMP_MAX = -30, 50       # °C; fuera de esto es un error de tipeo y va como None
HORIZONTE = 3                      # días que cubre cada emisión si el testigo no responde
MAX_HORIZONTE = 7                  # un testigo con más días no se cree (la página vieja aceptaba hasta 7)
DIAS_ANTES = 7                     # un día vale si cae entre hoy - DIAS_ANTES y hoy + el horizonte
# Las claves que todo día debe traer (temperatureUnit no: si falta, °C).
CLAVES_DIA = ("date", "description", "iconCode", "maxTemperature", "minTemperature")
# Recuadro del Perú (el mismo de backend/ingesta/pronostico.py y del check de report.geom).
LAT_MIN, LAT_MAX, LON_MIN, LON_MAX = -18.5, 0.2, -81.5, -68.5

# departmentCode (ubigeo del INEI) -> el departamento como lo escribía la página vieja (y el catálogo).
DEPARTAMENTOS = {
    "01": "AMAZONAS", "02": "ANCASH", "03": "APURIMAC", "04": "AREQUIPA", "05": "AYACUCHO",
    "06": "CAJAMARCA", "07": "CALLAO", "08": "CUSCO", "09": "HUANCAVELICA", "10": "HUANUCO",
    "11": "ICA", "12": "JUNIN", "13": "LA LIBERTAD", "14": "LAMBAYEQUE", "15": "LIMA",
    "16": "LORETO", "17": "MADRE DE DIOS", "18": "MOQUEGUA", "19": "PASCO", "20": "PIURA",
    "21": "PUNO", "22": "SAN MARTIN", "23": "TACNA", "24": "TUMBES", "25": "UCAYALI",
}
# Etiqueta de un día en el testigo ('Dic 18'): mes abreviado.
MESES_CORTOS = {"ENE": 1, "FEB": 2, "MAR": 3, "ABR": 4, "MAY": 5, "JUN": 6, "JUL": 7, "AGO": 8,
                "SEP": 9, "SET": 9, "OCT": 10, "NOV": 11, "DIC": 12}

# re.ASCII: un dígito es 0-9 (el check de la BD, '^\d{3}$', no acepta otros).
_FECHA = re.compile(r"\d{4}-\d{2}-\d{2}", re.ASCII)
_ICONO = re.compile(r"\d{3}", re.ASCII)
_ZONA = re.compile(r"\d{4}", re.ASCII)
_CIFRA = re.compile(r"\d", re.ASCII)
_NUMERO = re.compile(r"-?\d{1,3}(?:[.,]\d+)?", re.ASCII)   # hasta 3 cifras: un '100' se descarta por rango
_ID = re.compile(r"[^|]*\|[^|]*\|(\d{4}-\d{2}-\d{2})\|[^|]*\|(\d{1,2})\|(\d{4})", re.ASCII)
_ETIQUETA = re.compile(r"\s*([A-Za-z]{3})[A-Za-z]*\.?\s*(\d{1,2})\s*", re.ASCII)


@dataclass
class Dia:
    fecha: date            # día pronosticado (hora de Perú)
    icono: str | None      # '006': el ícono que eligió el pronosticador (None si vino vacío)
    tmax: int | None
    tmin: int | None
    texto: str             # literal (recortado a MAX_TEXTO)


@dataclass
class Localidad:
    dp: str                # '06'
    localidad: str         # '0011'
    nombre_senamhi: str    # 'CAJAMARCA - CAJAMARCA'
    dias: list[Dia] = field(default_factory=list)
    lat: float | None = None   # el punto de SENAMHI para la zona (None si no trae uno en el Perú)
    lon: float | None = None

    @property
    def codigo(self) -> str:
        """'06-0011': la clave de la localidad (la de la página vieja y del catálogo)."""
        return f"{self.dp}-{self.localidad}"


@dataclass
class Pronostico:
    emision: date
    localidades: list[Localidad]
    problemas: list[str] = field(default_factory=list)   # zonas o días que no se entendieron
    horizonte: int = HORIZONTE   # días por emisión con que se dedujo la emisión (el del testigo)


@dataclass
class Testigo:
    """Lo que dicen los ids de /citizens/summary en un punto: 'oficina|SENA|emisión|N|día|zona'."""
    zona: str          # '0011' (zoneCode)
    emision: date      # la emisión de la que vienen sus días
    horizonte: int     # su número de día más alto: los días que cubre esa emisión


class _Ilegible(ValueError):
    """Un valor que vino pero no se puede leer (no es "sin dato")."""


def decodificar(b: bytes) -> str:
    """La API responde en UTF-8 (lo exige JSON). Un byte dañado se reemplaza por U+FFFD y parsear lo anota."""
    return b.decode("utf-8", "replace")


def _texto(t) -> str:
    return re.sub(r"\s+", " ", html.unescape(t)).strip() if isinstance(t, str) else ""


def _corto(v) -> str:
    """repr de un valor para un problema, recortado (el latido guarda líneas cortas)."""
    r = repr(v)
    return r if len(r) <= 40 else r[:37] + "..."


def _fecha(t) -> date | None:
    """'2026-12-18' -> date; None si no es una fecha ISO que exista."""
    if not (isinstance(t, str) and _FECHA.fullmatch(t)):
        return None
    try:
        return date.fromisoformat(t)
    except ValueError:   # '2026-02-30'
        return None


def _numero(v) -> float | None:
    """21, 21.6, '21', '-3', '21,6' -> float; None si no es un número finito."""
    if isinstance(v, bool):
        return None
    if isinstance(v, str):
        v = v.strip()
        if not _NUMERO.fullmatch(v):
            return None
        v = v.replace(",", ".")
    try:
        v = float(v)
    except (TypeError, ValueError):
        return None
    return v if math.isfinite(v) else None


def _temperatura(v) -> int | None:
    """
    '21' -> 21 (con decimales, al entero más cercano). Sin dato (null, '' o un texto sin cifras
    como '--') o fuera de rango -> None. Ilegible ('25°C', '1e1', un objeto) -> _Ilegible.
    """
    if v is None or (isinstance(v, str) and not _CIFRA.search(v)):
        return None
    n = _numero(v)
    if n is None:
        raise _Ilegible
    t = math.floor(n + 0.5)
    return t if TEMP_MIN <= t <= TEMP_MAX else None


def _icono(v) -> str | None:
    """'006' -> '006'; sin dato (null o '') -> None; otra cosa (6, '6', 'icon006.png') -> _Ilegible."""
    if v is None or v == "":
        return None
    if isinstance(v, str) and _ICONO.fullmatch(v):
        return v
    raise _Ilegible


def _descripcion(v) -> str:
    """El texto del día, recortado; null -> ''; algo que no es texto -> _Ilegible."""
    if v is None:
        return ""
    if isinstance(v, str):
        return _texto(v)[:MAX_TEXTO]
    raise _Ilegible


def _celsius(unidad) -> bool:
    """'°C' (o 'ºC', 'C'). Sin unidad también: SENAMHI no usa otra."""
    return unidad in (None, "") or (isinstance(unidad, str) and unidad.strip().lstrip("°º").upper() == "C")


def _punto(zona: dict) -> tuple[float | None, float | None]:
    """latitude/longitude de la zona si caen en el recuadro del Perú; si no, (None, None)."""
    lat, lon = _numero(zona.get("latitude")), _numero(zona.get("longitude"))
    if lat is None or lon is None or not (LAT_MIN <= lat <= LAT_MAX and LON_MIN <= lon <= LON_MAX):
        return None, None
    return lat, lon


_LECTORES = (("iconCode", _icono), ("maxTemperature", _temperatura), ("minTemperature", _temperatura),
             ("description", _descripcion))


def _dias(crudos, hoy: date, horizonte: int) -> tuple[list[Dia], list[str]]:
    """Días legibles de una zona (por fecha) y lo que no se entendió de ellos (esos se descartan)."""
    if not isinstance(crudos, list):
        return [], [f"'days' es {type(crudos).__name__}, no una lista"]
    dias: list[Dia] = []
    malos: list[str] = []
    desde, hasta = hoy - timedelta(days=DIAS_ANTES), hoy + timedelta(days=horizonte)
    for d in crudos:
        if not isinstance(d, dict):
            malos.append(f"un día es {type(d).__name__}")
            continue
        f = _fecha(d.get("date"))
        if f is None:
            malos.append(f"fecha ilegible {_corto(d.get('date'))}")
            continue
        if not desde <= f <= hasta:
            malos.append(f"fecha {f.isoformat()} fuera de {desde.isoformat()} a {hasta.isoformat()}")
            continue
        if any(x.fecha == f for x in dias):
            malos.append(f"día {f.isoformat()} repetido (queda el primero)")
            continue
        faltan = [k for k in CLAVES_DIA if k not in d]
        if faltan:
            malos.append(f"{f.isoformat()}: sin {', '.join(faltan)}")
            continue
        if not _celsius(d.get("temperatureUnit")):
            malos.append(f"{f.isoformat()}: temperaturas en {_corto(d.get('temperatureUnit'))}")
            continue
        leidos, ilegibles = {}, []
        for clave, leer in _LECTORES:
            try:
                leidos[clave] = leer(d[clave])
            except _Ilegible:
                ilegibles.append(f"{clave}={_corto(d[clave])}")
        if ilegibles:
            malos.append(f"{f.isoformat()}: ilegible {', '.join(ilegibles)}")
            continue
        tmax, tmin = leidos["maxTemperature"], leidos["minTemperature"]
        if tmax is not None and tmin is not None and tmin > tmax:   # no se sabe cuál está mal
            tmax = tmin = None
        dias.append(Dia(fecha=f, icono=leidos["iconCode"], tmax=tmax, tmin=tmin, texto=leidos["description"]))
    return sorted(dias, key=lambda x: x.fecha), malos


def emision_localidad(loc: Localidad, horizonte: int = HORIZONTE) -> date:
    """La emisión de la que vienen los días de una localidad: su último día menos el horizonte."""
    return max(d.fecha for d in loc.dias) - timedelta(days=horizonte)


def _etiqueta(t) -> tuple[int, int] | None:
    """'Dic 18' -> (12, 18) (mes, día); None si no se entiende."""
    m = _ETIQUETA.fullmatch(t) if isinstance(t, str) else None
    mes = MESES_CORTOS.get(m.group(1).upper()) if m else None
    return (mes, int(m.group(2))) if mes else None


def leer_testigo(datos: bytes | str, hoy: date) -> Testigo:
    """
    Zona, emisión y horizonte de la respuesta de URL_TESTIGO. Falla (ValueError) si no se entiende:
    no es JSON, status no es true, no trae días, un id ilegible, ids de varias emisiones o zonas,
    un día cuya etiqueta ('Dic 18') no es la emisión más su número (el id ya no diría la emisión),
    un horizonte fuera de 1 a MAX_HORIZONTE o una emisión posterior a hoy.
    """
    if isinstance(datos, (bytes, bytearray)):
        datos = decodificar(bytes(datos))
    try:
        cuerpo = json.loads(datos)
    except ValueError as e:
        raise ValueError(f"no es JSON ({e})") from None
    resumen = cuerpo.get("data") if isinstance(cuerpo, dict) and cuerpo.get("status") is True else None
    if not isinstance(resumen, dict):
        estado = cuerpo.get("status") if isinstance(cuerpo, dict) else type(cuerpo).__name__
        raise ValueError(f"status={estado!r} o 'data' no es un objeto")
    de_hoy, siguientes = resumen.get("todayWeatherForecast"), resumen.get("nextDaysWeatherForecast")
    if not isinstance(siguientes, list):
        raise ValueError(f"'nextDaysWeatherForecast' es {type(siguientes).__name__}, no una lista")
    dias = ([de_hoy] if de_hoy is not None else []) + siguientes
    if not dias:
        raise ValueError("no trae días")
    vistos: set[tuple[date, str]] = set()
    numeros: list[int] = []
    for d in dias:
        ident = d.get("id") if isinstance(d, dict) else None
        m = _ID.fullmatch(ident) if isinstance(ident, str) else None
        emision = _fecha(m.group(1)) if m else None
        if emision is None or int(m.group(2)) < 1:
            raise ValueError(f"id ilegible {_corto(ident)}")
        n = int(m.group(2))
        dia = emision + timedelta(days=n)
        if _etiqueta(d.get("date")) != (dia.month, dia.day):
            raise ValueError(f"el id {ident!r} dice {dia.isoformat()} y la etiqueta {_corto(d.get('date'))}")
        vistos.add((emision, m.group(3)))
        numeros.append(n)
    if len(vistos) != 1:
        raise ValueError("ids de varias emisiones o zonas: "
                         + ", ".join(f"{e.isoformat()} {z}" for e, z in sorted(vistos)))
    [(emision, zona)] = vistos
    horizonte = max(numeros)
    if not 1 <= horizonte <= MAX_HORIZONTE:
        raise ValueError(f"horizonte de {horizonte} días (se esperan de 1 a {MAX_HORIZONTE})")
    if emision > hoy:
        raise ValueError(f"emisión {emision.isoformat()} posterior a hoy ({hoy.isoformat()})")
    return Testigo(zona=zona, emision=emision, horizonte=horizonte)


def parsear(datos: bytes | str, hoy: date, testigo: Testigo | None = None) -> Pronostico:
    """
    Localidades y días de la respuesta de URL_API (bytes tal como llegan, o ya como texto). `hoy`
    es la fecha de Perú; `testigo` (leer_testigo), de dónde sale el horizonte (sin él, HORIZONTE).
    Falla (ValueError) según el docstring del módulo; lo que no se entiende va a `problemas`.
    """
    problemas: list[str] = []
    if isinstance(datos, (bytes, bytearray)):
        datos = decodificar(bytes(datos))
        if "\ufffd" in datos:   # va primero: el latido guarda solo los primeros problemas
            problemas.append(f"la respuesta trae {datos.count(chr(0xFFFD))} caracteres ilegibles "
                             "(se reemplazaron por U+FFFD)")
    globales = len(problemas)   # aquí va también lo del testigo
    try:
        cuerpo = json.loads(datos)
    except ValueError as e:
        raise ValueError(f"La API del pronóstico de SENAMHI no devolvió JSON legible ({e})") from None
    if not isinstance(cuerpo, dict) or cuerpo.get("status") is not True:
        estado = cuerpo.get("status") if isinstance(cuerpo, dict) else type(cuerpo).__name__
        mensaje = cuerpo.get("message") if isinstance(cuerpo, dict) else None
        raise ValueError(f"La API del pronóstico de SENAMHI respondió status={estado!r} (message={mensaje!r})")
    zonas = cuerpo.get("data")
    if not isinstance(zonas, list):
        raise ValueError(f"La API del pronóstico de SENAMHI cambió: 'data' es {type(zonas).__name__}, "
                         "no una lista de zonas")
    if not MIN_LOCALIDADES <= len(zonas) <= MAX_LOCALIDADES:
        raise ValueError(f"La API del pronóstico de SENAMHI trae {len(zonas)} zonas "
                         f"(se esperan de {MIN_LOCALIDADES} a {MAX_LOCALIDADES})")
    horizonte = testigo.horizonte if testigo else HORIZONTE

    localidades: list[Localidad] = []
    sin_dias: list[str] = []
    con_problemas = 0
    vistas: set[str] = set()
    for i, zona in enumerate(zonas, 1):
        if not isinstance(zona, dict):
            problemas.append(f"zona {i}: es {type(zona).__name__}, no un objeto")
            con_problemas += 1
            continue
        dp, cod, nombre = zona.get("departmentCode"), zona.get("zoneCode"), _texto(zona.get("zoneName"))
        if not (isinstance(dp, str) and dp in DEPARTAMENTOS and isinstance(cod, str) and _ZONA.fullmatch(cod)
                and nombre):
            problemas.append(f"zona {i}: departamento, código o nombre ilegible (departmentCode={_corto(dp)}, "
                             f"zoneCode={_corto(cod)}, zoneName={_corto(zona.get('zoneName'))})")
            con_problemas += 1
            continue
        loc = Localidad(dp=dp, localidad=cod, nombre_senamhi=f"{nombre} - {DEPARTAMENTOS[dp]}")
        quien = f"{loc.codigo} {loc.nombre_senamhi}"
        if loc.codigo in vistas:
            problemas.append(f"{quien}: repetida en la respuesta (queda la primera)")
            con_problemas += 1
            continue
        vistas.add(loc.codigo)
        loc.lat, loc.lon = _punto(zona)
        loc.dias, malos = _dias(zona.get("days"), hoy, horizonte)
        if malos:
            problemas.append(f"{quien}: {'; '.join(malos)}")
            con_problemas += 1
        if loc.dias:
            localidades.append(loc)
        elif not malos:   # la API ya descartó todos sus días (SENAMHI no la renovó)
            sin_dias.append(loc.codigo)
    if sin_dias:
        problemas.append(f"{len(sin_dias)} zonas sin días desde hoy: {', '.join(sin_dias[:10])}"
                         + (" ..." if len(sin_dias) > 10 else ""))

    if con_problemas > MAX_PROBLEMAS * len(zonas):
        raise ValueError(f"La API del pronóstico de SENAMHI cambió: {con_problemas} de {len(zonas)} zonas "
                         f"no se entienden ({'; '.join(problemas[globales:globales + 3])})")
    dias = [d for loc in localidades for d in loc.dias]
    for que, vacio in (("texto", lambda d: not d.texto), ("ícono", lambda d: d.icono is None),
                       ("máxima", lambda d: d.tmax is None), ("mínima", lambda d: d.tmin is None)):
        n = sum(1 for d in dias if vacio(d))
        if n > MAX_PROBLEMAS * len(dias):
            raise ValueError(f"La API del pronóstico de SENAMHI cambió: {n} de {len(dias)} días vienen sin {que}")
    if not localidades:
        detalle = f" ({'; '.join(problemas[globales:globales + 3])})" if con_problemas else ""
        raise ValueError(f"La API del pronóstico de SENAMHI no trae días desde hoy ({hoy.isoformat()}) en "
                         f"ninguna de sus {len(zonas)} zonas: ¿SENAMHI no publicó?{detalle}")

    if testigo is not None:   # verificación: la zona del testigo termina en su emisión + su horizonte
        loc = next((x for x in localidades if x.localidad == testigo.zona), None)
        if loc is None:
            nota = (f"la zona {testigo.zona} del testigo no trae días en la API del país: la emisión no se "
                    "pudo verificar")
        elif emision_localidad(loc, horizonte) != testigo.emision:
            nota = (f"{loc.codigo} {loc.nombre_senamhi}: la API del país llega al "
                    f"{max(d.fecha for d in loc.dias).isoformat()} y el testigo dice emisión "
                    f"{testigo.emision.isoformat()} con {horizonte} días: no coinciden (¿cambio de emisión a medias?)")
        else:
            nota = None
        if nota:
            problemas.insert(globales, nota)
    # la más repetida entre las localidades; si empatan, la más reciente
    conteo = Counter(emision_localidad(loc, horizonte) for loc in localidades)
    emision = max(conteo, key=lambda f: (conteo[f], f))
    return Pronostico(emision=emision, localidades=localidades, problemas=problemas, horizonte=horizonte)


def pronostico_pais(hoy: date | None = None) -> Pronostico:
    """
    Pronóstico de todas las localidades del país (un JSON de ~233 KB), con el horizonte del testigo
    (~1 KB). Si el testigo falla se sigue con HORIZONTE y se anota primero en `problemas`.
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    datos = _http.con_reintentos(_http.get_bytes, URL_API, MAX_JSON_BYTES)
    testigo, nota = None, None
    # dos intentos y no tres: es opcional, y la tarea tiene 300 s (cada intento puede tardar 40: 10 para
    # conectar y 30 para leer)
    try:
        testigo = leer_testigo(_http.con_reintentos(_http.get_bytes, URL_TESTIGO, MAX_TESTIGO_BYTES,
                                                    intentos=INTENTOS_TESTIGO), hoy)
    except (OSError, ValueError, http.client.HTTPException) as e:   # red, HTTP 4xx/5xx o respuesta rara
        nota = (f"testigo (/citizens/summary) ilegible: {type(e).__name__}: {e}; la emisión se deduce con "
                f"{HORIZONTE} días por emisión, sin verificar")
    pron = parsear(datos, hoy, testigo)
    if nota:
        pron.problemas.insert(0, nota)
    return pron
