"""
Cargador del trazo (cauce) de los ríos con estación de caudal de ANA, con avisos hidrológicos de
SENAMHI o con estación de la red hidrométrica de SENAMHI, a la tabla rio_cauce: la web los resalta
como ya hace con el Mashcón (rio_vigilado). También unos pocos ríos sin estación junto a una ciudad
(solo_trazo, paso 6), solo para decir a qué distancia queda el río. Fuente: ANA - GeoSNIRH
(backend/connectors/ana_rios.py), dos capas: RJ056 (red hidrográfica oficial de 2018, línea central
por tramo) e IGN (Carta Nacional 1:100 000).

Carga ÚNICA, a mano (como cargar_rios.py y cargar_fen.py): la capa RJ056 es de 2018 y la IGN
cambió por última vez en abril de 2026; la web nunca consulta a ANA en vivo. Se repite cuando ANA
o SENAMHI ganan estaciones (la prueba en seco lista los ríos que aún no tienen fila).

Estaciones (armar_objetivos):
  - ANA: la última lectura de cada estación en lectura_caudal de los últimos 90 días (DIAS_ANA).
    caudal_actual solo guarda ayer y hoy, y queda vacía cuando ANA no responde (desde el 02-12-2026
    no le responde al worker en Railway): con ella el cargador se quedaba sin estaciones de ANA. Si
    ANA escribe el río de dos formas en esos días ('Santa Ana' y 'Corpacancha'), la fila lleva el de
    la lectura más nueva: rio_cauce_senal y guardar.py cruzan caudal_actual por el río exacto.
  - Avisos de SENAMHI (aviso_hidrologico): el ce se une al río por el nombre de su estación (igual a
    una de ANA; si hay homónimas, como las 'San Pedro' del Santa y del Charanal, la del río del título
    o la más cercana) o por el río del título. Su coordenada es la de la tabla estacion o, si el código no
    está ahí (210006 Shanao, 210503 Puente Eguiguren, 472AE494 Santa Rosa Chapimarca, 472C44A2 Puente
    Cunyac), la de hidro_senamhi_estacion.
  - Red hidrométrica de SENAMHI (hidro_senamhi_estacion, si la tabla existe): las estaciones sin aviso
    se unen por el río de su catálogo (el cuerpo de agua que declara SENAMHI) o, si ese río no tiene
    estación de ANA ni aviso, por el nombre de una estación de ANA; si no, son un río solo de SENAMHI.
  - El bloque estaciones_senamhi de cauces_alias.json fija el río de un código cuando el nombre
    engaña (Sibayo: SENAMHI la pone en el Colca y la estación homónima de ANA en el Llapa).

Emparejamiento (regla verificada en vivo el 14-10-2026, docs/README-tecnico.md):
  1. El nombre de ANA se normaliza (sin tildes, minúsculas, sin 'Río'/'Quebrada' delante) y se busca
     en la capa con un comodín por letra acentuable ('rimac' -> LIKE '% R_M_C'), porque ANA escribe
     la tilde a veces sí y a veces no.
  2. Solo cuentan los tramos con ese nombre que pasan a 2000 m de alguna estación del río (ANA o
     SENAMHI): así se separan los homónimos (los dos 'San Pedro', el Chancay de Lambayeque y el de
     Huaral, las seis quebradas 'Chonta').
  3. Con el tramo encontrado se baja el río completo (todos los tramos del país con ese nombre) y se
     queda solo con los CONECTADOS al tramo de la estación (extremos a menos de 200 m): el Huallaga
     son 10 tramos Pfafstetter; el Chancay de Huaral no toca al de Lambayeque.
  4. Orden de preferencia: RJ056 (oficial, línea central) y, si no tiene el río, IGN. El Mashcón y
     cualquier río que ya esté en rio_vigilado (OSM curado a mano) no se carga aquí.
  5. Los casos que no coinciden por nombre están en backend/data/rios/cauces_alias.json (nombre
     en la capa, capa forzada, radio mayor cuando la coordenada de la estación de ANA está
     desplazada, o 'sin_trazo' para el lago Titicaca y el canal Canopampa). Sus bloques 'ana' y
     'senamhi' juntan bajo un mismo rio_ana el río que ANA o SENAMHI escriben distinto (ANA 'Biavo'
     y el trazo 'biabo'; la estación Santa Ana, que ANA pasó del 'Santa Ana' al 'Corpacancha'), para
     que no queden dos filas del mismo río.
  6. Ríos sin estación (bloque 'solo_trazo' de cauces_alias.json): Trujillo (Moche), Chiclayo (Reque)
     y Cusco (Huatanay) no tenían ningún río trazado porque ni caudal_actual (ANA) ni los avisos de
     SENAMHI traen esos ríos (revisado el 18-12-2026); Baños del Inca y Llacanora, el Chonta, y
     Huancavelica, el Ichu (22-12-2026).
     Cada entrada trae el nombre en la capa, un punto [lat, lon] sobre el río junto a la ciudad, la
     ciudad y el departamento. Se busca igual que con una estación (el nombre a 2000 m del punto,
     RJ056 y luego IGN, el río completo con los tramos conectados) y la fila queda con estaciones = []
     y estaciones_senamhi = []: es solo el cauce, para decir a qué distancia queda el río. Si ANA o
     SENAMHI empiezan a publicar ese río, manda la estación y la entrada no se usa (la prueba en seco
     lo dice).
  7. Un trazo que repite otro río (opción 'excluir_cerca_de' de una entrada de 'rios' o 'solo_trazo',
     p. ej. {"rio": "cajamarca", "m": 300}): se quita del trazo lo que pasa a menos de m metros de la
     copia de ese otro río (backend/data/cauces/cajamarca.geojson) o, si es un río de rio_vigilado, de
     su trazo revisado a mano (backend/data/rios/mashcon/cauce.geojson: tronco y afluentes, lo que
     dibuja la web) y, de lo que queda, los pedazos sueltos que no pasan a 2000 m (o al radio_m de la
     entrada) de ninguna estación del río (o del punto de un río sin estación): son la cuenca del otro
     río aguas arriba del tramo repetido. La línea 'Río Crisnejas' de RJ056 es el eje de toda la
     cuenca: sube por el Cajamarca de la Carta Nacional desde su unión con el Condebamba hasta Jesús y
     sigue por Llacanora y Baños del Inca hasta las nacientes del Chonta, así que en esos lugares el río
     más cercano salía "río Crisnejas". El corte se guarda en la copia y se vuelve a aplicar al leerla
     (--desde-copia: no se pierde al recargar). Si falta la copia del otro río, el río no se carga.
  8. Un río que sigue aguas abajo con otro nombre en la misma capa (opción 'sigue_por' de su entrada,
     una lista de nombres): el San Juan de la Carta Nacional termina en la bocatoma de Conta, donde se
     abre en el Río Chico y el Río Matagente, que llegan al mar por el valle de Chincha. Se bajan esos
     ríos y se suman los tramos unidos al trazo (directa o indirectamente, la regla de unir_tramos),
     después de los del río; la nota dice cuántos km suman y cuáles traen las dos orillas en más de
     la mitad de sus líneas (el Chico y el Matagente). Quedan en la copia.
  9. Pedazos sueltos (opción 'quitar_sueltos': true de su entrada): se quitan los grupos de líneas
     unidas (la regla de unir_tramos) que no pasan a 2000 m (o al radio_m de la entrada) de ninguna
     estación del río (o de su punto), como hace excluir_cerca_de con lo que queda tras el corte. El
     registro 'Río San Juan' (IDE 20645) trae, además del cauce, un pedazo de 16,55 km a 19,8 km del
     resto. No es general: el registro del Huayllabamba (chunchuca) son dos grupos que se tocan a 8 m
     a mitad de línea, sin unirse por un extremo, y perdería el de 21,65 km. La copia se guarda sin
     ellos.
  Se guarda el río completo: las capas no traen el sentido del flujo ni tramos anclados a la
  estación, así que no se recorta aguas arriba/abajo por defecto. --recorte KM deja solo lo que
  está a menos de KM km (en línea recta) de alguna estación del río (o del punto de un solo_trazo).

km del trazo: el largo de sus líneas. La Carta Nacional (IGN) dibuja los ríos anchos y las islas con
las dos orillas, dos líneas que corren juntas: lo que corre a menos de 150 m de otra línea del mismo
registro, al costado y por 300 m o más cada una, cuenta la mitad (km_dos_orillas: la pieza que sigue
del mismo cauce queda adelante y no cuenta; las orillas que salen del mismo nudo, sí; una línea que se
cierra sobre sí misma es un contorno, las dos orillas en una línea, y se mira contra sí misma); la
copia y el dibujo guardan todas las líneas. Sin esto el San Juan con el Chico y el Matagente medía
248 km y pasaba los 200 km con los que rio_cauce_mapa ensancha la franja de 120 a 250 m. Lo declarado
por IGN también cuenta las dos orillas.

Franja de atención (rio_cauce_mapa.ancho_m: la banda que la web dibuja a cada lado del trazo con el río en
alerta o emergencia; no es un mapa de inundación): sale del largo (60 m si km < 50, 120 m si km < 200,
250 m si no) o de ancho_min_m de la entrada del río en cauces_alias.json, si es mayor (migración
20261222130000_rio_cauce_ancho_min). El largo no dice todo el ancho: medido por una orilla, el San
Alejandro (163,7 km, llanura amazónica) bajaba a 120 m y dejaba fuera al pueblo de San Alejandro, a 205 m,
y el Tulumayo (37,12 km, dos orillas a unos 63 m) a 60 m, sin Vitoc ni La Esperanza. ancho_min_m es un
entero de 60 a 1000 (el check de la columna) y va siempre con su motivo en ancho_por_que: si no, el
cargador no corre (errores_alias). La fila lo guarda en rio_cauce.ancho_min_m, nulo sin mínimo (quitarlo
del alias lo quita de la fila). La prueba en seco muestra el ancho de cada río con mínimo y, si la columna
existe, cuáles cambian en rio_cauce; sin la columna lo dice, y --aplicar no escribe nada hasta aplicar la
migración.

Validación (la prueba en seco la muestra por río; nada se escribe si falla):
  - alguna estación a menos de 300 m del trazo (si no: alias con radio_m o --forzar; las demás
    estaciones lejos se avisan, p. ej. Jesús Túnel a 865 m: coordenada del túnel, no del cauce);
  - un río sin estación (solo_trazo), en vez de eso, debe pasar a menos de 2000 m de su punto (o del
    radio_m de su entrada); su nota empieza diciendo que es un trazo sin estación de medición;
  - largo de las líneas del trazo entre el 50 % y el 150 % de lo declarado por la capa (en IGN, todas
    las líneas: lo declarado también cuenta las dos orillas; más del 150 %: parece doble línea, no se
    guarda; con excluir_cerca_de quedar por debajo es lo esperado y la nota dice cuántos km quedan);
  - ninguna coordenada fuera del Perú.
  Un río sin trazo no se inventa: la fila no se crea y la web sigue dibujando la estación como disco.

Se corre dentro del contenedor worker (tiene SUPABASE_DB_URL) o con la variable exportada:
    docker compose run --rm worker python -m backend.mapas.cargar_cauces              # prueba en seco
    docker compose run --rm worker python -m backend.mapas.cargar_cauces --aplicar    # escribe
Opciones:
    --rio NOMBRE      solo ese río (rio_ana o el nombre literal de ANA o SENAMHI; también uno de solo_trazo)
    --forzar          guarda también los ríos con estación a más de 300 m o km fuera de rango
    --recorte KM      recorta el trazo a KM km de las estaciones (por defecto, el río completo)
    --desde-copia     lee las copias de backend/data/cauces/ en vez de consultar a GeoSNIRH
    --sin-copia       no guarda copias en backend/data/cauces/
    --podar           con --aplicar, borra de rio_cauce los ríos que ya no tienen estación de ANA
                      (90 días) ni de SENAMHI (avisos o red) ni están en solo_trazo (sin esto nada
                      se borra: un río que no se pudo bajar se queda)
    --reemplazar-estaciones
                      con --aplicar, las listas estaciones y estaciones_senamhi de cada fila quedan
                      solo con las de esta corrida. Sin esto se SUMAN a las que ya tenía: una
                      estación que dejó de reportar no debe salirse de su río.
"""
from __future__ import annotations

