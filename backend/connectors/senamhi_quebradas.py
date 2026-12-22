"""
Conector SENAMHI — aviso de corto plazo ante posible activación de quebradas (huaicos).

El aviso sale una vez al día: su número es el día del año (el del 21-12-2026 es el 355) y rige desde
las 13:00 de Lima de su fecha hasta las 13:00 del día siguiente. La capa WFS
g_acti_quebrada:view_av_activ_qdra de la GeoServer de IDESEP (GeoJSON, sin key; le responde también al
worker de Railway) tiene solo el último: SENAMHI la cambia por la del día nuevo entre las ~11:15 y las
~13:50 de Lima. Una respuesta vacía cerca de esa hora no es calma.

Pedidos (WFS 1.0.0, outputFormat=application/json):
  sondeo   propertyName=nivel,fecha&maxFeatures=1: ~220 bytes con la fecha de la capa y totalFeatures,
           que con maxFeatures es el total de la capa (673 el 21-12-2026), no lo que trae la respuesta.
  nivel    uno por nivel, con cql_filter=nivel='Nivel N' y propertyName=nivel,fecha,nombdep,nombprov,
           nombdist,geom, comprimido (Accept-Encoding: gzip; llega chunked, sin Content-Length). El
           21-12-2026: nivel 2, 618 polígonos y 869 kB (193 kB en gzip); nivel 3, 55 y 87 kB (17 kB);
           nivel 4, vacío (71 bytes). El día más cargado del año (01-12-2026): 14 945 polígonos, ~31 MB;
           el nivel 3, 7194 y 12,7 MB. La GeoServer entrega hasta 50 000 por pedido (CountDefault).
  control  g_prono_pp_24h:view_aviso24h (el aviso de lluvia de 24 h) con propertyName=nivel,fecha y
           maxFeatures=1: siempre trae algún nivel, y su fecha dice qué día publicó SENAMHI. Con eso
           una capa de quebradas vacía se lee como "el aviso de hoy no marcó zonas" solo si el de lluvia
           de hoy ya salió; si no, es una capa sin renovar o una falla, nunca calma.

Niveles: 'Nivel 2' amarillo, 'Nivel 3' naranja, 'Nivel 4' rojo. El 'Nivel 1' (sin aviso) no viene:
uno que llegue, o cualquier otro valor, hace fallar la lectura (la suma de los niveles no cuadra con el
total de la capa).

Trampas verificadas (21-12-2026, y los avisos del 19-08 al 21-12-2026 de la API del Observatorio):
  - 'fecha' llega como '2026-12-21Z'. Los polígonos, en lon, lat (EPSG:4326), MultiPolygon de 8
    decimales.
  - El id de cada polígono (fid) cambia en cada pedido: para saber si la capa cambió se compara
    (fecha, totalFeatures).
  - Los nombres vienen en mayúsculas, sin tildes ('HUAMALIES'), a veces cortados ('SANTA CRUZ DE
    TOLED') y sin ubigeo. nombre_lugar los deja legibles sin inventar tildes.
  - La capa trae también 'descripcion' (el texto del nivel; el del nivel 3 está mal) y 'respons'
    (quien elaboró el aviso). No se piden: los textos de cada nivel son de la web y la app, y el
    nombre de una persona no se guarda.
  - Un error de la GeoServer llega con HTTP 200 y XML (ServiceExceptionReport).
  - totalFeatures mayor que los elementos: respuesta recortada.

Términos de uso: la leyenda literal de SENAMHI (ATRIBUCION, de senamhi_avisos).
"""
from __future__ import annotations

import json
import math
import unicodedata
import urllib.parse
from datetime import date, datetime, timedelta
from typing import NamedTuple

from . import _http
from .senamhi import HORA_PERU
from .senamhi_avisos import CAPA_24H, GEOSERVER, HORA_INICIO_24H, MAX_LIVIANO_BYTES, WFS_24H, _fecha

WFS_QUEBRADAS = f"{GEOSERVER}/g_acti_quebrada/ows"
CAPA = "g_acti_quebrada:view_av_activ_qdra"
NIVELES = (2, 3, 4)
NIVEL_COLOR = {2: "amarillo", 3: "naranja", 4: "rojo"}
CAMPOS = "nivel,fecha,nombdep,nombprov,nombdist,geom"
MAX_NIVEL_BYTES = 40 * 1024 * 1024   # el nivel más pesado del año: 12,7 MB (toda la capa, ~31 MB)
INTENTOS = 2                         # colgado, cada pedido cuesta hasta peor_s(2) = 82 s
# El Perú con margen: un punto afuera es un polígono que no es de este aviso (o lon y lat cruzadas).
_LON = (-84.0, -66.0)
_LAT = (-20.0, 2.0)
_NIVEL = {f"Nivel {n}": n for n in NIVELES}
_MINUSCULAS = frozenset({"de", "del", "la", "las", "los", "y", "e"})


