"""
Cargador de los cauces nacionales (backend/mapas/cargar_cauces.py) y su conector (connectors/ana_rios.py):
normalización y comodín de nombres, parseo de respuestas reales de GeoSNIRH (muestras chicas en
tests/muestras/ana_rios_*.json), emparejamiento por nombre + cercanía, unión de tramos, recorte,
validación, copias en disco y el --aplicar con la BD simulada. También los ríos sin estación
(bloque solo_trazo: búsqueda desde su punto, validación a 2000 m, fila sin estaciones) y la opción
excluir_cerca_de (corte de lo que repite otro río o el trazo de rio_vigilado y de los pedazos sueltos,
que se conserva al recargar la copia), con el alias y las copias reales del repo. Las estaciones: las
de ANA de 90 días de lectura_caudal, los avisos sin fila en la tabla estacion con la coordenada de la
red hidrométrica de SENAMHI (hidro_senamhi_estacion), las estaciones de la red sin aviso, el bloque
estaciones_senamhi que fija el río de un código, la opción sigue_por (el San Juan sigue por el Chico
y el Matagente hasta el mar), la opción quitar_sueltos (el pedazo suelto del registro del San Juan) y
los km de una orilla de la Carta Nacional, que dibuja los ríos anchos con las dos, y el ancho mínimo de la
franja (ancho_min_m del alias, con su motivo; la migración rio_cauce_ancho_min y la vista con ese mínimo). Sin red
ni psycopg: emparejar toma ana_rios._bajar al llamar y las pruebas lo reemplazan.
"""
import io
import json
import logging
import math
import re
import tempfile
import tracemalloc
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

from backend.connectors import ana_rios as ar
from backend.mapas import cargar_cauces as cc

MUESTRAS = Path(__file__).parent / "muestras"
RIMAC = (MUESTRAS / "ana_rios_rj056_rimac_chosica_2km.json").read_bytes()
INGENIO = (MUESTRAS / "ana_rios_rj056_quebrada_ingenio.json").read_bytes()
MASHCON = (MUESTRAS / "ana_rios_ign_mashcon_2km.json").read_bytes()
VACIO = b'{"type":"FeatureCollection","features":[]}'
SUPABASE = Path(__file__).resolve().parents[2] / "supabase"
CHOSICA = (-11.92986, -76.68964)


def _linea(lon0, lat0, lon1, lat1, n=5):
    return [[round(lon0 + (lon1 - lon0) * i / (n - 1), 6), round(lat0 + (lat1 - lat0) * i / (n - 1), 6)] for i in range(n)]


def _tramo(id_, codigo, nombre, lineas, km=None, capa="ana_rj056"):
    return ar.Tramo(capa=capa, id=id_, codigo=codigo, nombre=nombre, km_declarado=km, lineas=lineas, props={})


def _fc(*tramos, excedido=False):
    """Respuesta f=geojson como la de ArcGIS, armada con Tramos."""
    campo = {"ana_rj056": ("NOMBRE_CA", "CODIGO_CA", "LONG_KM"), "ana_ign": ("NOMBRE_COMPLETO", "IDE_CUERPO_AGUA", "NUM_LONGITUD")}
    feats = []
    for t in tramos:
        n, c, k = campo[t.capa]
        feats.append({"type": "Feature", "id": t.id, "properties": {n: t.nombre, c: t.codigo, k: t.km_declarado},
                      "geometry": {"type": "MultiLineString", "coordinates": t.lineas}})
    d = {"type": "FeatureCollection", "features": feats}
    if excedido:
        d["exceededTransferLimit"] = True
    return json.dumps(d).encode()


class Descargas:
    """descargar(url) de mentira: responde según la capa y el comodín que lleva la URL, y cuenta."""

    def __init__(self, respuestas):
        self.respuestas, self.urls = respuestas, []

    def __call__(self, url):
        self.urls.append(url)
        capa = "rj" if "NOMBRE_CA" in url else "ign"
        for (c, patron), cuerpo in self.respuestas.items():
            if c == capa and patron in url:
                return cuerpo.pop(0) if isinstance(cuerpo, list) else cuerpo
        return VACIO


class TestNombres(unittest.TestCase):
    def test_normalizado(self):
        self.assertEqual(ar.nombre_normalizado("Río Jequetepeque"), "jequetepeque")
        self.assertEqual(ar.nombre_normalizado("Rio  Mashcon"), "mashcon")
        self.assertEqual(ar.nombre_normalizado("Quebrada Ingenio"), "ingenio")
        self.assertEqual(ar.nombre_normalizado("Río Santiago"), "santiago")
        self.assertEqual(ar.nombre_normalizado("Madre De Dios"), "madre de dios")
        self.assertEqual(ar.nombre_normalizado("MARAÑÓN"), "maranon")
        self.assertEqual(ar.nombre_normalizado(None), "")

    def test_comodin(self):
        # cada letra acentuable pasa a '_' porque ANA escribe la tilde a veces sí y a veces no
        self.assertEqual(ar.patron_like("Rímac"), "% R_M_C")
        self.assertEqual(ar.patron_like("Río Marañón"), "% M_R____")
        self.assertEqual(ar.patron_like("Cañete"), "% C___T_")
        self.assertEqual(ar.patron_like("Madre De Dios"), "% M_DR_ D_ D__S")
        self.assertEqual(ar.where_nombre(ar.IGN, "Mashcon"), "UPPER(NOMBRE_COMPLETO) LIKE '% M_SHC__'")
        self.assertEqual(ar.patron_like("O'Higgins"), "% _''H_GG__S")

    def test_slug(self):
        self.assertEqual(cc.slug("Chancay Lambayeque"), "chancay_lambayeque")
        self.assertEqual(cc.slug("Río Santiago"), "santiago")
        self.assertEqual(cc.slug("Madre De Dios"), "madre_de_dios")
        self.assertEqual(cc.slug("El Ingenio"), "el_ingenio")

    def test_url_consulta(self):
        url = ar.url_consulta(ar.RJ056, ar.where_nombre(ar.RJ056, "Rímac"), punto=CHOSICA)
        self.assertTrue(url.startswith("https://geosnirh.ana.gob.pe/server/rest/services/P%C3%BAblico/Rios/MapServer/37/query?"))
        for trozo in ("f=geojson", "outSR=4326", "geometryPrecision=5", "maxAllowableOffset=5e-05",
                      "geometry=-76.68964%2C-11.92986", "distance=2000", "units=esriSRUnit_Meter",
                      "spatialRel=esriSpatialRelIntersects", "resultOffset=0", "resultRecordCount=5000"):
            self.assertIn(trozo, url)
        self.assertNotIn("distance", ar.url_consulta(ar.IGN, "1=1"))
        self.assertIn("resultRecordCount=2000", ar.url_consulta(ar.IGN, "1=1"))

    def test_titulo_aviso(self):
        self.assertEqual(cc.titulo_aviso("INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN"), ("MASHCÓN", "MASHCÓN"))
        self.assertEqual(cc.titulo_aviso("SITUACIÓN ACTUAL DEL DESCENSO DEL NIVEL DEL RIO AMAZONAS - ESTACIÓN TAMSHIYACU"),
                         ("AMAZONAS", "TAMSHIYACU"))
        self.assertEqual(cc.titulo_aviso("INCREMENTO DEL NIVEL DEL RÍO UCAYALI - ESTACIÓN PUCALLPA - COHIDRO"),
                         ("UCAYALI", "PUCALLPA - COHIDRO"))
        self.assertIsNone(cc.titulo_aviso("AVISO SIN FORMATO"))


class TestParsear(unittest.TestCase):
    def test_muestras_reales(self):
        tramos, excedido = ar.parsear(RIMAC, ar.RJ056)
        self.assertFalse(excedido)
        self.assertEqual(len(tramos), 1)
        t = tramos[0]
        self.assertEqual((t.id, t.codigo, t.nombre, t.capa), (518, "1375543", "Río Rímac", "ana_rj056"))
        self.assertAlmostEqual(t.km_declarado, 34.59141)
        self.assertEqual(t.vertices, 61)
        self.assertEqual(t.props["NOMBRE_UH"], "Cuenca Rímac")
        self.assertAlmostEqual(cc.longitud_km(t.lineas), 34.5, delta=0.3)       # el offset de 33 m apenas acorta
        self.assertLess(cc.distancia_m(*CHOSICA, t.lineas), 150)                # pasa junto a la estación Chosica
        q, _ = ar.parsear(INGENIO, ar.RJ056)
        self.assertEqual((q[0].nombre, q[0].codigo, q[0].vertices), ("Quebrada Ingenio", "13726", 279))
        self.assertEqual(ar.nombre_normalizado(q[0].nombre), "ingenio")
        m, _ = ar.parsear(MASHCON, ar.IGN)
        self.assertEqual((m[0].id, m[0].codigo, m[0].nombre, m[0].capa), (5553, "5597", "Río Mashcon", "ana_ign"))
        self.assertAlmostEqual(m[0].km_declarado, 6.531, places=2)
        self.assertLess(cc.distancia_m(-7.165, -78.4783, m[0].lineas), 60)      # estación Mashcón

    def test_error_y_formatos(self):
        with self.assertRaisesRegex(ValueError, "error 400"):
            ar.parsear(b'{"error":{"code":400,"message":"Invalid query","details":[]}}', ar.RJ056)
        with self.assertRaisesRegex(ValueError, "FeatureCollection"):
            ar.parsear(b'{"type":"Feature"}', ar.RJ056)
        with self.assertRaisesRegex(ValueError, "Polygon"):
            ar.parsear(b'{"type":"FeatureCollection","features":[{"type":"Feature","id":1,"properties":{},'
                       b'"geometry":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,0]]]}}]}', ar.RJ056)
        # exceededTransferLimit en cualquiera de sus dos formas; sin geometría se salta
        datos = {"type": "FeatureCollection", "properties": {"exceededTransferLimit": True},
                 "features": [{"type": "Feature", "id": 7, "properties": {"OBJECTID_1": 7}, "geometry": None}]}
        tramos, excedido = ar.parsear(json.dumps(datos).encode(), ar.RJ056)
        self.assertEqual((tramos, excedido), ([], True))
        # LineString con z y MultiLineString
        datos = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "id": 1, "properties": {"NOMBRE_CA": "Río X", "CODIGO_CA": "1", "LONG_KM": 1},
             "geometry": {"type": "LineString", "coordinates": [[-78, -7, 100], [-78.01, -7.01, 90]]}},
            {"type": "Feature", "id": 2, "properties": {"NOMBRE_CA": "Río X", "CODIGO_CA": "2", "LONG_KM": None},
             "geometry": {"type": "MultiLineString", "coordinates": [[[-78, -7], [-78, -7.1]], [[-78, -7.1]]]}}]}
        tramos, _ = ar.parsear(json.dumps(datos).encode(), ar.RJ056)
        self.assertEqual([t.lineas for t in tramos], [[[[-78.0, -7.0], [-78.01, -7.01]]], [[[-78.0, -7.0], [-78.0, -7.1]]]])
        self.assertIsNone(tramos[1].km_declarado)

    def test_paginacion(self):
        a, b = _tramo(1, "1", "Río X", [_linea(-78, -7, -78, -7.1)]), _tramo(2, "2", "Río X", [_linea(-78, -7.1, -78, -7.2)])
        d = Descargas({("rj", "resultOffset=0"): _fc(a, excedido=True), ("rj", "resultOffset=1"): _fc(b)})
        with mock.patch.object(ar.time, "sleep"):
            tramos, url, nbytes = ar.consultar(ar.RJ056, "1=1", descargar=d)
        self.assertEqual([t.id for t in tramos], [1, 2])
        self.assertEqual(len(d.urls), 2)
        self.assertIn("resultOffset=0", url)
        self.assertEqual(nbytes, len(_fc(a, excedido=True)) + len(_fc(b)))

    def test_buscar_cerca_confirma_el_nombre(self):
        d = Descargas({("rj", "R_M_C"): RIMAC})
        tramos, _, _ = ar.buscar_cerca(ar.RJ056, "Rímac", CHOSICA, descargar=d)
        self.assertEqual([t.codigo for t in tramos], ["1375543"])
        # el comodín también trae 'Apurímac' ('%R_M_C' casa con 'APURIMAC'): se descarta en el cliente
        tramos, _, _ = ar.buscar_cerca(ar.RJ056, "Apurímac", CHOSICA, descargar=d)
        self.assertEqual(tramos, [])