import argparse
import json
import logging
import math
import re
import sys
import time
from collections import Counter
from dataclasses import dataclass, field, replace
from datetime import datetime, timezone
from pathlib import Path

if __package__ in (None, ""):   # permite también: python backend/mapas/cargar_cauces.py
    sys.path.insert(0, __file__.rsplit("backend", 1)[0])

from backend.connectors import ana_rios
from backend.connectors.ana_rios import Capa, Tramo, nombre_normalizado
from backend.db import conectar

log = logging.getLogger("cargar_cauces")

RAIZ = Path(__file__).resolve().parents[1]
ALIAS_ARCHIVO = RAIZ / "data" / "rios" / "cauces_alias.json"
COPIAS = RAIZ / "data" / "cauces"
RIOS_VIGILADOS = RAIZ / "data" / "rios"   # <id>/cauce.geojson: el trazo de cada río de rio_vigilado (cargar_rios.py)

DIAS_ANA = 90           # estaciones de ANA: las que tienen alguna lectura en estos días (caudal_actual: ayer y hoy)

RADIO_M = 2000          # a qué distancia de la estación debe pasar el río para darlo por encontrado
DIST_OK_M = 300         # alguna estación debe quedar a menos de esto del trazo elegido
DIST_PUNTO_M = 2000     # un río sin estación (solo_trazo) debe pasar a menos de esto de su punto
DIST_EXCLUIR_M = 300    # excluir_cerca_de sin 'm': se quita lo que pasa a menos de esto del otro río
DIST_SENAMHI_M = 5000   # una estación SENAMHI emparejada solo por nombre debe pasar a menos de esto
TOL_CONEXION_M = 200    # dos tramos se consideran unidos si un extremo queda a menos de esto del otro
ORILLA_M = 150          # IGN: una línea a menos de esto de otra del mismo registro, al costado, es la otra orilla
JUNTO_M = 300           # y si cada una corre al menos esto al costado de la otra (un roce o un cuello de meandro, no)
PASO_M = 10             # cada cuánto se mira una línea al medir lo que corre junto a la otra orilla
KM_JUNTO_A_SI = 1.0     # IGN: una línea abierta que corre esto junto a sí misma, y un cuarto de su largo, se avisa
KM_MIN, KM_MAX = 0.5, 1.5   # km del trazo frente a lo declarado por la capa
ANCHO_MIN_M, ANCHO_MAX_M = 60, 1000   # ancho_min_m del alias: lo que acepta el check de rio_cauce.ancho_min_m
# franja de rio_cauce_mapa por el largo (migraciones rio_cauce_mapa_franja y rio_cauce_ancho_min): (km menor que, m)
ANCHOS_POR_KM = ((50, 60), (200, 120))
ANCHO_LARGO_M = 250     # 200 km o más
LAT_PERU, LON_PERU = (-18.5, 0.1), (-81.5, -68.5)
TITULO_AVISO = re.compile(r"R[IÍ]O\s+(.+?)\s+-\s+ESTACI[OÓ]N\s+(.+?)\s*$", re.IGNORECASE)


# ----------------------------------------------------------------------------- geometría (stdlib)
def _metros(lat: float) -> tuple[float, float]:
    """Metros por grado de longitud y de latitud a esa latitud (equirectangular: sobra para < 50 km)."""
    return 111_320.0 * math.cos(math.radians(lat)), 111_320.0