class Sondeo(NamedTuple):
    total: int              # polígonos de toda la capa
    fecha: date | None      # la de la capa; None si está vacía


class Poligono(NamedTuple):
    nivel: int
    departamento: str       # nombre_lugar; '' si no vino
    provincia: str
    distrito: str
    geometria: str          # GeoJSON compacto (Polygon o MultiPolygon), tal cual llegó


class Nivel(NamedTuple):
    nivel: int
    total: int                    # polígonos de ese nivel en la capa
    poligonos: list[Poligono]     # los que se pueden usar
    descartados: dict[str, int]   # motivo -> polígonos que no se pudieron usar
    sin_nombre: int               # polígonos usados a los que les falta algún nombre


class CapaEnCambio(ValueError):
    """La capa cambió entre un pedido y otro (SENAMHI la está renovando): se lee de nuevo en otra corrida."""


def vigencia(fecha: date) -> tuple[datetime, datetime]:
    """(inicio, fin) del aviso de esa fecha: de las 13:00 de Lima de ese día a las 13:00 del siguiente."""
    inicio = datetime.combine(fecha, HORA_INICIO_24H, tzinfo=HORA_PERU)
    return inicio, inicio + timedelta(days=1)


def nivel_de(valor) -> int | None:
    """'Nivel 3' -> 3; None si no es exactamente 'Nivel 2', 'Nivel 3' o 'Nivel 4'."""
    return _NIVEL.get(valor) if isinstance(valor, str) else None


def nombre_lugar(crudo) -> str | None:
    """
    Nombre de departamento, provincia o distrito de la capa, legible: 'SAN ANDRES DE TUPICOCHA' ->
    'San Andres de Tupicocha'; 'JOSE CRESPO Y CASTILLO' -> 'Jose Crespo y Castillo'; espacios de más
    fuera. Las tildes que no trae no se inventan y un nombre cortado queda cortado ('Santa Cruz de
    Toled'). None si viene vacío o no es texto.
    """
    if not isinstance(crudo, str):
        return None
    palabras = unicodedata.normalize("NFC", crudo).lower().split()
    if not palabras:
        return None
    return " ".join(p if i and p in _MINUSCULAS else p.title() for i, p in enumerate(palabras))


def _url(base: str, capa: str, **extra) -> str:
    params = {"service": "WFS", "version": "1.0.0", "request": "GetFeature", "typeName": capa, **extra,
              "outputFormat": "application/json"}
    return base + "?" + urllib.parse.urlencode(params)


def url_sondeo() -> str:
    return _url(WFS_QUEBRADAS, CAPA, propertyName="nivel,fecha", maxFeatures=1)


def url_nivel(nivel: int) -> str:
    return _url(WFS_QUEBRADAS, CAPA, propertyName=CAMPOS, cql_filter=f"nivel='Nivel {nivel}'")


def url_control() -> str:
    return _url(WFS_24H, CAPA_24H, propertyName="nivel,fecha", maxFeatures=1)


def _coleccion(datos: bytes, que: str) -> dict:
    """La FeatureCollection de una respuesta, con su totalFeatures entero; ValueError si no lo es."""
    try:
        fc = json.loads(datos.decode("utf-8"))
    except ValueError as e:   # excepción XML de la GeoServer (llega con HTTP 200) o bytes que no son UTF-8
        raise ValueError(f"GeoServer {que}: la respuesta no es JSON ({datos[:200]!r})") from e
    if not isinstance(fc, dict) or fc.get("type") != "FeatureCollection" or not isinstance(fc.get("features"), list):
        raise ValueError(f"GeoServer {que}: la respuesta no es una FeatureCollection")
    total = fc.get("totalFeatures")
    if type(total) is not int or total < 0:
        raise ValueError(f"GeoServer {que}: totalFeatures no es un entero ({total!r})")
    return fc


def _propiedades(feature, que: str) -> dict:
    props = feature.get("properties") if isinstance(feature, dict) else None
    if not isinstance(props, dict):
        raise ValueError(f"GeoServer {que}: un elemento sin properties")
    return props


def _fecha_de(props: dict, que: str) -> date:
    fecha = _fecha(props.get("fecha"))
    if fecha is None:
        raise ValueError(f"GeoServer {que}: fecha que no se entiende ({props.get('fecha')!r})")
    return fecha


def parse_sondeo(datos: bytes) -> Sondeo:
    """Respuesta de url_sondeo() -> Sondeo; ValueError si no tiene la forma de siempre."""
    que = "quebradas (sondeo)"
    fc = _coleccion(datos, que)
    total, features = fc["totalFeatures"], fc["features"]
    if total == 0:
        if features:
            raise ValueError(f"GeoServer {que}: totalFeatures 0 con {len(features)} elementos")
        return Sondeo(0, None)
    if not features:
        raise ValueError(f"GeoServer {que}: totalFeatures {total} sin ningún elemento")
    props = _propiedades(features[0], que)
    if nivel_de(props.get("nivel")) is None:
        raise ValueError(f"GeoServer {que}: nivel desconocido ({props.get('nivel')!r})")
    return Sondeo(total, _fecha_de(props, que))


