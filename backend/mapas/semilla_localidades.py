"""
Semilla del catálogo de coordenadas del pronóstico por localidad de SENAMHI
(backend/data/localidades_senamhi.json, lo lee la tarea 'pronostico').

La página vieja de pronóstico no traía coordenadas: cada localidad casi siempre coincide con
una estación meteorológica de SENAMHI del mismo nombre, en el mismo departamento (la tabla
estacion, que llena la ingesta con el inventario de todos los departamentos). La API nueva trae
un punto por zona, pero sin revisar (Bagua Grande y Encañada, a más de 20 km): la tarea no lo
usa, y aquí solo se imprime junto a las que quedan sin resolver, para revisarlas a mano. Se
corre UNA vez (o cuando SENAMHI agregue localidades), con red y con BD, y su salida se revisa a
mano y se sube al repo: la tarea nunca inventa un punto.

  1. Baja el pronóstico del país de la API (backend/connectors/senamhi_pronostico.py), o lee
     una respuesta guardada con --json.
  2. Lee las estaciones meteorológicas (tipo 'M') de la tabla estacion (solo lectura).
  3. Empareja por nombre normalizado (sin tildes ni signos) en el mismo departamento,
     prefiriendo las convencionales (CO, CP, MAP). ALIAS cubre los nombres que no coinciden
     (Cajamarca = AUGUSTO WEBERBAUER) y, si hay homónimas, cuál es.
  4. MANUAL manda sobre lo anterior: ciudades sin estación homónima, con el centro urbano
     aproximado (ubicacion 'ciudad (centro aproximado)').
  5. Imprime las localidades sin resolver (con el punto de SENAMHI, si lo trae) y las que tenían
     varias estaciones posibles.

Se corre dentro del contenedor worker, montando el repo para que el archivo quede en el host:
    docker compose run --rm -v "${PWD}:/app" worker python -m backend.mapas.semilla_localidades
Opciones:
    --json ARCHIVO    lee la respuesta guardada de la API en vez de bajarla
    --salida RUTA     dónde escribir el catálogo (por defecto, el del repo)
"""
from __future__ import annotations

import argparse
import json
import math
import re
import sys
import unicodedata
from datetime import date, datetime
from pathlib import Path

if __package__ in (None, ""):   # permite también: python backend/mapas/semilla_localidades.py
    sys.path.insert(0, __file__.rsplit("backend", 1)[0])

from backend.connectors import senamhi_pronostico as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.db import conectar
from backend.ingesta.departamentos import nombre_departamento
from backend.ingesta.pronostico import CATALOGO

PREFERIDAS = ("CO", "CP", "MAP")   # convencionales: el punto de referencia histórico de la localidad
CIUDAD = "ciudad (centro aproximado)"
SQL_ESTACIONES = ("select cod, nombre, categoria, departamento, lat, lon from estacion "
                  "where tipo = 'M' and geom is not null")

# Nombre normalizado de la localidad -> (nombre normalizado de la estación, punto para elegir
# entre homónimas del mismo departamento o None). Verificados con el inventario del 22-09-2026.
ALIAS: dict[str, tuple[str, tuple[float, float] | None]] = {
    "CAJAMARCA": ("AUGUSTO WEBERBAUER", None),
    "ENCANADA": ("LA ENCANADA", None),
    # hay otra SAN MIGUEL en la provincia de San Ignacio; la de San Miguel de Pallaques es la CO
    "SAN MIGUEL DE PALLAQUES": ("SAN MIGUEL", (-6.99684, -78.85308)),
    # la estación lleva el nombre del lugar más otra palabra (revisadas una por una)
    "ATICO": ("PUNTA ATICO", None),
    "MAJES": ("PAMPA DE MAJES", None),
    "ANTA": ("ANTA ANCACHURO", None),
    "BERNALES": ("HACIENDA BERNALES", None),
    "CHINCHA": ("FONAGRO CHINCHA", None),
    "HUACHO": ("UNJF SANCHEZ CARRION HUACHO", None),
    "SAN VICENTE DE CANETE": ("CANETE", None),
    "JENARO HERRERA": ("GENARO HERRERA", None),
    "STA RITA DE CASTILLA": ("SANTA RITA DE CASTILLA", None),
    "MOHO": ("HUARAYA MOHO", None),
    "YUNGUYO": ("TAHUACO YUNGUYO", None),
}