def haversine_km(a: list[float], b: list[float]) -> float:
    """a y b son [lon, lat]."""
    lon1, lat1, lon2, lat2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((lat2 - lat1) / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin((lon2 - lon1) / 2) ** 2
    return 2 * 6371.0088 * math.asin(math.sqrt(h))


def longitud_km(lineas: list[list[list[float]]]) -> float:
    return sum(haversine_km(l[i], l[i + 1]) for l in lineas for i in range(len(l) - 1))


def _al_segmento(px: float, py: float, ax: float, ay: float, bx: float, by: float) -> float:
    """Distancia del punto P al segmento AB, en coordenadas planas (proyección sobre el segmento)."""
    dx, dy = bx - ax, by - ay
    t = 0.0 if dx == dy == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def distancia_m(lat: float, lon: float, lineas: list[list[list[float]]]) -> float:
    """Distancia mínima (m) del punto a la polilínea (proyección sobre cada segmento)."""
    mx, my = _metros(lat)
    px, py = lon * mx, lat * my
    mejor = math.inf
    for l in lineas:
        for i in range(len(l) - 1):
            d = _al_segmento(px, py, l[i][0] * mx, l[i][1] * my, l[i + 1][0] * mx, l[i + 1][1] * my)
            if d < mejor:
                mejor = d
    return mejor


def en_peru(lineas: list[list[list[float]]]) -> bool:
    return all(LAT_PERU[0] <= y <= LAT_PERU[1] and LON_PERU[0] <= x <= LON_PERU[1] for l in lineas for x, y in l)


def _extremos(t: Tramo) -> list[list[float]]:
    return [p for l in t.lineas for p in (l[0], l[-1])]


def unir_tramos(tramos: list[Tramo], semillas: list[Tramo], tol_m: float = TOL_CONEXION_M) -> list[Tramo]:
    """
    Los tramos unidos (directa o indirectamente) a las semillas: un tramo entra si uno de sus
    extremos queda a menos de tol_m de algún vértice de un tramo ya aceptado. Separa homónimos
    lejanos (los dos 'Río Chancay') y arma el río completo a partir del tramo de la estación.
    """
    ids_semilla = {(t.capa, t.id) for t in semillas}
    aceptados = [t for t in tramos if (t.capa, t.id) in ids_semilla] or list(semillas)
    pendientes = [t for t in tramos if (t.capa, t.id) not in ids_semilla]
    cambio = True
    while cambio and pendientes:
        cambio = False
        for t in list(pendientes):
            if any(distancia_m(p[1], p[0], a.lineas) <= tol_m for p in _extremos(t) for a in aceptados):
                aceptados.append(t)
                pendientes.remove(t)
                cambio = True
    return sorted(aceptados, key=lambda t: (t.codigo, t.id))


def recortar(lineas: list[list[list[float]]], anclas: list[tuple[float, float]], km: float) -> list[list[list[float]]]:
    """Se queda con las partes de la línea a menos de km de alguna ancla (lat, lon), partiéndola si hace falta."""
    salida: list[list[list[float]]] = []
    for l in lineas:
        actual: list[list[float]] = []
        for p in l:
            if any(haversine_km(p, [lon, lat]) <= km for lat, lon in anclas):
                actual.append(p)
            elif len(actual) >= 2:
                salida.append(actual)
                actual = []
            else:
                actual = []
        if len(actual) >= 2:
            salida.append(actual)
    return salida


def _caja(lineas: list[list[list[float]]]) -> tuple[float, float, float, float]:
    """(oeste, sur, este, norte) de las líneas [lon, lat]."""
    xs = [p[0] for l in lineas for p in l]
    ys = [p[1] for l in lineas for p in l]
    return min(xs), min(ys), max(xs), max(ys)


def quitar_cerca(lineas: list[list[list[float]]], otras: list[list[list[float]]], m: float) -> list[list[list[float]]]:
    """
    Las partes de las líneas que quedan a más de m metros de las otras, partiéndolas donde se acercan
    (vértice a vértice, como recortar). Una caja con margen descarta rápido los vértices lejanos.
    Aplicarla dos veces da lo mismo: lo que queda ya está lejos.
    """
    if not otras:
        return [list(l) for l in lineas if len(l) >= 2]
    o, s, e, n = _caja(otras)
    dlat = m / 111_320.0

    def cerca(p: list[float]) -> bool:
        dlon = m / max(1.0, 111_320.0 * math.cos(math.radians(p[1])))
        if not (o - dlon <= p[0] <= e + dlon and s - dlat <= p[1] <= n + dlat):
            return False
        return distancia_m(p[1], p[0], otras) <= m

    salida: list[list[list[float]]] = []
    for l in lineas:
        actual: list[list[float]] = []
        for p in l:
            if not cerca(p):
                actual.append(p)
                continue
            if len(actual) >= 2:
                salida.append(actual)
            actual = []
        if len(actual) >= 2:
            salida.append(actual)
    return salida


def grupos_unidos(lineas: list[list[list[float]]], tol_m: float = TOL_CONEXION_M) -> list[list[int]]:
    """
    Índices de las líneas agrupados por conexión: dos líneas van juntas si un extremo de una queda a
    menos de tol_m de la otra, directa o indirectamente (la misma regla de unir_tramos).
    """
    grupo = list(range(len(lineas)))

    def raiz(i: int) -> int:
        while grupo[i] != i:
            grupo[i] = grupo[grupo[i]]
            i = grupo[i]
        return i

    def toca(a: list[list[float]], b: list[list[float]]) -> bool:
        return any(distancia_m(p[1], p[0], [b]) <= tol_m for p in (a[0], a[-1]))

    for i in range(len(lineas)):
        for j in range(i + 1, len(lineas)):
            if raiz(i) != raiz(j) and (toca(lineas[i], lineas[j]) or toca(lineas[j], lineas[i])):
                grupo[raiz(j)] = raiz(i)
    grupos: dict[int, list[int]] = {}
    for i in range(len(lineas)):
        grupos.setdefault(raiz(i), []).append(i)
    return list(grupos.values())


def km_dos_orillas(lineas: list[list[list[float]]], m: float = ORILLA_M, paso_m: float = PASO_M,
                   abiertas: bool = False) -> float:
    """
    Km de las líneas de un registro que corren junto a la otra orilla: la Carta Nacional dibuja los ríos
    anchos y las islas con las dos orillas (o los dos brazos), dos líneas que corren juntas y suman el
    doble: el río mide su largo menos la mitad de esto. Un punto cuenta si otra línea del registro le queda
    a menos de m metros y AL COSTADO (la recta a su punto más cercano forma 45° o más con la línea: la pieza
    que sigue del mismo cauce, pegada o tras un hueco, queda adelante, y un afluente que llega a la línea,
    de frente) y si el par corre junto: cada una tiene al menos JUNTO_M al costado de la otra (un roce o
    un cuello de meandro, no). Dos líneas que se tocan cuentan igual: las dos orillas o los dos brazos de
    una isla salen del mismo nudo. Una línea cuyas puntas quedan a menos de m es un contorno (las dos
    orillas en una sola línea, como el San Alejandro, o una isla): se mira también contra sí misma, con lo
    que queda a más de dos veces m de recorrido por los dos lados. Una línea abierta no se mira contra sí
    misma: un meandro que vuelve junto a ella es el mismo cauce. Se mira el punto medio de cada paso de
    paso_m metros; una grilla de celdas de m metros deja comparar solo con los segmentos cercanos (plano
    local, como distancia_m): cada segmento se anota en las celdas por las que pasa (las de la caja de cada
    pedazo de hasta m metros), no en todas las de su caja, que con un segmento largo en diagonal, una punta
    perdida en [0, 0] o lat y lon invertidas eran millones de celdas. Con abiertas=True es al revés: se
    miran contra sí mismas las líneas abiertas (con lo que queda a más de dos veces m de recorrido, sin dar
    la vuelta por las puntas) y no los contornos; es lo que usa completar para avisar de un contorno con la
    boca a más de m, que los km cuentan entero.
    """
    if not lineas:
        return 0.0
    mx, my = _metros(lineas[0][0][1])
    planas = [[(p[0] * mx, p[1] * my) for p in l] for l in lineas]
    recorrido: dict[int, list[float]] = {}      # las que se miran contra sí mismas: recorrido en cada vértice
    for i, l in enumerate(planas):
        if len(l) > 2 and (math.dist(l[0], l[-1]) <= m) != abiertas:
            recorrido[i] = [0.0]
            for a, b in zip(l, l[1:]):
                recorrido[i].append(recorrido[i][-1] + math.dist(a, b))
    if len(lineas) < 2 and not recorrido:
        return 0.0
    holgura = 1e-6                               # m: el redondeo de los pedazos no deja fuera una celda
    celdas: dict[tuple[int, int], list[tuple]] = {}
    for j, l in enumerate(planas):
        for k, ((ax, ay), (bx, by)) in enumerate(zip(l, l[1:])):
            n = max(1, math.ceil(math.hypot(bx - ax, by - ay) / m))
            puntos = [(ax + (bx - ax) * s / n, ay + (by - ay) * s / n) for s in range(n)] + [(bx, by)]
            suyas: set[tuple[int, int]] = set()
            for (px, py), (qx, qy) in zip(puntos, puntos[1:]):
                for cx in range(math.floor((min(px, qx) - holgura) / m), math.floor((max(px, qx) + holgura) / m) + 1):
                    for cy in range(math.floor((min(py, qy) - holgura) / m), math.floor((max(py, qy) + holgura) / m) + 1):
                        suyas.add((cx, cy))
            for c in suyas:
                celdas.setdefault(c, []).append((j, k, ax, ay, bx, by))

    def al_costado(i: int, x: float, y: float, tx: float, ty: float, s: float) -> list[int]:
        """
        Las líneas cuyo punto más cercano a (x, y) queda a menos de m y al costado de la dirección (tx, ty)
        de i; i misma solo si se mira contra sí misma (un contorno, o con abiertas una línea abierta), con lo
        que queda a más de dos veces m de recorrido de s.
        """
        cerca: dict[int, tuple[float, float, float]] = {}
        cx, cy = math.floor(x / m), math.floor(y / m)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for j, k, ax, ay, bx, by in celdas.get((cx + dx, cy + dy), ()):
                    if j == i and i not in recorrido:
                        continue
                    ux, uy = bx - ax, by - ay
                    u2 = ux * ux + uy * uy
                    t = 0.0 if u2 == 0 else max(0.0, min(1.0, ((x - ax) * ux + (y - ay) * uy) / u2))
                    if j == i:
                        r = recorrido[i]
                        arco = abs(r[k] + t * (r[k + 1] - r[k]) - s)
                        if (arco if abiertas else min(arco, r[-1] - arco)) <= 2 * m:
                            continue
                    qx, qy = ax + t * ux - x, ay + t * uy - y
                    d = math.hypot(qx, qy)
                    if d <= m and (j not in cerca or d < cerca[j][2]):
                        cerca[j] = (qx, qy, d)
        return [j for j, (qx, qy, _) in cerca.items() if abs(qx * ty - qy * tx) >= abs(qx * tx + qy * ty)]

    muestras: list[tuple[int, float, list[int]]] = []
    junto: Counter = Counter()                   # (i, j) -> km de i al costado de j
    for i, l in enumerate(planas):
        r = recorrido.get(i)
        for k, ((ax, ay), (bx, by)) in enumerate(zip(l, l[1:])):
            largo = math.hypot(bx - ax, by - ay)
            if largo == 0:
                continue
            km = haversine_km(lineas[i][k], lineas[i][k + 1])
            n = max(1, math.ceil(km * 1000 / paso_m))
            for s in range(n):
                u = (s + 0.5) / n
                js = al_costado(i, ax + u * (bx - ax), ay + u * (by - ay), (bx - ax) / largo, (by - ay) / largo,
                                r[k] + u * largo if r else 0.0)
                for j in js:
                    junto[i, j] += km / n
                if js:
                    muestras.append((i, km / n, js))
    minimo = JUNTO_M / 1000
    return sum(km for i, km, js in muestras if any(junto[i, j] >= minimo and junto[j, i] >= minimo for j in js))


def lineas_de_copia(fc: dict) -> list[list[list[float]]]:
    """Todas las líneas [lon, lat] de una copia de backend/data/cauces (FeatureCollection)."""
    lineas: list[list[list[float]]] = []
    for f in fc.get("features", []):
        g = f.get("geometry") or {}
        if g.get("type") == "MultiLineString":
            lineas.extend(g["coordinates"])
        elif g.get("type") == "LineString":
            lineas.append(g["coordinates"])
    return [l for l in lineas if len(l) >= 2]


# ----------------------------------------------------------------------------- qué ríos buscar
def slug(rio: str) -> str:
    """'Chancay Lambayeque' -> 'chancay_lambayeque'; 'Río Santiago' -> 'santiago'."""
    return re.sub(r"[^a-z0-9]+", "_", nombre_normalizado(rio)).strip("_")


@dataclass
class Ancla:
    nombre: str
    lat: float | None
    lon: float | None
    origen: str          # 'ana' | 'senamhi'
    codigo: str = ""     # ce de SENAMHI


@dataclass
class Objetivo:
    rio_ana: str                     # slug
    rio: str                         # literal de caudal_actual.rio (o del título de SENAMHI)
    departamentos: set[str] = field(default_factory=set)
    anclas: list[Ancla] = field(default_factory=list)
    ces: list[str] = field(default_factory=list)
    solo_senamhi: bool = False
    punto: tuple[float, float] | None = None   # río sin estación (solo_trazo): (lat, lon) del río junto a la ciudad
    ciudad: str = ""                            # río sin estación: la ciudad junto a la que pasa

    @property
    def estaciones(self) -> list[str]:
        return [a.nombre for a in self.anclas if a.origen == "ana"]

    @property
    def con_coordenada(self) -> list[Ancla]:
        return [a for a in self.anclas if a.lat is not None and a.lon is not None]

    @property
    def solo_trazo(self) -> bool:
        """Río sin estación de ANA ni de SENAMHI que se carga solo por su trazo (bloque solo_trazo)."""
        return self.punto is not None

    @property
    def puntos_ancla(self) -> list[tuple[float, float]]:
        """(lat, lon) de lo que ancla el trazo: sus estaciones con coordenada o, sin estación, su punto."""
        return [(a.lat, a.lon) for a in self.con_coordenada] + ([self.punto] if self.punto else [])


def leer_alias(ruta: Path = ALIAS_ARCHIVO) -> dict:
    datos = json.loads(ruta.read_text(encoding="utf-8")) if ruta.is_file() else {}
    return {"rios": datos.get("rios", {}), "senamhi": datos.get("senamhi", {}), "ana": datos.get("ana", {}),
            "solo_trazo": datos.get("solo_trazo", {}), "estaciones_senamhi": datos.get("estaciones_senamhi", {})}


def rios_fijos(alias: dict) -> dict[str, str]:
    """Bloque estaciones_senamhi del alias: código de SENAMHI -> rio_ana ({"47265686": {"rio": "colca", ...}})."""
    salida = {}
    for ce, v in (alias.get("estaciones_senamhi") or {}).items():
        rio = v.get("rio") if isinstance(v, dict) else v
        if rio and slug(str(rio)):
            salida[str(ce)] = slug(str(rio))
    return salida


def objetivo_solo_trazo(clave: str, a: dict) -> Objetivo | None:
    """
    El Objetivo de una entrada de solo_trazo ({nombre, punto: [lat, lon], ciudad, departamento, rio?}):
    sin anclas ni ces (estaciones = [] y estaciones_senamhi = []). rio, si no viene, es el nombre sin
    'Río' delante ('Río Moche' -> 'Moche', como escribe ANA). None si falta el nombre o el punto.
    """
    punto = a.get("punto")
    if not a.get("nombre") or not isinstance(punto, (list, tuple)) or len(punto) != 2:
        return None
    try:
        lat, lon = float(punto[0]), float(punto[1])
    except (TypeError, ValueError):
        return None
    rio = a.get("rio") or re.sub(r"^(R[íi]o|Quebrada)\s+", "", str(a["nombre"]).strip(), flags=re.IGNORECASE)
    return Objetivo(rio_ana=clave, rio=rio, departamentos={a["departamento"]} if a.get("departamento") else set(),
                    punto=(lat, lon), ciudad=a.get("ciudad") or "")


def alias_por_rio(objetivos: list[Objetivo], alias: dict) -> dict:
    """rio_ana -> su entrada de cauces_alias.json: la de 'solo_trazo' para un río sin estación, la de 'rios' si no."""
    salida = dict(alias.get("rios", {}))
    for o in objetivos:
        if o.solo_trazo:
            salida[o.rio_ana] = alias.get("solo_trazo", {}).get(o.rio_ana, {})
    return salida


def ancho_franja(km: float, minimo: int | None = None) -> int:
    """
    Metros a cada lado del trazo de la franja de rio_cauce_mapa (ancho_m): los de su largo (ANCHOS_POR_KM) o el
    mínimo de su entrada del alias (ancho_min_m) si es mayor. La regla de la vista, para la prueba en seco.
    """
    por_largo = next((m for tope, m in ANCHOS_POR_KM if km < tope), ANCHO_LARGO_M)
    return max(por_largo, minimo or 0)


def ancho_minimo(entrada: dict) -> tuple[int | None, str | None]:
    """
    (ancho_min_m, error) de una entrada de cauces_alias.json: el ancho mínimo de la franja en metros a cada lado
    del trazo, un entero de ANCHO_MIN_M a ANCHO_MAX_M (el check de la columna) que va con su motivo en
    ancho_por_que. (None, None) sin ancho_min_m; (None, 'qué falla') si no sirve.
    """
    v = entrada.get("ancho_min_m") if isinstance(entrada, dict) else None
    if v is None:
        return None, None
    if isinstance(v, bool) or not isinstance(v, int) or not ANCHO_MIN_M <= v <= ANCHO_MAX_M:
        return None, f"ancho_min_m {v!r}: debe ser un entero de {ANCHO_MIN_M} a {ANCHO_MAX_M} (metros a cada lado del trazo)"
    if not isinstance(entrada.get("ancho_por_que"), str) or not entrada["ancho_por_que"].strip():
        return None, f"ancho_min_m {v} sin ancho_por_que: di por qué la franja de ese río debe ser más ancha"
    return v, None


def errores_alias(alias: dict) -> list[str]:
    """Las entradas de 'rios' y 'solo_trazo' cuyo ancho_min_m no sirve ('tulumayo: ancho_min_m 120 sin ...')."""
    salida = []
    for bloque in ("rios", "solo_trazo"):
        for clave, entrada in sorted((alias.get(bloque) or {}).items()):
            error = ancho_minimo(entrada)[1]
            if error:
                salida.append(f"{bloque}.{clave}: {error}")
    return salida


def titulo_aviso(titulo: str) -> tuple[str, str] | None:
    """'INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN' -> ('MASHCÓN', 'MASHCÓN')."""
    m = TITULO_AVISO.search(titulo or "")
    return (m.group(1).strip(), m.group(2).strip()) if m else None


def armar_objetivos(caudal: list[dict], avisos: list[dict], vigilados: list[dict], alias: dict,
                    red: list[dict] | None = None) -> tuple[list[Objetivo], list[str]]:
    """
    caudal: estaciones de ANA {rio, departamento, estacion, lat, lon, fecha?}; avisos: {ce, titulo, n, nombre,
    departamento, lat, lon} (una por ce y título); vigilados: rio_vigilado {rio_ana, estacion_ana}; red:
    hidro_senamhi_estacion {codigo, nombre, rio, departamento, lat, lon}.
    Devuelve (objetivos, avisos de texto). Un ce de SENAMHI va al río que le fija el bloque
    estaciones_senamhi del alias; si no, se une por el nombre de su estación (igual a una de ANA; entre
    homónimas, la del río del título o la más cercana) o por el nombre del río del título; si no hay río de
    ANA, es un objetivo solo de SENAMHI (necesita una coordenada: la de la tabla estacion o, si no está
    ahí, la de la red). Las estaciones de la red sin aviso se unen por el río de su catálogo, si no por el
    nombre de una estación de ANA, y si no son un objetivo solo de SENAMHI. Las entradas del bloque
    solo_trazo del alias suman los ríos sin ninguna estación (solo el punto junto a su ciudad), salvo que
    ese río ya tenga estación de ANA o de SENAMHI: entonces manda la estación.
    """
    notas: list[str] = []
    por_rio: dict[str, Objetivo] = {}
    alias_ana = alias.get("ana", {})          # slug de ANA -> rio_ana del trazo ('biavo' -> 'biabo')
    fijos = rios_fijos(alias)                 # ce de SENAMHI -> rio_ana ('47265686' -> 'colca')
    catalogo = {str(h["codigo"]): h for h in red or [] if h.get("codigo")}

    def unir(o: Objetivo, ancla: Ancla, departamento: str | None) -> None:
        if departamento:
            o.departamentos.add(departamento)
        o.ces.append(ancla.codigo)
        o.anclas.append(ancla)

    def solo_senamhi(clave: str, rio: str) -> Objetivo:
        return por_rio.setdefault(clave, Objetivo(rio_ana=clave, rio=rio, solo_senamhi=True))

    fecha_rio: dict[str, str] = {}            # rio_ana -> fecha de la lectura que dio su nombre
    for f in caudal:
        clave = alias_ana.get(slug(f["rio"]), slug(f["rio"]))
        # con alias, la fila conserva el nombre del trazo ('Biabo'); la estación de ANA entra por su nombre
        rio = f["rio"] if clave == slug(f["rio"]) else clave.replace("_", " ").title()
        o = por_rio.setdefault(clave, Objetivo(rio_ana=clave, rio=rio))
        # si ANA cambió cómo escribe el río, manda la lectura más nueva (rio_cauce_senal cruza por ese nombre)
        fecha = str(f.get("fecha") or "")
        if fecha > fecha_rio.get(clave, ""):
            fecha_rio[clave], o.rio = fecha, rio
        if f.get("departamento"):
            o.departamentos.add(f["departamento"])
        if any(a.origen == "ana" and a.nombre == f["estacion"] for a in o.anclas):
            continue                          # la misma estación con el río escrito de otra forma
        o.anclas.append(Ancla(f["estacion"], f.get("lat"), f.get("lon"), "ana"))
    estaciones_ana: dict[str, list[Objetivo]] = {}     # nombre de la estación de ANA -> sus ríos (hay homónimas)
    for o in por_rio.values():
        for a in o.anclas:
            lista = estaciones_ana.setdefault(nombre_normalizado(a.nombre), [])
            if all(x is not o for x in lista):
                lista.append(o)

    def por_estacion(nombre: str, clave: str, lat: float | None, lon: float | None) -> Objetivo | None:
        """
        El río de la estación de ANA con ese nombre. Si hay homónimas (las 'San Pedro' del Santa y del
        Charanal), la del río clave o, si no, la más cercana a (lat, lon); sin coordenada, ninguna.
        """
        n = nombre_normalizado(nombre)
        candidatos = estaciones_ana.get(n, [])
        if len(candidatos) <= 1:
            return candidatos[0] if candidatos else None
        for o in candidatos:
            if o.rio_ana == clave:
                return o
        if lat is None or lon is None:
            return None
        return min(candidatos, key=lambda o: min((haversine_km([a.lon, a.lat], [lon, lat]) for a in o.con_coordenada
                                                   if a.origen == "ana" and nombre_normalizado(a.nombre) == n),
                                                  default=math.inf))

    # título más frecuente por estación SENAMHI (varían: 'RÍO SALCCA' 26 veces, 'RÍO VILCANOTA' 9)
    conteo: dict[str, Counter] = {}
    datos_ce: dict[str, dict] = {}
    for f in avisos:
        partes = titulo_aviso(f["titulo"])
        if not partes:
            continue
        conteo.setdefault(f["ce"], Counter())[partes] += int(f.get("n") or 1)
        datos_ce[f["ce"]] = f
    con_coordenada_red = []
    for ce in sorted(conteo):
        (rio_t, est_t), _ = conteo[ce].most_common(1)[0]
        d, h = datos_ce[ce], catalogo.get(ce, {})
        lat, lon = d.get("lat"), d.get("lon")
        if lat is None and h.get("lat") is not None and h.get("lon") is not None:
            lat, lon = h["lat"], h["lon"]     # el código no está en la tabla estacion: la de la red hidrométrica
            con_coordenada_red.append(ce)
        ancla = Ancla(d.get("nombre") or h.get("nombre") or est_t.title(), lat, lon, "senamhi", ce)
        if ce in fijos:
            nombre_rio = fijos[ce]
            o = por_rio.get(nombre_rio)
        else:
            nombre_rio = alias["senamhi"].get(nombre_normalizado(rio_t), nombre_normalizado(rio_t))
            o = por_estacion(est_t, slug(nombre_rio), lat, lon) or por_rio.get(slug(nombre_rio))
        if o is None:
            if ancla.lat is None:
                notas.append(f"SENAMHI {ce} ('{rio_t} - {est_t}'): río sin estación de ANA y sin coordenada en "
                             "la tabla estacion ni en hidro_senamhi_estacion: no se busca")
                continue
            o = solo_senamhi(slug(nombre_rio), nombre_rio.replace("_", " ").title())
        unir(o, ancla, d.get("departamento") or h.get("departamento"))
    if con_coordenada_red:
        notas.append(f"SENAMHI: {len(con_coordenada_red)} estaciones de los avisos sin fila en la tabla estacion toman "
                     f"la coordenada de hidro_senamhi_estacion: {', '.join(con_coordenada_red)}")

    # estaciones de la red hidrométrica sin aviso: por el río que declara su catálogo
    unidas = {ce for o in por_rio.values() for ce in o.ces}
    sin_coordenada = []
    for ce, h in sorted(catalogo.items()):
        if ce in unidas or not (h.get("rio") or ce in fijos):
            continue
        if h.get("lat") is None or h.get("lon") is None:
            sin_coordenada.append(ce)
            continue
        ancla = Ancla(h.get("nombre") or ce, h["lat"], h["lon"], "senamhi", ce)
        if ce in fijos:
            clave = fijos[ce]
            o = por_rio.get(clave)
        else:
            clave = slug(alias["senamhi"].get(nombre_normalizado(h["rio"]), nombre_normalizado(h["rio"])))
            o = por_rio.get(clave) or por_estacion(h.get("nombre") or "", clave, h["lat"], h["lon"])
        if o is None:
            rio = h["rio"] if h.get("rio") and slug(h["rio"]) == clave else clave.replace("_", " ").title()
            o = solo_senamhi(clave, rio)
        unir(o, ancla, h.get("departamento"))
    if sin_coordenada:
        notas.append(f"hidro_senamhi_estacion: {len(sin_coordenada)} estaciones con río y sin coordenada no se "
                     f"buscan: {', '.join(sin_coordenada)}")

    # ríos sin estación de ANA ni de SENAMHI que se cargan solo por su trazo (bloque solo_trazo)
    for clave, a in sorted(alias.get("solo_trazo", {}).items()):
        if clave in por_rio:
            notas.append(f"{clave}: ya tiene estación de ANA o de SENAMHI: se busca desde sus estaciones "
                         "(su entrada de solo_trazo no se usa)")
            continue
        o = objetivo_solo_trazo(clave, a)
        if o is None:
            notas.append(f"solo_trazo {clave}: le falta 'nombre' o 'punto' [lat, lon]: no se busca")
            continue
        por_rio[clave] = o

    # el Mashcón (y cualquier río vigilado) ya tiene su trazo revisado a mano: no se duplica
    ya = {slug(v["rio_ana"]) for v in vigilados if v.get("rio_ana")}
    ya |= {o.rio_ana for o in por_rio.values()
           for v in vigilados if v.get("estacion_ana") and nombre_normalizado(v["estacion_ana"]) in
           {nombre_normalizado(e) for e in o.estaciones}}
    objetivos = []
    for o in por_rio.values():
        if o.rio_ana in ya:
            notas.append(f"{o.rio_ana}: ya está en rio_vigilado (trazo OSM revisado a mano): no se carga aquí")
            continue
        objetivos.append(o)
    return sorted(objetivos, key=lambda o: o.rio_ana), notas


# ----------------------------------------------------------------------------- emparejar y validar
@dataclass
class Resultado:
    objetivo: Objetivo
    capa: Capa | None = None
    tramos: list[Tramo] = field(default_factory=list)
    lineas: list[list[list[float]]] = field(default_factory=list)
    km: float = 0.0
    km_declarado: float | None = None
    distancias: list[dict] = field(default_factory=list)   # [{estacion, origen, m}]
    dist_punto_m: float | None = None                       # río sin estación: de su punto al trazo
    avisos: list[str] = field(default_factory=list)
    motivo: str | None = None                               # por qué queda sin trazo
    alias: dict = field(default_factory=dict)
    url_consulta: str = ""
    bytes: int = 0
    desde_copia: bool = False

    @property
    def ok(self) -> bool:
        return self.motivo is None and bool(self.lineas)

    @property
    def nombre_capa(self) -> str:
        return self.tramos[0].nombre if self.tramos else ""

    @property
    def nombre(self) -> str:
        return self.alias.get("mostrar") or self.nombre_capa

    @property
    def dist_min_m(self) -> float | None:
        return min((d["m"] for d in self.distancias), default=None)

    @property
    def ancho_min_m(self) -> int | None:
        """Ancho mínimo de la franja de su entrada del alias; None sin mínimo o si no sirve (errores_alias)."""
        return ancho_minimo(self.alias)[0]


def _capas_para(alias: dict) -> list[Capa]:
    if alias.get("capa"):
        return [ana_rios.CAPAS[alias["capa"]]]
    return [ana_rios.RJ056, ana_rios.IGN]


def radio_de(o: Objetivo, alias: dict) -> int:
    """Radio de búsqueda: el radio_m del alias o, si no, 2000 m de la estación (o del punto de un solo_trazo)."""
    return int(alias.get("radio_m") or (DIST_PUNTO_M if o.solo_trazo else RADIO_M))


def emparejar(o: Objetivo, alias_rios: dict, descargar=None, pausa: float = ana_rios.PAUSA_S,
              recorte_km: float | None = None, forzar: bool = False, copias: Path = COPIAS) -> Resultado:
    """
    Busca el río en las capas (RJ056 y luego IGN) a partir de sus estaciones (o, sin estación, de su
    punto de solo_trazo) y baja el río completo. descargar(url) -> bytes: por defecto ana_rios._bajar,
    tomado al llamar (no al importar) para que las pruebas lo reemplacen sin red. copias: carpeta de
    las copias de los otros ríos que pide excluir_cerca_de.
    """
    descargar = descargar or ana_rios._bajar
    r = Resultado(objetivo=o, alias=alias_rios.get(o.rio_ana, {}))
    if r.alias.get("sin_trazo"):
        r.motivo = r.alias["sin_trazo"]
        return r
    anclas = sorted(o.con_coordenada, key=lambda a: a.origen != "ana")   # primero las de ANA
    puntos = [(a.lat, a.lon) for a in anclas] + ([o.punto] if o.punto else [])
    if not puntos:
        r.motivo = "ninguna estación con coordenada: no hay dónde buscar"
        return r
    nombre = r.alias.get("nombre") or o.rio
    radio = radio_de(o, r.alias)
    for capa in _capas_para(r.alias):
        for lat, lon in puntos:
            semillas, url, nbytes = ana_rios.buscar_cerca(capa, nombre, (lat, lon), radio, descargar=descargar)
            r.bytes += nbytes
            time.sleep(pausa)
            if not semillas:
                continue
            todos, url, nbytes = ana_rios.bajar_rio(capa, semillas[0].nombre, descargar=descargar)
            r.bytes += nbytes
            r.capa, r.url_consulta = capa, url
            r.tramos = unir_tramos(todos, semillas)
            time.sleep(pausa)
            if r.alias.get("sigue_por"):
                r.bytes += seguir_por(r, descargar, pausa)
            return completar(r, nombre, radio, recorte_km, forzar, copias)
    donde = f"de su punto ({o.ciudad or 'solo_trazo'})" if o.solo_trazo else "de sus estaciones"
    r.motivo = (f"sin línea llamada '{nombre}' a {radio} m {donde} en RJ056 ni en IGN "
                "(revisa backend/data/rios/cauces_alias.json)")
    return r


def seguir_por(r: Resultado, descargar, pausa: float = ana_rios.PAUSA_S) -> int:
    """
    Opción sigue_por del alias (lista de nombres en la misma capa): el río sigue aguas abajo con otro
    nombre (el San Juan se abre en el Río Chico y el Río Matagente en el valle de Chincha). Baja cada
    nombre y suma a r.tramos los registros unidos al trazo, directa o indirectamente (la regla de
    unir_tramos: un homónimo de otra cuenca no entra), después de los del río, que siguen primero
    (nombre_capa sale del primero). Devuelve los bytes bajados.
    """
    propios, pozo, nbytes = list(r.tramos), list(r.tramos), 0
    for nombre in r.alias.get("sigue_por") or []:
        todos, _, n = ana_rios.bajar_rio(r.capa, nombre, descargar=descargar)
        nbytes += n
        time.sleep(pausa)
        ya = {(t.capa, t.id) for t in pozo}
        pozo += [t for t in todos if (t.capa, t.id) not in ya]
    ids = {(t.capa, t.id) for t in propios}
    r.tramos = propios + [t for t in unir_tramos(pozo, propios) if (t.capa, t.id) not in ids]
    return nbytes


def tramos_seguidos(r: Resultado) -> list[Tramo]:
    """Los tramos de r que vienen de sigue_por (por su nombre en la capa)."""
    nombres = {nombre_normalizado(n) for n in r.alias.get("sigue_por") or []}
    return [t for t in r.tramos if nombre_normalizado(t.nombre) in nombres] if nombres else []


def trazo_de_otro(otro: str, carpeta: Path = COPIAS) -> tuple[list[list[list[float]]], str, str] | None:
    """
    Las líneas de otro río para excluir_cerca_de: su copia (carpeta/<otro>.geojson) o, si es un río de
    rio_vigilado, su trazo revisado a mano (RIOS_VIGILADOS/<otro>/cauce.geojson: tronco y afluentes, lo
    que dibuja la web). (líneas, nombre del río, de dónde salió) o None si no hay ninguno.
    """
    ruta = carpeta / f"{otro}.geojson"
    if ruta.is_file():
        fc = json.loads(ruta.read_text(encoding="utf-8"))
        return lineas_de_copia(fc), fc.get("rio") or otro, "su copia"
    ruta = RIOS_VIGILADOS / otro / "cauce.geojson"
    if ruta.is_file():
        partes = [f for f in json.loads(ruta.read_text(encoding="utf-8")).get("features", [])
                  if (f.get("properties") or {}).get("parte") in ("tronco", "afluente")]
        tronco = next((f["properties"].get("nombre") for f in partes if f["properties"]["parte"] == "tronco"), None)
        nombre = re.sub(r"^(R[íi]o|Quebrada)\s+", "", tronco or otro, flags=re.IGNORECASE)
        return lineas_de_copia({"features": partes}), nombre, "su trazo de rio_vigilado"
    return None


def quitar_sueltos(r: Resultado, radio: float) -> bool:
    """
    Deja en r.tramos solo los grupos de líneas unidas (grupos_unidos, la regla de unir_tramos) que pasan
    a radio metros de alguna estación del río (o de su punto): un pedazo suelto lejos de ellas no es el
    cauce que se mide. Si ningún grupo pasa cerca se dejan todos (la validación de distancia lo rechaza).
    Cambia r.tramos, así la copia se guarda sin ellos; repetirlo no quita nada más. Devuelve si algún
    grupo pasa cerca. La usan excluir_cerca_de (lo que queda tras el corte) y la opción quitar_sueltos.
    """
    pares = [(i, l) for i, t in enumerate(r.tramos) for l in t.lineas]
    lineas = [l for _, l in pares]
    grupos = grupos_unidos(lineas)
    cerca = [g for g in grupos
             if any(distancia_m(lat, lon, [lineas[k] for k in g]) <= radio for lat, lon in r.objetivo.puntos_ancla)]
    if cerca and len(cerca) < len(grupos):
        quedan = {k for g in cerca for k in g}
        por_tramo: dict[int, list] = {}
        for k, (i, l) in enumerate(pares):
            if k in quedan:
                por_tramo.setdefault(i, []).append(l)
        r.tramos = [replace(t, lineas=por_tramo[i]) for i, t in enumerate(r.tramos) if i in por_tramo]
    r.tramos = [t for t in r.tramos if t.lineas]
    return bool(cerca)


def excluir_cerca(r: Resultado, radio: float, carpeta: Path = COPIAS) -> str | None:
    """
    Opción excluir_cerca_de del alias ({"rio": slug, "m": metros} o una lista de ellos): quita de los
    tramos de r lo que pasa a menos de m metros (DIST_EXCLUIR_M si no viene) de la copia de cada río (o
    del trazo de rio_vigilado, ver trazo_de_otro) y, de lo que queda, los pedazos sueltos que no pasan a
    radio metros de ninguna estación del río (o de su punto; quitar_sueltos): con la regla de tramos
    unidos de unir_tramos, son la cuenca del otro río aguas arriba del tramo repetido. Si ningún pedazo
    pasa cerca se dejan todos (la validación de distancia lo rechaza). Cambia r.tramos, así la copia se
    guarda ya cortada; volver a cortar una copia cortada no le quita nada. Devuelve el motivo para no
    cargar el río si falta la copia de un río a excluir.
    """
    pedidos = r.alias.get("excluir_cerca_de") or []
    pedidos = [pedidos] if isinstance(pedidos, dict) else list(pedidos)
    if not pedidos:
        return None
    o = r.objetivo
    antes = longitud_km([l for t in r.tramos for l in t.lineas])
    nombres = []
    for p in pedidos:
        otro, m = slug(str(p.get("rio") or "")), float(p.get("m") or DIST_EXCLUIR_M)
        if not otro or otro == o.rio_ana:
            return f"excluir_cerca_de: '{p.get('rio')}' no es otro río (revisa cauces_alias.json)"
        trazo = trazo_de_otro(otro, carpeta)
        if trazo is None:
            return (f"excluir_cerca_de: falta la copia de '{otro}' ({otro}.geojson); sin ella el trazo repetiría ese "
                    "río: carga antes ese río o quita la opción")
        otras, nombre_otro, donde = trazo
        r.tramos = [replace(t, lineas=quitar_cerca(t.lineas, otras, m)) for t in r.tramos]
        nombres.append(f"el río {nombre_otro} (a menos de {m:.0f} m de {donde})")
    # los pedazos que quedaron: se guardan los grupos unidos que pasan cerca de una estación o del punto
    cerca = quitar_sueltos(r, radio)
    despues = longitud_km([l for t in r.tramos for l in t.lineas])
    if antes - despues > 0.005:
        log.info("%s: excluir_cerca_de quitó %.2f km (de %.2f a %.2f km)", o.rio_ana, antes - despues, antes, despues)
    declarados = sum(t.km_declarado for t in r.tramos if t.km_declarado)
    r.avisos.append(f"trazo sin lo que repite {' ni '.join(nombres)} ni los pedazos que quedan sueltos de "
                    f"{'su punto' if o.solo_trazo else 'sus estaciones'}: {despues:.2f} km"
                    + (f" de {declarados:.2f} km declarados" if declarados else ""))
    if not cerca:
        r.avisos.append(f"excluir_cerca_de: ningún pedazo pasa a {radio:.0f} m de "
                        f"{'su punto' if o.solo_trazo else 'sus estaciones'}: se dejan todos")
    return None


def completar(r: Resultado, nombre: str, radio: int, recorte_km: float | None = None, forzar: bool = False,
              copias: Path = COPIAS) -> Resultado:
    """
    Corta lo que pide excluir_cerca_de, quita los pedazos sueltos si lo pide quitar_sueltos, une los
    tramos, mira que haya líneas y que caigan en el Perú, mide (en IGN, una orilla: ver km_dos_orillas, y
    avisa de una línea abierta que corre junto a sí misma), calcula distancias a las estaciones (o al punto
    de un río sin estación) y valida. Deja motivo si no pasa.
    """
    o = r.objetivo
    motivo = excluir_cerca(r, radio, copias)
    if motivo:
        r.motivo = motivo
        return r
    if r.alias.get("quitar_sueltos") and not r.alias.get("excluir_cerca_de"):    # excluir_cerca ya los quitó
        antes = longitud_km([l for t in r.tramos for l in t.lineas])
        if not quitar_sueltos(r, radio):
            r.avisos.append(f"quitar_sueltos: ningún pedazo pasa a {radio:.0f} m de "
                            f"{'su punto' if o.solo_trazo else 'sus estaciones'}: se dejan todos")
        despues = longitud_km([l for t in r.tramos for l in t.lineas])
        if antes - despues > 0.005:
            log.info("%s: quitar_sueltos quitó %.2f km (de %.2f a %.2f km)", o.rio_ana, antes - despues, antes, despues)
    por_tramo = [recortar(t.lineas, o.puntos_ancla, recorte_km) if recorte_km else t.lineas for t in r.tramos]
    r.lineas = [l for ls in por_tramo for l in ls]
    # antes de medir: una punta perdida en [0, 0] o lat y lon invertidas no llegan a km_dos_orillas
    if not r.lineas:
        donde = "de su punto" if o.solo_trazo else "de las estaciones"
        r.motivo = "sin geometría" + (f" a esa distancia {donde} (--recorte)" if recorte_km else " en la capa")
        return r
    if not en_peru(r.lineas):
        r.motivo = "coordenadas fuera del Perú (¿lat y lon invertidas?)"
        return r
    # la Carta Nacional dibuja los ríos anchos con las dos orillas: los km cuentan una; la copia y el dibujo
    # guardan todas las líneas
    dobles = [km_dos_orillas(ls) if r.capa is ana_rios.IGN else 0.0 for ls in por_tramo]
    r.km = round(longitud_km(r.lineas) - sum(dobles) / 2, 2)
    declarados = [t.km_declarado for t in r.tramos if t.km_declarado]
    r.km_declarado = round(sum(declarados), 2) if declarados else None
    r.distancias = [{"estacion": a.nombre, "origen": a.origen, "codigo": a.codigo,
                     "m": round(distancia_m(a.lat, a.lon, r.lineas), 1)} for a in o.con_coordenada] if r.lineas else []
    if o.solo_trazo and r.lineas:
        r.dist_punto_m = round(distancia_m(o.punto[0], o.punto[1], r.lineas), 1)
        # primero en la nota: así se lee que la fila no tiene estación
        r.avisos.insert(0, f"trazo sin estación de medición: solo el cauce, cerca de {o.ciudad or o.rio} "
                           f"(su punto queda a {r.dist_punto_m:.0f} m)")
    if nombre_normalizado(nombre) != nombre_normalizado(o.rio):
        r.avisos.append(f"alias: {'se buscó' if o.solo_trazo else 'ANA lo llama'} '{o.rio}', "
                        f"en la capa es '{r.nombre_capa}'")
    seguidos = tramos_seguidos(r)
    if r.alias.get("sigue_por") and r.lineas:
        if seguidos:
            nombres = sorted({t.nombre for t in seguidos})
            nombres = " y ".join([", ".join(nombres[:-1]), nombres[-1]]) if len(nombres) > 1 else nombres[0]
            ids = {(t.capa, t.id) for t in seguidos}
            de_ellos = [i for i, t in enumerate(r.tramos) if (t.capa, t.id) in ids]
            km = sum(longitud_km(por_tramo[i]) - dobles[i] / 2 for i in de_ellos)
            r.avisos.append(f"sigue aguas abajo por {nombres} (otros nombres del mismo cauce en la capa): "
                            f"{km:.2f} km de los {r.km} km")
            # sus registros no cuentan como otra orilla (más abajo): se dice aquí si traen las dos
            for i in de_ellos:
                largo = longitud_km(por_tramo[i])
                if dobles[i] > largo / 2:
                    r.avisos.append(f"{r.tramos[i].nombre}: la capa trae las dos orillas ({dobles[i] / largo:.0%} "
                                    "de sus líneas junto a otra): los km cuentan una")
        else:
            r.avisos.append(f"sigue_por: ningún tramo de {', '.join(r.alias['sigue_por'])} se une al trazo")
    propios = len(r.tramos) - len(seguidos)        # los de sigue_por son otro río: no cuentan como otra orilla
    if r.capa is ana_rios.IGN and propios > 1:
        r.avisos.append(f"IGN con {propios} registros unidos (en ríos anchos puede ser la otra orilla)")
    if r.capa is ana_rios.IGN:
        # las dos orillas en una sola línea con la boca a más de ORILLA_M no son un contorno y cuentan enteras (el
        # San Alejandro cierra a 47 m): una línea abierta que corre mucho junto a sí misma se avisa (un meandro
        # que vuelve junto al cauce corre poco)
        for l in r.lineas:
            largo = longitud_km([l])
            if largo < KM_JUNTO_A_SI:
                continue
            propio = km_dos_orillas([l], abiertas=True)
            if propio >= KM_JUNTO_A_SI and propio >= largo / 4:
                r.avisos.append(f"una línea abierta de {largo:.2f} km corre {propio:.2f} km junto a sí misma "
                                f"({propio / largo:.0%}; puntas a {haversine_km(l[0], l[-1]) * 1000:.0f} m): si son "
                                f"las dos orillas con la boca a más de {ORILLA_M} m, los km las cuentan enteras")
    if o.solo_trazo:
        # sin estación: el trazo debe pasar junto a su punto (2000 m o el radio_m de su entrada)
        if r.dist_punto_m > radio:
            msg = f"el trazo pasa a {r.dist_punto_m:.0f} m de su punto (más de {radio} m)"
            if forzar:
                r.avisos.append(msg + " [forzado]")
            else:
                r.motivo = msg + ": revisa el punto en solo_trazo de cauces_alias.json o usa --forzar"
                return r
    else:
        # estaciones de ANA que quedan lejos: se avisa (la coordenada de ANA puede ser la del túnel o la bocatoma)
        for d in r.distancias:
            if d["origen"] == "ana" and d["m"] > DIST_OK_M:
                r.avisos.append(f"estación {d['estacion']} a {d['m']:.0f} m del trazo")
        # una estación SENAMHI unida solo por el nombre del río no puede estar a 5 km: es otro río homónimo
        for d in list(r.distancias):
            if d["origen"] == "senamhi" and d["m"] > DIST_SENAMHI_M and d["codigo"] in o.ces:
                r.avisos.append(f"SENAMHI {d['codigo']} ({d['estacion']}) a {d['m'] / 1000:.1f} km: no se une a este río")
                o.ces.remove(d["codigo"])
                r.distancias.remove(d)
        dmin = r.dist_min_m
        if dmin is None or dmin > max(DIST_OK_M, radio if r.alias.get("radio_m") else 0):
            msg = f"ninguna estación a menos de {DIST_OK_M} m del trazo (la más cercana a {dmin:.0f} m)"
            if forzar:
                r.avisos.append(msg + " [forzado]")
            else:
                r.motivo = msg + ": agrega radio_m en cauces_alias.json o usa --forzar"
                return r
        elif dmin > DIST_OK_M:          # aceptado por el radio_m del alias: queda dicho en la nota
            cercana = min(r.distancias, key=lambda d: d["m"])
            r.avisos.append(f"la estación más cercana ({cercana['estacion']}) queda a {dmin:.0f} m del trazo "
                            f"(aceptado por radio_m del alias)")
    if r.km_declarado:
        # lo declarado por IGN también cuenta las dos orillas: se compara con todas las líneas, no con r.km
        largo = round(longitud_km(r.lineas), 2)
        razon = largo / r.km_declarado
        if razon > KM_MAX:
            msg = f"{largo} km frente a {r.km_declarado} km declarados ({razon:.0%}): parece doble línea (orillas)"
            if forzar:
                r.avisos.append(msg + " [forzado]")
            else:
                r.motivo = msg
                return r
        # con excluir_cerca_de quedar corto es lo esperado: su aviso ya dice los km que quedan
        if razon < KM_MIN and not recorte_km and not r.alias.get("excluir_cerca_de"):
            r.avisos.append(f"{largo} km frente a {r.km_declarado} km declarados ({razon:.0%})")
    return r


# ----------------------------------------------------------------------------- copias en disco
def guardar_copia(r: Resultado, carpeta: Path = COPIAS) -> Path:
    """FeatureCollection con los tramos elegidos (geometría tal como se guarda) y los datos de la consulta."""
    carpeta.mkdir(parents=True, exist_ok=True)
    fc = {
        "type": "FeatureCollection",
        "rio_ana": r.objetivo.rio_ana, "rio": r.objetivo.rio, "capa": r.capa.clave, "nombre_capa": r.nombre_capa,
        "fuente": r.capa.fuente, "fuente_url": r.capa.fuente_url, "atribucion": r.capa.atribucion,
        "licencia": ana_rios.LICENCIA, "url_consulta": r.url_consulta, "bytes_descargados": r.bytes,
        "descargado_en": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "features": [{"type": "Feature", "id": t.id,
                      "properties": {**t.props, "capa": t.capa},
                      "geometry": {"type": "MultiLineString", "coordinates": t.lineas}} for t in r.tramos],
    }
    ruta = carpeta / f"{r.objetivo.rio_ana}.geojson"
    ruta.write_text(json.dumps(fc, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    return ruta


def leer_copia(o: Objetivo, alias_rios: dict, carpeta: Path = COPIAS) -> Resultado | None:
    ruta = carpeta / f"{o.rio_ana}.geojson"
    if not ruta.is_file():
        return None
    fc = json.loads(ruta.read_text(encoding="utf-8"))
    capa = ana_rios.CAPAS[fc["capa"]]
    r = Resultado(objetivo=o, capa=capa, alias=alias_rios.get(o.rio_ana, {}), url_consulta=fc.get("url_consulta", ""),
                  bytes=int(fc.get("bytes_descargados") or 0), desde_copia=True)
    for f in fc["features"]:
        p = f["properties"]
        km = p.get(capa.campo_km)
        r.tramos.append(Tramo(capa=capa.clave, id=int(f["id"]), codigo=str(p.get(capa.campo_codigo) or ""),
                              nombre=p.get(capa.campo_nombre) or "", km_declarado=float(km) if km else None,
                              lineas=f["geometry"]["coordinates"], props=p))
    return r


# ----------------------------------------------------------------------------- BD
# estaciones de ANA: la última lectura de cada una en los últimos DIAS_ANA días (caudal_actual solo guarda
# ayer y hoy y queda vacía mientras ANA no responde); fecha, para quedarse con el nombre del río más nuevo
SQL_CAUDAL = f"""
select rio, departamento, estacion, lat, lon, fecha from (
  select distinct on (estacion, rio) estacion, rio, departamento, lat, lon, fecha
  from lectura_caudal
  where rio is not null and fecha >= (now() at time zone 'America/Lima')::date - {DIAS_ANA}
  order by estacion, rio, fecha desc, hora desc) u
order by rio, estacion
"""
# red hidrométrica de SENAMHI (migración hidrometria_senamhi), con la coordenada y el departamento de la
# tabla estacion cuando el catálogo no los trae
SQL_HAY_RED = "select to_regclass('public.hidro_senamhi_estacion') is not null"
SQL_RED = """
select h.codigo, h.nombre, h.rio, coalesce(h.departamento, e.departamento) as departamento,
       coalesce(h.lat, e.lat) as lat, coalesce(h.lon, e.lon) as lon
from hidro_senamhi_estacion h left join estacion e on e.cod = h.codigo
order by h.codigo
"""
SQL_AVISOS = """
select a.ce, a.titulo, count(*) as n, e.nombre, e.departamento, e.lat, e.lon
from aviso_hidrologico a left join estacion e on e.cod = a.ce
group by a.ce, a.titulo, e.nombre, e.departamento, e.lat, e.lon
"""
SQL_VIGILADOS = "select id, rio_ana, estacion_ana from rio_vigilado"
SQL_EXISTENTES = "select rio_ana, capa, km from rio_cauce order by rio_ana"
SQL_EXISTENTES_ANCHO = "select rio_ana, capa, km, ancho_min_m from rio_cauce order by rio_ana"
SQL_HAY_TABLA = "select to_regclass('public.rio_cauce') is not null"
# migración rio_cauce_ancho_min: sin la columna la prueba en seco lo dice y --aplicar no escribe
SQL_HAY_ANCHO_MIN = ("select exists (select 1 from information_schema.columns where table_schema = 'public' "
                     "and table_name = 'rio_cauce' and column_name = 'ancho_min_m')")
MIGRACION_ANCHO_MIN = "20261222130000_rio_cauce_ancho_min"
SQL_UPSERT = """
insert into rio_cauce (rio_ana, rio, nombre, departamento, estaciones, estaciones_senamhi, capa, nombre_capa, codigos,
                       tramos, km, km_declarado, dist_estacion_m, distancias, alias, nota, geom, geom_lejos,
                       fuente, fuente_url, licencia, atribucion, fecha_fuente, url_consulta, bytes, ancho_min_m)
values (%(rio_ana)s, %(rio)s, %(nombre)s, %(departamento)s, %(estaciones)s, %(estaciones_senamhi)s, %(capa)s,
        %(nombre_capa)s, %(codigos)s, %(tramos)s, %(km)s, %(km_declarado)s, %(dist_estacion_m)s, %(distancias)s::jsonb,
        %(alias)s, %(nota)s,
        st_multi(st_setsrid(st_geomfromgeojson(%(geom)s), 4326)),
        st_multi(st_simplifypreservetopology(st_setsrid(st_geomfromgeojson(%(geom)s), 4326), 0.00045)),
        %(fuente)s, %(fuente_url)s, %(licencia)s, %(atribucion)s, %(fecha_fuente)s, %(url_consulta)s, %(bytes)s,
        %(ancho_min_m)s)
on conflict (rio_ana) do update set
  rio = excluded.rio, nombre = excluded.nombre, departamento = excluded.departamento,
  -- sin --reemplazar-estaciones las listas se suman a las que ya tenía (caudal_actual solo guarda ayer y hoy)
  estaciones = case when %(reemplazar)s then excluded.estaciones else
    array(select distinct e from unnest(coalesce(rio_cauce.estaciones, '{}') || excluded.estaciones) as t(e) order by e) end,
  estaciones_senamhi = case when %(reemplazar)s then excluded.estaciones_senamhi else
    array(select distinct e from unnest(coalesce(rio_cauce.estaciones_senamhi, '{}') || excluded.estaciones_senamhi)
          as t(e) order by e) end,
  capa = excluded.capa, nombre_capa = excluded.nombre_capa,
  codigos = excluded.codigos, tramos = excluded.tramos, km = excluded.km, km_declarado = excluded.km_declarado,
  dist_estacion_m = excluded.dist_estacion_m, distancias = excluded.distancias, alias = excluded.alias,
  nota = excluded.nota, geom = excluded.geom, geom_lejos = excluded.geom_lejos, fuente = excluded.fuente,
  fuente_url = excluded.fuente_url, licencia = excluded.licencia, atribucion = excluded.atribucion,
  fecha_fuente = excluded.fecha_fuente, url_consulta = excluded.url_consulta, bytes = excluded.bytes,
  -- nulo sin mínimo en el alias: quitarlo de cauces_alias.json lo quita de la fila
  ancho_min_m = excluded.ancho_min_m, ts_carga = now()
"""
SQL_PODAR = "delete from rio_cauce where not (rio_ana = any(%s))"


def _dicts(cur) -> list[dict]:
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, fila)) for fila in cur.fetchall()]