class TestGeometria(unittest.TestCase):
    def test_distancias_y_largo(self):
        linea = [[-78.0, -7.0], [-78.0, -7.1]]              # 11,1 km hacia el sur
        self.assertAlmostEqual(cc.haversine_km(linea[0], linea[1]), 11.12, places=1)
        self.assertAlmostEqual(cc.longitud_km([linea]), 11.12, places=1)
        self.assertAlmostEqual(cc.distancia_m(-7.05, -78.0, [linea]), 0, delta=0.5)       # sobre la línea
        self.assertAlmostEqual(cc.distancia_m(-7.05, -78.001, [linea]), 110.5, delta=1)   # 0,001° al oeste
        self.assertAlmostEqual(cc.distancia_m(-7.2, -78.0, [linea]), 11_120, delta=20)    # más allá del extremo
        self.assertTrue(cc.en_peru([linea]))
        self.assertFalse(cc.en_peru([[[-7.0, -78.0], [-7.1, -78.0]]]))                  # lat y lon invertidas

    def test_unir_tramos(self):
        semilla = _tramo(1, "1375583", "Río Chancay", [_linea(-76.9, -11.3, -76.8, -11.3)])
        unido = _tramo(2, "1375581", "Río Chancay", [_linea(-76.8, -11.3, -76.7, -11.25)])      # toca el extremo
        encadenado = _tramo(3, "1375585", "Río Chancay", [_linea(-76.7001, -11.25, -76.6, -11.2)])  # a 11 m del 2
        lambayeque = _tramo(4, "137769", "Río Chancay", [_linea(-79.4, -6.6, -79.3, -6.65)])     # el homónimo
        tramos = cc.unir_tramos([lambayeque, encadenado, unido, semilla], [semilla])
        self.assertEqual([t.id for t in tramos], [2, 1, 3])      # ordenados por código
        self.assertNotIn(4, [t.id for t in tramos])
        # la semilla entra aunque la lista completa no la traiga
        self.assertEqual([t.id for t in cc.unir_tramos([lambayeque], [semilla])], [1])

    def test_recortar(self):
        linea = _linea(-78.0, -7.0, -78.0, -8.0, n=101)        # 111 km, un vértice cada 1,1 km
        corto = cc.recortar([linea], [(-7.5, -78.0)], 10)
        self.assertEqual(len(corto), 1)
        self.assertAlmostEqual(cc.longitud_km(corto), 18.9, delta=1.2)   # los vértices van cada 1,1 km
        self.assertEqual(cc.recortar([linea], [(-7.5, -78.0), (-7.9, -78.0)], 5), cc.recortar([linea], [(-7.5, -78.0), (-7.9, -78.0)], 5))
        self.assertEqual(len(cc.recortar([linea], [(-7.5, -78.0), (-7.9, -78.0)], 5)), 2)   # dos ventanas separadas
        self.assertEqual(cc.recortar([linea], [(-6.0, -78.0)], 5), [])                       # ancla lejos: nada

    def test_quitar_cerca_y_grupos_unidos(self):
        linea = _linea(-78.0, -7.0, -78.0, -8.0, n=101)          # 111 km, un vértice cada 1,1 km
        otro = _linea(-78.0005, -7.25, -78.0005, -7.65, n=41)    # 55 m al oeste, de -7,25 a -7,65
        resto = cc.quitar_cerca([linea], [otro], 300)
        self.assertEqual(len(resto), 2)                           # el tramo repetido parte la línea en dos
        self.assertEqual((resto[0][-1][1], resto[1][0][1]), (-7.24, -7.66))
        self.assertAlmostEqual(cc.longitud_km(resto), 111.3 - 46.8, delta=0.5)
        self.assertEqual(cc.quitar_cerca(resto, [otro], 300), resto)            # cortar dos veces no quita más
        self.assertEqual(cc.quitar_cerca([linea], [otro], 30), [linea])         # a 30 m no lo toca
        self.assertEqual(cc.quitar_cerca([linea], [], 300), [linea])
        # dos pedazos separados por 46 km son dos grupos; uno que toca el extremo de otro, el mismo grupo
        self.assertEqual(sorted(map(sorted, cc.grupos_unidos(resto))), [[0], [1]])
        pegado = _linea(-78.0, -8.0, -77.9, -8.1)
        self.assertEqual(sorted(map(sorted, cc.grupos_unidos(resto + [pegado]))), [[0], [1, 2]])
        self.assertEqual(cc.lineas_de_copia({"features": [
            {"geometry": {"type": "MultiLineString", "coordinates": [linea, [[0, 0]]]}},
            {"geometry": {"type": "LineString", "coordinates": otro}}, {"geometry": None}]}), [linea, otro])

    def test_km_dos_orillas(self):
        # la Carta Nacional dibuja los ríos anchos con las dos orillas: dos líneas a 99 m
        izq = _linea(-78.0, -7.0, -78.0, -7.1, n=11)                  # 11,12 km hacia el sur
        der = _linea(-78.0009, -7.0, -78.0009, -7.1, n=11)            # la otra orilla, 99 m al oeste
        largo = cc.longitud_km([izq])
        self.assertAlmostEqual(cc.km_dos_orillas([izq, der]), 2 * largo, delta=0.01)
        self.assertEqual(cc.km_dos_orillas([izq]), 0.0)
        # a 331 m ya no es la otra orilla
        self.assertEqual(cc.km_dos_orillas([izq, _linea(-78.003, -7.0, -78.003, -7.1, n=11)]), 0.0)
        # media orilla: la mitad de abajo de izq y toda la otra; de izq, 99 m más arriba de la punta de la otra,
        # mientras le queda al costado (a 45° o más: sin mirar al costado serían 109 m, hasta 150 m de la punta)
        media = _linea(-78.0009, -7.05, -78.0009, -7.1, n=6)
        self.assertAlmostEqual(cc.km_dos_orillas([izq, media]), 2 * largo / 2 + 0.099, delta=0.002)
        # el cauce que sigue queda adelante y un afluente llega de frente: no cuentan aunque corran a menos de 150 m
        sigue = _linea(-78.0, -7.1, -78.0, -7.2, n=11)                # empieza donde acaba izq
        afluente = _linea(-78.02, -7.05, -78.0, -7.05)                # llega a la mitad de izq
        self.assertEqual(cc.km_dos_orillas([izq, sigue, afluente]), 0.0)

    def test_km_dos_orillas_pedazos_de_una_linea(self):
        # la Carta Nacional parte un cauce en pedazos, pegados o con huecos: el que sigue queda adelante, no al
        # costado, aunque esté a menos de 150 m (contaban como otra orilla: 7 km de 7 km)
        d = 0.00063                                                   # 70 m de latitud
        pegados = [[[-78.0, round(-7.0 - k * d, 6)], [-78.0, round(-7.0 - (k + 1) * d, 6)]] for k in range(100)]
        con_huecos = [[[-78.0, round(-7.0 - k * (d + 0.00018), 6)], [-78.0, round(-7.0 - k * (d + 0.00018) - d, 6)]]
                      for k in range(100)]                            # 20 m entre uno y otro
        self.assertAlmostEqual(cc.longitud_km(pegados), 7.0, delta=0.01)
        self.assertEqual(cc.km_dos_orillas(pegados), 0.0)
        self.assertEqual(cc.km_dos_orillas(con_huecos), 0.0)
        # también en curva: pedazos de 23 m sobre un arco de 300 m de radio
        r, c = 300 / 111_320, math.cos(math.radians(7))
        arco = [[round(-78.0 + r * math.cos(k * math.pi / 40) / c, 6), round(-7.0 + r * math.sin(k * math.pi / 40), 6)]
                for k in range(41)]
        self.assertEqual(cc.km_dos_orillas([arco[k:k + 2] for k in range(40)]), 0.0)

    def test_km_dos_orillas_corren_juntas(self):
        # cada una corre al menos 300 m (JUNTO_M) al costado de la otra: un pedazo más corto junto a la orilla no
        # es la otra orilla; con 310 m cuentan el pedazo y lo de izq que lo tiene al costado (99 m más a cada lado)
        izq = _linea(-78.0, -7.0, -78.0, -7.1, n=11)

        def corta(metros):
            return [[-78.0009, -7.05], [-78.0009, round(-7.05 - metros / 111_000, 6)]]

        self.assertEqual(cc.km_dos_orillas([izq, corta(290)]), 0.0)
        self.assertAlmostEqual(cc.km_dos_orillas([izq, corta(310)]), 2 * 0.309 + 0.198, delta=0.005)

    def test_km_dos_orillas_desde_un_nudo(self):
        # las dos orillas o los dos brazos de una isla salen del mismo nudo: se tocan y cuentan igual (las líneas
        # que se tocaban no contaban: el San Juan, el Huancabamba y el Zapatilla quedaban largos)
        izq = _linea(-78.0, -7.0, -78.0, -7.1, n=11)
        largo = cc.longitud_km([izq])
        der = [[-78.0, -7.0], [-78.0009, -7.001]] + _linea(-78.0009, -7.01, -78.0009, -7.1, n=10)
        self.assertAlmostEqual(cc.km_dos_orillas([izq, der]), 2 * largo, delta=0.1)
        brazo = [[-78.0, -7.02], [-78.0009, -7.021]] + _linea(-78.0009, -7.03, -78.0009, -7.07, n=5) + [[-78.0, -7.071]]
        self.assertAlmostEqual(cc.km_dos_orillas([izq, brazo]), 2 * cc.longitud_km([brazo]), delta=0.1)

    def test_km_dos_orillas_contorno(self):
        # una sola línea que baja por una orilla y sube por la otra (puntas a 99 m): un contorno, como el San
        # Alejandro de la Carta Nacional; se mira contra sí misma con lo que queda a más de 300 m de recorrido:
        # cuenta todo menos 150 m de cada orilla junto a las puntas y 100 m junto a la vuelta (no contaba nada)
        izq = _linea(-78.0, -7.0, -78.0, -7.1, n=11)
        largo = cc.longitud_km([izq])
        contorno = izq + _linea(-78.0009, -7.1, -78.0009, -7.0, n=11)
        self.assertAlmostEqual(cc.km_dos_orillas([contorno]), 2 * largo - 0.5, delta=0.01)
        # una línea abierta (puntas a 5,6 km) no se mira contra sí misma: un meandro que vuelve es el mismo cauce
        horquilla = izq + _linea(-78.0009, -7.1, -78.0009, -7.05, n=6)
        self.assertEqual(cc.km_dos_orillas([horquilla]), 0.0)
        # con abiertas=True es al revés: la abierta se mira contra sí misma (las dos mitades de abajo menos unos 100 m
        # de cada una junto a la vuelta, y 99 m de izq más arriba de la punta) y el contorno no
        self.assertAlmostEqual(cc.km_dos_orillas([horquilla], abiertas=True), largo - 0.2 + 0.099, delta=0.01)
        self.assertEqual(cc.km_dos_orillas([contorno], abiertas=True), 0.0)

    def test_km_dos_orillas_segmentos_largos(self):
        # cada segmento se anota en las celdas por las que pasa, no en todas las de su caja: dos orillas de un solo
        # segmento de 63 km en diagonal, a 102 m (con la caja eran ~88 000 celdas y unos 45 MB; con una punta perdida
        # en [0, 0] o lat y lon invertidas, cientos de millones de celdas)
        izq = [[-78.0, -7.0], [-77.6, -7.4]]
        der = [[-77.9987, -7.0], [-77.5987, -7.4]]
        ya = tracemalloc.is_tracing()
        if not ya:
            tracemalloc.start()
        tracemalloc.reset_peak()
        antes = tracemalloc.get_traced_memory()[0]
        try:
            dobles = cc.km_dos_orillas([izq, der], paso_m=100)
            pico = tracemalloc.get_traced_memory()[1] - antes
        finally:
            if not ya:
                tracemalloc.stop()
        self.assertAlmostEqual(dobles, 2 * cc.longitud_km([izq]), delta=0.3)
        self.assertLess(pico, 5_000_000)


CAUDAL = [
    {"rio": "Rímac", "departamento": "Lima", "estacion": "Chosica", "lat": -11.92986, "lon": -76.68964},
    {"rio": "Rímac", "departamento": "Lima", "estacion": "San Mateo", "lat": -11.7601, "lon": -76.3011},
    {"rio": "Santa", "departamento": "Áncash", "estacion": "San Pedro", "lat": -9.60776, "lon": -77.50963},
    {"rio": "Charanal", "departamento": "Piura", "estacion": "San Pedro", "lat": -5.07954, "lon": -80.0162},
    {"rio": "Mashcon", "departamento": "Cajamarca", "estacion": "Mashcón", "lat": -7.165, "lon": -78.4783},
    {"rio": "Salcca", "departamento": "Cusco", "estacion": "Salcca", "lat": -14.16991, "lon": -71.23186},
    {"rio": "Marañón", "departamento": "Loreto", "estacion": "Nauta", "lat": -4.5146, "lon": -73.5831},
    {"rio": "Marañón", "departamento": "Cajamarca", "estacion": "Balsas", "lat": -6.8448, "lon": -78.0301},
    {"rio": "Titicaca", "departamento": "Puno", "estacion": "Muelle Enafer", "lat": None, "lon": None},
]
AVISOS = [
    {"ce": "47278214", "titulo": "INCREMENTO DEL CAUDAL DEL RÍO RÍMAC - ESTACIÓN CHOSICA", "n": 19, "nombre": "CHOSICA",
     "departamento": "Lima", "lat": -11.92986, "lon": -76.68964},
    {"ce": "114118", "titulo": "INCREMENTO DEL NIVEL DEL RÍO VILCANOTA - ESTACIÓN SALCCA", "n": 7, "nombre": "SALCCA",
     "departamento": "Cusco", "lat": -14.16991, "lon": -71.23186},
    {"ce": "114118", "titulo": "INCREMENTO DEL NIVEL DEL RÍO SALCCA - ESTACIÓN SALCCA", "n": 20, "nombre": "SALCCA",
     "departamento": "Cusco", "lat": -14.16991, "lon": -71.23186},
    {"ce": "472B3006", "titulo": "SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO MARAÑÓN - ESTACIÓN CUMBA", "n": 3, "nombre": "CUMBA",
     "departamento": "Cajamarca", "lat": -5.94135, "lon": -78.66413},
    {"ce": "221804", "titulo": "INCREMENTO DEL NIVEL DEL RÍO BIAVO - ESTACIÓN BIAVO", "n": 1, "nombre": "BIAVO",
     "departamento": "San Martín", "lat": -7.25497, "lon": -76.47778},
    {"ce": "210503", "titulo": "SITUACIÓN ACTUAL DEL CAUDAL DEL RÍO PIURA - ESTACIÓN PUENTE EGUIGUREN", "n": 1,
     "nombre": None, "departamento": None, "lat": None, "lon": None},
    {"ce": "220213", "titulo": "INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN", "n": 24, "nombre": "MASHCON",
     "departamento": "Cajamarca", "lat": -7.165, "lon": -78.47833},
    {"ce": "999", "titulo": "AVISO SIN FORMATO", "n": 1, "nombre": None, "departamento": None, "lat": None, "lon": None},
]
VIGILADOS = [{"id": "mashcon", "rio_ana": "Mashcon", "estacion_ana": "Mashcón"}]
ALIAS = {"rios": {"titicaca": {"sin_trazo": "Es el lago Titicaca: no hay cauce."}}, "senamhi": {"biavo": "biabo"}}
# red hidrométrica de SENAMHI (hidro_senamhi_estacion, con la coordenada de la tabla estacion si falta)
RED = [
    {"codigo": "210503", "nombre": "PUENTE EGUIGUREN", "rio": "Piura", "departamento": None, "lat": -5.18792, "lon": -80.625},
    {"codigo": "212607", "nombre": "PUENTE HUACHIPA", "rio": "Rímac", "departamento": "Lima", "lat": -12.01283, "lon": -76.89542},
    {"codigo": "260501", "nombre": "LIMBANI", "rio": "Limbani", "departamento": "Puno", "lat": -14.1522, "lon": -69.6907},
    {"codigo": "47265686", "nombre": "SIBAYO", "rio": "Colca", "departamento": "Arequipa", "lat": -15.494169, "lon": -71.463688},
    {"codigo": "47278214", "nombre": "CHOSICA", "rio": "Rímac", "departamento": "Lima", "lat": -11.92986, "lon": -76.68964},
    {"codigo": "999001", "nombre": "OTRA BIAVO", "rio": "Biavo", "departamento": "San Martín", "lat": -7.1, "lon": -76.5},
    {"codigo": "999002", "nombre": "SIN COORDENADA", "rio": "Sama", "departamento": "Tacna", "lat": None, "lon": None},
    {"codigo": "999003", "nombre": "SIN RIO", "rio": None, "departamento": "Lima", "lat": -12.0, "lon": -77.0},
]


class TestObjetivos(unittest.TestCase):
    def test_armar(self):
        objetivos, notas = cc.armar_objetivos(CAUDAL, AVISOS, VIGILADOS, ALIAS)
        por = {o.rio_ana: o for o in objetivos}
        self.assertEqual(sorted(por), ["biabo", "charanal", "maranon", "rimac", "salcca", "santa", "titicaca"])
        # el Mashcón ya está en rio_vigilado: no se duplica
        self.assertTrue(any("mashcon" in n and "rio_vigilado" in n for n in notas))
        # un río, varias estaciones y departamentos; la estación SENAMHI se une por el nombre de la estación
        self.assertEqual(por["rimac"].estaciones, ["Chosica", "San Mateo"])
        self.assertEqual(por["rimac"].ces, ["47278214"])
        self.assertEqual(por["maranon"].departamentos, {"Cajamarca", "Loreto"})
        self.assertEqual(por["maranon"].ces, ["472B3006"])                      # Cumba, por el nombre del río
        self.assertEqual([a.origen for a in por["maranon"].anclas], ["ana", "ana", "senamhi"])
        # los dos 'San Pedro' quedan en ríos distintos
        self.assertEqual((por["santa"].estaciones, por["charanal"].estaciones), (["San Pedro"], ["San Pedro"]))
        # el título más frecuente manda (Salcca 20 frente a Vilcanota 7) y coincide con ANA
        self.assertEqual(por["salcca"].ces, ["114118"])
        # río solo de SENAMHI, con alias de nombre y la coordenada de la tabla estacion
        self.assertTrue(por["biabo"].solo_senamhi)
        self.assertEqual((por["biabo"].rio, por["biabo"].estaciones, por["biabo"].ces), ("Biabo", [], ["221804"]))
        self.assertEqual(por["biabo"].con_coordenada[0].lat, -7.25497)
        # sin coordenada ni río de ANA no hay dónde buscar; sin coordenada de ANA tampoco
        self.assertTrue(any("210503" in n for n in notas))
        self.assertEqual(por["titicaca"].con_coordenada, [])
        self.assertNotIn("piura", por)

    def test_alias_de_ana_junta_el_rio_escrito_distinto(self):
        # ANA escribe 'Biavo' (estación Biavo) y el trazo es 'biabo': una sola fila, con la estación de ANA
        # y la de SENAMHI; sin el alias quedaban 'biavo' sin trazo y 'biabo' sin estación de ANA
        caudal = CAUDAL + [{"rio": "Biavo", "departamento": "San Martín", "estacion": "Biavo",
                            "lat": -7.2549, "lon": -76.4893}]
        alias = {**ALIAS, "ana": {"biavo": "biabo"}}
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, AVISOS, VIGILADOS, alias)[0]}
        self.assertNotIn("biavo", por)
        self.assertEqual((por["biabo"].rio, por["biabo"].estaciones, por["biabo"].ces), ("Biabo", ["Biavo"], ["221804"]))
        self.assertFalse(por["biabo"].solo_senamhi)
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, AVISOS, VIGILADOS, ALIAS)[0]}
        self.assertIn("biavo", por)

    def test_estaciones_de_ana_homonimas(self):
        # el aviso de SAN PEDRO del Charanal (47E08444) se iba al San Pedro del Santa (la última homónima), a
        # 440 km, y el Santa lo soltaba: entre homónimas manda el río del título o, si no, la más cercana
        avisos = AVISOS + [{"ce": "47E08444", "titulo": "INCREMENTO DEL CAUDAL DEL RÍO CHARANAL - ESTACIÓN SAN PEDRO",
                            "n": 1, "nombre": "SAN PEDRO", "departamento": "Piura", "lat": -5.07954, "lon": -80.0162}]
        red = [{"codigo": "999004", "nombre": "SAN PEDRO", "rio": "Quebrada Otra", "departamento": "Áncash",
                "lat": -9.61, "lon": -77.51}]
        por = {o.rio_ana: o for o in cc.armar_objetivos(CAUDAL, avisos, VIGILADOS, ALIAS, red)[0]}
        self.assertEqual((por["charanal"].ces, por["santa"].ces), (["47E08444"], ["999004"]))
        # sin el río del título ni coordenada no se elige ninguna
        avisos = AVISOS + [{"ce": "47E08445", "titulo": "INCREMENTO DEL CAUDAL DEL RÍO OTRO - ESTACIÓN SAN PEDRO",
                            "n": 1, "nombre": None, "departamento": None, "lat": None, "lon": None}]
        por, notas = cc.armar_objetivos(CAUDAL, avisos, VIGILADOS, ALIAS)
        self.assertFalse(any("47E08445" in o.ces for o in por))
        self.assertTrue(any(n.startswith("SENAMHI 47E08445 ('OTRO - SAN PEDRO')") for n in notas))

    def test_ana_de_90_dias_y_el_nombre_mas_nuevo(self):
        # caudal_actual solo guarda ayer y hoy (vacía desde que ANA no le responde al worker): las estaciones de
        # ANA salen de la última lectura de cada una en 90 días de lectura_caudal
        sql = " ".join(cc.SQL_CAUDAL.split())
        self.assertEqual(cc.DIAS_ANA, 90)
        self.assertTrue(sql.startswith("select rio, departamento, estacion, lat, lon, fecha from ("), sql)
        self.assertIn("distinct on (estacion, rio)", sql)
        self.assertIn("from lectura_caudal where rio is not null and fecha >= (now() at time zone 'America/Lima')::date - 90",
                      sql)
        self.assertIn("order by estacion, rio, fecha desc, hora desc", sql)
        # ANA escribió 'Santa Ana' el río de su estación Santa Ana hasta el 01-12-2026 y 'Corpacancha' desde el
        # 18-12: con el alias es una fila y una estación. Si un mismo río llega escrito de dos formas, manda la
        # lectura más nueva (rio_cauce_senal y guardar.py cruzan caudal_actual por el río exacto)
        santa_ana = {"departamento": "Junín", "estacion": "Santa Ana", "lat": -11.357646, "lon": -76.186558}
        socsi = {"departamento": "Lima", "estacion": "Socsi", "lat": -13.0283, "lon": -76.19453}
        caudal = [{**santa_ana, "rio": "Santa Ana", "fecha": "2026-12-01"}, {**santa_ana, "rio": "Corpacancha", "fecha": "2026-12-18"},
                  {**socsi, "rio": "Canete", "fecha": "2026-10-02"}, {**socsi, "rio": "Cañete", "fecha": "2026-12-01"}]
        alias = {**ALIAS, "ana": {"santa_ana": "corpacancha"}}
        for filas in (caudal, caudal[::-1]):
            por = {o.rio_ana: o for o in cc.armar_objetivos(filas, [], [], alias)[0]}
            self.assertEqual(sorted(por), ["canete", "corpacancha"])
            self.assertEqual((por["corpacancha"].rio, por["corpacancha"].estaciones), ("Corpacancha", ["Santa Ana"]))
            self.assertEqual((por["canete"].rio, por["canete"].estaciones), ("Cañete", ["Socsi"]))
        self.assertEqual(sorted(o.rio_ana for o in cc.armar_objetivos(caudal, [], [], ALIAS)[0]),
                         ["canete", "corpacancha", "santa_ana"])

    def test_red_hidrometrica(self):
        objetivos, notas = cc.armar_objetivos(CAUDAL, AVISOS, VIGILADOS, ALIAS, RED)
        por = {o.rio_ana: o for o in objetivos}
        # 210503 no está en la tabla estacion: con la coordenada de la red ya no queda fuera
        p = por["piura"]
        self.assertEqual((p.rio, p.estaciones, p.ces, p.solo_senamhi), ("Piura", [], ["210503"], True))
        self.assertEqual((p.anclas[0].nombre, p.anclas[0].lat, p.anclas[0].lon), ("PUENTE EGUIGUREN", -5.18792, -80.625))
        self.assertIn("SENAMHI: 1 estaciones de los avisos sin fila en la tabla estacion toman la coordenada de "
                      "hidro_senamhi_estacion: 210503", notas)
        self.assertFalse(any("210503" in n and "no se busca" in n for n in notas))
        # una estación de la red sin aviso entra por el río de su catálogo; la que ya entró por su aviso no se repite
        self.assertEqual((por["rimac"].estaciones, por["rimac"].ces), (["Chosica", "San Mateo"], ["47278214", "212607"]))
        # río solo de la red: el nombre de su catálogo y su departamento
        lim = por["limbani"]
        self.assertEqual((lim.rio, lim.estaciones, lim.ces, lim.departamentos, lim.solo_senamhi),
                         ("Limbani", [], ["260501"], {"Puno"}, True))
        self.assertEqual((por["colca"].rio, por["colca"].ces), ("Colca", ["47265686"]))
        # el alias de SENAMHI vale también para el río del catálogo ('Biavo' -> biabo)
        self.assertEqual(por["biabo"].ces, ["221804", "999001"])
        # sin coordenada no hay dónde buscar (se dice); sin río no se busca
        self.assertIn("hidro_senamhi_estacion: 1 estaciones con río y sin coordenada no se buscan: 999002", notas)
        self.assertNotIn("sama", por)
        self.assertFalse(any("999003" in o.ces for o in objetivos))

    def test_aviso_sin_ana_toma_la_coordenada_de_la_red(self):
        # sin ninguna estación de ANA (ANA caída) el aviso de Shanao igual tiene dónde buscar el Mayo
        avisos = [{"ce": "210006", "titulo": "INCREMENTO DEL NIVEL DEL RÍO MAYO - ESTACIÓN SHANAO", "n": 3,
                   "nombre": None, "departamento": None, "lat": None, "lon": None}]
        red = [{"codigo": "210006", "nombre": "SHANAO", "rio": "Mayo", "departamento": "San Martín",
                "lat": -6.41291, "lon": -76.60001}]
        objetivos, notas = cc.armar_objetivos([], avisos, [], ALIAS, red)
        [o] = objetivos
        self.assertEqual((o.rio_ana, o.rio, o.ces, o.departamentos), ("mayo", "Mayo", ["210006"], {"San Martín"}))
        self.assertEqual((o.anclas[0].nombre, o.anclas[0].lat), ("SHANAO", -6.41291))
        # sin la red: la nota de siempre, ahora nombrando las dos fuentes de coordenada
        objetivos, notas = cc.armar_objetivos([], avisos, [], ALIAS)
        self.assertEqual(objetivos, [])
        self.assertIn("SENAMHI 210006 ('MAYO - SHANAO'): río sin estación de ANA y sin coordenada en la tabla estacion "
                      "ni en hidro_senamhi_estacion: no se busca", notas)

    def test_estaciones_senamhi_fija_el_rio(self):
        # ANA llama Sibayo a su estación del Llapa; SENAMHI pone la suya (47265686) en el Colca. Canal Uchusuma
        # (215000) es la estación de ANA del 'Ushusuma'; el 'Uchusuma' del catálogo es el de Cerro Blanco, a 33,6 km
        caudal = CAUDAL + [
            {"rio": "Llapa", "departamento": "Arequipa", "estacion": "Sibayo", "lat": -15.494169, "lon": -71.46369},
            {"rio": "Ushusuma", "departamento": "Tacna", "estacion": "Canal Uchusuma", "lat": -17.5807, "lon": -69.6264},
            {"rio": "Uchusuma", "departamento": "Tacna", "estacion": "Cerro Blanco", "lat": -17.9684, "lon": -70.1522}]
        red = RED + [{"codigo": "215000", "nombre": "CANAL UCHUSUMA", "rio": "Uchusuma", "departamento": "Tacna",
                      "lat": -17.5807, "lon": -69.6264}]
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, AVISOS, VIGILADOS, ALIAS, red)[0]}
        self.assertEqual(por["llapa"].ces, ["47265686"])            # por el nombre de la estación de ANA
        self.assertEqual(por["uchusuma"].ces, ["215000"])           # por el río del catálogo
        self.assertNotIn("colca", por)
        alias = {**ALIAS, "estaciones_senamhi": {"47265686": {"rio": "colca", "nota": "Sibayo"}, "215000": "ushusuma"}}
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, AVISOS, VIGILADOS, alias, red)[0]}
        self.assertEqual((por["llapa"].estaciones, por["llapa"].ces), (["Sibayo"], []))
        self.assertEqual((por["colca"].rio, por["colca"].ces, por["colca"].solo_senamhi), ("Colca", ["47265686"], True))
        self.assertEqual((por["ushusuma"].estaciones, por["ushusuma"].ces), (["Canal Uchusuma"], ["215000"]))
        self.assertEqual(por["uchusuma"].ces, [])
        # también manda sobre el título de un aviso: si Puente Lutis (210803) avisara por el 'RÍO SANGANA', iría
        # al La Leche de la capa y no a un río 'sangana' solo de SENAMHI
        avisos = AVISOS + [{"ce": "210803", "titulo": "INCREMENTO DEL CAUDAL DEL RÍO SANGANA - ESTACIÓN PUENTE LUTIS", "n": 1,
                            "nombre": "PUENTE LUTIS", "departamento": "Cajamarca", "lat": -6.34723, "lon": -79.3416}]
        caudal = CAUDAL + [{"rio": "La Leche", "departamento": "Lambayeque", "estacion": "Puchaca",
                            "lat": -6.373167, "lon": -79.466972}]
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, avisos, VIGILADOS, ALIAS)[0]}
        self.assertEqual((por["sangana"].ces, por["la_leche"].ces), (["210803"], []))
        alias = {**ALIAS, "estaciones_senamhi": {"210803": {"rio": "la_leche"}}}
        por = {o.rio_ana: o for o in cc.armar_objetivos(caudal, avisos, VIGILADOS, alias)[0]}
        self.assertNotIn("sangana", por)
        self.assertEqual((por["la_leche"].ces, por["la_leche"].departamentos), (["210803"], {"Cajamarca", "Lambayeque"}))
        # rios_fijos: {"rio": ...} o el río solo; lo demás no fija nada
        self.assertEqual(cc.rios_fijos({"estaciones_senamhi": {"1": {"rio": "Río Colca"}, "2": "la_leche", "3": {"nota": "x"},
                                                               "4": ""}}), {"1": "colca", "2": "la_leche"})
        self.assertEqual(cc.rios_fijos({}), {})