# codigo -> (lat, lon, ubicacion). Ciudades sin estación homónima: las 13 de la maqueta
# (centro urbano aproximado) y las capitales, con las coordenadas de frontend/src/data/cities.js.
MANUAL: dict[str, tuple[float, float, str]] = {
    "20-0003": (-5.1945, -80.6328, CIUDAD),     # Piura
    "14-0004": (-6.7714, -79.8409, CIUDAD),     # Chiclayo
    "24-0002": (-3.5669, -80.4515, CIUDAD),     # Tumbes
    "20-0151": (-4.9039, -80.6853, CIUDAD),     # Sullana
    "20-0034": (-4.5772, -81.2719, CIUDAD),     # Talara
    "20-0149": (-5.0892, -81.1144, CIUDAD),     # Paita
    "13-0280": (-7.2271, -79.4292, CIUDAD),     # Chepén
    "01-0118": (-5.7561, -78.4436, CIUDAD),     # Bagua Grande
    "01-0309": (-5.9444, -77.9775, CIUDAD),     # Pedro Ruiz
    "14-0307": (-5.9853, -79.7461, CIUDAD),     # Olmos
    "14-0134": (-6.1519, -79.7142, CIUDAD),     # Motupe
    "14-0128": (-6.6408, -79.3894, CIUDAD),     # Chongoyape
    "22-0324": (-7.1778, -76.7289, CIUDAD),     # Juanjuí
    "02-0013": (-9.5278, -77.5278, CIUDAD),     # Huaraz
    "03-0031": (-13.6339, -72.8814, CIUDAD),    # Abancay
    "04-0018": (-16.409, -71.5375, CIUDAD),     # Arequipa
    "05-0017": (-13.1587, -74.2239, CIUDAD),    # Ayacucho
    "08-0019": (-13.532, -71.9675, CIUDAD),     # Cusco
    "11-0029": (-14.0678, -75.7286, CIUDAD),    # Ica
    "12-0028": (-12.0686, -75.2103, CIUDAD),    # Huancayo
    "15-0001": (-12.0464, -77.0428, CIUDAD),    # Lima Oeste / Callao (el centro de Lima)
    "16-0021": (-3.7491, -73.2538, CIUDAD),     # Iquitos
    "23-0010": (-18.0066, -70.2463, CIUDAD),    # Tacna
    # Las 40 que la API no deja ubicar con una estación homónima, más Juliaca, revisadas el 19-12-2026
    # una por una con OpenStreetMap, el censo de centros poblados del INEI 2017 (capa CCPP_2017 del
    # GeoSNIRH de ANA) y GeoNames: la plaza o el centro del pueblo. El punto de la API de SENAMHI quedaba
    # a ~1 km o menos salvo donde se anota (lo que hay en ese punto).
    "08-0038": (-13.9192, -71.6835, CIUDAD),    # Acomayo
    "23-0308": (-17.574, -69.6806, CIUDAD),     # Alto Perú (Palca), caserío junto a la frontera
    "10-0384": (-10.1292, -76.2044, CIUDAD),    # Ambo
    "05-0377": (-13.0605, -73.7068, CIUDAD),    # Anco: su capital, Chiquintirca (API: Chacapampa, a 2 km)
    "03-0373": (-14.3648, -72.8778, CIUDAD),    # Antabamba
    "25-0214": (-10.7299, -73.7549, CIUDAD),    # Atalaya
    "13-0272": (-7.7446, -79.1879, CIUDAD),     # Casa Grande
    "02-0259": (-9.476, -78.3055, CIUDAD),      # Casma
    "03-0070": (-14.2945, -73.2442, CIUDAD),    # Chalhuanca
    "13-0383": (-8.5391, -78.6791, CIUDAD),     # Chao (API: chacras junto a Marverde, a 3,9 km)
    "23-0165": (-17.3584, -69.651, CIUDAD),     # Chiluyo Grande, Tarata (API: estaciones de Chuapalca, a 6 km)
    "02-0006": (-9.0746, -78.5936, CIUDAD),     # Chimbote
    "25-0312": (-8.4341, -75.153, CIUDAD),      # Curimaná
    "08-0378": (-13.1747, -72.5596, CIUDAD),    # Hidroeléctrica: estación de tren junto a la central Machupicchu
                                                # (API: 5,5 km al sur, en el cerro; parece un error de latitud)
    "15-0111": (-11.4954, -77.2072, CIUDAD),    # Huaral
    "10-0138": (-9.8285, -76.8013, CIUDAD),     # La Unión, Dos de Mayo (API: Sillapata, a 8 km)
    "15-0116": (-12.0264, -76.9213, CIUDAD),    # Lima Este: Vitarte, capital de Ate (API: Santa Anita, en el
                                                # borde oeste de la zona)
    "23-0160": (-17.6139, -70.7624, CIUDAD),    # Locumba
    "21-0052": (-16.7419, -69.7164, CIUDAD),    # Mazocruz
    "04-0157": (-17.0293, -72.0155, CIUDAD),    # Mollendo
    "11-0008": (-14.8277, -74.9371, CIUDAD),    # Nasca
    "23-0218": (-17.8969, -70.1547, CIUDAD),    # Pachía (API: Calana, a 5 km)
    "15-0255": (-10.6752, -77.8185, CIUDAD),    # Paramonga
    "21-0147": (-16.9085, -69.3713, CIUDAD),    # Pisacoma
    "11-0007": (-13.71, -76.203, CIUDAD),       # Pisco
    "22-0140": (-7.9076, -76.6682, CIUDAD),     # Pólvora
    "19-0293": (-10.0689, -75.5508, CIUDAD),    # Pozuzo
    "10-0268": (-9.1884, -75.9549, CIUDAD),     # Pumahuasi
    "08-0181": (-12.8634, -72.693, CIUDAD),     # Quillabamba
    "08-0376": (-12.6204, -73.7885, CIUDAD),    # Kimbiri (Quimbiri), a orillas del Apurímac (API: Villa
                                                # Kintiarina, distrito separado de Kimbiri en 2016, a 44 km)
    "21-0148": (-14.2208, -69.1535, CIUDAD),    # San Juan del Oro
    "08-0182": (-13.1302, -72.5943, CIUDAD),    # Santa Teresa
    "22-0252": (-6.6903, -76.2173, CIUDAD),     # Sauce
    "20-0150": (-5.5575, -80.8223, CIUDAD),     # Sechura
    "12-0289": (-11.8767, -75.2952, CIUDAD),    # Santa Rosa de Ocopa
    "22-0325": (-8.1888, -76.5103, CIUDAD),     # Tocache
    "13-0382": (-8.4143, -78.7522, CIUDAD),     # Virú (API: en la Panamericana, a 7 km)
    "12-0290": (-12.2011, -75.3866, CIUDAD),    # Yanacancha (Chupaca)
    "08-0119": (-14.7931, -71.4128, CIUDAD),    # Yauri, Espinar (API: borde sur del pueblo, a 2,7 km)
    "16-0054": (-5.8952, -76.1044, CIUDAD),     # Yurimaguas
    "21-0020": (-15.4932, -70.1356, CIUDAD),    # Juliaca: reemplaza a la estación JULIACA (CO), que queda en el
                                                # campo 9,5 km al noroeste de la ciudad
}