def leer_bd(conn) -> tuple[list[dict], list[dict], list[dict], list[dict], list[dict], bool]:
    """
    (estaciones de ANA, avisos por estación y título, rio_vigilado, filas que ya hay en rio_cauce (con su
    ancho_min_m si la columna existe), red hidrométrica de SENAMHI: vacía si falta la tabla, si rio_cauce tiene
    la columna ancho_min_m).
    """
    with conn.cursor() as cur:
        cur.execute(SQL_CAUDAL)
        caudal = _dicts(cur)
        cur.execute(SQL_AVISOS)
        avisos = _dicts(cur)
        cur.execute(SQL_VIGILADOS)
        vigilados = _dicts(cur)
        cur.execute(SQL_HAY_TABLA)
        existentes, con_ancho_min = [], False
        if cur.fetchone()[0]:
            cur.execute(SQL_HAY_ANCHO_MIN)
            con_ancho_min = bool(cur.fetchone()[0])
            cur.execute(SQL_EXISTENTES_ANCHO if con_ancho_min else SQL_EXISTENTES)
            existentes = _dicts(cur)
        cur.execute(SQL_HAY_RED)
        red = []
        if cur.fetchone()[0]:
            cur.execute(SQL_RED)
            red = _dicts(cur)
    return caudal, avisos, vigilados, existentes, red, con_ancho_min


