"""
Departamentos del Perú: slug del endpoint ?dp= de SENAMHI -> nombre para mostrar.

Las fuentes escriben los nombres cada una a su manera ("Apurimac", "ÁNCASH",
"Madre De Dios", "LIMA METROPOLITANA"...). nombre_departamento() los lleva todos a una sola
forma, así el filtro por departamento y la zona de las alertas coinciden entre fuentes. Un
nombre que no es de ningún departamento da None (sin departamento) y se avisa una vez en el
log: antes se devolvía con mayúsculas de título ('Lima Metropolitana'), un departamento que
ningún cliente reconoce.
"""
from __future__ import annotations

import logging
import math
import re
import unicodedata

log = logging.getLogger(__name__)

# Los 24 departamentos del mapa de estaciones de SENAMHI, con SU slug (verificados
# el 22-09-2026). Un slug mal escrito no da error: SENAMHI devuelve las ~980
# estaciones del país, que quedarían todas con el departamento equivocado.
DEPARTAMENTOS = {
    "amazonas": "Amazonas",
    "ancash": "Áncash",
    "apurimac": "Apurímac",
    "arequipa": "Arequipa",
    "ayacucho": "Ayacucho",
    "cajamarca": "Cajamarca",
    "cusco": "Cusco",
    "huancavelica": "Huancavelica",
    "huanuco": "Huánuco",
    "ica": "Ica",
    "junin": "Junín",
    "la-libertad": "La Libertad",
    "lambayeque": "Lambayeque",
    "lima": "Lima",
    "loreto": "Loreto",
    "madre-de-dios": "Madre de Dios",
    "moquegua": "Moquegua",
    "pasco": "Pasco",
    "piura": "Piura",
    "puno": "Puno",
    "san-martin": "San Martín",
    "tacna": "Tacna",
    "tumbes": "Tumbes",
    "ucayali": "Ucayali",
}


def clave(texto: str) -> str:
    """'Madre De Dios' -> 'madrededios' (sin tildes, espacios, guiones ni mayúsculas)."""
    sin_tildes = unicodedata.normalize("NFKD", texto).encode("ascii", "ignore").decode()
    return re.sub(r"[^a-z]", "", sin_tildes.lower())


# Otras formas de nombrar Lima y el Callao (Lima Metropolitana y Lima Provincias son el mismo
# departamento en SIFEC: una sola zona, la del selector).
_ALIAS = {
    "LIMA METROPOLITANA": "Lima",
    "LIMA PROVINCIAS": "Lima",
    "LIMA REGION": "Lima",
    "REGION LIMA": "Lima",
    "PROV. CONST. DEL CALLAO": "Callao",
    "PROVINCIA CONSTITUCIONAL DEL CALLAO": "Callao",
}

# El Callao no tiene página propia en SENAMHI, pero ANA sí lo reporta.
_NOMBRES = {clave(n): n for n in [*DEPARTAMENTOS.values(), "Callao"]}
_NOMBRES.update({clave(alias): n for alias, n in _ALIAS.items()})

# Nombres desconocidos ya avisados en el log (clave()): uno por nombre, no uno por fila.
_DESCONOCIDOS: set[str] = set()

# Ciudad de referencia de cada zona (nombre canónico -> (ciudad, lat, lon)): la misma del selector
# de la web (frontend/src/data/cities.js) y de la app. Sirve para decidir si un aviso o una alerta
# que toca solo una parte del departamento llega a la ciudad que la gente eligió: un aviso
# provincial no vuelve EMERGENCIA todo el departamento (alerta.en_capital, titular, push).
CIUDAD_REFERENCIA: dict[str, tuple[str, float, float]] = {
    "Amazonas": ("Chachapoyas", -6.2299, -77.8688),
    "Áncash": ("Huaraz", -9.5278, -77.5278),
    "Apurímac": ("Abancay", -13.6339, -72.8814),
    "Arequipa": ("Arequipa", -16.409, -71.5375),
    "Ayacucho": ("Ayacucho", -13.1587, -74.2239),
    "Cajamarca": ("Cajamarca", -7.1617, -78.5127),
    "Callao": ("Callao", -12.0566, -77.1181),
    "Cusco": ("Cusco", -13.532, -71.9675),
    "Huancavelica": ("Huancavelica", -12.7861, -74.9736),
    "Huánuco": ("Huánuco", -9.9306, -76.2422),
    "Ica": ("Ica", -14.0678, -75.7286),
    "Junín": ("Huancayo", -12.0686, -75.2103),
    "La Libertad": ("Trujillo", -8.1091, -79.0215),
    "Lambayeque": ("Chiclayo", -6.7714, -79.8409),
    "Lima": ("Lima", -12.0464, -77.0428),
    "Loreto": ("Iquitos", -3.7491, -73.2538),
    "Madre de Dios": ("Puerto Maldonado", -12.5933, -69.1891),
    "Moquegua": ("Moquegua", -17.1934, -70.9355),
    "Pasco": ("Cerro de Pasco", -10.6828, -76.2565),
    "Piura": ("Piura", -5.1945, -80.6328),
    "Puno": ("Puno", -15.8402, -70.0219),
    "San Martín": ("Moyobamba", -6.0341, -76.9711),
    "Tacna": ("Tacna", -18.0066, -70.2463),
    "Tumbes": ("Tumbes", -3.5669, -80.4515),
    "Ucayali": ("Pucallpa", -8.3791, -74.5539),
}

# "Llega a la ciudad" (alerta.en_capital) de una alerta con punto (caudal, nivel_bajo y
# aviso_hidro: el punto de la estación): está a CIUDAD_CERCA_KM o menos de la ciudad de referencia
# de su departamento, o a CIUDAD_RIO_KM o menos y el trazo de su río (rio_cauce) pasa a RIO_CIUDAD_KM
# o menos de la ciudad. Si no llega, el titular y el push la cuentan como 'aviso' en el departamento.
CIUDAD_CERCA_KM = 25.0
CIUDAD_RIO_KM = 100.0
RIO_CIUDAD_KM = 10.0


def distancia_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Distancia sobre la esfera (haversine)."""
    p1, p2 = math.radians(lat1), math.radians(lat2)
    h = (math.sin((p2 - p1) / 2) ** 2
         + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2)
    return 2 * 6371.0088 * math.asin(math.sqrt(min(1.0, h)))


def km_a_la_ciudad(depto: str | None, lat: float | None, lon: float | None) -> float | None:
    """Km de un punto a la ciudad de referencia de `depto` (canónico); None sin punto o sin ciudad."""
    ciudad = CIUDAD_REFERENCIA.get(depto) if depto else None
    if ciudad is None or lat is None or lon is None:
        return None
    return distancia_km(lat, lon, ciudad[1], ciudad[2])


def nombre_departamento(texto: str | None) -> str | None:
    """
    Nombre canónico ('APURIMAC' -> 'Apurímac', 'LIMA METROPOLITANA' -> 'Lima'); None si viene
    vacío o no es de ningún departamento (avisado una vez por nombre en el log).
    """
    if not texto or not texto.strip():
        return None
    k = clave(texto)
    nombre = _NOMBRES.get(k)
    if nombre is None and k not in _DESCONOCIDOS:
        _DESCONOCIDOS.add(k)
        log.warning("Departamento desconocido %r: queda sin departamento", texto.strip())
    return nombre