MOCHE = {"nombre": "Río Moche", "punto": [-8.13, -79.0], "ciudad": "Trujillo", "departamento": "La Libertad"}


class TestSoloTrazo(unittest.TestCase):
    """Ríos sin estación de ANA ni de SENAMHI que se cargan solo por su trazo (bloque solo_trazo)."""

    def setUp(self):
        self.sleep = mock.patch.object(cc.time, "sleep")
        self.sleep.start()
        self.o = cc.objetivo_solo_trazo("moche", MOCHE)

    def tearDown(self):
        self.sleep.stop()

    def test_objetivos(self):
        alias = {**ALIAS, "solo_trazo": {"moche": MOCHE, "roto": {"nombre": "Río Roto"},
                                         "rimac": {"nombre": "Río Rímac", "punto": [-11.93, -76.69], "ciudad": "Chosica"}}}
        objetivos, notas = cc.armar_objetivos(CAUDAL, AVISOS, VIGILADOS, alias)
        por = {o.rio_ana: o for o in objetivos}
        m = por["moche"]
        self.assertTrue(m.solo_trazo)
        self.assertEqual((m.rio, m.estaciones, m.ces, m.anclas, m.departamentos, m.punto, m.ciudad),
                         ("Moche", [], [], [], {"La Libertad"}, (-8.13, -79.0), "Trujillo"))
        self.assertEqual(m.puntos_ancla, [(-8.13, -79.0)])
        # el Rímac ya tiene estaciones de ANA: manda la estación y su entrada no se usa
        self.assertFalse(por["rimac"].solo_trazo)
        self.assertEqual(por["rimac"].estaciones, ["Chosica", "San Mateo"])
        self.assertTrue(any(n.startswith("rimac: ya tiene estación") for n in notas))
        # sin punto no hay dónde buscar
        self.assertNotIn("roto", por)
        self.assertTrue(any("solo_trazo roto" in n for n in notas))
        # sin el bloque no hay río sin estación
        self.assertNotIn("moche", {o.rio_ana for o in cc.armar_objetivos(CAUDAL, AVISOS, VIGILADOS, ALIAS)[0]})
        # el nombre del río sale del nombre en la capa, o de 'rio' si viene
        self.assertEqual(cc.objetivo_solo_trazo("ingenio", {"nombre": "Quebrada Ingenio", "punto": [-14.6, -75.1]}).rio, "Ingenio")
        self.assertEqual(cc.objetivo_solo_trazo("x", {**MOCHE, "rio": "Moche Alto"}).rio, "Moche Alto")
        self.assertIsNone(cc.objetivo_solo_trazo("x", {**MOCHE, "punto": ["a", 1]}))
        # cada río usa su entrada: la de solo_trazo para el río sin estación
        rios = cc.alias_por_rio(objetivos, alias)
        self.assertEqual((rios["moche"], rios["titicaca"]), (MOCHE, ALIAS["rios"]["titicaca"]))

    def test_busca_por_nombre_cerca_del_punto(self):
        # RJ056: el tramo que pasa por el punto, otro unido aguas arriba y un homónimo en otra cuenca
        abajo = _tramo(699, "1377161", "Río Moche", [_linea(-79.04, -8.16, -79.0, -8.13)], km=5.5)
        arriba = _tramo(700, "1377163", "Río Moche", [_linea(-79.0, -8.13, -78.9, -8.05)], km=14.1)
        homonimo = _tramo(3925, "3925", "Río Moche", [_linea(-79.2, -6.5, -79.19, -6.52)], km=2.5)
        d = Descargas({("rj", "M_CH_"): [_fc(abajo), _fc(abajo, arriba, homonimo)]})
        r = cc.emparejar(self.o, {"moche": MOCHE}, descargar=d, pausa=0)
        self.assertTrue(r.ok, r.motivo)
        self.assertIs(r.capa, ar.RJ056)
        self.assertEqual([t.codigo for t in r.tramos], ["1377161", "1377163"])   # el homónimo no está unido
        self.assertIn("distance=2000", d.urls[0])
        self.assertLess(r.dist_punto_m, 1)
        self.assertEqual(r.distancias, [])
        self.assertTrue(r.avisos[0].startswith("trazo sin estación de medición"))
        f = cc.fila(r)
        self.assertEqual((f["rio_ana"], f["rio"], f["nombre"], f["departamento"], f["estaciones"], f["estaciones_senamhi"],
                          f["dist_estacion_m"], json.loads(f["distancias"]), f["alias"]),
                         ("moche", "Moche", "Río Moche", "La Libertad", [], [], None, [], None))
        self.assertTrue(f["nota"].startswith("trazo sin estación de medición"))
        self.assertIn("Trujillo", f["nota"])
        linea = cc.linea_resumen(r)
        self.assertIn("SOLO TRAZO", linea)
        self.assertIn("punto de Trujillo 0 m", linea)
        texto = cc.resumen([r], [])
        self.assertIn("1 ríos buscados: 0 bien, 0 con aviso, 0 sin trazo, 1 solo trazo (sin estación: moche)", texto)

    def test_cae_a_ign_y_valida_el_punto(self):
        # RJ056 no lo tiene; el de IGN pasa a 2,5 km del punto (0,0225° de latitud): más de 2000 m, no se guarda
        lejos = _tramo(1, "13612", "Río Moche", [_linea(-79.0, -8.1525, -78.95, -8.1525)], km=5.5, capa="ana_ign")
        d = Descargas({("ign", "M_CH_"): _fc(lejos)})
        r = cc.emparejar(self.o, {"moche": MOCHE}, descargar=d, pausa=0)
        self.assertEqual([u.count("NOMBRE_CA") > 0 for u in d.urls], [True, False, False])   # RJ056 vacío, luego IGN
        self.assertFalse(r.ok)
        self.assertIn("el trazo pasa a 2505 m de su punto (más de 2000 m)", r.motivo)
        # --forzar lo guarda con aviso; un radio_m en su entrada busca y acepta más lejos
        r = cc.emparejar(self.o, {"moche": MOCHE}, descargar=Descargas({("ign", "M_CH_"): _fc(lejos)}), pausa=0, forzar=True)
        self.assertTrue(r.ok)
        self.assertTrue(any("[forzado]" in a for a in r.avisos))
        d = Descargas({("ign", "M_CH_"): _fc(lejos)})
        r = cc.emparejar(self.o, {"moche": {**MOCHE, "radio_m": 3000}}, descargar=d, pausa=0)
        self.assertTrue(r.ok)
        self.assertIn("distance=3000", d.urls[0])
        self.assertEqual(cc.fila(r)["fecha_fuente"], "2026-04")
        # en ninguna capa
        r = cc.emparejar(self.o, {"moche": MOCHE}, descargar=Descargas({}), pausa=0)
        self.assertFalse(r.ok)
        self.assertIn("sin línea llamada 'Río Moche' a 2000 m de su punto (Trujillo)", r.motivo)


class TestEmparejar(unittest.TestCase):
    def setUp(self):
        self.o = cc.Objetivo(rio_ana="rimac", rio="Rímac", departamentos={"Lima"},
                             anclas=[cc.Ancla("Chosica", *CHOSICA, "ana"), cc.Ancla("San Mateo", -11.7601, -76.3011, "ana")])
        self.sleep = mock.patch.object(cc.time, "sleep")
        self.sleep.start()

    def tearDown(self):
        self.sleep.stop()

    def test_rj056_primero_y_rio_completo(self):
        # cerca de Chosica solo está el tramo 1375543; el río completo trae otro conectado y un homónimo lejano
        tramo, _ = ar.parsear(RIMAC, ar.RJ056)
        fin = tramo[0].lineas[0][-1]
        otro = _tramo(519, "1375545", "Río Rímac", [[fin, [fin[0] - 0.1, fin[1] - 0.05]]], km=12)
        lejos = _tramo(900, "4999", "Río Rímac", [_linea(-73.0, -12.0, -73.1, -12.0)], km=10)
        d = Descargas({("rj", "R_M_C"): [RIMAC, _fc(tramo[0], otro, lejos)]})
        r = cc.emparejar(self.o, {}, descargar=d, pausa=0)
        self.assertTrue(r.ok)
        self.assertIs(r.capa, ar.RJ056)
        self.assertEqual([t.codigo for t in r.tramos], ["1375543", "1375545"])
        self.assertEqual(len(d.urls), 2)                   # búsqueda cerca + río completo
        self.assertIn("distance=2000", d.urls[0])
        self.assertNotIn("distance", d.urls[1])
        self.assertAlmostEqual(r.km_declarado, 46.59, places=1)
        self.assertEqual(r.distancias[0]["estacion"], "Chosica")
        self.assertLess(r.dist_min_m, 150)
        self.assertEqual(r.nombre, "Río Rímac")
        self.assertEqual(r.avisos, ["estación San Mateo a 32582 m del trazo"][:0] + [a for a in r.avisos if "San Mateo" in a])
        f = cc.fila(r)
        self.assertEqual((f["rio_ana"], f["capa"], f["codigos"], f["tramos"], f["estaciones"]),
                         ("rimac", "ana_rj056", ["1375543", "1375545"], 2, ["Chosica", "San Mateo"]))
        self.assertEqual(json.loads(f["geom"])["type"], "MultiLineString")
        self.assertEqual(len(json.loads(f["geom"])["coordinates"]), 2)
        self.assertTrue(f["fuente_url"].startswith("https://") and f["url_consulta"].startswith("https://"))
        self.assertIn("ANA", f["atribucion"])
        self.assertEqual(f["fecha_fuente"], "2018-01-30")
        self.assertIn("OK" if not r.avisos else "AVISO", cc.linea_resumen(r))

    def test_cae_a_ign_y_avisa_alias(self):
        o = cc.Objetivo(rio_ana="mashcon", rio="Mashcon", anclas=[cc.Ancla("Mashcón", -7.165, -78.4783, "ana")])
        d = Descargas({("ign", "M_SHC__"): MASHCON})
        r = cc.emparejar(o, {}, descargar=d, pausa=0)
        self.assertTrue(r.ok)
        self.assertIs(r.capa, ar.IGN)
        self.assertEqual(r.nombre_capa, "Río Mashcon")
        self.assertEqual([u.count("NOMBRE_CA") > 0 for u in d.urls], [True, False, False])   # RJ056 vacío, luego IGN
        self.assertEqual(cc.fila(r)["fecha_fuente"], "2026-04")

    def test_sin_trazo_y_alias(self):
        r = cc.emparejar(self.o, {"rimac": {"sin_trazo": "no hay cauce"}}, descargar=Descargas({}), pausa=0)
        self.assertEqual((r.ok, r.motivo), (False, "no hay cauce"))
        self.assertIn("SIN TRAZO", cc.linea_resumen(r))
        # alias con nombre y capa forzada: solo consulta IGN con el nombre del alias
        d = Descargas({("ign", "LL__T_"): _fc(_tramo(1, "77", "Río Llauta", [_linea(-76.69, -11.93, -76.6, -11.9)], km=10, capa="ana_ign"))})
        r = cc.emparejar(self.o, {"rimac": {"nombre": "Río Llauta", "capa": "ana_ign", "mostrar": "Río Llauta (Palpa)"}},
                         descargar=d, pausa=0)
        self.assertTrue(r.ok)
        self.assertTrue(all("NOMBRE_COMPLETO" in u for u in d.urls))
        self.assertEqual(r.nombre, "Río Llauta (Palpa)")
        self.assertTrue(any(a.startswith("alias:") for a in r.avisos))
        self.assertEqual(cc.fila(r)["alias"], "Río Llauta")
        # nada en ninguna capa
        r = cc.emparejar(self.o, {}, descargar=Descargas({}), pausa=0)
        self.assertFalse(r.ok)
        self.assertIn("sin línea llamada 'Rímac'", r.motivo)
        self.assertIn("cauces_alias.json", r.motivo)

    def test_validaciones(self):
        lejos = _tramo(1, "1", "Río Rímac", [_linea(-76.68, -11.915, -76.60, -11.90)], km=9)   # a ~1,7 km de Chosica
        d = Descargas({("rj", "R_M_C"): _fc(lejos)})
        r = cc.emparejar(self.o, {}, descargar=d, pausa=0)
        self.assertFalse(r.ok)
        self.assertIn("ninguna estación a menos de 300 m", r.motivo)
        self.assertIn("distance=2000", d.urls[0])
        # con radio_m en el alias (coordenada de ANA desplazada) se busca más lejos, se acepta y queda el aviso
        d = Descargas({("rj", "R_M_C"): _fc(lejos)})
        r = cc.emparejar(self.o, {"rimac": {"radio_m": 3000}}, descargar=d, pausa=0)
        self.assertTrue(r.ok)
        self.assertTrue(any("Chosica a" in a for a in r.avisos))
        self.assertIn("distance=3000", d.urls[0])
        # --forzar también
        r = cc.emparejar(self.o, {}, descargar=Descargas({("rj", "R_M_C"): _fc(lejos)}), pausa=0, forzar=True)
        self.assertTrue(r.ok)
        self.assertTrue(any("[forzado]" in a for a in r.avisos))
        # km muy por encima de lo declarado: doble orilla, no se guarda
        doble, _ = ar.parsear(RIMAC, ar.RJ056)
        doble[0].km_declarado = 10.0
        r = cc.emparejar(self.o, {}, descargar=Descargas({("rj", "R_M_C"): _fc(doble[0])}), pausa=0)
        self.assertFalse(r.ok)
        self.assertIn("doble línea", r.motivo)
        # fuera del Perú
        fuera = _tramo(1, "1", "Río Rímac", [_linea(-76.69, -11.93, -60.0, -11.9)], km=1)
        r = cc.emparejar(self.o, {}, descargar=Descargas({("rj", "R_M_C"): _fc(fuera)}), pausa=0)
        self.assertIn("fuera del Perú", r.motivo)

    def test_senamhi_lejana_se_suelta_y_recorte(self):
        self.o.anclas.append(cc.Ancla("Otra", -11.5, -76.0, "senamhi", "123"))
        self.o.ces.append("123")
        tramo, _ = ar.parsear(RIMAC, ar.RJ056)
        r = cc.emparejar(self.o, {}, descargar=Descargas({("rj", "R_M_C"): RIMAC}), pausa=0, recorte_km=5)
        self.assertTrue(r.ok)
        self.assertEqual(self.o.ces, [])
        self.assertTrue(any("SENAMHI 123" in a for a in r.avisos))
        self.assertLess(r.km, 11)                                       # 5 km a cada lado de Chosica
        self.assertEqual(cc.fila(r)["estaciones_senamhi"], [])