def fila(r: Resultado) -> dict:
    """
    La fila de rio_cauce (geometrías como GeoJSON para st_geomfromgeojson). Un río sin estación
    (solo_trazo) queda con estaciones y estaciones_senamhi vacías, distancias [] y dist_estacion_m nulo;
    su alias solo si el nombre en la capa no es el mismo río ('Río Moche' para 'Moche' no lo es).
    ancho_min_m: el de su entrada del alias o nulo; ValueError si no sirve (main lo revisa antes, errores_alias).
    """
    o = r.objetivo
    alias = r.alias.get("nombre")
    if o.solo_trazo and alias and nombre_normalizado(alias) == nombre_normalizado(o.rio):
        alias = None
    ancho_min, error = ancho_minimo(r.alias)
    if error:
        raise ValueError(f"{o.rio_ana}: {error} (cauces_alias.json)")
    return {
        "rio_ana": o.rio_ana, "rio": o.rio, "nombre": r.nombre,
        "departamento": ", ".join(sorted(o.departamentos)) or "s.d.",
        "estaciones": o.estaciones, "estaciones_senamhi": sorted(set(o.ces)),
        "capa": r.capa.clave, "nombre_capa": r.nombre_capa, "codigos": [t.codigo for t in r.tramos],
        "tramos": len(r.tramos), "km": r.km, "km_declarado": r.km_declarado, "dist_estacion_m": r.dist_min_m,
        "distancias": json.dumps(r.distancias, ensure_ascii=False),
        "alias": alias, "nota": "; ".join(r.avisos) or None,
        "geom": json.dumps({"type": "MultiLineString", "coordinates": r.lineas}),
        "fuente": r.capa.fuente, "fuente_url": r.capa.fuente_url, "licencia": ana_rios.LICENCIA,
        "atribucion": r.capa.atribucion, "fecha_fuente": r.capa.fecha_fuente,
        "url_consulta": r.url_consulta, "bytes": r.bytes, "ancho_min_m": ancho_min,
    }