def normalizar(nombre: str) -> str:
    """'Chancay Baños' -> 'CHANCAY BANOS'; 'LIMA OESTE / CALLAO' -> 'LIMA OESTE CALLAO'."""
    sin_tildes = unicodedata.normalize("NFKD", nombre).encode("ascii", "ignore").decode()
    return " ".join(re.sub(r"[^A-Z]+", " ", sin_tildes.upper()).split())


def _km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    dy = (lat2 - lat1) * 111.2
    dx = (lon2 - lon1) * 111.2 * math.cos(math.radians((lat1 + lat2) / 2))
    return math.hypot(dx, dy)


def emparejar(localidades: list[fuente.Localidad], estaciones: list[tuple]) -> tuple[dict, list[str], list[str]]:
    """
    (catálogo {codigo: entrada}, sin resolver, notas de homónimas). estaciones: filas
    (cod, nombre, categoria, departamento, lat, lon) de la tabla estacion.
    """
    por_nombre: dict[tuple[str | None, str], list[tuple]] = {}
    for e in estaciones:
        por_nombre.setdefault((nombre_departamento(e[3]), normalizar(e[1])), []).append(e)
    catalogo: dict[str, dict] = {}
    sin_resolver: list[str] = []
    notas: list[str] = []
    for loc in localidades:
        nombre, _, depto = loc.nombre_senamhi.rpartition(" - ")
        depto = nombre_departamento(depto)
        n = normalizar(nombre or loc.nombre_senamhi)
        alias, cerca = ALIAS.get(n, (None, None))
        candidatas = por_nombre.get((depto, n)) or (por_nombre.get((depto, alias)) if alias else None) or []
        if cerca:
            candidatas = sorted(candidatas, key=lambda e: _km(cerca[0], cerca[1], e[4], e[5]))[:1]
        else:
            candidatas = sorted(candidatas, key=lambda e: (e[2] not in PREFERIDAS, e[0]))
            mejores = [e for e in candidatas if (e[2] in PREFERIDAS) == (candidatas[0][2] in PREFERIDAS)]
            if len(mejores) > 1:
                notas.append(f"{loc.codigo} {loc.nombre_senamhi}: varias estaciones posibles, se usa la primera: "
                             + "; ".join(f"{e[1]} {e[2]} {e[0]} ({e[4]:.5f}, {e[5]:.5f})" for e in mejores))
        entrada = None
        if candidatas:
            cod, nom, cat, _, lat, lon = candidatas[0]
            entrada = {"nombre_senamhi": loc.nombre_senamhi, "lat": round(lat, 5), "lon": round(lon, 5),
                       "ubicacion": f"estación SENAMHI {nom} ({cat or 's/c'})"}
        if loc.codigo in MANUAL:
            lat, lon, ubicacion = MANUAL[loc.codigo]
            if entrada:
                notas.append(f"{loc.codigo} {loc.nombre_senamhi}: MANUAL reemplaza a la {entrada['ubicacion']}")
            entrada = {"nombre_senamhi": loc.nombre_senamhi, "lat": lat, "lon": lon, "ubicacion": ubicacion}
        if entrada:
            catalogo[loc.codigo] = entrada
        else:
            sin_resolver.append(f"{loc.codigo} {loc.nombre_senamhi}")
    return catalogo, sin_resolver, notas