def parse_control(datos: bytes) -> date:
    """Respuesta de url_control() -> la fecha del aviso de lluvia de 24 h; ValueError si no se puede."""
    que = "aviso de 24 h (control)"
    fc = _coleccion(datos, que)
    if not fc["features"]:
        raise ValueError(f"GeoServer {que}: la capa vino vacía (siempre trae algún nivel)")
    return _fecha_de(_propiedades(fc["features"][0], que), que)


def _es_numero(valor) -> bool:
    return isinstance(valor, (int, float)) and not isinstance(valor, bool) and math.isfinite(valor)


def _motivo_descarte(g) -> str | None:
    """Por qué no se puede usar una geometría; None si es un polígono con coordenadas del Perú."""
    if not isinstance(g, dict) or g.get("type") not in ("Polygon", "MultiPolygon"):
        return "sin polígono"
    poligonos = g.get("coordinates")
    if g["type"] == "Polygon":
        poligonos = [poligonos]
    if not isinstance(poligonos, list) or not poligonos:
        return "coordenadas mal formadas"
    for anillos in poligonos:
        if not isinstance(anillos, list) or not anillos:
            return "coordenadas mal formadas"
        for anillo in anillos:
            if not isinstance(anillo, list) or len(anillo) < 4:
                return "coordenadas mal formadas"
            for p in anillo:
                if not (isinstance(p, list) and len(p) >= 2 and _es_numero(p[0]) and _es_numero(p[1])):
                    return "coordenadas mal formadas"
                if not (_LON[0] <= p[0] <= _LON[1] and _LAT[0] <= p[1] <= _LAT[1]):
                    return "fuera del Perú"
    return None


def parse_nivel(datos: bytes, nivel: int, fecha: date) -> Nivel:
    """
    Respuesta de url_nivel(nivel) -> Nivel. Todos sus polígonos tienen que ser de ese nivel (si no, el
    filtro no funcionó: ValueError) y de `fecha`, la del sondeo (si no, CapaEnCambio). Un polígono sin
    geometría usable se descarta y se cuenta; uno sin nombre se guarda igual (la zona importa más).
    """
    que = f"quebradas (nivel {nivel})"
    fc = _coleccion(datos, que)
    features, total = fc["features"], fc["totalFeatures"]
    if total != len(features):
        raise ValueError(f"GeoServer {que}: trajo {len(features)} de {total} polígonos (respuesta recortada)")
    esperado = f"Nivel {nivel}"
    poligonos: list[Poligono] = []
    descartados: dict[str, int] = {}
    sin_nombre = 0
    for f in features:
        props = _propiedades(f, que)
        if props.get("nivel") != esperado:
            raise ValueError(f"GeoServer {que}: trajo un polígono de {props.get('nivel')!r} (el filtro no funcionó)")
        dia = _fecha_de(props, que)
        if dia != fecha:
            raise CapaEnCambio(f"GeoServer {que}: trae polígonos del {dia:%d-%m-%Y} y el sondeo, del {fecha:%d-%m-%Y}")
        motivo = _motivo_descarte(f.get("geometry"))
        if motivo:
            descartados[motivo] = descartados.get(motivo, 0) + 1
            continue
        nombres = [nombre_lugar(props.get(c)) for c in ("nombdep", "nombprov", "nombdist")]
        if not all(nombres):
            sin_nombre += 1
        poligonos.append(Poligono(nivel, *(n or "" for n in nombres),
                                  json.dumps(f["geometry"], separators=(",", ":"))))
    return Nivel(nivel, total, poligonos, descartados, sin_nombre)


def _pedir(url: str, max_bytes: int, comprimido: bool = False) -> bytes:
    pedir = _http.get_bytes_gzip if comprimido else _http.get_bytes
    return _http.con_reintentos(pedir, url, max_bytes, intentos=INTENTOS)


def sondeo() -> Sondeo:
    """Fecha y total de polígonos de la capa (un pedido de ~220 bytes)."""
    return parse_sondeo(_pedir(url_sondeo(), MAX_LIVIANO_BYTES))


def control() -> date:
    """Fecha del aviso de lluvia de 24 h publicado (un pedido de ~210 bytes)."""
    return parse_control(_pedir(url_control(), MAX_LIVIANO_BYTES))


def leer_nivel(nivel: int, fecha: date) -> Nivel:
    """Los polígonos de un nivel (fecha: la del sondeo)."""
    return parse_nivel(_pedir(url_nivel(nivel), MAX_NIVEL_BYTES, comprimido=True), nivel, fecha)