def aplicar(conn, filas: list[dict], conservar: list[str], podar: bool = False,
            reemplazar_estaciones: bool = False) -> int:
    """
    Upsert de las filas en la transacción de conn (sin commit). Las listas de estaciones de una fila que
    ya existe se suman a las nuevas, salvo con reemplazar_estaciones. Con podar borra lo que no esté en
    conservar.
    """
    with conn.cursor() as cur:
        cur.executemany(SQL_UPSERT, [{**f, "reemplazar": reemplazar_estaciones} for f in filas])
        borrados = 0
        if podar:
            cur.execute(SQL_PODAR, (conservar,))
            borrados = cur.rowcount
    return borrados


# ----------------------------------------------------------------------------- resumen
def linea_resumen(r: Resultado) -> str:
    o = r.objetivo
    if r.motivo:
        return f"SIN TRAZO  {o.rio_ana:<22} {r.motivo}"
    dist = ", ".join(f"{d['estacion']} {d['m']:.0f} m" for d in sorted(r.distancias, key=lambda d: d["m"])[:3])
    if o.solo_trazo and r.dist_punto_m is not None:
        dist = f"punto de {o.ciudad or o.rio} {r.dist_punto_m:.0f} m"
    decl = f" (decl. {r.km_declarado})" if r.km_declarado else ""
    estado = "SOLO TRAZO" if o.solo_trazo else ("AVISO" if r.avisos else "OK")
    origen = " [copia]" if r.desde_copia else ""
    texto = (f"{estado:<10} {o.rio_ana:<22} {r.capa.clave:<9} '{r.nombre_capa}' {len(r.tramos)} tramos "
             f"{r.km} km{decl} | {dist}{origen}")
    minimo = r.ancho_min_m
    franja = (f"\n{'':11}franja de {ancho_franja(r.km, minimo)} m a cada lado del trazo (ancho_min_m {minimo} m; "
              f"por su largo, {ancho_franja(r.km)} m): {r.alias['ancho_por_que']}") if minimo else ""
    return texto + "".join(f"\n{'':11}- {a}" for a in r.avisos) + franja