def escribir(ruta: Path, catalogo: dict, sin_resolver: list[str]) -> None:
    """Una localidad por línea (diffs legibles al revisar)."""
    lineas = [f"  {json.dumps(c)}: {json.dumps(catalogo[c], ensure_ascii=False)}" for c in sorted(catalogo)]
    texto = ('{"generado": ' + json.dumps(datetime.now(HORA_PERU).date().isoformat())
             + ',\n "sin_ubicar": ' + json.dumps(sorted(sin_resolver), ensure_ascii=False)
             + ',\n "localidades": {\n' + ",\n".join(lineas) + "\n}}\n")
    json.loads(texto)   # que sea JSON válido antes de escribirlo
    ruta.write_text(texto, encoding="utf-8")


def dia_guardado(datos: bytes) -> date:
    """
    El 'hoy' de una respuesta guardada de la API: su primer día (la API no trae días pasados), para
    que los días no queden fuera de la ventana del conector. Si no se entiende, hoy.
    """
    try:
        zonas = json.loads(fuente.decodificar(datos))["data"]
        return min(date.fromisoformat(d["date"]) for z in zonas for d in z["days"])
    except (ValueError, TypeError, KeyError):
        return datetime.now(HORA_PERU).date()


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Arma el catálogo de coordenadas del pronóstico por localidad.")
    ap.add_argument("--json", type=Path, help="respuesta de la API ya guardada (si no, se baja)")
    ap.add_argument("--salida", type=Path, default=CATALOGO)
    args = ap.parse_args(argv)

    if args.json:
        datos = args.json.read_bytes()
        pron = fuente.parsear(datos, dia_guardado(datos))
    else:
        pron = fuente.pronostico_pais(datetime.now(HORA_PERU).date())
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_ESTACIONES)
        estaciones = [(cod, nom, cat, dep, float(lat), float(lon)) for cod, nom, cat, dep, lat, lon in cur.fetchall()]
    catalogo, sin_resolver, notas = emparejar(pron.localidades, estaciones)
    escribir(args.salida, catalogo, sin_resolver)
    print(f"emisión {pron.emision}: {len(pron.localidades)} localidades, {len(estaciones)} estaciones M")
    print(f"con punto: {len(catalogo)}; sin resolver: {len(sin_resolver)} -> {args.salida}")
    puntos = {loc.codigo: (loc.lat, loc.lon) for loc in pron.localidades if loc.lat is not None}
    for s in sin_resolver:
        punto = puntos.get(s.split(" ", 1)[0])
        print("  SIN RESOLVER", s + (f" (punto de SENAMHI, sin revisar: {punto[0]}, {punto[1]})" if punto else ""))
    for n in notas:
        print("  REVISAR", n)
    return 0


if __name__ == "__main__":
    sys.exit(main())