class TestCopiasYResumen(unittest.TestCase):
    def test_copia_ida_y_vuelta(self):
        o = cc.Objetivo(rio_ana="rimac", rio="Rímac", departamentos={"Lima"}, anclas=[cc.Ancla("Chosica", *CHOSICA, "ana")])
        with mock.patch.object(cc.time, "sleep"):
            r = cc.emparejar(o, {}, descargar=Descargas({("rj", "R_M_C"): RIMAC}), pausa=0)
        with tempfile.TemporaryDirectory() as tmp:
            ruta = cc.guardar_copia(r, Path(tmp))
            self.assertEqual(ruta.name, "rimac.geojson")
            fc = json.loads(ruta.read_text(encoding="utf-8"))
            self.assertEqual((fc["capa"], fc["nombre_capa"], len(fc["features"])), ("ana_rj056", "Río Rímac", 1))
            self.assertTrue(fc["url_consulta"].startswith("https://"))
            self.assertEqual(fc["features"][0]["properties"]["CODIGO_CA"], "1375543")
            r2 = cc.leer_copia(o, {}, Path(tmp))
            self.assertTrue(r2.desde_copia)
            r2 = cc.completar(r2, "Rímac", cc.RADIO_M)
            self.assertEqual((r2.km, r2.dist_min_m, r2.nombre_capa), (r.km, r.dist_min_m, r.nombre_capa))
            self.assertIn("[copia]", cc.linea_resumen(r2))
            self.assertIsNone(cc.leer_copia(cc.Objetivo(rio_ana="otro", rio="Otro"), {}, Path(tmp)))

    def test_resumen(self):
        o1 = cc.Objetivo(rio_ana="rimac", rio="Rímac")
        o2 = cc.Objetivo(rio_ana="titicaca", rio="Titicaca")
        bien = cc.Resultado(objetivo=o1, capa=ar.RJ056, lineas=[[[-76.7, -11.9], [-76.6, -11.9]]], km=10.9)
        sin = cc.Resultado(objetivo=o2, motivo="Es el lago")
        texto = cc.resumen([bien, sin], [{"rio_ana": "viejo", "capa": "ana_ign", "km": 1}])
        self.assertIn("2 ríos buscados: 1 bien, 0 con aviso, 1 sin trazo", texto)
        self.assertIn("sin trazo: titicaca", texto)
        self.assertIn("sin fila todavía en rio_cauce (1): rimac", texto)
        self.assertIn("--podar): viejo", texto)


class TestSiguePor(unittest.TestCase):
    """Opción sigue_por: el río sigue aguas abajo con otro nombre en la misma capa (San Juan -> Chico y Matagente)."""

    # el San Juan de IGN termina donde se abre en el Chico y el Matagente; Conta queda sobre el Chico, a 574 m
    SAN_JUAN = _tramo(20634, "20645", "Río San Juan", [_linea(-75.80, -13.30, -75.97, -13.44, n=10)], capa="ana_ign")
    CHICO = _tramo(20625, "20636", "Río Chico", [_linea(-75.97, -13.44, -76.18, -13.47, n=12)], capa="ana_ign")
    MATAGENTE = _tramo(20631, "20642", "Río Matagente", [_linea(-75.9705, -13.4405, -76.185, -13.50, n=12)], capa="ana_ign")
    OTRO_CHICO = _tramo(9, "9999", "Río Chico", [_linea(-78.0, -7.0, -78.1, -7.1)], capa="ana_ign")   # de otra cuenca
    CONTA = (-13.44075, -75.97525)
    ALIAS = {"capa": "ana_ign", "sigue_por": ["Río Chico", "Río Matagente"]}

    def setUp(self):
        self.sleep = mock.patch.object(cc.time, "sleep")
        self.sleep.start()
        self.o = cc.Objetivo(rio_ana="san_juan", rio="San Juan", departamentos={"Ica"},
                             anclas=[cc.Ancla("CONTA", *self.CONTA, "senamhi", "203501")], ces=["203501"])

    def tearDown(self):
        self.sleep.stop()

    def _descargas(self, chico=None, matagente=None):
        chico = [self.CHICO, self.OTRO_CHICO] if chico is None else chico
        matagente = [self.MATAGENTE] if matagente is None else matagente
        return Descargas({("ign", "S__%20J___"): _fc(self.SAN_JUAN), ("ign", "CH_C_"): _fc(*chico),
                          ("ign", "M_T_G__T_"): _fc(*matagente)})

    def test_suma_el_valle_aguas_abajo(self):
        # sin sigue_por el trazo acaba antes de Conta: no pasa la validación
        r = cc.emparejar(self.o, {"san_juan": {"capa": "ana_ign"}}, descargar=self._descargas(), pausa=0)
        self.assertFalse(r.ok)
        self.assertIn("ninguna estación a menos de 300 m del trazo (la más cercana a 574 m)", r.motivo)
        d = self._descargas()
        r = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=d, pausa=0)
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual([t.nombre for t in r.tramos], ["Río San Juan", "Río Chico", "Río Matagente"])   # sin el homónimo
        self.assertEqual(r.nombre_capa, "Río San Juan")
        self.assertEqual(len(d.urls), 4)          # cerca de Conta, el San Juan completo, el Chico y el Matagente
        self.assertLess(r.dist_min_m, 1)
        km = cc.longitud_km(self.CHICO.lineas + self.MATAGENTE.lineas)
        # un solo aviso: los registros de sigue_por no cuentan como otra orilla de IGN
        self.assertEqual(r.avisos, [f"sigue aguas abajo por Río Chico y Río Matagente (otros nombres del mismo cauce en "
                                    f"la capa): {km:.2f} km de los {r.km} km"])
        f = cc.fila(r)
        self.assertEqual((f["codigos"], f["tramos"], f["nombre_capa"], f["estaciones_senamhi"]),
                         (["20645", "20636", "20642"], 3, "Río San Juan", ["203501"]))

    def test_la_copia_conserva_lo_seguido(self):
        r = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(), pausa=0)
        with tempfile.TemporaryDirectory() as tmp:
            fc = json.loads(cc.guardar_copia(r, Path(tmp)).read_text(encoding="utf-8"))
            self.assertEqual([f["properties"]["NOMBRE_COMPLETO"] for f in fc["features"]],
                             ["Río San Juan", "Río Chico", "Río Matagente"])
            self.assertEqual(fc["nombre_capa"], "Río San Juan")
            r2 = cc.completar(cc.leer_copia(self.o, {"san_juan": self.ALIAS}, Path(tmp)), "San Juan", cc.RADIO_M)
        self.assertEqual((r2.ok, r2.km, r2.lineas, r2.avisos), (True, r.km, r.lineas, r.avisos))

    def test_nada_unido_lo_dice(self):
        r = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(chico=[self.OTRO_CHICO], matagente=[]),
                         pausa=0)
        self.assertEqual([t.nombre for t in r.tramos], ["Río San Juan"])
        self.assertIn("sigue_por: ningún tramo de Río Chico, Río Matagente se une al trazo", r.avisos)
        self.assertFalse(r.ok)
        self.assertEqual(cc.tramos_seguidos(r), [])

    def test_lo_seguido_con_las_dos_orillas(self):
        # el Chico de la Carta Nacional viene con las dos orillas (la otra, 100 m al sur): el trazo y la copia
        # guardan las dos, los km cuentan una y la nota lo dice (sus registros no cuentan como otra orilla)
        una = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(), pausa=0)
        otra = [[x, round(y - 0.0009, 6)] for x, y in self.CHICO.lineas[0]]
        chico = _tramo(20625, "20636", "Río Chico", self.CHICO.lineas + [otra], capa="ana_ign")
        r = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(chico=[chico]), pausa=0)
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual(r.lineas, una.lineas[:2] + [otra] + una.lineas[2:])
        self.assertAlmostEqual(r.km, una.km, delta=0.05)
        km = cc.longitud_km(self.CHICO.lineas + self.MATAGENTE.lineas)
        self.assertEqual(r.avisos, [f"sigue aguas abajo por Río Chico y Río Matagente (otros nombres del mismo cauce en "
                                    f"la capa): {km:.2f} km de los {r.km} km",
                                    "Río Chico: la capa trae las dos orillas (100% de sus líneas junto a otra): los km "
                                    "cuentan una"])
        with tempfile.TemporaryDirectory() as tmp:
            fc = json.loads(cc.guardar_copia(r, Path(tmp)).read_text(encoding="utf-8"))
        self.assertEqual(fc["features"][1]["geometry"]["coordinates"], self.CHICO.lineas + [otra])

    def test_la_nota_de_las_dos_orillas_pide_mas_de_la_mitad(self):
        # la nota dice que la capa trae las dos orillas si más de la mitad de las líneas del registro corre junto a
        # otra: con la otra orilla del Chico en sus primeros 4 puntos (6,3 km), el 43 %, no; con 5 puntos, el 54 %, sí
        una = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(), pausa=0)
        sigue = "sigue aguas abajo por Río Chico y Río Matagente (otros nombres del mismo cauce en la capa): "
        for puntos, notas in ((4, []), (5, ["Río Chico: la capa trae las dos orillas (54% de sus líneas junto a otra): "
                                            "los km cuentan una"])):
            otra = [[x, round(y - 0.0009, 6)] for x, y in self.CHICO.lineas[0][:puntos]]
            chico = _tramo(20625, "20636", "Río Chico", self.CHICO.lineas + [otra], capa="ana_ign")
            r = cc.emparejar(self.o, {"san_juan": self.ALIAS}, descargar=self._descargas(chico=[chico]), pausa=0)
            self.assertTrue(r.ok, r.motivo)
            self.assertAlmostEqual(r.km, una.km, delta=0.15)
            self.assertEqual(len(r.avisos), 1 + len(notas))
            self.assertTrue(r.avisos[0].startswith(sigue), r.avisos[0])
            self.assertEqual(r.avisos[1:], notas)


class TestDosOrillas(unittest.TestCase):
    """La Carta Nacional dibuja los ríos anchos con las dos orillas: los km cuentan una, el trazo guarda las dos."""

    IZQ = _linea(-78.0, -7.0, -78.0, -7.1, n=11)                      # 11,12 km
    DER = _linea(-78.0009, -7.0, -78.0009, -7.1, n=11)                # la otra orilla, 99 m al oeste

    def _resultado(self, capa, km=None):
        o = cc.Objetivo(rio_ana="ancho", rio="Ancho", anclas=[cc.Ancla("Puente", -7.05, -78.0, "ana")])
        t = _tramo(1, "77", "Río Ancho", [self.IZQ, self.DER], km=km, capa=capa.clave)
        return cc.Resultado(objetivo=o, capa=capa, tramos=[t], url_consulta="https://geosnirh.ana.gob.pe/consulta")

    def test_ign_cuenta_una_orilla(self):
        largo = cc.longitud_km([self.IZQ])
        r = cc.completar(self._resultado(ar.IGN), "Ancho", cc.RADIO_M)
        self.assertTrue(r.ok, r.motivo)
        self.assertAlmostEqual(r.km, largo, delta=0.01)
        self.assertEqual(r.lineas, [self.IZQ, self.DER])
        f = cc.fila(r)
        self.assertEqual((f["km"], json.loads(f["geom"])["coordinates"]), (r.km, [self.IZQ, self.DER]))
        self.assertEqual(r.avisos, [])        # un registro propio: ni sigue_por ni 'IGN con N registros'
        # RJ056 es la línea central de cada tramo: se mide entera
        r = cc.completar(self._resultado(ar.RJ056), "Ancho", cc.RADIO_M)
        self.assertEqual(r.km, round(2 * largo, 2))

    def test_lo_declarado_se_compara_con_todas_las_lineas(self):
        # IGN declara el largo de todas sus líneas (las dos orillas): frente a los km de una orilla, el río ancho
        # bien bajado quedaría en la mitad de lo declarado y uno con el doble de líneas pasaría
        largo = cc.longitud_km([self.IZQ])
        r = cc.completar(self._resultado(ar.IGN, km=round(2 * largo * 1.02, 2)), "Ancho", cc.RADIO_M)
        self.assertTrue(r.ok, r.motivo)
        self.assertAlmostEqual(r.km, largo, delta=0.01)
        self.assertEqual(r.avisos, [])
        r = cc.completar(self._resultado(ar.IGN, km=round(largo, 2)), "Ancho", cc.RADIO_M)
        self.assertFalse(r.ok)
        self.assertIn(f"{round(2 * largo, 2)} km frente a {round(largo, 2)} km declarados (200%): parece doble línea",
                      r.motivo)

    def _con_lineas(self, *lineas):
        o = cc.Objetivo(rio_ana="ancho", rio="Ancho", anclas=[cc.Ancla("Puente", -7.03, -78.0, "ana")])
        t = _tramo(1, "77", "Río Ancho", list(lineas), capa="ana_ign")
        return cc.Resultado(objetivo=o, capa=ar.IGN, tramos=[t], url_consulta="https://geosnirh.ana.gob.pe/consulta")

    def test_fuera_del_peru_no_llega_a_medir(self):
        # una punta perdida en [0, 0] o lat y lon invertidas se rechazan antes de medir las orillas (se medían antes de
        # mirarlas y la grilla de km_dos_orillas tomaba la caja de cada segmento: cientos de millones de celdas)
        for lineas in ([self.IZQ + [[0.0, 0.0]], self.DER], [self.IZQ, [[lat, lon] for lon, lat in self.DER]]):
            with mock.patch.object(cc, "km_dos_orillas", side_effect=AssertionError("midió las orillas")):
                r = cc.completar(self._con_lineas(*lineas), "Ancho", cc.RADIO_M)
            self.assertEqual(r.motivo, "coordenadas fuera del Perú (¿lat y lon invertidas?)")
            self.assertFalse(r.ok)

    def test_aviso_de_una_linea_abierta_junto_a_si_misma(self):
        # las dos orillas en una sola línea con la boca a 1000 m no son un contorno: los km las cuentan enteras (10,18
        # en vez de ~5,6) y el seco lo avisa; cerrada a 74 m es un contorno, cuenta una y no hay aviso
        ida = _linea(-78.0, -7.0, -78.0, -7.05, n=6)                   # 5,56 km hacia el sur
        r = cc.completar(self._con_lineas(ida + _linea(-78.0006, -7.05, -78.0006, -7.009, n=6)), "Ancho", cc.RADIO_M)
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual(r.km, 10.18)
        self.assertEqual(r.avisos, ["una línea abierta de 10.18 km corre 8.95 km junto a sí misma (88%; puntas a "
                                    "1003 m): si son las dos orillas con la boca a más de 150 m, los km las cuentan enteras"])
        r = cc.completar(self._con_lineas(ida + _linea(-78.0006, -7.05, -78.0006, -7.0003, n=6)), "Ancho", cc.RADIO_M)
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual((r.km, r.avisos), (5.88, []))
        # en RJ056 (la línea central) no se mira
        r = self._con_lineas(ida + _linea(-78.0006, -7.05, -78.0006, -7.009, n=6))
        r.capa, r.tramos[0].capa = ar.RJ056, "ana_rj056"
        self.assertEqual(cc.completar(r, "Ancho", cc.RADIO_M).avisos, [])