def _texto_minimo(m: int | None) -> str:
    return f"{m} m" if m else "sin mínimo"


def resumen(resultados: list[Resultado], existentes: list[dict], con_ancho_min: bool = False) -> str:
    """
    Los totales de la corrida frente a rio_cauce (existentes: rio_ana, capa, km y, con con_ancho_min, el
    ancho_min_m guardado): ríos nuevos, los que sobran y los que tienen o cambian el ancho mínimo de la franja.
    """
    ok = [r for r in resultados if r.ok and not r.avisos and not r.objetivo.solo_trazo]
    con_aviso = [r for r in resultados if r.ok and r.avisos and not r.objetivo.solo_trazo]
    solo = [r for r in resultados if r.ok and r.objetivo.solo_trazo]
    sin = [r for r in resultados if not r.ok]
    en_bd = {e["rio_ana"] for e in existentes}
    nuevos = [r.objetivo.rio_ana for r in resultados if r.ok and r.objetivo.rio_ana not in en_bd]
    sobran = sorted(en_bd - {r.objetivo.rio_ana for r in resultados})
    partes = [f"{len(resultados)} ríos buscados: {len(ok)} bien, {len(con_aviso)} con aviso, {len(sin)} sin trazo"
              + (f", {len(solo)} solo trazo (sin estación: {', '.join(r.objetivo.rio_ana for r in solo)})" if solo else ""),
              f"km totales: {round(sum(r.km for r in resultados if r.ok), 1)}; "
              f"vértices: {sum(sum(len(l) for l in r.lineas) for r in resultados if r.ok)}"]
    if sin:
        partes.append("sin trazo: " + ", ".join(r.objetivo.rio_ana for r in sin))
    if nuevos:
        partes.append(f"sin fila todavía en rio_cauce ({len(nuevos)}): " + ", ".join(nuevos))
    if sobran:
        partes.append(f"en rio_cauce pero ya sin estación ni aviso ni solo_trazo ({len(sobran)}; se borran solo con "
                      "--podar): " + ", ".join(sobran))
    con_minimo = [r for r in resultados if r.ok and r.ancho_min_m]
    if con_minimo:
        partes.append(f"ancho mínimo de la franja ({len(con_minimo)}, cauces_alias.json): " + ", ".join(
            f"{r.objetivo.rio_ana} {r.ancho_min_m} m (por su largo, {ancho_franja(r.km)} m)" for r in con_minimo))
    if con_ancho_min:
        guardado = {e["rio_ana"]: e.get("ancho_min_m") for e in existentes}
        cambian = [(r.objetivo.rio_ana, guardado[r.objetivo.rio_ana], r.ancho_min_m) for r in resultados
                   if r.ok and r.objetivo.rio_ana in guardado and guardado[r.objetivo.rio_ana] != r.ancho_min_m]
        if cambian:
            partes.append(f"ancho_min_m que cambia en rio_cauce ({len(cambian)}): " + ", ".join(
                f"{rio} de {_texto_minimo(antes)} a {_texto_minimo(despues)}" for rio, antes, despues in cambian))
    return "\n".join(partes)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Carga el trazo de los ríos con estación de ANA o de SENAMHI "
                                             "y de los de solo_trazo (rio_cauce).")
    ap.add_argument("--rio", default=None, help="solo ese río (rio_ana, nombre literal de ANA o SENAMHI o uno de solo_trazo)")
    ap.add_argument("--aplicar", action="store_true", help="escribe en la BD (sin esto es prueba en seco)")
    ap.add_argument("--forzar", action="store_true", help="guarda también los ríos que no pasan la validación de distancia o km")
    ap.add_argument("--recorte", type=float, default=None, metavar="KM", help="recorta el trazo a KM km de las estaciones")
    ap.add_argument("--desde-copia", action="store_true", help="usa las copias de backend/data/cauces/ en vez de GeoSNIRH")
    ap.add_argument("--sin-copia", action="store_true", help="no guarda copias en backend/data/cauces/")
    ap.add_argument("--copias", type=Path, default=COPIAS, metavar="DIR", help="carpeta de las copias")
    ap.add_argument("--podar", action="store_true", help="con --aplicar, borra los ríos que ya no se buscan")
    ap.add_argument("--reemplazar-estaciones", action="store_true",
                    help="con --aplicar, las listas de estaciones quedan solo con las de esta corrida "
                         "(sin esto se suman)")
    args = ap.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    if hasattr(sys.stdout, "reconfigure"):          # nombres con tilde en la consola de Windows
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    if args.podar and args.rio:
        log.error("--podar no se combina con --rio: borraría todos los demás ríos.")
        return 1

    try:
        with conectar() as conn:
            caudal, avisos, vigilados, existentes, red, con_ancho_min = leer_bd(conn)
    except RuntimeError as e:
        log.error("%s Corre el cargador dentro del contenedor worker.", e)
        return 2
    alias = leer_alias()
    errores = errores_alias(alias)
    if errores:
        for e in errores:
            log.error("cauces_alias.json, %s", e)
        log.error("Corrige el ancho mínimo en backend/data/rios/cauces_alias.json: no se buscó ningún río.")
        return 1
    objetivos, notas = armar_objetivos(caudal, avisos, vigilados, alias, red)
    for n in notas:
        log.info("%s", n)
    if args.rio:
        pedido = slug(args.rio)
        objetivos = [o for o in objetivos if o.rio_ana == pedido or o.rio == args.rio]
        if not objetivos:
            log.error("No hay ningún río '%s' con estación de ANA o de SENAMHI ni en solo_trazo", args.rio)
            return 1
    log.info("%d ríos por buscar (%d estaciones de ANA, %d de SENAMHI, %d sin estación por solo_trazo)",
             len(objetivos), sum(len(o.estaciones) for o in objetivos), sum(len(o.ces) for o in objetivos),
             sum(1 for o in objetivos if o.solo_trazo))
    alias_rios = alias_por_rio(objetivos, alias)

    resultados: list[Resultado] = []
    for o in objetivos:
        r = leer_copia(o, alias_rios, args.copias) if args.desde_copia else None
        if r is not None:
            r = completar(r, r.alias.get("nombre") or o.rio, radio_de(o, r.alias), args.recorte, args.forzar,
                          args.copias)
        else:
            try:
                r = emparejar(o, alias_rios, recorte_km=args.recorte, forzar=args.forzar, copias=args.copias)
            except (OSError, ValueError) as e:
                r = Resultado(objetivo=o, alias=alias_rios.get(o.rio_ana, {}), motivo=f"GeoSNIRH falló: {e}")
            if r.ok and not args.sin_copia:
                guardar_copia(r, args.copias)
        resultados.append(r)
        print(linea_resumen(r), flush=True)
    if args.rio:     # con --rio se compara solo con ese río: las demás filas no "sobran"
        existentes = [e for e in existentes if e["rio_ana"] in {o.rio_ana for o in objetivos}]
    print(resumen(resultados, existentes, con_ancho_min), flush=True)
    if not args.aplicar:
        if not con_ancho_min:
            log.warning("rio_cauce no tiene la columna ancho_min_m (ancho mínimo de la franja): aplica la migración "
                        "%s (supabase/migrations/) antes de --aplicar; sin ella --aplicar no escribe nada.",
                        MIGRACION_ANCHO_MIN)
        log.info("Prueba en seco: no se escribió nada. Usa --aplicar para guardar.")
        return 0

    filas = [fila(r) for r in resultados if r.ok]
    conservar = [o.rio_ana for o in objetivos]
    try:
        with conectar() as conn:   # una sola transacción: commit al salir, rollback si algo falla
            with conn.cursor() as cur:
                cur.execute(SQL_HAY_TABLA)
                if not cur.fetchone()[0]:
                    log.error("Falta la tabla rio_cauce: aplica antes la migración rio_cauce (supabase/migrations/).")
                    return 2
                cur.execute(SQL_HAY_ANCHO_MIN)
                if not cur.fetchone()[0]:
                    log.error("Falta la columna ancho_min_m de rio_cauce: aplica antes la migración %s "
                              "(supabase/migrations/). No se escribió nada.", MIGRACION_ANCHO_MIN)
                    return 2
            borrados = aplicar(conn, filas, conservar, podar=args.podar,
                               reemplazar_estaciones=args.reemplazar_estaciones)
    except RuntimeError as e:
        log.error("%s", e)
        return 2
    log.info("Guardado: %d ríos en rio_cauce (%d borrados por --podar); %d quedaron sin trazo y no se tocaron.",
             len(filas), borrados, sum(1 for r in resultados if not r.ok))
    return 0


if __name__ == "__main__":
    sys.exit(main())