def _copia_de(carpeta, rio_ana, rio, *lineas):
    """Copia mínima de backend/data/cauces (la que lee excluir_cerca_de) con las líneas dadas."""
    fc = {"type": "FeatureCollection", "rio_ana": rio_ana, "rio": rio, "capa": "ana_ign",
          "features": [{"type": "Feature", "id": 1, "properties": {},
                        "geometry": {"type": "MultiLineString", "coordinates": list(lineas)}}]}
    (Path(carpeta) / f"{rio_ana}.geojson").write_text(json.dumps(fc), encoding="utf-8")


class TestExcluirCercaDe(unittest.TestCase):
    """Opción excluir_cerca_de: quita lo que repite otro río y los pedazos que quedan sueltos de las estaciones."""

    LINEA = _linea(-78.0, -7.0, -78.0, -8.0, n=101)               # 111 km, un vértice cada 1,1 km
    OTRO = _linea(-78.0005, -7.25, -78.0005, -7.65, n=41)         # repite de -7,25 a -7,65 (55 m al oeste)
    ALIAS = {"excluir_cerca_de": {"rio": "otro", "m": 300}}

    def _resultado(self, estacion=(-7.9, -78.0), alias=None):
        o = cc.Objetivo(rio_ana="crisnejas", rio="Crisnejas", departamentos={"Cajamarca"},
                        anclas=[cc.Ancla("Puente", *estacion, "ana")])
        t = ar.Tramo(capa="ana_rj056", id=733, codigo="49898", nombre="Río Crisnejas", km_declarado=111.0,
                     lineas=[list(self.LINEA)], props={"NOMBRE_CA": "Río Crisnejas", "CODIGO_CA": "49898", "LONG_KM": 111.0})
        return cc.Resultado(objetivo=o, capa=ar.RJ056, tramos=[t], alias=self.ALIAS if alias is None else alias,
                            url_consulta="https://geosnirh.ana.gob.pe/consulta")

    def test_corta_lo_repetido_y_lo_suelto(self):
        with tempfile.TemporaryDirectory() as tmp:
            _copia_de(tmp, "otro", "Otro", self.OTRO)
            sin_opcion = cc.completar(self._resultado(alias={}), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
            self.assertAlmostEqual(sin_opcion.km, 111.3, delta=0.2)
            r = cc.completar(self._resultado(), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
        self.assertTrue(r.ok, r.motivo)
        # queda solo el pedazo de la estación (de -7,66 a -8,0): el de arriba (-7,0 a -7,24) quedó suelto
        self.assertAlmostEqual(r.km, 37.8, delta=0.3)
        self.assertEqual(len(r.tramos[0].lineas), 1)
        self.assertEqual((r.tramos[0].lineas[0][0], r.lineas[-1][-1]), ([-78.0, -7.66], [-78.0, -8.0]))
        self.assertGreater(cc.distancia_m(-7.1, -78.0, r.lineas), 60_000)
        self.assertLess(r.dist_min_m, 1)
        self.assertEqual(r.km_declarado, 111.0)
        self.assertEqual(len(r.avisos), 1)        # sin el aviso de km cortos frente a lo declarado
        self.assertIn("trazo sin lo que repite el río Otro (a menos de 300 m de su copia)", r.avisos[0])
        self.assertIn("37.8", r.avisos[0])

    def test_la_copia_cortada_sobrevive_la_recarga(self):
        with tempfile.TemporaryDirectory() as tmp:
            _copia_de(tmp, "otro", "Otro", self.OTRO)
            r = cc.completar(self._resultado(), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
            self.assertAlmostEqual(r.km, 37.8, delta=0.3)
            ruta = cc.guardar_copia(r, Path(tmp))
            fc = json.loads(ruta.read_text(encoding="utf-8"))
            self.assertEqual(fc["features"][0]["geometry"]["coordinates"], r.lineas)   # la copia ya va cortada
            r2 = cc.leer_copia(r.objetivo, {"crisnejas": self.ALIAS}, Path(tmp))
            self.assertEqual(r2.tramos[0].km_declarado, 111.0)
            r2 = cc.completar(r2, "Crisnejas", cc.RADIO_M, copias=Path(tmp))
            self.assertEqual((r2.ok, r2.km, r2.lineas, r2.avisos), (True, r.km, r.lineas, r.avisos))

    def test_sin_la_copia_del_otro_rio_no_se_carga(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = cc.completar(self._resultado(), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
            self.assertFalse(r.ok)
            self.assertIn("falta la copia de 'otro'", r.motivo)
            r = cc.completar(self._resultado(alias={"excluir_cerca_de": {"rio": "Crisnejas"}}), "Crisnejas",
                             cc.RADIO_M, copias=Path(tmp))
            self.assertIn("no es otro río", r.motivo)

    def test_estacion_en_lo_repetido_no_borra_todo(self):
        # la estación cae en el tramo repetido: ningún pedazo pasa a 2 km, se dejan todos y la validación lo dice
        with tempfile.TemporaryDirectory() as tmp:
            _copia_de(tmp, "otro", "Otro", self.OTRO)
            r = cc.completar(self._resultado(estacion=(-7.45, -78.0)), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
        self.assertAlmostEqual(r.km, 111.3 - 46.8, delta=0.5)
        self.assertTrue(any("ningún pedazo pasa a 2000 m" in a for a in r.avisos))
        self.assertFalse(r.ok)
        self.assertIn("ninguna estación a menos de 300 m", r.motivo)

    def test_rio_vigilado_sin_copia_usa_su_trazo(self):
        # un río de rio_vigilado (el Mashcón) no tiene copia en backend/data/cauces: se corta con su trazo revisado
        # a mano, tronco y afluentes (lo que dibuja la web); el rótulo no cuenta
        def parte(nombre_parte, nombre, linea):
            return {"type": "Feature", "properties": {"parte": nombre_parte, "nombre": nombre},
                    "geometry": {"type": "LineString", "coordinates": linea}}

        rotulo = _linea(-78.0005, -7.70, -78.0005, -7.80, n=11)        # junto al tramo de la estación
        with tempfile.TemporaryDirectory() as vigilados, tempfile.TemporaryDirectory() as copias:
            (Path(vigilados) / "otro").mkdir()
            (Path(vigilados) / "otro" / "cauce.geojson").write_text(json.dumps({"type": "FeatureCollection", "features": [
                parte("tronco", "Río Otro", self.OTRO), parte("afluente", "Río Grande", _linea(-77.5, -7.3, -77.6, -7.3)),
                parte("rotulo", "Río Otro", rotulo)]}), encoding="utf-8")
            with mock.patch.object(cc, "RIOS_VIGILADOS", Path(vigilados)):
                lineas, nombre, donde = cc.trazo_de_otro("otro", Path(copias))
                self.assertEqual((len(lineas), nombre, donde), (2, "Otro", "su trazo de rio_vigilado"))
                r = cc.completar(self._resultado(), "Crisnejas", cc.RADIO_M, copias=Path(copias))
                self.assertTrue(r.ok, r.motivo)
                self.assertAlmostEqual(r.km, 37.8, delta=0.3)          # lo mismo que con la copia: el rótulo no corta
                self.assertIn("trazo sin lo que repite el río Otro (a menos de 300 m de su trazo de rio_vigilado)",
                              r.avisos[0])
                # si hay copia, manda la copia; sin ninguna de las dos, None (y el río no se carga)
                _copia_de(copias, "otro", "Otro", self.OTRO)
                self.assertEqual(cc.trazo_de_otro("otro", Path(copias))[1:], ("Otro", "su copia"))
                self.assertIsNone(cc.trazo_de_otro("nadie", Path(copias)))

    def test_varios_rios_a_excluir(self):
        # una lista de ríos (el Chonta: el Cajamarca y el Mashcón); sin 'm', 300 m
        with tempfile.TemporaryDirectory() as tmp:
            _copia_de(tmp, "otro", "Otro", self.OTRO)
            _copia_de(tmp, "tercero", "Tercero", _linea(-78.0005, -7.80, -78.0005, -7.85, n=6))
            alias = {"excluir_cerca_de": [{"rio": "otro", "m": 300}, {"rio": "tercero"}]}
            r = cc.completar(self._resultado(alias=alias), "Crisnejas", cc.RADIO_M, copias=Path(tmp))
        self.assertTrue(r.ok, r.motivo)
        self.assertIn("trazo sin lo que repite el río Otro (a menos de 300 m de su copia) ni el río Tercero (a menos de "
                      "300 m de su copia) ni los pedazos que quedan sueltos de sus estaciones", r.avisos[0])
        self.assertAlmostEqual(r.km, 15.6, delta=0.3)           # de -7,86 a -8,0: lo de arriba quedó suelto


class TestQuitarSueltos(unittest.TestCase):
    """Opción quitar_sueltos: salen los grupos de líneas unidas que no pasan cerca de las estaciones (el San Juan)."""

    CAUCE = _linea(-78.0, -7.0, -78.0, -7.2, n=21)                  # 22,2 km por la estación
    AFLUENTE = _linea(-78.0, -7.1, -77.95, -7.1, n=6)               # llega al cauce: queda
    SUELTO = _linea(-77.8, -6.8, -77.75, -6.75, n=6)                # a 31 km, 7,8 km de largo
    OTRO_SUELTO = _linea(-77.7, -6.7, -77.65, -6.65, n=6)           # todo su registro está suelto: el registro sale
    ALIAS = {"capa": "ana_ign", "quitar_sueltos": True}

    def _resultado(self, alias, estacion=(-7.15, -78.0)):
        o = cc.Objetivo(rio_ana="suelto", rio="Suelto", anclas=[cc.Ancla("Puente", *estacion, "ana")])
        t = ar.Tramo(capa="ana_ign", id=1, codigo="20645", nombre="Río Suelto", km_declarado=None,
                     lineas=[list(self.CAUCE), list(self.AFLUENTE), list(self.SUELTO)],
                     props={"NOMBRE_COMPLETO": "Río Suelto", "IDE_CUERPO_AGUA": "20645"})
        t2 = ar.Tramo(capa="ana_ign", id=2, codigo="20646", nombre="Río Suelto", km_declarado=None,
                      lineas=[list(self.OTRO_SUELTO)], props={"NOMBRE_COMPLETO": "Río Suelto", "IDE_CUERPO_AGUA": "20646"})
        return cc.Resultado(objetivo=o, capa=ar.IGN, tramos=[t, t2], alias=alias,
                            url_consulta="https://geosnirh.ana.gob.pe/consulta")

    def test_quita_lo_suelto(self):
        sin_opcion = cc.completar(self._resultado({"capa": "ana_ign"}), "Suelto", cc.RADIO_M)
        self.assertEqual(len(sin_opcion.lineas), 4)
        self.assertIn("IGN con 2 registros unidos (en ríos anchos puede ser la otra orilla)", sin_opcion.avisos)
        with self.assertLogs("cargar_cauces", level="INFO") as logs:
            r = cc.completar(self._resultado(self.ALIAS), "Suelto", cc.RADIO_M)
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual([t.id for t in r.tramos], [1])
        self.assertEqual(r.lineas, [self.CAUCE, self.AFLUENTE])
        self.assertEqual(r.km, round(cc.longitud_km([self.CAUCE, self.AFLUENTE]), 2))
        self.assertEqual(r.avisos, [])
        quitados = cc.longitud_km([self.SUELTO, self.OTRO_SUELTO])
        self.assertIn(f"suelto: quitar_sueltos quitó {quitados:.2f} km", "\n".join(logs.output))

    def test_la_copia_va_sin_lo_suelto(self):
        with self.assertLogs("cargar_cauces", level="INFO"):
            r = cc.completar(self._resultado(self.ALIAS), "Suelto", cc.RADIO_M)
        with tempfile.TemporaryDirectory() as tmp:
            fc = json.loads(cc.guardar_copia(r, Path(tmp)).read_text(encoding="utf-8"))
            self.assertEqual([f["geometry"]["coordinates"] for f in fc["features"]], [[self.CAUCE, self.AFLUENTE]])
            r2 = cc.completar(cc.leer_copia(r.objetivo, {"suelto": self.ALIAS}, Path(tmp)), "Suelto", cc.RADIO_M)
        self.assertEqual((r2.ok, r2.km, r2.lineas, r2.avisos), (True, r.km, r.lineas, r.avisos))

    def test_ningun_pedazo_cerca_se_dejan_todos(self):
        r = cc.completar(self._resultado(self.ALIAS, estacion=(-7.5, -78.3)), "Suelto", cc.RADIO_M)
        self.assertEqual(len(r.lineas), 4)
        self.assertIn("quitar_sueltos: ningún pedazo pasa a 2000 m de sus estaciones: se dejan todos", r.avisos)
        self.assertFalse(r.ok)
        self.assertIn("ninguna estación a menos de 300 m", r.motivo)


class CursorFalso:
    def __init__(self, bd):
        self.bd, self.description, self._filas = bd, None, []

    def execute(self, sql, params=None):
        self.bd["sql"].append((sql.strip().split("\n")[0], params))
        self._filas = []
        if "information_schema.columns" in sql:      # SQL_HAY_ANCHO_MIN: la migración rio_cauce_ancho_min
            self._filas = [(self.bd.get("hay_ancho_min", True),)]
        elif "to_regclass" in sql:
            hay = self.bd.get("hay_red", True) if "hidro_senamhi_estacion" in sql else self.bd["hay_tabla"]
            self._filas = [(hay,)]
        elif "from lectura_caudal" in sql:
            self.description = [("rio",), ("departamento",), ("estacion",), ("lat",), ("lon",), ("fecha",)]
            self._filas = [(f["rio"], f["departamento"], f["estacion"], f["lat"], f["lon"], f.get("fecha")) for f in CAUDAL]
        elif "from hidro_senamhi_estacion" in sql:
            cols = ("codigo", "nombre", "rio", "departamento", "lat", "lon")
            self.description = [(c,) for c in cols]
            self._filas = [tuple(h[c] for c in cols) for h in self.bd.get("red", [])]
        elif "from aviso_hidrologico" in sql:
            self.description = [("ce",), ("titulo",), ("n",), ("nombre",), ("departamento",), ("lat",), ("lon",)]
            self._filas = [(a["ce"], a["titulo"], a["n"], a["nombre"], a["departamento"], a["lat"], a["lon"]) for a in AVISOS]
        elif "from rio_vigilado" in sql:
            self.description = [("id",), ("rio_ana",), ("estacion_ana",)]
            self._filas = [("mashcon", "Mashcon", "Mashcón")]
        elif "from rio_cauce" in sql and "delete" not in sql:
            cols = ("rio_ana", "capa", "km", "ancho_min_m")[:4 if "ancho_min_m" in sql else 3]
            self.description = [(c,) for c in cols]
            self._filas = [f[:len(cols)] for f in self.bd.get("existentes", [("viejo", "ana_ign", 1, None)])]
        elif sql.strip().startswith("delete"):
            self.bd["borrados"] = params
            self.rowcount = 1

    def executemany(self, sql, filas):
        self.bd["upserts"].extend(filas)

    def fetchone(self):
        return self._filas[0]

    def fetchall(self):
        return self._filas

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class ConnFalsa:
    def __init__(self, bd):
        self.bd = bd

    def cursor(self):
        return CursorFalso(self.bd)

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class TestMain(unittest.TestCase):
    def _correr(self, argv, bd):
        salida = io.StringIO()
        with mock.patch.object(cc, "conectar", lambda: ConnFalsa(bd)), redirect_stdout(salida), \
                self.assertLogs("cargar_cauces", level="INFO") as logs:
            codigo = cc.main(argv)
        return codigo, salida.getvalue(), "\n".join(logs.output)

    def test_seco_y_aplicar_desde_copia(self):
        o = cc.Objetivo(rio_ana="rimac", rio="Rímac", anclas=[cc.Ancla("Chosica", *CHOSICA, "ana")])
        with mock.patch.object(cc.time, "sleep"):
            r = cc.emparejar(o, {}, descargar=Descargas({("rj", "R_M_C"): RIMAC}), pausa=0)
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(cc, "leer_alias", lambda: ALIAS):
            cc.guardar_copia(r, Path(tmp))
            bd = {"sql": [], "upserts": [], "hay_tabla": True}
            # en seco: solo lee la BD; sin copia ni red, los demás ríos quedan sin trazo pero no revientan
            with mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
                codigo, salida, logs = self._correr(["--desde-copia", "--copias", tmp], bd)
            self.assertEqual(codigo, 0)
            self.assertIn("rimac", salida)
            self.assertIn("[copia]", salida)
            self.assertIn("SIN TRAZO  titicaca", salida)
            self.assertIn("Prueba en seco", logs)
            self.assertEqual(bd["upserts"], [])
            # --aplicar escribe solo los que tienen trazo; --podar no se combina con --rio
            with mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
                codigo, salida, logs = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--rio", "Rímac"], bd)
            self.assertEqual(codigo, 0)
            self.assertEqual([f["rio_ana"] for f in bd["upserts"]], ["rimac"])
            self.assertNotIn("borrados", bd)
            self.assertIn("Guardado: 1 ríos", logs)
            codigo, _, logs = self._correr(["--aplicar", "--rio", "Rímac", "--podar"], bd)
            self.assertEqual(codigo, 1)
            self.assertIn("--podar no se combina", logs)
            # sin la tabla: sale con 2 sin escribir
            bd = {"sql": [], "upserts": [], "hay_tabla": False}
            with mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
                codigo, _, logs = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--rio", "rimac"], bd)
            self.assertEqual(codigo, 2)
            self.assertIn("Falta la tabla rio_cauce", logs)
            self.assertEqual(bd["upserts"], [])

    def test_rio_desconocido_y_sin_dsn(self):
        bd = {"sql": [], "upserts": [], "hay_tabla": True}
        codigo, _, logs = self._correr(["--rio", "Nilo"], bd)
        self.assertEqual(codigo, 1)
        self.assertIn("Nilo", logs)
        with mock.patch.object(cc, "conectar", side_effect=RuntimeError("Falta SUPABASE_DB_URL")), \
                self.assertLogs("cargar_cauces", level="ERROR") as logs:
            self.assertEqual(cc.main([]), 2)
        self.assertIn("SUPABASE_DB_URL", "\n".join(logs.output))

    def test_leer_bd_con_y_sin_red(self):
        bd = {"sql": [], "upserts": [], "hay_tabla": True, "red": RED}
        caudal, avisos, vigilados, existentes, red, con_ancho_min = cc.leer_bd(ConnFalsa(bd))
        self.assertEqual((len(caudal), len(avisos), existentes, con_ancho_min),
                         (len(CAUDAL), len(AVISOS), [{"rio_ana": "viejo", "capa": "ana_ign", "km": 1, "ancho_min_m": None}],
                          True))
        self.assertEqual(red, RED)
        self.assertTrue(any(s.startswith("select h.codigo") for s, _ in bd["sql"]))
        # sin la tabla de la red (migración hidrometria_senamhi sin aplicar) no se consulta
        bd = {"sql": [], "upserts": [], "hay_tabla": True, "red": RED, "hay_red": False}
        self.assertEqual(cc.leer_bd(ConnFalsa(bd))[4], [])
        self.assertFalse(any(s.startswith("select h.codigo") for s, _ in bd["sql"]))
        self.assertIn("coalesce(h.lat, e.lat) as lat", cc.SQL_RED)

    def test_leer_bd_sin_la_columna_del_ancho_minimo(self):
        # migración rio_cauce_ancho_min sin aplicar: las filas se leen sin ancho_min_m (pedirla fallaría)
        bd = {"sql": [], "upserts": [], "hay_tabla": True, "hay_ancho_min": False}
        *_, existentes, _, con_ancho_min = cc.leer_bd(ConnFalsa(bd))
        self.assertEqual((existentes, con_ancho_min), ([{"rio_ana": "viejo", "capa": "ana_ign", "km": 1}], False))
        consultas = [s for s, _ in bd["sql"]]
        self.assertIn(cc.SQL_HAY_ANCHO_MIN, consultas)
        self.assertIn(cc.SQL_EXISTENTES, consultas)
        self.assertNotIn(cc.SQL_EXISTENTES_ANCHO, consultas)
        # sin la tabla tampoco se pregunta por la columna
        bd = {"sql": [], "upserts": [], "hay_tabla": False}
        self.assertEqual(cc.leer_bd(ConnFalsa(bd))[3:], ([], [], False))
        self.assertNotIn(cc.SQL_HAY_ANCHO_MIN, [s for s, _ in bd["sql"]])
        # la columna se busca en public.rio_cauce, por su nombre
        for parte in ("information_schema.columns", "table_schema = 'public'", "table_name = 'rio_cauce'",
                      "column_name = 'ancho_min_m'"):
            self.assertIn(parte, cc.SQL_HAY_ANCHO_MIN)

    def _con_copia_del_rimac(self, tmp):
        o = cc.Objetivo(rio_ana="rimac", rio="Rímac", anclas=[cc.Ancla("Chosica", *CHOSICA, "ana")])
        with mock.patch.object(cc.time, "sleep"):
            r = cc.emparejar(o, {}, descargar=Descargas({("rj", "R_M_C"): RIMAC}), pausa=0)
        cc.guardar_copia(r, Path(tmp))
        return r

    def test_ancho_minimo_en_seco_y_al_aplicar(self):
        por_que = "Llanura: el pueblo queda a 205 m del trazo."
        alias = {**ALIAS, "rios": {**ALIAS["rios"], "rimac": {"ancho_min_m": 250, "ancho_por_que": por_que}}}
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(cc, "leer_alias", lambda: alias), \
                mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
            r = self._con_copia_del_rimac(tmp)
            argv = ["--desde-copia", "--copias", tmp, "--rio", "rimac"]
            por_largo = cc.ancho_franja(r.km)
            self.assertLess(por_largo, 250)
            # rio_cauce sin la columna: la prueba en seco corre, muestra el mínimo y dice qué falta
            bd = {"sql": [], "upserts": [], "hay_tabla": True, "hay_ancho_min": False,
                  "existentes": [("rimac", "ana_rj056", r.km, None)]}
            codigo, salida, logs = self._correr(argv, bd)
            self.assertEqual(codigo, 0)
            self.assertIn(f"franja de 250 m a cada lado del trazo (ancho_min_m 250 m; por su largo, {por_largo} m): "
                          f"{por_que}", salida)
            self.assertIn(f"ancho mínimo de la franja (1, cauces_alias.json): rimac 250 m (por su largo, {por_largo} m)",
                          salida)
            self.assertNotIn("que cambia en rio_cauce", salida)     # sin la columna no se sabe lo guardado
            self.assertIn("WARNING", logs)
            self.assertIn("rio_cauce no tiene la columna ancho_min_m", logs)
            self.assertIn("20261222130000_rio_cauce_ancho_min", logs)
            self.assertIn("Prueba en seco", logs)
            self.assertEqual(bd["upserts"], [])
            # --aplicar sin la columna: sale con 2 y no escribe nada
            codigo, _, logs = self._correr(argv + ["--aplicar"], bd)
            self.assertEqual(codigo, 2)
            self.assertIn("Falta la columna ancho_min_m de rio_cauce: aplica antes la migración "
                          "20261222130000_rio_cauce_ancho_min", logs)
            self.assertEqual(bd["upserts"], [])
            # con la columna: la prueba en seco dice lo que cambia y --aplicar guarda el mínimo
            bd = {**bd, "hay_ancho_min": True, "sql": []}
            codigo, salida, logs = self._correr(argv, bd)
            self.assertEqual(codigo, 0)
            self.assertIn("ancho_min_m que cambia en rio_cauce (1): rimac de sin mínimo a 250 m", salida)
            self.assertNotIn("no tiene la columna", logs)
            self.assertIn(cc.SQL_EXISTENTES_ANCHO, [s for s, _ in bd["sql"]])
            codigo, _, logs = self._correr(argv + ["--aplicar"], bd)
            self.assertEqual(codigo, 0)
            [f] = bd["upserts"]
            self.assertEqual((f["rio_ana"], f["ancho_min_m"]), ("rimac", 250))
            # sin el mínimo en el alias la fila lo lleva nulo: el upsert lo quita de rio_cauce
            bd = {"sql": [], "upserts": [], "hay_tabla": True, "existentes": [("rimac", "ana_rj056", r.km, 250)]}
            with mock.patch.object(cc, "leer_alias", lambda: ALIAS):
                codigo, salida, _ = self._correr(argv, bd)
                self.assertIn("ancho_min_m que cambia en rio_cauce (1): rimac de 250 m a sin mínimo", salida)
                self.assertNotIn("franja de", salida)
                codigo, _, _ = self._correr(argv + ["--aplicar"], bd)
            self.assertEqual(codigo, 0)
            [f] = bd["upserts"]
            self.assertIsNone(f["ancho_min_m"])

    def test_ancho_minimo_sin_motivo_no_corre(self):
        # un ancho sin su motivo (o fuera de 60-1000 m) no se busca ni se escribe: hay que corregir el alias
        llamadas = []

        def bajar(url):
            llamadas.append(url)
            return VACIO

        malos = {"rimac": {"ancho_min_m": 250}, "santa": {"ancho_min_m": 30, "ancho_por_que": "x"},
                 "moche": {"ancho_min_m": 120, "ancho_por_que": "  "}}
        alias = {**ALIAS, "rios": {**ALIAS["rios"], **malos}}
        bd = {"sql": [], "upserts": [], "hay_tabla": True}
        with mock.patch.object(cc, "leer_alias", lambda: alias), mock.patch.object(cc.ana_rios, "_bajar", bajar), \
                mock.patch.object(cc.time, "sleep"):
            for argv in ([], ["--aplicar"]):
                codigo, salida, logs = self._correr(argv, bd)
                self.assertEqual(codigo, 1)
                self.assertIn("cauces_alias.json, rios.rimac: ancho_min_m 250 sin ancho_por_que", logs)
                self.assertIn("cauces_alias.json, rios.santa: ancho_min_m 30: debe ser un entero de 60 a 1000", logs)
                self.assertIn("cauces_alias.json, rios.moche: ancho_min_m 120 sin ancho_por_que", logs)
                self.assertIn("no se buscó ningún río", logs)
                self.assertEqual(salida, "")
        self.assertEqual((llamadas, bd["upserts"]), ([], []))

    def test_rio_solo_de_la_red(self):
        # LIMBANI (260501) no tiene avisos ni estación de ANA: entra por la red hidrométrica
        lat, lon = -14.1522, -69.6907
        o = cc.Objetivo(rio_ana="limbani", rio="Limbani", anclas=[cc.Ancla("LIMBANI", lat, lon, "senamhi", "260501")])
        t = ar.Tramo(capa="ana_ign", id=1, codigo="777", nombre="Río Limbani", km_declarado=15.6,
                     lineas=[_linea(lon - 0.05, lat + 0.05, lon + 0.05, lat - 0.05)],
                     props={"NOMBRE_COMPLETO": "Río Limbani", "IDE_CUERPO_AGUA": "777", "NUM_LONGITUD": 15.6})
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(cc, "leer_alias", lambda: ALIAS), \
                mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
            cc.guardar_copia(cc.Resultado(objetivo=o, capa=ar.IGN, tramos=[t],
                                          url_consulta="https://geosnirh.ana.gob.pe/consulta"), Path(tmp))
            bd = {"sql": [], "upserts": [], "hay_tabla": True, "red": RED}
            codigo, salida, logs = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--rio", "limbani"], bd)
            self.assertEqual(codigo, 0)
            self.assertIn("1 ríos por buscar (0 estaciones de ANA, 1 de SENAMHI, 0 sin estación por solo_trazo)", logs)
            self.assertIn("SENAMHI: 1 estaciones de los avisos sin fila en la tabla estacion", logs)     # 210503
            self.assertIn("OK         limbani", salida)
            [f] = bd["upserts"]
            self.assertEqual((f["rio_ana"], f["rio"], f["departamento"], f["estaciones"], f["estaciones_senamhi"], f["capa"]),
                             ("limbani", "Limbani", "Puno", [], ["260501"], "ana_ign"))
            # sin la tabla de la red el río no existe para el cargador
            codigo, _, logs = self._correr(["--rio", "limbani"], {**bd, "upserts": [], "hay_red": False})
            self.assertEqual(codigo, 1)
            self.assertIn("No hay ningún río 'limbani' con estación de ANA o de SENAMHI ni en solo_trazo", logs)

    def test_aplicar_podar(self):
        bd = {"sql": [], "upserts": [], "hay_tabla": True}
        borrados = cc.aplicar(ConnFalsa(bd), [{"rio_ana": "rimac"}], ["rimac", "santa"], podar=True)
        self.assertEqual((borrados, bd["borrados"]), (1, (["rimac", "santa"],)))
        self.assertEqual(bd["upserts"], [{"rio_ana": "rimac", "reemplazar": False}])

    def test_las_estaciones_se_suman_salvo_que_se_pida_reemplazar(self):
        # caudal_actual solo guarda ayer y hoy: una estación que no reportó esos días no sale de su río
        sql = " ".join(cc.SQL_UPSERT.split())
        for col in ("estaciones", "estaciones_senamhi"):
            self.assertIn(f"{col} = case when %(reemplazar)s then excluded.{col} else array(select distinct e "
                          f"from unnest(coalesce(rio_cauce.{col}, '{{}}') || excluded.{col})", sql)
        bd = {"sql": [], "upserts": [], "hay_tabla": True}
        cc.aplicar(ConnFalsa(bd), [{"rio_ana": "rimac"}], ["rimac"], reemplazar_estaciones=True)
        self.assertEqual(bd["upserts"], [{"rio_ana": "rimac", "reemplazar": True}])
        # la opción llega desde la línea de comandos
        with mock.patch.object(cc, "aplicar", return_value=0) as ap, mock.patch.object(cc, "leer_alias", lambda: ALIAS), \
                mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
            self._correr(["--aplicar", "--sin-copia", "--reemplazar-estaciones", "--rio", "rimac"],
                         {"sql": [], "upserts": [], "hay_tabla": True})
        self.assertTrue(ap.call_args.kwargs["reemplazar_estaciones"])

    def test_solo_trazo_sin_red_y_podar(self):
        # emparejar toma ana_rios._bajar al llamar (no al importar): reemplazarlo deja la prueba sin red
        llamadas = []

        def bajar(url):
            llamadas.append(url)
            return VACIO

        def sin_red(*a, **k):
            raise ValueError("sin red en las pruebas")

        alias = {**ALIAS, "solo_trazo": {"moche": MOCHE}}
        o = cc.objetivo_solo_trazo("moche", MOCHE)
        t = ar.Tramo(capa="ana_rj056", id=699, codigo="1377161", nombre="Río Moche", km_declarado=5.5,
                     lineas=[_linea(-79.04, -8.16, -79.0, -8.13)],
                     props={"NOMBRE_CA": "Río Moche", "CODIGO_CA": "1377161", "LONG_KM": 5.5})
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(cc, "leer_alias", lambda: alias), \
                mock.patch.object(cc.ana_rios, "_bajar", bajar), mock.patch.object(cc.ana_rios, "get_bytes", sin_red), \
                mock.patch.object(cc.time, "sleep"):
            cc.guardar_copia(cc.Resultado(objetivo=o, capa=ar.RJ056, tramos=[t],
                                          url_consulta="https://geosnirh.ana.gob.pe/consulta"), Path(tmp))
            bd = {"sql": [], "upserts": [], "hay_tabla": True}
            codigo, salida, logs = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--rio", "moche"], bd)
            self.assertEqual(codigo, 0)
            self.assertEqual(llamadas, [])                        # sale de su copia
            self.assertIn("SOLO TRAZO moche", salida)
            self.assertIn("1 sin estación por solo_trazo", logs)
            self.assertIn("sin fila todavía en rio_cauce (1): moche", salida)
            self.assertNotIn("--podar)", salida)                  # con --rio las demás filas ('viejo') no sobran
            [f] = bd["upserts"]
            self.assertEqual((f["rio_ana"], f["rio"], f["departamento"], f["estaciones"], f["estaciones_senamhi"],
                              f["dist_estacion_m"], f["capa"]),
                             ("moche", "Moche", "La Libertad", [], [], None, "ana_rj056"))
            self.assertTrue(f["nota"].startswith("trazo sin estación de medición"))
            # --podar no borra el río sin estación; los ríos sin copia se buscan con el _bajar de la prueba
            bd = {"sql": [], "upserts": [], "hay_tabla": True}
            codigo, salida, _ = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--podar"], bd)
            self.assertEqual(codigo, 0)
            self.assertIn("--podar): viejo", salida)
            self.assertTrue({"moche", "rimac", "santa"} <= set(bd["borrados"][0]))
            self.assertTrue(llamadas)
            self.assertEqual([f["rio_ana"] for f in bd["upserts"]], ["moche"])
            # el aviso de --rio desconocido nombra también solo_trazo
            codigo, _, logs = self._correr(["--rio", "Nilo"], {"sql": [], "upserts": [], "hay_tabla": True})
            self.assertEqual(codigo, 1)
            self.assertIn("ni en solo_trazo", logs)

    def test_desde_copia_vuelve_a_cortar(self):
        # una copia sin cortar: --desde-copia aplica excluir_cerca_de con la copia del otro río de --copias
        o = cc.Objetivo(rio_ana="rimac", rio="Rímac", anclas=[cc.Ancla("Chosica", *CHOSICA, "ana")])
        linea = _linea(CHOSICA[1], -11.70, CHOSICA[1], -12.20, n=51)    # 55,6 km de norte a sur, por Chosica
        t = ar.Tramo(capa="ana_rj056", id=518, codigo="1375543", nombre="Río Rímac", km_declarado=55.6,
                     lineas=[linea], props={"NOMBRE_CA": "Río Rímac", "CODIGO_CA": "1375543", "LONG_KM": 55.6})
        alias = {**ALIAS, "rios": {**ALIAS["rios"], "rimac": {"excluir_cerca_de": {"rio": "otro", "m": 300}}}}
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(cc, "leer_alias", lambda: alias), \
                mock.patch.object(cc.ana_rios, "_bajar", lambda url: VACIO), mock.patch.object(cc.time, "sleep"):
            cc.guardar_copia(cc.Resultado(objetivo=o, capa=ar.RJ056, tramos=[t],
                                          url_consulta="https://geosnirh.ana.gob.pe/consulta"), Path(tmp))
            # el otro río repite de -11,95 a -12,05 (39 m al oeste): queda el pedazo de Chosica y el de abajo,
            # suelto de las estaciones, sale
            _copia_de(tmp, "otro", "Otro", _linea(CHOSICA[1] - 0.00036, -11.95, CHOSICA[1] - 0.00036, -12.05, n=11))
            bd = {"sql": [], "upserts": [], "hay_tabla": True}
            codigo, salida, _ = self._correr(["--desde-copia", "--copias", tmp, "--aplicar", "--rio", "rimac"], bd)
        self.assertEqual(codigo, 0)
        self.assertIn("trazo sin lo que repite el río Otro", salida)
        [f] = bd["upserts"]
        self.assertAlmostEqual(f["km"], 26.7, delta=0.3)
        self.assertEqual(json.loads(f["geom"])["coordinates"], [linea[:25]])
        self.assertIn("trazo sin lo que repite el río Otro", f["nota"])


class TestAnchoMinimo(unittest.TestCase):
    """
    ancho_min_m del alias (con su motivo en ancho_por_que): la franja de rio_cauce_mapa no baja de ese ancho. Medidos
    por una orilla, el San Alejandro y el Tulumayo bajaron de clase y la franja dejaba fuera a poblados junto al río.
    """

    POR_QUE = "El pueblo queda a 205 m del trazo."

    def _resultado(self, rio_ana="san_alejandro", km=163.7, alias=None):
        lineas = [_linea(-75.3, -8.8, -75.2, -8.8)]
        return cc.Resultado(objetivo=cc.Objetivo(rio_ana=rio_ana, rio=rio_ana.title()), capa=ar.IGN,
                            tramos=[_tramo(267, "267", f"Río {rio_ana.title()}", lineas, capa="ana_ign")],
                            lineas=lineas, km=km, alias=alias or {})

    def test_ancho_franja_como_la_vista(self):
        casos = [(0, None, 60), (49.99, None, 60), (50, None, 120), (199.99, None, 120), (200, None, 250),
                 (163.7, 250, 250), (37.12, 120, 120), (37.12, 60, 60), (302.31, 120, 250), (10, 1000, 1000)]
        for km, minimo, ancho in casos:
            self.assertEqual(cc.ancho_franja(km, minimo), ancho, (km, minimo))

    def test_ancho_minimo_de_una_entrada(self):
        bien = {"ancho_min_m": 250, "ancho_por_que": self.POR_QUE}
        self.assertEqual(cc.ancho_minimo(bien), (250, None))
        self.assertEqual(cc.ancho_minimo({"nota": "x"}), (None, None))
        self.assertEqual(cc.ancho_minimo({"ancho_min_m": None}), (None, None))
        # lo que acepta el check de la columna: un entero de 60 a 1000
        for malo in (59, 1001, 120.0, "120", True, -60):
            v, error = cc.ancho_minimo({**bien, "ancho_min_m": malo})
            self.assertIsNone(v, malo)
            self.assertIn("debe ser un entero de 60 a 1000", error)
        self.assertEqual(cc.ancho_minimo({**bien, "ancho_min_m": 60}), (60, None))
        self.assertEqual(cc.ancho_minimo({**bien, "ancho_min_m": 1000}), (1000, None))
        # siempre con su motivo
        for entrada in ({"ancho_min_m": 120}, {"ancho_min_m": 120, "ancho_por_que": ""},
                        {"ancho_min_m": 120, "ancho_por_que": "   "}, {"ancho_min_m": 120, "ancho_por_que": 7}):
            self.assertEqual(cc.ancho_minimo(entrada),
                             (None, "ancho_min_m 120 sin ancho_por_que: di por qué la franja de ese río debe ser más ancha"))
        # las entradas por río de los dos bloques que las tienen
        alias = {"rios": {"a": bien, "b": {"ancho_min_m": 120}},
                 "solo_trazo": {"c": {"ancho_min_m": 2000, "ancho_por_que": "x"}}, "senamhi": {"biavo": "biabo"}}
        self.assertEqual([e.split(":")[0] for e in cc.errores_alias(alias)], ["rios.b", "solo_trazo.c"])

    def test_la_fila_lleva_el_minimo_o_nulo(self):
        r = self._resultado()
        self.assertIsNone(cc.fila(r)["ancho_min_m"])
        r.alias = {"ancho_min_m": 120, "ancho_por_que": self.POR_QUE}
        self.assertEqual((r.ancho_min_m, cc.fila(r)["ancho_min_m"]), (120, 120))
        r.alias = {"ancho_min_m": 120}
        self.assertIsNone(r.ancho_min_m)
        with self.assertRaisesRegex(ValueError, "san_alejandro: ancho_min_m 120 sin ancho_por_que"):
            cc.fila(r)

    def test_el_upsert_escribe_y_quita_el_minimo(self):
        sql = " ".join(cc.SQL_UPSERT.split())
        columnas = re.search(r"insert into rio_cauce \((.*?)\) values", sql).group(1).split(", ")
        self.assertEqual(columnas[-1], "ancho_min_m")
        self.assertIn("%(bytes)s, %(ancho_min_m)s) on conflict", sql)
        # cada columna del insert sale de la fila (geom_lejos, de geom)
        self.assertEqual(set(columnas) - {"geom_lejos"}, set(cc.fila(self._resultado())))
        # se actualiza siempre, nulo incluido: sin el mínimo en el alias la fila lo pierde
        self.assertIn("ancho_min_m = excluded.ancho_min_m, ts_carga = now()", sql)
        self.assertNotIn("coalesce(excluded.ancho_min_m", sql)

    def test_la_prueba_en_seco_lo_muestra(self):
        r = self._resultado(alias={"ancho_min_m": 250, "ancho_por_que": self.POR_QUE})
        self.assertTrue(cc.linea_resumen(r).endswith(
            f"\n{'':11}franja de 250 m a cada lado del trazo (ancho_min_m 250 m; por su largo, 120 m): {self.POR_QUE}"))
        otro = self._resultado("rimac", 10.9)
        self.assertNotIn("franja", cc.linea_resumen(otro))
        existentes = [{"rio_ana": "san_alejandro", "capa": "ana_ign", "km": 163.7, "ancho_min_m": None},
                      {"rio_ana": "rimac", "capa": "ana_ign", "km": 10.9, "ancho_min_m": 120}]
        texto = cc.resumen([r, otro], existentes, con_ancho_min=True)
        self.assertIn("ancho mínimo de la franja (1, cauces_alias.json): san_alejandro 250 m (por su largo, 120 m)", texto)
        self.assertIn("ancho_min_m que cambia en rio_cauce (2): san_alejandro de sin mínimo a 250 m, rimac de 120 m a "
                      "sin mínimo", texto)
        # sin la columna no se compara con lo guardado; lo que no cambia no se lista
        self.assertNotIn("que cambia", cc.resumen([r, otro], existentes))
        iguales = [{**existentes[0], "ancho_min_m": 250}, {**existentes[1], "ancho_min_m": None}]
        self.assertNotIn("que cambia", cc.resumen([r, otro], iguales, con_ancho_min=True))
        # un río sin trazo no se escribe: su mínimo guardado no cambia
        sin = cc.Resultado(objetivo=cc.Objetivo(rio_ana="rimac", rio="Rímac"), motivo="sin línea")
        self.assertNotIn("que cambia", cc.resumen([sin], existentes[1:], con_ancho_min=True))


def _plano(sql: str) -> str:
    """Sin comentarios, con los espacios colapsados y sin el esquema public."""
    sql = re.sub(r"--[^\n]*", "", sql)
    return re.sub(r"\s+", " ", sql).replace("public.", "").strip()


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
class TestMigracionAnchoMin(unittest.TestCase):
    """supabase/migrations/20261222130000_rio_cauce_ancho_min.sql: la columna, y la vista con sus mismas columnas."""

    def setUp(self):
        self.archivo = SUPABASE / "migrations" / f"{cc.MIGRACION_ANCHO_MIN}.sql"
        self.texto = self.archivo.read_text(encoding="utf-8")
        self.sql = _plano(self.texto)
        self.franja = _plano((SUPABASE / "migrations" / "20261020164715_rio_cauce_mapa_franja.sql").read_text(
            encoding="utf-8"))
        self.schema = (SUPABASE / "schema.sql").read_text(encoding="utf-8")
        inicio = self.schema.index("-- H) FRANJA DE ATENCIÓN")
        self.seccion_h = _plano(self.schema[inicio:self.schema.index("-- I) ZONAS QUE PODRÍAN INUNDARSE", inicio)])

    def _vista(self, sql):
        """(lista de columnas, el lateral que calcula ancho_m) de rio_cauce_mapa."""
        m = re.search(r"create or replace view rio_cauce_mapa with \(security_invoker = true\) as select (.*?) "
                      r"from rio_cauce c cross join lateral \((.*?)\) a;", sql)
        self.assertIsNotNone(m)
        return m.group(1), m.group(2)

    def test_nombre_orden_e_idempotente(self):
        self.assertTrue(self.archivo.is_file())
        self.assertGreater(self.archivo.name, "20261222000000_aviso_quebrada.sql")
        self.assertTrue((SUPABASE / "migrations" / "20261222000000_aviso_quebrada.sql").is_file())
        sin_textos = re.sub(r"'[^']*'", "''", self.sql)
        permitidas = (r"alter table rio_cauce add column if not exists ancho_min_m smallint "
                      r"check \(ancho_min_m between 60 and 1000\)$",
                      r"comment on column rio_cauce\.ancho_min_m is ''$",
                      r"create or replace view rio_cauce_mapa with \(security_invoker = true\) as select ",
                      r"revoke all on rio_cauce_mapa from anon, authenticated$",
                      r"grant select on rio_cauce_mapa to anon, authenticated$",
                      r"comment on view rio_cauce_mapa is ''( '')*$")
        sentencias = [s.strip() for s in sin_textos.split(";") if s.strip()]
        self.assertEqual(len(sentencias), len(permitidas))
        for s, p in zip(sentencias, permitidas):
            self.assertRegex(s, "^" + p)
        self.assertNotRegex(sin_textos.lower(), r"\b(drop|truncate|insert|update|delete)\b|alter view")
        self.assertIn("Idempotente", self.texto)
        # el check es el que revisa el cargador
        self.assertIn(f"between {cc.ANCHO_MIN_M} and {cc.ANCHO_MAX_M}", self.sql)

    def test_la_vista_conserva_sus_columnas_y_toma_el_mayor(self):
        columnas_antes, ancho_antes = self._vista(self.franja)
        columnas, ancho = self._vista(self.sql)
        # create or replace view exige las mismas columnas, en el mismo orden y del mismo tipo
        self.assertEqual(columnas, columnas_antes)
        caso = ("case " + " ".join(f"when c.km < {tope} then {m}" for tope, m in cc.ANCHOS_POR_KM)
                + f" else {cc.ANCHO_LARGO_M} end")
        self.assertEqual(ancho_antes, f"select ({caso})::int as ancho_m")
        self.assertEqual(ancho, f"select greatest({caso}, coalesce(c.ancho_min_m, 0))::int as ancho_m")
        self.assertIn("with (security_invoker = true)", self.sql)
        self.assertIn("revoke all on rio_cauce_mapa from anon, authenticated; "
                      "grant select on rio_cauce_mapa to anon, authenticated;", self.sql)
        self.assertIn("250 m si km >= 200, ' 'o rio_cauce.ancho_min_m si es mayor). '", self.sql)

    def test_schema_igual_a_la_migracion(self):
        # sección H: la vista, sus permisos y los comentarios de la vista y de la columna
        self.assertEqual(self._vista(self.seccion_h), self._vista(self.sql))
        for patron in (r"comment on column rio_cauce\.ancho_min_m is '[^']*';", r"comment on view rio_cauce_mapa is [^;]*;",
                       r"revoke all on rio_cauce_mapa from anon, authenticated;",
                       r"grant select on rio_cauce_mapa to anon, authenticated;"):
            [en_migracion] = re.findall(patron, self.sql)
            self.assertEqual(re.findall(patron, self.seccion_h), [en_migracion], patron)
        # la tabla de la sección E trae la columna al final, como queda en la BD
        self.assertIn("ts_carga timestamptz not null default now(), ancho_min_m smallint check (ancho_min_m between 60 "
                      "and 1000) );", _plano(self.schema))
        self.assertRegex(self.schema, r"\n--   20261222130000 rio_cauce_ancho_min +\(pendiente de aplicar\) +"
                                      r"rio_cauce\.ancho_min_m ")


class TestAliasReal(unittest.TestCase):
    def test_archivo_del_repo(self):
        alias = cc.leer_alias()
        self.assertEqual(alias["senamhi"], {"biavo": "biabo", "cajamarquino": "cajamarca", "callacame": "callaccame",
                                            "maure": "mauri", "quilviri": "quilvire"})
        for destino in alias["senamhi"].values():       # todos llevan a un cauce guardado
            self.assertTrue((cc.COPIAS / f"{destino}.geojson").exists(), destino)
        # ANA 'Biavo' es el Biabo del trazo; ANA cambió el río de su estación Santa Ana a 'Corpacancha' el 18-12-2026
        self.assertEqual(alias["ana"], {"biavo": "biabo", "santa_ana": "corpacancha"})
        for origen, destino in alias["ana"].items():
            self.assertEqual((origen, destino), (cc.slug(origen), cc.slug(destino)))
            self.assertTrue((cc.COPIAS / f"{destino}.geojson").exists(), destino)
            self.assertNotIn(origen, alias["rios"])
        for clave, a in alias["rios"].items():
            self.assertEqual(clave, cc.slug(clave), clave)
            self.assertTrue(a.get("nombre") or a.get("sin_trazo") or a.get("radio_m") or a.get("nota")
                            or a.get("ancho_min_m"), clave)
            if a.get("capa"):
                self.assertIn(a["capa"], ar.CAPAS)
        self.assertIn("sin_trazo", alias["rios"]["titicaca"])
        self.assertIn("sin_trazo", alias["rios"]["canopampa"])
        self.assertEqual(alias["rios"]["chancay_lambayeque"]["nombre"], "Río Chancay")
        # Piura: la estación Puente Sanchez Cerro queda a 35 m del trazo de RJ056; la nota documenta que la
        # fila perdió la estación por el orden de carga, no por la distancia (sin radio_m ni sin_trazo)
        piura = alias["rios"]["piura"]
        self.assertIn("Puente Sanchez Cerro", piura["nota"])
        self.assertNotIn("radio_m", piura)
        self.assertNotIn("sin_trazo", piura)

    def test_ancho_minimo_del_repo(self):
        # medidos por una orilla, el San Alejandro bajó de 250 a 120 m y el Tulumayo de 120 a 60 m: la franja dejaba
        # fuera al pueblo de San Alejandro (205 m), a Vitoc (106 m) y a La Esperanza (94 m). Su mínimo es el ancho
        # que tenían con las dos orillas
        alias = cc.leer_alias()
        self.assertEqual(cc.errores_alias(alias), [])
        minimos = {c: a["ancho_min_m"] for b in ("rios", "solo_trazo") for c, a in alias[b].items() if "ancho_min_m" in a}
        self.assertEqual(minimos, {"san_alejandro": 250, "tulumayo": 120})
        km = {}
        for rio, minimo in minimos.items():
            fc = json.loads((cc.COPIAS / f"{rio}.geojson").read_text(encoding="utf-8"))
            registros = [f["geometry"]["coordinates"] for f in fc["features"]]
            lineas = [l for ls in registros for l in ls]
            km[rio] = round(cc.longitud_km(lineas) - sum(cc.km_dos_orillas(ls) for ls in registros) / 2, 2)
            self.assertLess(cc.ancho_franja(km[rio]), minimo, rio)                         # el mínimo sube la franja
            self.assertEqual(cc.ancho_franja(round(cc.longitud_km(lineas), 2)), minimo, rio)   # con las dos orillas
            self.assertEqual(cc.ancho_franja(km[rio], minimo), minimo, rio)
        self.assertEqual(km, {"san_alejandro": 163.7, "tulumayo": 37.12})
        for texto in ("llanura amazónica", "pueblo de San Alejandro (a 205 m"):
            self.assertIn(texto, alias["rios"]["san_alejandro"]["ancho_por_que"])
        for texto in ("dos orillas, a unos 63 m", "Vitoc (a 106 m", "La Esperanza (94 m)"):
            self.assertIn(texto, alias["rios"]["tulumayo"]["ancho_por_que"])
        nota = json.loads(cc.ALIAS_ARCHIVO.read_text(encoding="utf-8"))["_nota"]
        for opcion in ("ancho_min_m", "ancho_por_que", cc.MIGRACION_ANCHO_MIN):
            self.assertIn(opcion, nota)

    def test_solo_trazo_del_repo_y_sus_copias(self):
        # Trujillo, Chiclayo y Cusco no tenían ningún río trazado, Baños del Inca y Llacanora leían el Mashcón
        # o el Cajamarca y Huancavelica el Mantaro, a 28 km: cada uno tiene su río sin estación, con la copia de
        # backend/data/cauces y el punto sobre el trazo (a menos de 50 m)
        alias = cc.leer_alias()
        self.assertEqual(set(alias), {"rios", "senamhi", "ana", "solo_trazo", "estaciones_senamhi"})
        nota = json.loads(cc.ALIAS_ARCHIVO.read_text(encoding="utf-8"))["_nota"]
        for opcion in ("solo_trazo", "excluir_cerca_de", "sigue_por", "quitar_sueltos", "estaciones_senamhi"):
            self.assertIn(opcion, nota)
        esperado = {"moche": ("Moche", "Trujillo", "La Libertad", "ana_rj056"),
                    "reque": ("Reque", "Chiclayo", "Lambayeque", "ana_rj056"),
                    "huatanay": ("Huatanay", "Cusco", "Cusco", "ana_ign"),
                    "chonta": ("Chonta", "Baños del Inca", "Cajamarca", "ana_ign"),
                    "ichu": ("Ichu", "Huancavelica", "Huancavelica", "ana_rj056")}
        self.assertEqual(sorted(alias["solo_trazo"]), sorted(esperado))
        for clave, a in alias["solo_trazo"].items():
            rio, ciudad, depto, capa = esperado[clave]
            self.assertEqual(clave, cc.slug(clave))
            self.assertTrue(a["nombre"].startswith("Río ") and a.get("nota"), clave)
            self.assertEqual((a["ciudad"], a["departamento"]), (ciudad, depto))
            lat, lon = a["punto"]
            self.assertTrue(cc.LAT_PERU[0] <= lat <= cc.LAT_PERU[1] and cc.LON_PERU[0] <= lon <= cc.LON_PERU[1], clave)
            o = cc.objetivo_solo_trazo(clave, a)
            self.assertEqual((o.rio, o.estaciones, o.ces), (rio, [], []))
            fc = json.loads((cc.COPIAS / f"{clave}.geojson").read_text(encoding="utf-8"))
            self.assertEqual((fc["rio_ana"], fc["rio"], fc["capa"], fc["nombre_capa"]), (clave, rio, capa, a["nombre"]))
            lineas = cc.lineas_de_copia(fc)
            self.assertLess(cc.distancia_m(lat, lon, lineas), 50, clave)
            self.assertTrue(cc.en_peru(lineas))

    def test_crisnejas_sin_el_cajamarca(self):
        # la línea 'Río Crisnejas' de RJ056 subía por el Cajamarca y el Chonta: la copia ya va cortada y
        # conserva el tramo de sus estaciones (Puente Crisnejas, ANA y SENAMHI 220201)
        alias = cc.leer_alias()
        self.assertEqual(alias["rios"]["crisnejas"]["excluir_cerca_de"], {"rio": "cajamarca", "m": 300})
        leer = lambda rio: cc.lineas_de_copia(json.loads((cc.COPIAS / f"{rio}.geojson").read_text(encoding="utf-8")))
        cris, caj = leer("crisnejas"), leer("cajamarca")
        self.assertEqual(cc.quitar_cerca(cris, caj, 300), cris)          # nada a menos de 300 m del Cajamarca
        self.assertAlmostEqual(cc.longitud_km(cris), 47.8, delta=0.5)    # de 153,2 km
        self.assertLess(cc.distancia_m(-7.4639, -78.1131, cris), 300)     # Puente Crisnejas (ANA)
        self.assertLess(cc.distancia_m(-7.46354, -78.11313, cris), 300)   # 220201 (SENAMHI)
        for lugar, (lat, lon) in {"Baños del Inca": (-7.1626, -78.4609), "Llacanora": (-7.1922, -78.4257),
                                  "Jesús": (-7.2470, -78.3791)}.items():
            self.assertGreater(cc.distancia_m(lat, lon, cris), 30_000, lugar)

    def test_chonta_sin_el_cajamarca_ni_el_mashcon(self):
        # Baños del Inca y Llacanora están sobre el Chonta (IGN 5564, 27,3 km) y leían el Mashcón (1,9 km) o el
        # Cajamarca (3,5 km). Su copia no repite la del Cajamarca ni el trazo vigilado del Mashcón
        alias = cc.leer_alias()
        ch = alias["solo_trazo"]["chonta"]
        self.assertEqual(ch["excluir_cerca_de"], [{"rio": "cajamarca", "m": 300}, {"rio": "mashcon", "m": 300}])
        leer = lambda rio: cc.lineas_de_copia(json.loads((cc.COPIAS / f"{rio}.geojson").read_text(encoding="utf-8")))
        chonta, caj = leer("chonta"), leer("cajamarca")
        self.assertFalse((cc.COPIAS / "mashcon.geojson").exists())        # el Mashcón sale de rio_vigilado
        mashcon, nombre, donde = cc.trazo_de_otro("mashcon")
        self.assertEqual((nombre, donde), ("Mashcón", "su trazo de rio_vigilado"))
        self.assertEqual(cc.quitar_cerca(chonta, caj, 300), chonta)
        self.assertEqual(cc.quitar_cerca(chonta, mashcon, 300), chonta)
        self.assertEqual(len(cc.grupos_unidos(chonta)), 2)                 # el corte en la unión con el Mashcón
        self.assertAlmostEqual(cc.longitud_km(chonta), 26.1, delta=0.1)
        self.assertLess(cc.distancia_m(-7.1626, -78.4609, chonta), 600)    # Baños del Inca
        self.assertLess(cc.distancia_m(-7.1922, -78.4257, chonta), 400)    # Llacanora
        self.assertGreater(cc.distancia_m(-7.1626, -78.4609, mashcon), 1800)
        self.assertGreater(cc.distancia_m(-7.1922, -78.4257, caj), 3400)
        # recargar la copia con el alias del repo la deja igual y pasa la validación (radio_m 3000: el
        # pedazo de Llacanora queda a 2,5 km del punto)
        o = cc.objetivo_solo_trazo("chonta", ch)
        r = cc.completar(cc.leer_copia(o, {"chonta": ch}), ch["nombre"], cc.radio_de(o, ch))
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual((r.km, r.lineas), (26.11, chonta))
        self.assertIn("ni el río Mashcón (a menos de 300 m de su trazo de rio_vigilado)", r.avisos[1])

    def test_san_juan_llega_al_mar(self):
        # el San Juan de la Carta Nacional acaba en Conta (bocatoma), 18 km aguas arriba de Chincha: sigue por el
        # Río Chico y el Río Matagente hasta el mar
        alias = cc.leer_alias()
        sj = alias["rios"]["san_juan"]
        self.assertEqual((sj["capa"], sj["sigue_por"], sj["quitar_sueltos"]), ("ana_ign", ["Río Chico", "Río Matagente"], True))
        self.assertNotIn("radio_m", sj)
        fc = json.loads((cc.COPIAS / "san_juan.geojson").read_text(encoding="utf-8"))
        self.assertEqual([f["properties"]["NOMBRE_COMPLETO"] for f in fc["features"]],
                         ["Río San Juan", "Río Chico", "Río Matagente"])
        self.assertEqual(fc["nombre_capa"], "Río San Juan")
        lineas = cc.lineas_de_copia(fc)
        self.assertLess(cc.distancia_m(-13.4394, -75.9751, lineas), 100)        # Conta (SENAMHI 203501): antes 1067 m
        self.assertLess(cc.distancia_m(-13.45935, -76.15243, lineas), 1000)     # Chincha (localidades_senamhi.json)
        # la Plaza de Armas de Chincha Alta (OpenStreetMap) queda a 5,2 km del Chico, como dice la nota (decía 6,1 km
        # del centro: se había medido desde una cancha 0,9 km al norte)
        self.assertAlmostEqual(cc.distancia_m(-13.4176, -76.1326, lineas), 5250, delta=50)
        self.assertIn("el Chico a 5,2 km de la Plaza de Armas de Chincha Alta", sj["nota"])
        # sin el pedazo suelto del registro del San Juan (16,55 km cerca de -13,0, -75,53, a 19,8 km del resto): un
        # solo grupo de líneas, con las dos orillas
        self.assertEqual(len(cc.grupos_unidos(lineas)), 1)
        self.assertAlmostEqual(cc.longitud_km(lineas), 231.61, delta=0.01)
        self.assertGreater(cc.distancia_m(-13.0, -75.53, lineas), 19_000)
        o = cc.Objetivo(rio_ana="san_juan", rio="San Juan", anclas=[cc.Ancla("CONTA", -13.4394, -75.9751, "senamhi", "203501")],
                        ces=["203501"])
        r = cc.completar(cc.leer_copia(o, {"san_juan": sj}), "San Juan", cc.radio_de(o, sj))
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual(r.lineas, lineas)
        # la Carta Nacional dibuja los tres con las dos orillas (lo declarado también): los km cuentan una y quedan
        # bajo los 200 km con los que rio_cauce_mapa ensancha la franja de 120 a 250 m (con las dos, 248,16 km)
        self.assertLess(r.km, 200)
        self.assertEqual((r.km, r.km_declarado), (141.18, 248.22))
        # las orillas que salen del mismo nudo cuentan (antes no: 155,09 km, con el Chico en el 74 % y el Matagente
        # en el 78 %)
        self.assertEqual(r.avisos, ["sigue aguas abajo por Río Chico y Río Matagente (otros nombres del mismo cauce en la "
                                    "capa): 64.06 km de los 141.18 km",
                                    "Río Chico: la capa trae las dos orillas (89% de sus líneas junto a otra): los km "
                                    "cuentan una",
                                    "Río Matagente: la capa trae las dos orillas (83% de sus líneas junto a otra): los km "
                                    "cuentan una"])
        # la nota del alias dice lo mismo
        self.assertIn("(el Chico en el 89 % de sus líneas, el Matagente en el 83 %)", sj["nota"])
        self.assertIn(f"el trazo mide {r.km:.1f} km, contando una orilla".replace(".", ","), sj["nota"])
        # en Chincha Alta y en el valle la línea más cercana es el Chico o el Matagente: la web nombra el río con sus
        # dos brazos (decía 'A 5,1 km del río San Juan')
        self.assertEqual(sj["mostrar"], "Río San Juan (Chico y Matagente)")
        self.assertEqual((r.nombre, cc.fila(r)["nombre"], r.nombre_capa),
                         ("Río San Juan (Chico y Matagente)", "Río San Juan (Chico y Matagente)", "Río San Juan"))

    def test_km_de_las_copias_ign(self):
        # los km de una orilla de cada copia de la Carta Nacional del repo, como los mide completar (las copias ya
        # vienen cortadas: excluir_cerca_de y quitar_sueltos no les quitan nada); si un cambio en km_dos_orillas o una
        # copia nueva los mueve, se ve aquí. Ninguna tiene una línea abierta que corra junto a sí misma (el aviso de
        # completar): el San Alejandro es un contorno que cierra a 47 m y con la boca a más de 150 m contaría sus dos
        # orillas enteras (~300 km y la franja de 250 m)
        esperado = {"cajamarca": 65.07, "charanal": 16.53, "chinchao": 50.19, "chonta": 26.11, "chotano": 114.54,
                    "chunchuca": 65.06, "corpacancha": 19.39, "cumbaza": 53.39, "cunas": 78.47, "desaguadero": 20.02,
                    "higueras": 12.85, "huancabamba": 226.66, "huatanay": 38.89, "limbani": 41.37, "llaucano": 52.79,
                    "mapacho": 30.21, "maygasbamba": 12.05, "namora": 17.71, "otora": 16.64, "palpa": 12.02,
                    "quilvire": 16.2, "rumichaca": 7.01, "san_alejandro": 163.7, "san_juan": 141.18, "shullcas": 5.51,
                    "sisa": 175.3, "socabaya": 9.2, "tulumayo": 37.12, "ushusuma": 31.32, "vichaycocha": 10.14,
                    "zapatilla": 39.94}
        medidos = {}
        for ruta in sorted(cc.COPIAS.glob("*.geojson")):
            fc = json.loads(ruta.read_text(encoding="utf-8"))
            if fc["capa"] != "ana_ign":
                continue
            registros = [f["geometry"]["coordinates"] for f in fc["features"]]
            lineas = [l for ls in registros for l in ls]
            medidos[ruta.stem] = round(cc.longitud_km(lineas) - sum(cc.km_dos_orillas(ls) for ls in registros) / 2, 2)
            for l in lineas:
                largo = cc.longitud_km([l])
                if largo >= cc.KM_JUNTO_A_SI:
                    propio = cc.km_dos_orillas([l], abiertas=True)
                    self.assertFalse(propio >= cc.KM_JUNTO_A_SI and propio >= largo / 4, (ruta.stem, largo, propio))
        self.assertEqual(medidos, esperado)
        # el contorno del San Alejandro: una línea de 272 km con las puntas a 47 m
        lineas = cc.lineas_de_copia(json.loads((cc.COPIAS / "san_alejandro.geojson").read_text(encoding="utf-8")))
        largas = [l for l in lineas if cc.longitud_km([l]) > 200]
        self.assertEqual(len(largas), 1)
        self.assertAlmostEqual(cc.longitud_km(largas), 272.45, delta=0.01)
        self.assertAlmostEqual(cc.haversine_km(largas[0][0], largas[0][-1]) * 1000, 47, delta=1)

    def test_ichu_cruza_huancavelica(self):
        # Huancavelica no tenía río trazado (el Mantaro, el más cercano, a 28 km) y el Ichu la cruza: en RJ056 son
        # dos registros con el código 49964, de sus nacientes a su junta con el Mantaro (la Carta Nacional no trae
        # el de arriba)
        ichu = cc.leer_alias()["solo_trazo"]["ichu"]
        self.assertEqual((ichu["nombre"], ichu["punto"]), ("Río Ichu", [-12.7851, -74.9737]))
        self.assertNotIn("capa", ichu)
        fc = json.loads((cc.COPIAS / "ichu.geojson").read_text(encoding="utf-8"))
        self.assertEqual([(f["properties"]["CODIGO_CA"], f["properties"]["NOMBRE_UH"]) for f in fc["features"]],
                         [("49964", "Cuenca Mantaro")] * 2)
        lineas = cc.lineas_de_copia(fc)
        self.assertEqual(len(cc.grupos_unidos(lineas)), 1)
        self.assertLess(cc.distancia_m(-12.7861, -74.9736, lineas), 150)     # Huancavelica (frontend/src/data/cities.js)
        self.assertLess(cc.distancia_m(-12.78526, -74.97692, lineas), 100)   # Ascensión (censo 2017)
        self.assertLess(cc.distancia_m(-12.6426, -74.8617, lineas), 100)     # Acoria (censo 2017)
        mantaro = cc.lineas_de_copia(json.loads((cc.COPIAS / "mantaro.geojson").read_text(encoding="utf-8")))
        self.assertGreater(cc.distancia_m(-12.7861, -74.9736, mantaro), 28_000)
        self.assertLess(cc.distancia_m(-12.53405, -74.92926, mantaro), 100)  # su punta de abajo, en el Mantaro
        o = cc.objetivo_solo_trazo("ichu", ichu)
        r = cc.completar(cc.leer_copia(o, {"ichu": ichu}), ichu["nombre"], cc.radio_de(o, ichu))
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual((r.km, r.km_declarado, r.lineas), (102.88, 102.59, lineas))

    def test_quitar_sueltos_solo_donde_se_pide(self):
        # no es general: el registro del Huayllabamba (chunchuca) son dos grupos que se tocan a 8 m a mitad de línea,
        # sin unirse por un extremo; con la opción perdería el de 21,65 km, a 24 km de la estación Cacao
        alias = cc.leer_alias()
        con = sorted(k for bloque in ("rios", "solo_trazo") for k, a in alias[bloque].items() if a.get("quitar_sueltos"))
        self.assertEqual(con, ["san_juan"])
        ch = alias["rios"]["chunchuca"]
        lineas = cc.lineas_de_copia(json.loads((cc.COPIAS / "chunchuca.geojson").read_text(encoding="utf-8")))
        self.assertEqual(sorted(round(cc.longitud_km([lineas[k] for k in g]), 2) for g in cc.grupos_unidos(lineas)),
                         [21.65, 62.89])
        o = cc.Objetivo(rio_ana="chunchuca", rio="Chunchuca", anclas=[cc.Ancla("Cacao", -5.8837, -78.9625, "ana")])
        r = cc.completar(cc.leer_copia(o, {"chunchuca": ch}), ch["nombre"], cc.radio_de(o, ch))
        self.assertTrue(r.ok, r.motivo)
        self.assertEqual(r.lineas, lineas)
        forzado = {**ch, "quitar_sueltos": True}
        with self.assertLogs("cargar_cauces", level="INFO") as logs:
            r = cc.completar(cc.leer_copia(o, {"chunchuca": forzado}), ch["nombre"], cc.radio_de(o, forzado))
        self.assertAlmostEqual(cc.longitud_km(r.lineas), 62.89, delta=0.01)
        self.assertIn("chunchuca: quitar_sueltos quitó 21.65 km", "\n".join(logs.output))

    def test_estaciones_senamhi_del_repo(self):
        alias = cc.leer_alias()
        self.assertEqual(cc.rios_fijos(alias), {"210803": "la_leche", "215000": "ushusuma", "47265686": "colca"})
        for ce, v in alias["estaciones_senamhi"].items():
            self.assertTrue(v.get("nota"), ce)
            self.assertTrue((cc.COPIAS / f"{v['rio']}.geojson").exists(), ce)
        leer = lambda rio: cc.lineas_de_copia(json.loads((cc.COPIAS / f"{rio}.geojson").read_text(encoding="utf-8")))
        # Sibayo (47265686) queda a 24 m del Colca y a 459 m del Llapa, donde ANA pone su estación homónima
        self.assertLess(cc.distancia_m(-15.494169, -71.463688, leer("colca")), 50)
        self.assertGreater(cc.distancia_m(-15.494169, -71.463688, leer("llapa")), 400)
        # Puente Lutis (210803, en el Sangana para SENAMHI) queda a 36 m del La Leche de RJ056
        self.assertLess(cc.distancia_m(-6.34723, -79.3416, leer("la_leche")), 50)
        # Canal Uchusuma (215000) es la estación del ushusuma (400 m, su radio_m); el uchusuma es Cerro Blanco
        self.assertLess(cc.distancia_m(-17.5807, -69.6264, leer("ushusuma")), alias["rios"]["ushusuma"]["radio_m"])
        self.assertGreater(cc.distancia_m(-17.5807, -69.6264, leer("uchusuma")), cc.DIST_SENAMHI_M)

    def test_rios_nuevos_del_repo(self):
        # los ríos con estación y sin trazo del 21-12-2026: la copia con el nombre de la capa (el del alias si
        # ANA lo llama distinto) y la estación a menos de 300 m
        nuevos = {
            "colca": ("ana_rj056", "Río Colca", 303.8, (-15.494169, -71.463688)),         # SIBAYO 47265686
            "limbani": ("ana_ign", "Río Limbani", 45.68, (-14.1522, -69.6907)),            # LIMBANI 260501
            "maygasbamba": ("ana_ign", "Río La Quebrada", 12.05, (-6.67411, -78.52437)),   # MAYGASBAMBA 221110
            "pallanga": ("ana_rj056", "Río Conocancha", 59.18, (-11.1865, -76.32569)),     # Pallanga (ANA) y 230801
            "rumichaca": ("ana_ign", "Quebrada Rumichaca", 7.01, (-11.6989, -76.1064)),    # RUMICHACA 230803
            "sumbay": ("ana_rj056", "Río Chili - Sumbay", 39.26, (-15.84122, -71.11446)),  # Sumbay (ANA) y 472ED434
            "chunchuca": ("ana_ign", "Río Huayllabamba", 84.55, (-5.8837, -78.9625)),      # Cacao (ANA) y 220405
            "yauli": ("ana_rj056", "Río Yauli", 58.0, (-11.631925, -76.051003)),           # Yauli (ANA)
            "sisa": ("ana_ign", "Río Sisa", 180.01, (-6.811333, -76.576736)),              # Bocatoma San Pablo (ANA)
        }
        alias = cc.leer_alias()
        for rio, (capa, nombre, km, (lat, lon)) in nuevos.items():
            fc = json.loads((cc.COPIAS / f"{rio}.geojson").read_text(encoding="utf-8"))
            self.assertEqual((fc["rio_ana"], fc["capa"], fc["nombre_capa"]), (rio, capa, nombre))
            a = alias["rios"].get(rio, {})
            self.assertNotIn("sin_trazo", a, rio)
            if cc.nombre_normalizado(nombre) != rio:
                self.assertEqual((a.get("nombre"), a.get("capa")), (nombre, capa), rio)
            lineas = cc.lineas_de_copia(fc)
            self.assertAlmostEqual(cc.longitud_km(lineas), km, delta=0.05, msg=rio)
            self.assertLess(cc.distancia_m(lat, lon, lineas), cc.DIST_OK_M, rio)
            self.assertTrue(cc.en_peru(lineas), rio)


if __name__ == "__main__":
    unittest.main()
